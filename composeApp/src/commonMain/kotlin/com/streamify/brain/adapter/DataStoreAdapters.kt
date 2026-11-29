package com.streamify.brain.adapter

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SubjectRef
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.CachedCandidatePool
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.StoredTasteModel
import com.streamify.brain.spi.TasteStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.ExperimentalTime

internal val homeBrainJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

object HomeBrainPreferenceKeys {
    const val HAS_COMPLETED_TASTE_CALIBRATION = "has_completed_taste_calibration"
    const val DEBUG_SCORE_INSPECTOR = "home_brain_debug_scores"
    const val SIGNAL_LOG_JSON = "home_brain_signal_log_v1"
    const val BOOTSTRAPPED_FLAG = "home_brain_bootstrapped_v1"
    const val EXPOSURES_JSON = "home_brain_exposures_v1"
    const val CANDIDATE_CACHE_JSON = "home_brain_candidate_cache_v1"
    const val TASTE_MODEL_JSON = "home_brain_taste_model_v1"
    const val CONFIG_JSON = "home_brain_config_v1"
}

class DataStoreBrainConfigSource(
    private val dataStoreManager: DataStoreManager,
) {
    val hasCompletedCalibration: Flow<Boolean> =
        dataStoreManager.getString(HomeBrainPreferenceKeys.HAS_COMPLETED_TASTE_CALIBRATION)
            .map { it == TRUE }

    suspend fun setCalibrationCompleted(completed: Boolean) {
        dataStoreManager.putString(
            HomeBrainPreferenceKeys.HAS_COMPLETED_TASTE_CALIBRATION,
            if (completed) TRUE else "FALSE",
        )
    }

    suspend fun loadConfig(): HomeBrainConfig {
        val raw = dataStoreManager.getString(HomeBrainPreferenceKeys.CONFIG_JSON).firstOrNull()
        if (raw.isNullOrBlank()) return HomeBrainConfig()
        return runCatching { homeBrainJson.decodeFromString<HomeBrainConfig>(raw) }
            .getOrDefault(HomeBrainConfig())
    }

    suspend fun saveConfig(config: HomeBrainConfig) {
        dataStoreManager.putString(
            HomeBrainPreferenceKeys.CONFIG_JSON,
            homeBrainJson.encodeToString(config),
        )
    }
}

@Serializable
private data class PersistedSignalLog(
    val nextCursor: Long = 1L,
    val entries: List<SignalEnvelope> = emptyList(),
)

/**
 * Append-only bounded [SignalLogPort] persisted in [DataStoreManager], with a one-time
 * day-1 bootstrap that converts existing Room playback history, liked songs, and playlists
 * into immutable [Signal] records (leaving calibration unset so users still see onboarding once).
 */
