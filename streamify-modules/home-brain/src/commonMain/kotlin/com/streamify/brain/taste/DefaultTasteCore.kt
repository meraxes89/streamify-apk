package com.streamify.brain.taste

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.StoredTasteModel
import com.streamify.brain.spi.TasteStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultTasteCore(
    private val signalLog: SignalLogPort,
    private val tasteStore: TasteStorePort,
    private val clock: BrainClock,
    private val configProvider: () -> HomeBrainConfig = { HomeBrainConfig() },
) : TasteCore {
    private val mutex = Mutex()
    private var state = PersistedTasteState()
    private var loadedFromStore = false
    private val _snapshot = MutableStateFlow(TasteSnapshot())

    override val snapshot: StateFlow<TasteSnapshot> = _snapshot.asStateFlow()

    override fun scoreArtist(id: ArtistId): Double = _snapshot.value.artistScores[id] ?: 0.0

    override fun scoreGenre(id: GenreId): Double {
        val normalized = GenreId(id.value.trim().lowercase())
        return _snapshot.value.genreScores[normalized] ?: 0.0
    }

    override fun relatedArtists(limit: Int): List<ArtistId> {
        if (limit <= 0) return emptyList()
        val snap = _snapshot.value
        return snap.artistScores.entries
            .asSequence()
            .filter { it.key !in snap.vetoedArtists && it.value > 0.0 }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
            .toList()
    }

    override fun circadianBoost(
        artistIds: List<ArtistId>,
        genres: List<GenreId>,
        hourOfDay: Int,
    ): Double {
        val cfg = configProvider()
        val snap = _snapshot.value
        return CircadianProfile.computeBoost(
            artistIds = artistIds,
            genres = genres,
            hourOfDay = hourOfDay,
            circadianArtistScores = snap.circadianArtistScores,
            circadianGenreScores = snap.circadianGenreScores,
            decay = cfg.decay,
            graph = cfg.graph,
        )
    }

    override suspend fun ingest(signal: Signal) {
        mutex.withLock {
            ensureLoadedLocked()
            val cursor = signalLog.append(signal)
            val cfg = configProvider()
            state = TasteReducer.foldOne(state, SignalEnvelope(cursor, signal), cfg)
            persistAndEmitLocked(cfg)
        }
    }

    override suspend fun syncFromLog() {
        mutex.withLock {
            ensureLoadedLocked()
            val latest = signalLog.latestCursor()
            if (latest < state.cursor) {
                tasteStore.clear()
                state = PersistedTasteState()
            }
            val cfg = configProvider()
            val folded = foldIncrementalFromLogLocked(state, cfg)
            if (folded != state || _snapshot.value.cursor != folded.cursor) {
                state = folded
                persistAndEmitLocked(cfg)
            } else {
                // Re-project snapshot at current clock even if no new signals arrived so time-decay stays fresh.
                _snapshot.value = TasteReducer.projectSnapshot(
                    state = state,
                    nowEpochMs = clock.nowEpochMs(),
                    config = cfg,
                    coroutineContext = currentCoroutineContext(),
                )
            }
        }
    }

    override suspend fun rebuild() {
        mutex.withLock {
            val cfg = configProvider()
            tasteStore.clear()
            state = foldIncrementalFromLogLocked(PersistedTasteState(), cfg)
            persistAndEmitLocked(cfg)
        }
    }

    internal suspend fun enrichAcousticsAndGraph(
        features: Map<TrackKey, AudioFeatures>,
        relatedByArtist: Map<ArtistId, Pair<List<ArtistId>, List<GenreId>>>,
    ) {
        mutex.withLock {
            ensureLoadedLocked()
            val cfg = configProvider()
            var next = state
            if (features.isNotEmpty()) {
                next = TasteReducer.enrichAcoustics(
                    state = next,
                    features = features,
                    bucket = CircadianBucket.fromHour(clock.localHourOfDay()),
                    dayType = DayType.fromDayOfWeek(clock.localDayOfWeek()),
                )
            }
            for ((artistId, pair) in relatedByArtist) {
                next = TasteReducer.registerRelatedArtists(
                    state = next,
                    source = artistId,
                    related = pair.first,
                    genres = pair.second,
                )
            }
            if (next != state) {
                state = next
                persistAndEmitLocked(cfg)
            }
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loadedFromStore || state.cursor > 0L) return
        loadedFromStore = true
        val stored = runCatching { tasteStore.read() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (stored != null && stored.version == TasteReducer.TASTE_MODEL_VERSION) {
            state = stored.state
        }
    }

    private suspend fun foldIncrementalFromLogLocked(
        startState: PersistedTasteState,
        config: HomeBrainConfig,
    ): PersistedTasteState {
        val ctx = currentCoroutineContext()
        var current = startState
        var cursor = current.cursor
        while (true) {
            ctx.ensureActive()
            val batch = signalLog.readAfter(cursor, limit = 500)
            if (batch.isEmpty()) break
            current = TasteReducer.foldAll(current, batch, config, ctx)
            cursor = batch.last().cursor
            if (batch.size < 500) break
        }
        return current
    }

    private suspend fun persistAndEmitLocked(config: HomeBrainConfig) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        runCatching {
            tasteStore.write(
                StoredTasteModel(
                    version = TasteReducer.TASTE_MODEL_VERSION,
                    cursor = state.cursor,
                    state = state,
                ),
            )
        }.onFailure { if (it is CancellationException) throw it }
        _snapshot.value = TasteReducer.projectSnapshot(
            state = state,
            nowEpochMs = clock.nowEpochMs(),
            config = config,
            coroutineContext = ctx,
        )
    }
}