@OptIn(ExperimentalTime::class)
class DataStoreSignalLogAdapter(
    private val dataStoreManager: DataStoreManager,
    private val analyticsRepository: AnalyticsRepository,
    private val songRepository: SongRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
) : SignalLogPort {
    private val mutex = Mutex()
    private val tailFlow = MutableSharedFlow<SignalEnvelope>(extraBufferCapacity = 64)
    private var loaded: PersistedSignalLog? = null

    override suspend fun append(signal: Signal): Long = mutex.withLock {
        val current = ensureBootstrappedLocked()
        val cursor = current.nextCursor
        val envelope = SignalEnvelope(cursor = cursor, signal = signal)
        val trimmed = trimRetainingPinned(current.entries + envelope, MAX_LOG_ENTRIES)
        val updated = PersistedSignalLog(nextCursor = cursor + 1L, entries = trimmed)
        persistLocked(updated)
        tailFlow.tryEmit(envelope)
        cursor
    }

    override suspend fun readAfter(cursor: Long, limit: Int): List<SignalEnvelope> = mutex.withLock {
        val current = ensureBootstrappedLocked()
        current.entries
            .asSequence()
            .filter { it.cursor > cursor }
            .take(limit)
            .toList()
    }

    override suspend fun latestCursor(): Long = mutex.withLock {
        val current = ensureBootstrappedLocked()
        (current.nextCursor - 1L).coerceAtLeast(0L)
    }

    override fun tail(): Flow<SignalEnvelope> = tailFlow.asSharedFlow()

    override suspend fun clear() {
        mutex.withLock {
            val empty = PersistedSignalLog(nextCursor = 1L, entries = emptyList())
            persistLocked(empty)
        }
    }

    private suspend fun ensureBootstrappedLocked(): PersistedSignalLog {
        loaded?.let { return it }

        val raw = dataStoreManager.getString(HomeBrainPreferenceKeys.SIGNAL_LOG_JSON).firstOrNull()
        val existing = if (!raw.isNullOrBlank()) {
            runCatching { homeBrainJson.decodeFromString<PersistedSignalLog>(raw) }.getOrNull()
        } else {
            null
        }

        val alreadyBootstrapped =
            dataStoreManager.getString(HomeBrainPreferenceKeys.BOOTSTRAPPED_FLAG).firstOrNull() == TRUE
        if (existing != null && (existing.entries.isNotEmpty() || alreadyBootstrapped)) {
            loaded = existing
            return existing
        }

        val seeded = runDayOneBootstrapLocked(existing ?: PersistedSignalLog())
        dataStoreManager.putString(HomeBrainPreferenceKeys.BOOTSTRAPPED_FLAG, TRUE)
        persistLocked(seeded)
        return seeded
    }

    private suspend fun runDayOneBootstrapLocked(base: PersistedSignalLog): PersistedSignalLog {
        val signals = ArrayList<Signal>()
        var seq = 0L

        val events = runCatching {
            analyticsRepository.getPlaybackEventsByOffset(offset = 0, limit = 250).firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        val likedSongs = runCatching {
            songRepository.getLikedSongs().firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        val playlists = runCatching {
            localPlaylistRepository.getAllLocalPlaylists().firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        val allIds = LinkedHashSet<String>().apply {
            events.forEach { if (it.videoId.isNotBlank()) add(it.videoId) }
            playlists.forEach { pl -> pl.tracks.orEmpty().take(15).forEach { if (it.isNotBlank()) add(it) } }
        }.toList()

        val songsById: Map<String, SongEntity> = if (allIds.isNotEmpty()) {
            runCatching {
                songRepository.getSongsByListVideoId(allIds).firstOrNull().orEmpty().associateBy { it.videoId }
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        val tz = TimeZone.currentSystemDefault()

        for (ev in events.sortedBy { it.timestamp }) {
            if (ev.videoId.isBlank()) continue
            val song = songsById[ev.videoId]
            val artists = song?.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) }
            val epochMs = ev.timestamp.toEpochMsSafe(tz)
            val durationMs = (ev.durationSecond.takeIf { it > 0 } ?: song?.durationSeconds?.toLong() ?: 0L) * 1000L
            val playedMs = ev.listenedSecond.coerceAtLeast(0L) * 1000L
            seq++
            if (durationMs > 0L && playedMs < (durationMs * 0.25).toLong() && playedMs < 25_000L) {
                signals.add(
                    Signal.Skipped(
                        id = "boot_skip_$seq",
                        atEpochMs = epochMs,
                        localHourOfDay = ev.timestamp.hour,
                        trackKey = TrackKey(ev.videoId),
                        artistIds = artists,
                        playedMs = playedMs,
                        durationMs = durationMs,
                        sourceOrigin = OriginTag.LISTENING_HISTORY,
                    ),
                )
            } else {
                signals.add(
                    Signal.Played(
                        id = "boot_play_$seq",
                        atEpochMs = epochMs,
                        localHourOfDay = ev.timestamp.hour,
                        trackKey = TrackKey(ev.videoId),
                        artistIds = artists,
                        albumId = ev.albumBrowseId ?: song?.albumId,
                        playedMs = playedMs.coerceAtLeast(30_000L),
                        durationMs = durationMs,
                        sourceOrigin = OriginTag.LISTENING_HISTORY,
                    ),
                )
            }
        }

        for (song in likedSongs.take(150)) {
            if (song.videoId.isBlank()) continue
            val ts = song.favoriteAt ?: song.inLibrary
            seq++
            signals.add(
                Signal.Liked(
                    id = "boot_like_$seq",
                    atEpochMs = ts.toEpochMsSafe(tz),
                    localHourOfDay = ts.hour,
                    trackKey = TrackKey(song.videoId),
                    artistIds = song.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                    isLiked = true,
                ),
            )
        }

        for (pl in playlists.take(20)) {
            val ts = pl.inLibrary
            val epochMs = ts.toEpochMsSafe(tz)
            for (vid in pl.tracks.orEmpty().take(15)) {
                if (vid.isBlank()) continue
                val song = songsById[vid]
                seq++
                signals.add(
                    Signal.PlaylistAdded(
                        id = "boot_pl_$seq",
                        atEpochMs = epochMs,
                        localHourOfDay = ts.hour,
                        trackKey = TrackKey(vid),
                        artistIds = song?.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                        playlistId = PlaylistId(pl.id.toString()),
                    ),
                )
            }
        }

        var cursor = base.nextCursor
        val envelopes = ArrayList<SignalEnvelope>(base.entries.size + signals.size)
        envelopes.addAll(base.entries)
        for (sig in signals.sortedBy { it.atEpochMs }) {
            envelopes.add(SignalEnvelope(cursor = cursor++, signal = sig))
        }
        return PersistedSignalLog(
            nextCursor = cursor,
            entries = trimRetainingPinned(envelopes, MAX_LOG_ENTRIES),
        )
    }

    /**
     * Retains the latest [Signal.Anchor] and latest [Signal.Vetoed] per subject when trimming the
     * rolling log so calibration selections and blocked items are never evicted by tail history.
     */
    private fun trimRetainingPinned(
        entries: List<SignalEnvelope>,
        maxEntries: Int,
    ): List<SignalEnvelope> {
        if (entries.size <= maxEntries) return entries

        val latestAnchorCursor = entries.lastOrNull { it.signal is Signal.Anchor }?.cursor
        val latestVetoBySubject = HashMap<SubjectRef, Pair<Long, Boolean>>()
        for (env in entries) {
            when (val sig = env.signal) {
                is Signal.Vetoed -> latestVetoBySubject[sig.subject] = env.cursor to true
                is Signal.Unvetoed -> latestVetoBySubject[sig.subject] = env.cursor to false
                else -> Unit
            }
        }

        val pinned = ArrayList<SignalEnvelope>()
        val unpinned = ArrayList<SignalEnvelope>()
        for (env in entries) {
            val isPinnedAnchor = env.signal is Signal.Anchor && env.cursor == latestAnchorCursor
            val sig = env.signal
            val isPinnedVeto = sig is Signal.Vetoed && latestVetoBySubject[sig.subject] == (env.cursor to true)
            if (isPinnedAnchor || isPinnedVeto) {
                pinned.add(env)
            } else {
                unpinned.add(env)
            }
        }

        if (pinned.size >= maxEntries) {
            return pinned.takeLast(maxEntries)
        }
        val remainingBudget = maxEntries - pinned.size
        val kept = pinned + unpinned.takeLast(remainingBudget)
        return kept.sortedBy { it.cursor }
    }

    private suspend fun persistLocked(log: PersistedSignalLog) {
        loaded = log
        dataStoreManager.putString(
            HomeBrainPreferenceKeys.SIGNAL_LOG_JSON,
            homeBrainJson.encodeToString(log),
        )
    }

    private fun LocalDateTime.toEpochMsSafe(tz: TimeZone): Long =
        runCatching { this.toInstant(tz).toEpochMilliseconds() }.getOrDefault(0L)

    companion object {
        private const val MAX_LOG_ENTRIES = 2_000
    }
}

class DataStoreExposureAdapter(
    private val dataStoreManager: DataStoreManager,
) : ExposureStorePort {
    private val mutex = Mutex()
    private var cache: MutableList<ExposureRecord>? = null

    override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> = mutex.withLock {
        val list = ensureLoadedLocked()
        list.filter { it.atEpochMs >= sinceEpochMs }
    }

    override suspend fun append(record: ExposureRecord) {
        mutex.withLock {
            val list = ensureLoadedLocked()
            list.add(record)
            if (list.size > MAX_EXPOSURES) {
                val excess = list.size - MAX_EXPOSURES
                repeat(excess) { list.removeAt(0) }
            }
            persistLocked(list)
        }
    }

    override suspend fun pruneBefore(cutoffEpochMs: Long) {
        mutex.withLock {
            val list = ensureLoadedLocked()
            val removed = list.removeAll { it.atEpochMs < cutoffEpochMs }
            if (removed) {
                persistLocked(list)
            }
        }
    }

    override suspend fun clearDismissed(
        trackKey: TrackKey?,
        artistIds: List<ArtistId>,
    ) {
        if (trackKey == null && artistIds.isEmpty()) return
        mutex.withLock {
            val list = ensureLoadedLocked()
            val removed = list.removeAll { it.matchesDismissal(trackKey, artistIds) }
            if (removed) {
                persistLocked(list)
            }
        }
    }

    private suspend fun ensureLoadedLocked(): MutableList<ExposureRecord> {
        cache?.let { return it }
        val raw = dataStoreManager.getString(HomeBrainPreferenceKeys.EXPOSURES_JSON).firstOrNull()
        val parsed = if (!raw.isNullOrBlank()) {
            runCatching { homeBrainJson.decodeFromString<List<ExposureRecord>>(raw) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return parsed.toMutableList().also { cache = it }
    }

    private suspend fun persistLocked(list: List<ExposureRecord>) {
        dataStoreManager.putString(
            HomeBrainPreferenceKeys.EXPOSURES_JSON,
            homeBrainJson.encodeToString(list),
        )
    }

    companion object {
        private const val MAX_EXPOSURES = 1_500
    }
}

class DataStoreCandidateCacheAdapter(
    private val dataStoreManager: DataStoreManager,
) : CandidateCachePort {
    private val mutex = Mutex()

    override suspend fun read(maxAgeMs: Long, nowEpochMs: Long): CachedCandidatePool? = mutex.withLock {
        val raw = dataStoreManager.getString(HomeBrainPreferenceKeys.CANDIDATE_CACHE_JSON).firstOrNull()
            ?: return@withLock null
        if (raw.isBlank()) return@withLock null
        val decoded = runCatching { homeBrainJson.decodeFromString<CachedCandidatePool>(raw) }
            .getOrNull() ?: return@withLock null
        if (nowEpochMs - decoded.cachedAtEpochMs <= maxAgeMs) decoded else null
    }

    override suspend fun write(pool: CachedCandidatePool) {
        mutex.withLock {
            dataStoreManager.putString(
                HomeBrainPreferenceKeys.CANDIDATE_CACHE_JSON,
                homeBrainJson.encodeToString(pool),
            )
        }
    }
}

class DataStoreTasteStoreAdapter(
    private val dataStoreManager: DataStoreManager,
) : TasteStorePort {
    private val mutex = Mutex()

    override suspend fun read(): StoredTasteModel? = mutex.withLock {
        val raw = dataStoreManager.getString(HomeBrainPreferenceKeys.TASTE_MODEL_JSON).firstOrNull()
            ?: return@withLock null
        if (raw.isBlank()) return@withLock null
        runCatching { homeBrainJson.decodeFromString<StoredTasteModel>(raw) }.getOrNull()
    }

    override suspend fun write(stored: StoredTasteModel) {
        mutex.withLock {
            dataStoreManager.putString(
                HomeBrainPreferenceKeys.TASTE_MODEL_JSON,
                homeBrainJson.encodeToString(stored),
            )
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            dataStoreManager.putString(HomeBrainPreferenceKeys.TASTE_MODEL_JSON, "")
        }
    }
}

/**
 * One-time migration: converts existing Room playback history, liked songs, and playlists (plus
 * any legacy DataStore signal-log entries) into seed [Signal]s for the segmented store. Calves
 * the day-1 bootstrap out of the old [DataStoreSignalLogAdapter] so its behavior — including
 * "never synthesize an Anchor so onboarding still shows once" — carries over unchanged.
 *
 * Returns an empty list when there is nothing to seed, in which case the caller simply starts
 * with an empty log.
 */
internal suspend fun migrateLegacyDataStoreBrainState(
    dataStoreManager: DataStoreManager,
    analyticsRepository: AnalyticsRepository,
    songRepository: SongRepository,
    localPlaylistRepository: LocalPlaylistRepository,
): List<Signal> {
    val legacy = DataStoreSignalLogAdapter(
        dataStoreManager = dataStoreManager,
        analyticsRepository = analyticsRepository,
        songRepository = songRepository,
        localPlaylistRepository = localPlaylistRepository,
    )
    val envelopes = legacy.readAfter(0L, limit = 5_000)
    return envelopes.map { it.signal }
}
