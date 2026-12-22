package com.maxrave.data.repository

import com.maxrave.common.ITAG
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.QUALITY
import com.maxrave.common.VIDEO_QUALITY
import com.maxrave.data.db.datasource.LocalDataSource
import com.maxrave.data.mapping.toSponsorSkipSegments
import com.maxrave.data.mapping.toTrack
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.mediaService.SponsorSkipSegments
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.domain.extension.isBefore
import com.maxrave.domain.extension.now
import com.maxrave.domain.extension.plusSeconds
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.mediaservice.version.ResolvedVideoManifest
import com.maxrave.domain.mediaservice.version.VideoResolveException
import com.maxrave.domain.mediaservice.version.VideoResolveFailureKind
import com.maxrave.domain.mediaservice.version.VideoVariant
import com.maxrave.domain.mediaservice.version.classifyVideoCodec
import com.maxrave.domain.mediaservice.version.normalizeVideoContainerMimeType
import com.maxrave.domain.mediaservice.version.parseExpiresAtEpochSec
import com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION
import com.maxrave.domain.repository.SAAVN_BITRATE_VERDICT_TTL_MS
import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.SaavnResolution
import com.maxrave.domain.repository.SaavnUpgradeBudgets
import com.maxrave.domain.repository.SaavnUpgradeEvent
import com.maxrave.domain.repository.SaavnUpgradeSettleResult
import com.maxrave.domain.repository.SaavnVerdict
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.repository.UpgradeOrigin
import com.maxrave.domain.repository.UpgradeResult
import com.maxrave.domain.utils.Resource
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.extractor.VideoTransportSpec
import com.maxrave.kotlinytmusicscraper.jiosaavn.SaavnResolved
import com.maxrave.kotlinytmusicscraper.jiosaavn.SaavnTransientException
import com.maxrave.kotlinytmusicscraper.models.MediaType
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Breathing room between library-scan attempts (ADR-024): metadata only, spread over the radio. */
private const val SAAVN_SCAN_STAGGER_MS = 100L

/**
 * How long a detached win holds the racing flag open for *internal*
 * consumers (ADR-029 review): the resolver's cold-serve pin guard and
 * `attemptParallelRace`'s stamp deferral read the flag as a control signal,
 * and both race the settlement's suspends if it ends at emit time. Long
 * enough for a muted prepare (8 s + drift re-ready) plus the swap itself;
 * a consumer-less target (Desktop, a released adapter) leaks at most this
 * long. The badge no longer reads this flag (ADR-028).
 */
private const val SAAVN_SETTLE_ACK_TIMEOUT_MS = 20_000L

/** Videos with a JioSaavn resolution in flight (#551); see [StreamRepository.racingVideoIds]. */
internal class RacingVideoIds {
    private val _ids = MutableStateFlow<Set<String>>(emptySet())

    val ids: StateFlow<Set<String>> = _ids

    fun begin(videoId: String) {
        _ids.update { it + videoId }
    }

    fun end(videoId: String) {
        _ids.update { it - videoId }
    }
}

/**
 * Wins whose `settleSaavnUpgrade` acknowledgement is still outstanding (#575,
 * restored ADR-029 for the internal pin/stamp consumers above), keyed by
 * videoId to the timeout job that will clear the racing flag if no consumer
 * ever answers. `take` removes atomically so exactly one of the timeout or
 * the acknowledgement ends the race.
 */
internal class SaavnPendingAcks {
    private val _jobs = MutableStateFlow<Map<String, Job>>(emptyMap())

    val jobs: StateFlow<Map<String, Job>> = _jobs

    fun register(
        videoId: String,
        job: Job,
    ) {
        _jobs.update { it + (videoId to job) }
    }

    fun take(videoId: String): Job? {
        var taken: Job? = null
        _jobs.update { jobs ->
            taken = jobs[videoId]
            jobs - videoId
        }
        return taken
    }

    fun contains(videoId: String): Boolean = videoId in jobs.value
}

internal class StreamRepositoryImpl(
    private val localDataSource: LocalDataSource,
    private val youTube: YouTube,
    private val attemptStore: SaavnAttemptStore = createSaavnAttemptStore(),
    private val resolutionStore: SaavnResolutionStore = createSaavnResolutionStore(),
) : StreamRepository {
    override suspend fun insertNewFormat(newFormat: NewFormatEntity) =
        withContext(Dispatchers.IO) {
            localDataSource.insertNewFormat(newFormat)
        }

    override fun getNewFormat(videoId: String): Flow<NewFormatEntity?> = flow { emit(localDataSource.getNewFormat(videoId)) }.flowOn(Dispatchers.Main)

    override suspend fun getFormatFlow(videoId: String) = localDataSource.getNewFormatAsFlow(videoId)

    override fun getExtractSource(videoId: String): String? = youTube.getExtractSource(videoId)

    private val racing = RacingVideoIds()

    override val racingVideoIds: StateFlow<Set<String>> = racing.ids

    /**
     * Scope for work that must outlive the `getStream` flow that started it
     * (#575): the first-past-the-post race itself is born here, so neither a
     * collector finishing at the YouTube emit nor a caller cancellation can
     * kill a still-running JioSaavn resolution. Singleton-lived like
     * `SingleFlightUpgrades.scope`; in-flight work lost on process death is
     * fine (the row simply never inserts).
     */
    private val detachedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _saavnUpgradeEvents =
        MutableSharedFlow<SaavnUpgradeEvent>(replay = 0, extraBufferCapacity = 16)

    override val saavnUpgradeEvents: SharedFlow<SaavnUpgradeEvent> = _saavnUpgradeEvents.asSharedFlow()

    private val pendingAcks = SaavnPendingAcks()

    /**
     * Publish one detached win (#575/ADR-029): re-begin the racing flag and
     * hold it until the consumer settles (or the bounded timeout fires) —
     * the resolver's pin guards and the parallel-race stamp deferral read
     * that flag across suspends and must not lose it at emit time. The
     * badge itself no longer reads the flag (ADR-028).
     */
    private fun emitSaavnUpgradeWon(
        videoId: String,
        url: String,
        kbps: Int?,
    ) {
        pendingAcks.take(videoId)?.cancel()
        val ackJob =
            detachedScope.launch {
                delay(SAAVN_SETTLE_ACK_TIMEOUT_MS)
                pendingAcks.take(videoId)
                racing.end(videoId)
            }
        pendingAcks.register(videoId, ackJob)
        racing.begin(videoId)
        _saavnUpgradeEvents.tryEmit(SaavnUpgradeEvent(videoId, url, kbps))
    }

    override suspend fun settleSaavnUpgrade(
        videoId: String,
        result: SaavnUpgradeSettleResult,
    ) {
        pendingAcks.take(videoId)?.cancel()
        racing.end(videoId)
        if (result == SaavnUpgradeSettleResult.REVERTED) {
            try {
                stamp(videoId, SaavnAttemptOutcome.TRANSIENT_ERROR)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Stream", "Saavn revert stamp error: ${e.message}", e)
            }
        }
    }

    override suspend fun getSaavnResolution(videoId: String): SaavnResolution? = resolutionStore.getResolution(videoId)

    @OptIn(ExperimentalTime::class)
    private fun currentTimeMs(): Long = Clock.System.now().toEpochMilliseconds()

    override suspend fun purgeStaleYouTubeFormatsOnce(dataStoreManager: DataStoreManager) {
        val enabled = dataStoreManager.jioSaavnEnabled.first() == TRUE
        val purged = dataStoreManager.jioSaavnCachePurged.first() == TRUE
        if (!JioSaavnPolicy.shouldPurgeYouTubeCache(enabled, purged)) return
        withContext(Dispatchers.IO) {
            localDataSource.deleteYouTubeNewFormats()
            dataStoreManager.setJioSaavnCachePurged(true)
            Logger.i("Stream", "Purged stale YouTube format rows (pre-JioSaavn cache, #551)")
        }
    }

    private val singleFlight = SingleFlightUpgrades()

    /** Background-origin miss throttle (ADR-026): never consulted by foreground plays. */
    private val backgroundMisses = BackgroundMissCache()

    /** Single-flight key per origin class (ADR-029 review): foreground plays never join a background leader. */
    private fun singleFlightKey(
        videoId: String,
        origin: UpgradeOrigin,
    ): String = if (origin == UpgradeOrigin.FOREGROUND_PLAY) "fg:$videoId" else "bg:$videoId"

    override suspend fun upgradeCachedFormat(
        dataStoreManager: DataStoreManager,
        videoId: String,
        blockingBudgetMs: Long,
        isOnline: Boolean,
    ): UpgradeResult = upgradeWithOrigin(dataStoreManager, videoId, blockingBudgetMs, isOnline, UpgradeOrigin.FOREGROUND_PLAY)

    override suspend fun upgradeCachedFormatForOrigin(
        dataStoreManager: DataStoreManager,
        videoId: String,
        blockingBudgetMs: Long,
        isOnline: Boolean,
        origin: UpgradeOrigin,
    ): UpgradeResult = upgradeWithOrigin(dataStoreManager, videoId, blockingBudgetMs, isOnline, origin)

    /**
     * The single-flight upgrade entry with its origin (ADR-026): foreground
     * plays enter here, the library scan re-enters as [UpgradeOrigin.LIBRARY_SCAN]
     * so its misses can never stamp the persistent attempt store.
     */
    private suspend fun upgradeWithOrigin(
        dataStoreManager: DataStoreManager,
        videoId: String,
        blockingBudgetMs: Long,
        isOnline: Boolean,
        origin: UpgradeOrigin,
    ): UpgradeResult {
        // ADR-029 review: single-flight is keyed per origin class — a foreground
        // play must never join (and inherit the stamps of) a background leader.
        val deferred =
            singleFlight.execute(singleFlightKey(videoId, origin)) {
                doUpgrade(dataStoreManager, videoId, isOnline, origin)
            }
        // The deferred runs on the detached single-flight scope: timing out (or the
        // caller being cancelled) never cancels the attempt or its row writes.
        return withTimeoutOrNull(blockingBudgetMs) { deferred.await() }
            ?: UpgradeResult.BlockingBudgetExceeded
    }

    override suspend fun prefetchNextUpgrade(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isOnline: Boolean,
    ) {
        singleFlight.execute(singleFlightKey(videoId, UpgradeOrigin.NEXT_PREFETCH)) {
            doUpgrade(dataStoreManager, videoId, isOnline, UpgradeOrigin.NEXT_PREFETCH)
        }
    }

    /**
     * Library sweep (ADR-024): metadata-only convergence of the cached library.
     * Tracks with a current verdict (won, or bitrate-rejected against the
     * unchanged warm row) cost one store/row read and no network; the rest
     * join the same single-flight attempt a play would start, awaited to the
     * full race budget so the sweep stays sequential. Bytes are never
     * fetched here — playback/precache own them.
     */
    override suspend fun scanCachedForSaavn(
        dataStoreManager: DataStoreManager,
        cachedVideoIds: List<String>,
        isOnline: Boolean,
    ) {
        if (!isOnline) return
        // One preference read up front: a disabled provider/upgrade pass or a
        // Low/Medium quality ceiling makes the whole sweep a no-op instead of
        // a per-track walk that re-learns it from doUpgrade's gate.
        val saavnEnabled = dataStoreManager.jioSaavnEnabled.first() == TRUE
        val upgradeEnabled = dataStoreManager.jioSaavnCacheUpgradeEnabled.first() == TRUE
        val qualityLabel = dataStoreManager.quality.first()
        if (!upgradeEnabled || !JioSaavnPolicy.shouldTry(saavnEnabled, isVideo = false, muxed = false, qualityLabel)) return
        var attempted = 0
        for (videoId in cachedVideoIds.distinct()) {
            if (attemptStore.isCircuitOpen(currentTimeMs())) break
            val resolution = resolutionStore.getResolution(videoId)
            if (resolution?.verdict == SaavnVerdict.WON) continue
            val row = localDataSource.getNewFormat(videoId)
            if (JioSaavnUpgradePolicy.isBitrateVerdictCurrent(resolution, row?.bitrate, currentTimeMs())) continue
            // Sweep attempts are discovery-only fast paths: without a usable
            // warm YouTube row + local metadata the attempt would fall to the
            // parallel race (full player() + Tidal per track) — that discovery
            // belongs to play/prefetch, not a library-wide sweep.
            if (row == null || row.itag == 0 || row.bitrate == null || row.mimeType.isNullOrBlank()) continue
            if (localDataSource.getSong(videoId) == null) continue
            attempted++
            try {
                upgradeWithOrigin(
                    dataStoreManager,
                    videoId,
                    SaavnUpgradeBudgets.FULL_MS,
                    isOnline,
                    UpgradeOrigin.LIBRARY_SCAN,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Stream", "JioSaavn scan attempt failed for $videoId: ${e.message}", e)
            }
            delay(SAAVN_SCAN_STAGGER_MS)
        }
        if (attempted > 0) {
            Logger.i("Stream", "saavn scan attempted=$attempted of ${cachedVideoIds.size} cached tracks")
        }
    }

    @OptIn(ExperimentalTime::class)
    private suspend fun doUpgrade(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isOnline: Boolean,
        origin: UpgradeOrigin,
    ): UpgradeResult {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val saavnEnabled = dataStoreManager.jioSaavnEnabled.first() == TRUE
        val upgradeEnabled = dataStoreManager.jioSaavnCacheUpgradeEnabled.first() == TRUE
        val qualityLabel = dataStoreManager.quality.first()
        if (!JioSaavnPolicy.shouldTry(saavnEnabled, isVideo = false, muxed = false, qualityLabel)) {
            return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.NO_MATCH)
        }
        // Origin isolation (ADR-026): a recent background miss throttles only
        // further background work — a foreground play never consults this cache.
        if (origin != UpgradeOrigin.FOREGROUND_PLAY && backgroundMisses.isFresh(videoId, nowMs)) {
            return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.NO_MATCH)
        }
        val song =
            try {
                localDataSource.getSong(videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Stream", "JioSaavn upgrade target lookup error: ${e.message}", e)
                null
            }
        val row = localDataSource.getNewFormat(videoId)
        val lastAttempt = attemptStore.get(videoId)
        val circuitOpen = attemptStore.isCircuitOpen(nowMs)
        // Proven identity first (ADR-024): a stored resolution turns this attempt
        // into one by-id round-trip, judged fresh against the warm row. A
        // current bitrate verdict needs no network at all. The by-id path takes
        // the same gates as every other attempt — kill switch, online, circuit,
        // attempt TTL — so an offline call can never stamp TRANSIENT_ERROR and
        // poison the circuit breaker, and a disabled upgrade pass truly disables.
        val resolution = resolutionStore.getResolution(videoId)
        if (resolution != null && resolution.verdict == SaavnVerdict.WON) {
            when {
                !upgradeEnabled || !isOnline ->
                    return UpgradeResult.KeptYouTube(lastAttempt?.outcome ?: SaavnAttemptOutcome.NO_MATCH)
                circuitOpen ->
                    return UpgradeResult.KeptYouTube(lastAttempt?.outcome ?: SaavnAttemptOutcome.TRANSIENT_ERROR)
                !JioSaavnUpgradePolicy.isAttemptDue(lastAttempt, nowMs) ->
                    return UpgradeResult.KeptYouTube(lastAttempt?.outcome ?: SaavnAttemptOutcome.NO_MATCH)
                else -> {
                    val byId = attemptResolutionById(resolution, song, row, origin)
                    if (byId != null) {
                        // Detached win (#575): publish the hot-swap event exactly
                        // once per single-flight leader, here at the funnel.
                        if (byId is UpgradeResult.SaavnWon) {
                            emitSaavnUpgradeWon(videoId, byId.audioUrl, byId.bitrateKbps)
                        }
                        return byId
                    }
                    // Stale mapping deleted inside: fall through to the gate below.
                }
            }
        }
        if (JioSaavnUpgradePolicy.isBitrateVerdictCurrent(resolution, row?.bitrate, nowMs)) {
            Logger.i(
                "Stream",
                "upgrade videoId=$videoId origin=$origin outcome=bitrate_rejected verdict=current " +
                    "ruleV=${resolution?.ruleVersion} expiresAtMs=${resolution?.expiresAtMs} judgedBps=${row?.bitrate}",
            )
            return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.BITRATE_REJECTED)
        }
        val gate =
            JioSaavnUpgradePolicy.evaluateGate(
                saavnEnabled = saavnEnabled,
                upgradeEnabled = upgradeEnabled,
                isOnline = isOnline,
                circuitOpen = circuitOpen,
                nowMs = nowMs,
                existingRow = row?.let { FormatSnapshot(it.itag, it.bitrate, it.mimeType) },
                hasLocalSongMeta = song != null,
                lastAttempt = lastAttempt,
            )
        val result =
            when (gate) {
                is UpgradeGate.Skip ->
                    UpgradeResult.KeptYouTube(lastAttempt?.outcome ?: SaavnAttemptOutcome.NO_MATCH)
                UpgradeGate.RunSaavnOnly ->
                    if (song != null && row != null) {
                        attemptSaavnOnly(song, row, origin)
                    } else {
                        attemptParallelRace(dataStoreManager, videoId, origin)
                    }
                UpgradeGate.RunParallelRace -> attemptParallelRace(dataStoreManager, videoId, origin)
            }
        val gateToken =
            when (gate) {
                UpgradeGate.RunSaavnOnly -> "saavn_only"
                UpgradeGate.RunParallelRace -> "parallel"
                is UpgradeGate.Skip -> "skip:${gate.reason}"
            }
        val outcomeToken =
            when (result) {
                is UpgradeResult.SaavnWon -> "saavn_won"
                is UpgradeResult.KeptYouTube -> result.outcome.name.lowercase()
                UpgradeResult.BlockingBudgetExceeded -> "budget_exceeded"
            }
        Logger.i(
            "Stream",
            "upgrade videoId=$videoId origin=$origin gate=$gateToken outcome=$outcomeToken " +
                "waitMs=${Clock.System.now().toEpochMilliseconds() - nowMs} cb=${if (circuitOpen) "open" else "closed"}",
        )
        // Detached win (#575): one event per single-flight leader. The parallel
        // race's grace-window win lands here; its detached win reports through
        // the settlement handler instead (this result then reads budget-exceeded).
        if (result is UpgradeResult.SaavnWon) {
            emitSaavnUpgradeWon(videoId, result.audioUrl, result.bitrateKbps)
        }
        return result
    }

    /**
     * Insert the itag-0 Saavn row for a win, carrying the replaced row's
     * tracking/loudness/groove fields (the search-based and by-id wins insert
     * identically), and record the extract source for the info sheet.
     */
    private suspend fun insertSaavnWin(
        videoId: String,
        url: String,
        kbps: Int?,
        carryFrom: NewFormatEntity?,
        lengthSeconds: Int?,
    ) {
        insertNewFormat(
            NewFormatEntity(
                videoId = videoId,
                itag = 0,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrate = kbps?.times(1000),
                sampleRate = null,
                contentLength = null,
                loudnessDb = carryFrom?.loudnessDb,
                lengthSeconds = lengthSeconds,
                playbackTrackingVideostatsPlaybackUrl = carryFrom?.playbackTrackingVideostatsPlaybackUrl,
                playbackTrackingAtrUrl = carryFrom?.playbackTrackingAtrUrl,
                playbackTrackingVideostatsWatchtimeUrl = carryFrom?.playbackTrackingVideostatsWatchtimeUrl,
                cpn = carryFrom?.cpn,
                expiredTime = now().plusSeconds(JioSaavnPolicy.CACHE_SECONDS),
                audioUrl = url,
                videoUrl = null,
                bpm = carryFrom?.bpm,
                musicKey = carryFrom?.musicKey,
                keyScale = carryFrom?.keyScale,
            ),
        )
        youTube.recordExtractSource(
            videoId,
            if (kbps != null) {
                "JioSaavn · $kbps kbps AAC"
            } else {
                "JioSaavn · AAC"
            },
        )
    }

    /**
     * By-id attempt for a stored resolution (ADR-024): one details round-trip for
     * the proven catalogue row, judged fresh against the warm row. Returns
     * null only to fall through to the normal gate — a stale resolution whose
     * catalogue row has vanished or thinned below the floor is deleted first,
     * so the fall-through re-searches cleanly. Transient failures stamp like
     * any other attempt; a stale mapping never stamps a day-long miss.
     */
    private suspend fun attemptResolutionById(
        resolution: SaavnResolution,
        song: SongEntity?,
        row: NewFormatEntity?,
        origin: UpgradeOrigin,
    ): UpgradeResult? {
        if (resolution.verdict != SaavnVerdict.WON || resolution.saavnId.isBlank()) return null
        val videoId = resolution.videoId
        racing.begin(videoId)
        try {
            var timedOut = false
            var failed = false
            val resolved =
                try {
                    withTimeout(JioSaavnUpgradePolicy.FULL_RACE_TIMEOUT_MS) {
                        youTube.resolveSaavnById(resolution.saavnId)
                    }
                } catch (e: TimeoutCancellationException) {
                    timedOut = true
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SaavnTransientException) {
                    Logger.e("Stream", "JioSaavn by-id resolve transient: ${e.message}", e)
                    failed = true
                    null
                } catch (e: Exception) {
                    Logger.e("Stream", "JioSaavn by-id resolve error: ${e.message}", e)
                    failed = true
                    null
                }
            if (timedOut || failed) {
                stamp(videoId, SaavnAttemptOutcome.TRANSIENT_ERROR, origin)
                return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.TRANSIENT_ERROR)
            }
            if (resolved == null) {
                resolutionStore.deleteResolution(videoId)
                return null
            }
            // No warm row to judge against (expired/purged): the stored WON
            // verdict already cleared the bar once, and the service floor
            // re-checks >96kbps, so accept. A warm row that is already Saavn's
            // own (itag 0) is a refresh, not a swap: never judge it against
            // itself or the verdict flips.
            val wins = row == null || row.itag == 0 || JioSaavnPolicy.saavnWins(resolved.kbps, row.bitrate)
            if (!wins) {
                // Self-rejection guard (ADR-026): never persist a rejection
                // judged against Saavn's own itag-0 row. Unreachable today
                // (itag 0 wins above) — kept as the invariant's enforcement.
                if (JioSaavnUpgradePolicy.shouldPersistBitrateVerdict(row?.itag)) {
                    resolutionStore.putResolution(
                        resolution.copy(
                            kbps = resolved.kbps,
                            verdict = SaavnVerdict.BITRATE_REJECTED,
                            judgedAgainstBitrateBps = row?.bitrate,
                            matchedAtMs = currentTimeMs(),
                            ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                            expiresAtMs = currentTimeMs() + SAAVN_BITRATE_VERDICT_TTL_MS,
                        ),
                    )
                }
                stamp(videoId, SaavnAttemptOutcome.BITRATE_REJECTED, origin)
                return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.BITRATE_REJECTED)
            }
            insertSaavnWin(
                videoId = videoId,
                url = resolved.url,
                kbps = resolved.kbps,
                carryFrom = row,
                lengthSeconds = song?.durationSeconds ?: row?.lengthSeconds,
            )
            resolutionStore.putResolution(
                SaavnResolution(
                    videoId = videoId,
                    saavnId = resolved.id.ifBlank { resolution.saavnId },
                    kbps = resolved.kbps,
                    verdict = SaavnVerdict.WON,
                    matchedAtMs = currentTimeMs(),
                    ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                ),
            )
            stamp(videoId, SaavnAttemptOutcome.SAAVN_WON, origin)
            return UpgradeResult.SaavnWon(resolved.url, resolved.kbps)
        } finally {
            racing.end(videoId)
        }
    }

    /**
     * Saavn-only fast path (#557): the warm YouTube row already proves the served
     * bitrate, so no `YouTube.player()` call is spent re-learning it — the local
     * song row feeds the matcher and the row insert mirrors `getStream`'s Saavn
     * row (tracking/cpn/bpm carry over from the YouTube row being upgraded).
     */
    private suspend fun attemptSaavnOnly(
        song: SongEntity,
        row: NewFormatEntity,
        origin: UpgradeOrigin,
    ): UpgradeResult {
        racing.begin(song.videoId)
        try {
            var timedOut = false
            var failed = false
            val resolved =
                try {
                    withTimeout(JioSaavnUpgradePolicy.FULL_RACE_TIMEOUT_MS) {
                        youTube.resolveJioSaavnStream(
                            title = song.title,
                            artist = song.artistName.orEmpty().joinToString(", "),
                            durationSec = song.durationSeconds.takeIf { it > 0 },
                            album = song.albumName,
                            // SongEntity.isExplicit is non-null in Room (default false when unflagged),
                            // so only `true` is proven explicit; `false` must be treated as unknown
                            // (`null`) matching BitChord so explicit tracks are not hard-rejected into
                            // CREDITS_DISAGREE decoy matches.
                            isExplicit = song.isExplicit.takeIf { it },
                        )
                    }
                } catch (e: TimeoutCancellationException) {
                    timedOut = true
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SaavnTransientException) {
                    // ADR-029: the service now throws transient failures instead
                    // of returning null — fast network/HTTP/parse failures land
                    // here, never as a catalogue miss.
                    Logger.e("Stream", "JioSaavn upgrade resolve transient: ${e.message}", e)
                    failed = true
                    null
                } catch (e: Exception) {
                    Logger.e("Stream", "JioSaavn upgrade resolve error: ${e.message}", e)
                    failed = true
                    null
                }
            if (timedOut || failed) {
                stamp(song.videoId, SaavnAttemptOutcome.TRANSIENT_ERROR, origin)
                return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.TRANSIENT_ERROR)
            }
            if (resolved == null) {
                stamp(song.videoId, SaavnAttemptOutcome.NO_MATCH, origin)
                return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.NO_MATCH)
            }
            if (!JioSaavnPolicy.saavnWins(resolved.kbps, row.bitrate)) {
                if (resolved.id.isNotBlank() && JioSaavnUpgradePolicy.shouldPersistBitrateVerdict(row.itag)) {
                    resolutionStore.putResolution(
                        SaavnResolution(
                            videoId = song.videoId,
                            saavnId = resolved.id,
                            kbps = resolved.kbps,
                            verdict = SaavnVerdict.BITRATE_REJECTED,
                            judgedAgainstBitrateBps = row.bitrate,
                            matchedAtMs = currentTimeMs(),
                            ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                            expiresAtMs = currentTimeMs() + SAAVN_BITRATE_VERDICT_TTL_MS,
                        ),
                    )
                }
                stamp(song.videoId, SaavnAttemptOutcome.BITRATE_REJECTED, origin)
                return UpgradeResult.KeptYouTube(SaavnAttemptOutcome.BITRATE_REJECTED)
            }
            insertSaavnWin(
                videoId = song.videoId,
                url = resolved.url,
                kbps = resolved.kbps,
                carryFrom = row,
                lengthSeconds = song.durationSeconds,
            )
            if (resolved.id.isNotBlank()) {
                resolutionStore.putResolution(
                    SaavnResolution(
                        videoId = song.videoId,
                        saavnId = resolved.id,
                        kbps = resolved.kbps,
                        verdict = SaavnVerdict.WON,
                        matchedAtMs = currentTimeMs(),
                        ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                    ),
                )
            }
            stamp(song.videoId, SaavnAttemptOutcome.SAAVN_WON, origin)
            Logger.i(
                "Stream",
                "${song.videoId}: JioSaavn upgrade won ${resolved.kbps} kbps AAC over YouTube ${row.bitrate?.div(1000)} kbps",
            )
            return UpgradeResult.SaavnWon(resolved.url, resolved.kbps)
        } finally {
            racing.end(song.videoId)
        }
    }

    /**
     * Parallel-race path (#557): delegates to [getStream] so the swap policy, row
     * insert and racing badge stay single-sourced, then reads the winner back from
     * the format row the race just inserted.
     */
    private suspend fun attemptParallelRace(
        dataStoreManager: DataStoreManager,
        videoId: String,
        origin: UpgradeOrigin,
    ): UpgradeResult {
        val outcome =
            try {
                val emitted =
                    getStreamInternal(
                        dataStoreManager = dataStoreManager,
                        videoId = videoId,
                        isDownloading = false,
                        isVideo = false,
                        muxed = false,
                        origin = origin,
                    ).lastOrNull()
                if (emitted == null) {
                    UpgradeResult.KeptYouTube(SaavnAttemptOutcome.TRANSIENT_ERROR)
                } else {
                    val row = localDataSource.getNewFormat(videoId)
                    val saavnUrl = row?.audioUrl
                    if (row != null && row.itag == 0 && !saavnUrl.isNullOrBlank()) {
                        UpgradeResult.SaavnWon(saavnUrl, row.bitrate?.div(1000))
                    } else {
                        UpgradeResult.KeptYouTube(SaavnAttemptOutcome.NO_MATCH)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Stream", "JioSaavn upgrade race error: ${e.message}", e)
                UpgradeResult.KeptYouTube(SaavnAttemptOutcome.TRANSIENT_ERROR)
            }
        // First-past-the-post (#575): getStream already emitted the YouTube URL
        // while its JioSaavn race continues detached — stamping the YouTube row
        // as NO_MATCH now would poison the attempt store (4h TTL) seconds before
        // the detached settlement stamps its real outcome. Defer to it.
        if (videoId in racingVideoIds.value && outcome !is UpgradeResult.SaavnWon) {
            return UpgradeResult.BlockingBudgetExceeded
        }
        val stampedOutcome =
            when (outcome) {
                is UpgradeResult.SaavnWon -> SaavnAttemptOutcome.SAAVN_WON
                is UpgradeResult.KeptYouTube -> outcome.outcome
                UpgradeResult.BlockingBudgetExceeded -> SaavnAttemptOutcome.TRANSIENT_ERROR
            }
        stamp(videoId, stampedOutcome, origin)
        return outcome
    }

    /**
     * Records an attempt outcome under origin isolation (ADR-026): a background
     * `NO_MATCH` goes to the in-memory [BackgroundMissCache] and never reaches
     * the persistent attempt store, so speculative work cannot freeze a later
     * foreground play; everything else stamps authoritatively.
     */
    @OptIn(ExperimentalTime::class)
    private suspend fun stamp(
        videoId: String,
        outcome: SaavnAttemptOutcome,
        origin: UpgradeOrigin = UpgradeOrigin.FOREGROUND_PLAY,
    ) {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        when (JioSaavnUpgradePolicy.stampTarget(origin, outcome)) {
            StampTarget.BACKGROUND_MISS_CACHE -> backgroundMisses.record(videoId, nowMs)
            StampTarget.ATTEMPT_STORE ->
                attemptStore.record(
                    SaavnAttemptRecord(
                        videoId = videoId,
                        checkedAtMs = nowMs,
                        outcome = outcome,
                    ),
                )
        }
    }

    /** Hand a grace-expired race to its detached settlement (#575) on the detached scope. */
    private fun launchDetachedSettlement(
        videoId: String,
        deferred: Deferred<SaavnResolved?>,
        youtubeBitrateBps: Int?,
        lengthSeconds: Int?,
        origin: UpgradeOrigin,
    ) {
        detachedScope.launch {
            settleDetachedSaavn(videoId, deferred, youtubeBitrateBps, lengthSeconds, origin)
        }
    }

    /**
     * Terminal settlement of a first-past-the-post race that lost the grace
     * window (#575): bounded by [SaavnUpgradeBudgets.FULL_MS] from the YouTube
     * emit, it owns the terminal attempt stamp (a won race stamps SAAVN_WON,
     * a proven-but-thin match BITRATE_REJECTED, a miss NO_MATCH, a timeout
     * TRANSIENT_ERROR) and, on a win, inserts the Saavn row and publishes the
     * hot-swap event whose acknowledgement the consumer owes. The row insert
     * is a whole-row REPLACE, so fields carry from a fresh row read (the
     * YouTube row this very play just inserted), never a stale snapshot; a
     * row already carrying this exact win means a concurrent settlement got
     * there first and owns the event.
     */
    private suspend fun settleDetachedSaavn(
        videoId: String,
        deferred: Deferred<SaavnResolved?>,
        youtubeBitrateBps: Int?,
        lengthSeconds: Int?,
        origin: UpgradeOrigin,
    ) {
        var pendingAck = false
        try {
            var timedOut = false
            var failed = false
            val resolved =
                try {
                    withTimeout(SaavnUpgradeBudgets.FULL_MS) { deferred.await() }
                } catch (e: TimeoutCancellationException) {
                    timedOut = true
                    deferred.cancel()
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e("Stream", "JioSaavn detached resolve error: ${e.message}", e)
                    failed = true
                    null
                }
            when {
                timedOut || failed -> stamp(videoId, SaavnAttemptOutcome.TRANSIENT_ERROR, origin)
                resolved == null -> stamp(videoId, SaavnAttemptOutcome.NO_MATCH, origin)
                !JioSaavnPolicy.saavnWins(resolved.kbps, youtubeBitrateBps) -> {
                    if (resolved.id.isNotBlank()) {
                        resolutionStore.putResolution(
                            SaavnResolution(
                                videoId = videoId,
                                saavnId = resolved.id,
                                kbps = resolved.kbps,
                                verdict = SaavnVerdict.BITRATE_REJECTED,
                                judgedAgainstBitrateBps = youtubeBitrateBps,
                                matchedAtMs = currentTimeMs(),
                                ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                                expiresAtMs = currentTimeMs() + SAAVN_BITRATE_VERDICT_TTL_MS,
                            ),
                        )
                    }
                    stamp(videoId, SaavnAttemptOutcome.BITRATE_REJECTED, origin)
                }
                else -> {
                    val carry =
                        try {
                            localDataSource.getNewFormat(videoId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e("Stream", "JioSaavn detached row read error: ${e.message}", e)
                            null
                        }
                    val alreadyWon = carry?.itag == 0 && carry.audioUrl == resolved.url
                    if (!alreadyWon) {
                        insertSaavnWin(
                            videoId = videoId,
                            url = resolved.url,
                            kbps = resolved.kbps,
                            carryFrom = carry,
                            lengthSeconds = lengthSeconds ?: carry?.lengthSeconds,
                        )
                    }
                    if (resolved.id.isNotBlank()) {
                        resolutionStore.putResolution(
                            SaavnResolution(
                                videoId = videoId,
                                saavnId = resolved.id,
                                kbps = resolved.kbps,
                                verdict = SaavnVerdict.WON,
                                matchedAtMs = currentTimeMs(),
                                ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                            ),
                        )
                    }
                    stamp(videoId, SaavnAttemptOutcome.SAAVN_WON, origin)
                    Logger.i(
                        "Stream",
                        "upgrade videoId=$videoId path=detached_race outcome=saavn_won " +
                            "kbps=${resolved.kbps} key=saavn",
                    )
                    if (!alreadyWon) {
                        emitSaavnUpgradeWon(videoId, resolved.url, resolved.kbps)
                        pendingAck = true
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Stream", "JioSaavn detached settlement error: ${e.message}", e)
            try {
                stamp(videoId, SaavnAttemptOutcome.TRANSIENT_ERROR, origin)
            } catch (stampError: CancellationException) {
                throw stampError
            } catch (_: Exception) {
                // The settlement already failed; a failed stamp must not mask it.
            }
        } finally {
            // A published win keeps the flag held for its internal consumers
            // until the ack/timeout (ADR-029); every other exit ends it here.
            if (!pendingAck) racing.end(videoId)
        }
    }

    override suspend fun updateFormat(videoId: String) {
        localDataSource.getNewFormat(videoId)?.let { oldFormat ->
            Logger.d("Stream", "oldFormatExpired: ${oldFormat.expiredTime}")
            Logger.d("Stream", "now: ${now()}")
            Logger.d("Stream", "isExpired: ${oldFormat.expiredTime.isBefore(now())}")
            if (oldFormat.expiredTime.isBefore(now())) {
                youTube
                    .player(videoId)
                    .onSuccess { triple ->
                        val response = triple.second
                        // Conditional on the snapshot read above (#561): if a concurrent
                        // insert (a JioSaavn upgrade landing during the player() call)
                        // replaced the row, this updates 0 rows and the fresh row —
                        // Saavn URL included — survives untouched.
                        val updated =
                            localDataSource.refreshNewFormatIfUnchanged(
                                videoId = videoId,
                                oldExpiredTime = oldFormat.expiredTime,
                                oldAudioUrl = oldFormat.audioUrl,
                                newExpiredTime =
                                    now().plusSeconds(response.streamingData?.expiresInSeconds?.toLong() ?: 0L),
                                cpn = triple.first,
                                playbackUrl =
                                    response.playbackTracking?.videostatsPlaybackUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                                atrUrl =
                                    response.playbackTracking?.atrUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                                watchtimeUrl =
                                    response.playbackTracking?.videostatsWatchtimeUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                            )
                        if (updated > 0) {
                            Logger.w("UpdateFormat", "Updated format for $videoId")
                        } else {
                            Logger.i("UpdateFormat", "Format for $videoId changed during refresh; update skipped")
                        }
                    }.onFailure { throwable ->
                        Logger.e("UpdateFormat", "Error: ${throwable.message}")
                    }
            }
        }
    }

    override fun getStream(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isDownloading: Boolean,
        isVideo: Boolean,
        muxed: Boolean,
    ): Flow<String?> =
        getStreamInternal(dataStoreManager, videoId, isDownloading, isVideo, muxed, UpgradeOrigin.FOREGROUND_PLAY)

    override suspend fun getYouTubeStreamOnly(
        dataStoreManager: DataStoreManager,
        videoId: String,
    ): String? =
        getStreamInternal(
            dataStoreManager,
            videoId,
            isDownloading = false,
            isVideo = false,
            muxed = false,
            origin = UpgradeOrigin.FOREGROUND_PLAY,
            forceYouTube = true,
        ).lastOrNull()

    override suspend fun getVideoManifest(
        dataStoreManager: DataStoreManager,
        videoId: String,
        skipClients: Set<String>,
        ageRestricted: Boolean,
    ): ResolvedVideoManifest? = withContext(Dispatchers.IO) {
        val preferredAudioLanguage = dataStoreManager.preferredAudioLanguage.first()
        val playerResult =
            youTube.videoStreamExtractor.resolveVideoStreams(
                videoId = videoId,
                skipClients = skipClients,
                noLogIn = !ageRestricted,
                preferredAudioLanguage = preferredAudioLanguage,
            )
        val result =
            playerResult.getOrElse { error ->
                val msg = error.message.orEmpty()
                val kind =
                    when {
                        "403" in msg || "410" in msg || "LOGIN_REQUIRED" in msg -> VideoResolveFailureKind.REFUSED_OR_403
                        "AGE" in msg.uppercase() -> VideoResolveFailureKind.AGE_RESTRICTED
                        else -> VideoResolveFailureKind.TRANSIENT_NETWORK
                    }
                throw VideoResolveException(kind = kind, message = msg.ifBlank { "Video manifest fetch failed" }, cause = error)
            }
        val response = result.response
        val client = result.client
        val isLive = response.videoDetails?.isLive == true
        LiveStreamRegistry.recordLiveStatus(videoId, isLive)
        if (isLive) {
            Logger.w("Stream", "getVideoManifest($videoId): skipping live stream")
            return@withContext null
        }

        val streamingData =
            response.streamingData ?: run {
                Logger.w("Stream", "getVideoManifest($videoId): streamingData is null (client=${client.clientName})")
                return@withContext null
            }
        val transport = result.transportSpec ?: VideoTransportSpec.forClient(client)
        val clientProfile = transport.clientName.takeIf { it.isNotBlank() } ?: "DEFAULT"
        val requestHeaders =
            buildClientRequestHeaders(
                userAgent = transport.userAgent,
                origin = transport.origin,
                referer = transport.referer,
            )
        val allFormats = buildList {
            streamingData.adaptiveFormats?.let(::addAll)
            streamingData.formats?.let(::addAll)
        }
        val rejectedAspects = mutableListOf<String>()
        val videoCandidates =
            allFormats.filter { !it.isAudio && !it.url.isNullOrEmpty() && (it.height ?: 0) > 0 }
        val variants =
            videoCandidates
                .mapNotNull { format ->
                    val url = format.url ?: return@mapNotNull null
                    val width = format.width ?: 0
                    val height = format.height ?: 0
                    if (width <= 0 || height <= 0) {
                        rejectedAspects += "${width}x$height(invalid)"
                        return@mapNotNull null
                    }
                    // Reject static 1:1 album-cover streams (BitChord MIN_VIDEO_ASPECT guard) while
                    // still permitting intentional vertical 9:16 portrait videos (Shorts/Canvas).
                    val aspect = width.toFloat() / height.toFloat()
                    if (aspect in 0.85f..1.19f) {
                        rejectedAspects += "${width}x$height(aspect=${((aspect * 100).toInt() / 100f)})"
                        return@mapNotNull null
                    }
                    VideoVariant(
                        itag = format.itag,
                        url = url,
                        mimeType = normalizeVideoContainerMimeType(format.mimeType),
                        codecFamily = classifyVideoCodec(format.mimeType),
                        width = width,
                        height = height,
                        fps = format.fps ?: 30,
                        bitrateBps = format.bitrate,
                    )
                }.sortedWith(compareByDescending<VideoVariant> { it.height }.thenByDescending { it.fps }.thenByDescending { it.bitrateBps })
        if (variants.isEmpty()) {
            Logger.w(
                "Stream",
                "getVideoManifest($videoId): 0 usable variants client=$clientProfile " +
                    "rawFormats=${allFormats.size} videoCandidates=${videoCandidates.size} " +
                    "rejected=${rejectedAspects.take(6)}",
            )
            return@withContext null
        }

        val durationMs =
            response.videoDetails
                ?.lengthSeconds
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?.let { it * 1_000L }
                ?: allFormats
                    .firstNotNullOfOrNull { it.approxDurationMs?.toLongOrNull()?.takeIf { ms -> ms > 0L } }
        val fallbackExpiryEpochSec =
            Clock.System.now().epochSeconds + (streamingData.expiresInSeconds.toLong().coerceAtLeast(300L))
        val expiresAtEpochSec =
            parseExpiresAtEpochSec(variants.first().url, fallbackEpochSec = fallbackExpiryEpochSec)

        ResolvedVideoManifest(
            assetId = videoId,
            variants = variants,
            durationMs = durationMs,
            clientProfile = clientProfile,
            expiresAtEpochSec = expiresAtEpochSec,
            requestHeaders = requestHeaders,
            maxRangeBytes = transport.maxRangeBytes,
        )
    }

    private fun buildClientRequestHeaders(
        userAgent: String,
        origin: String?,
        referer: String?,
    ): Map<String, String> =
        buildMap {
            put("User-Agent", userAgent)
            origin?.takeIf { it.isNotBlank() }?.let { put("Origin", it) }
            referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
        }

    /**
     * [getStream] with its origin (ADR-026): the parallel-race upgrade path
     * re-enters here with its own origin so a detached settlement stamps
     * exactly what that origin may stamp. Public plays are foreground.
     * [forceYouTube] (ADR-029) skips the Saavn race entirely for the
     * resolver's pinned-session provenance recovery.
     */
    private fun getStreamInternal(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isDownloading: Boolean,
        isVideo: Boolean,
        muxed: Boolean,
        origin: UpgradeOrigin,
        forceYouTube: Boolean = false,
    ): Flow<String?> =
        flow {
            coroutineScope {
                val itag =
                    if (isDownloading) {
                        QUALITY.itagOf(dataStoreManager.downloadQuality.first())
                    } else {
                        QUALITY.itagOf(dataStoreManager.quality.first())
                    }
                val videoItag =
                    if (!muxed) {
                        VIDEO_QUALITY.itags.getOrNull(
                            VIDEO_QUALITY.items.indexOf(
                                if (isDownloading) {
                                    dataStoreManager.videoDownloadQuality.first()
                                } else {
                                    dataStoreManager.videoQuality.first()
                                },
                            ),
                        )
                            ?: ITAG.VIDEO_360P
                    } else {
                        ITAG.MUXED_360P
                    }
                // JioSaavn (#541): when the local song row can be the target, resolution
                // runs beside the player call below under JioSaavnPolicy's bound; the
                // swap decision happens once the YouTube format is known. Without a
                // row there is nothing to race yet — the sequential ask after the
                // player response covers that case below.
                val saavnQualityLabel =
                    if (isDownloading) {
                        dataStoreManager.downloadQuality.first()
                    } else {
                        dataStoreManager.quality.first()
                    }
                val saavnEnabled = dataStoreManager.jioSaavnEnabled.first() == TRUE
                val trySaavn =
                    !forceYouTube && JioSaavnPolicy.shouldTry(saavnEnabled, isVideo, muxed, saavnQualityLabel)
                if (trySaavn) racing.begin(videoId)
                // First-past-the-post (#575): a playback race that outlives the grace
                // window settles detached instead of holding first audio hostage.
                // Downloads are excluded — they resolve once, up front, and must
                // never flip provider mid-download.
                val detachedEligible = trySaavn && !isDownloading
                var detachedLaunched = false
                val saavnSong =
                    if (trySaavn) {
                        try {
                            localDataSource.getSong(videoId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e("Stream", "JioSaavn target lookup error: ${e.message}", e)
                            null
                        }
                    } else {
                        null
                    }
                val saavnDeferred =
                    saavnSong?.let { song ->
                        val title = song.title
                        val artist = song.artistName.orEmpty().joinToString(", ")
                        val durationSec = song.durationSeconds.takeIf { it > 0 }
                        val album = song.albumName
                        val explicit = song.isExplicit.takeIf { it }
                        // Born on the detached scope (#575): inside the flow's
                        // coroutineScope a child would either hold .lastOrNull()
                        // collectors until settlement or be cancelled with them.
                        detachedScope.async {
                            try {
                                youTube.resolveJioSaavnStream(
                                    title = title,
                                    artist = artist,
                                    durationSec = durationSec,
                                    album = album,
                                    isExplicit = explicit,
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: SaavnTransientException) {
                                // ADR-029: complete exceptionally so the detached
                                // settlement stamps TRANSIENT, not a miss.
                                throw e
                            } catch (e: Exception) {
                                Logger.e("Stream", "JioSaavn resolve error: ${e.message}", e)
                                null
                            }
                        }
                    }
                // Settlement, failure and cancellation all complete the deferred, so the
                // racing flag clears on every exit path of the parallel race (#551) —
                // unless a detached settlement was launched (#575): it owns the flag
                // from here so the badge does not flicker through its DB writes.
                saavnDeferred?.invokeOnCompletion { if (!detachedLaunched) racing.end(videoId) }
                youTube
                    .player(
                        videoId,
                        noLogIn = muxed,
                        preferredAudioLanguage = dataStoreManager.preferredAudioLanguage.first(),
                    ).onSuccess { data ->
                        val response = data.second
                        val isLive = response.videoDetails?.isLive == true
                        LiveStreamRegistry.recordLiveStatus(videoId, isLive)
                        // The song row follows, so the LIVE badge and the download gate know too —
                        // including when a broadcast has ended and its recording downloads normally.
                        localDataSource.updateSongLiveStatus(videoId, isLive)
                        if (isLive && isDownloading) {
                            // Nothing to save: handing an endless HLS playlist to a downloader stores
                            // the playlist text as if it were the song. Emitting nothing fails the
                            // download where the caller resolves its URL.
                            Logger.i("Stream", "$videoId: live stream, refusing download")
                            saavnDeferred?.cancel()
                            return@onSuccess
                        }
                        if (isLive) {
                            // A live broadcast plays from its HLS playlist alone, so none of the itag
                            // choice below applies. Nothing about it goes into the format table either:
                            // the playlist URL is good for a few hours and the broadcast may be over by
                            // the next run, so every play resolves it afresh — and the players learn
                            // that it is live from LiveStreamRegistry, recorded just above.
                            val liveHlsUrl = response.streamingData?.hlsManifestUrl
                            Logger.i("Stream", "$videoId: live stream, HLS URL ${if (liveHlsUrl == null) "missing" else "found"}")
                            emit(liveHlsUrl)
                            saavnDeferred?.cancel()
                            return@onSuccess
                        }
                        Logger.d(
                            "Stream",
                            response.streamingData
                                ?.formats
                                ?.map { it.itag }
                                .toString() + " " +
                                response.streamingData
                                    ?.adaptiveFormats
                                    ?.map { it.itag }
                                    .toString(),
                        )
                        val formatList = mutableListOf<PlayerResponse.StreamingData.Format>()
                        formatList.addAll(
                            response.streamingData?.formats?.filter { it.url.isNullOrEmpty().not() } ?: emptyList(),
                        )
                        formatList.addAll(
                            response.streamingData?.adaptiveFormats?.filter { it.url.isNullOrEmpty().not() }
                                ?: emptyList(),
                        )
                        val videoFormat =
                            formatList.find { it.itag == videoItag }
                                ?: formatList.find { it.itag == ITAG.VIDEO_720P }
                                ?: formatList.find { it.itag == ITAG.VIDEO_360P }
                                ?: formatList.find { !it.isAudio && it.url.isNullOrEmpty().not() }
                        val audioTwinItag = ITAG.highQualityTwinOf(itag)
                        val audioFormat =
                            formatList.find { it.itag == itag } ?: if (audioTwinItag != null) {
                                formatList.find { it.itag == audioTwinItag }
                            } else {
                                formatList.find { it.isAudio && it.url.isNullOrEmpty().not() }
                            }
                        var format =
                            if (isVideo) {
                                videoFormat
                            } else {
                                audioFormat
                            }
                        if (format == null) {
                            format = formatList.lastOrNull { it.url.isNullOrEmpty().not() }
                        }
                        if (muxed) {
                            format = formatList
                                .filter {
                                    val url = it.url
                                    url != null && youTube.isManifestUrl(url)
                                }.maxByOrNull { it.width ?: 0 } ?: formatList.find { it.itag == videoItag }
                        }
                        // One line per resolved stream and never the URL: a googlevideo URL carries the
                        // listener's IP address.
                        Logger.i(
                            "Stream",
                            "$videoId: ${data.third}, itag ${format?.itag} ${format?.mimeType?.substringBefore(';')}" +
                                (if (muxed) ", HLS" else "") +
                                ", expires in ${response.streamingData?.expiresInSeconds}s",
                        )
                        // JioSaavn swap (#541, policy in JioSaavnPolicy): the raced answer (or,
                        // with no local song row, a sequential ask on the player response's
                        // own metadata) replaces the format only on a proven match that
                        // clearly beats the served bitrate. The JioSaavn row is inserted
                        // before emitting, so the main player's quality label — read off
                        // the format flow — follows the stream actually playing.
                        if (trySaavn) {
                            val resolved =
                                if (saavnDeferred != null) {
                                    // First-past-the-post (#575): playback races get only
                                    // the grace window before the YouTube stream below is
                                    // emitted; a still-active race settles detached.
                                    val waitMs =
                                        if (detachedEligible) {
                                            SaavnUpgradeBudgets.GRACE_MS
                                        } else {
                                            JioSaavnPolicy.TIMEOUT_MS
                                        }
                                    var graceTransient = false
                                    val graceResult =
                                        try {
                                            withTimeoutOrNull(waitMs) { saavnDeferred.await() }
                                        } catch (e: SaavnTransientException) {
                                            // Fast transient failure (ADR-029): the race is
                                            // already over — settlement still stamps it.
                                            graceTransient = true
                                            Logger.d("Stream", "JioSaavn race transient failure: ${e.message}")
                                            null
                                        }
                                    if (graceResult == null && detachedEligible && (saavnDeferred.isActive || graceTransient)) {
                                        detachedLaunched = true
                                        launchDetachedSettlement(
                                            videoId = videoId,
                                            deferred = saavnDeferred,
                                            youtubeBitrateBps = format?.bitrate,
                                            lengthSeconds =
                                                response.videoDetails?.lengthSeconds?.toIntOrNull()
                                                    ?: saavnSong?.durationSeconds,
                                            origin = origin,
                                        )
                                    }
                                    graceResult
                                } else if (detachedEligible) {
                                    // Sequential ask, detached identically (#575): search/home
                                    // taps often have no local song row yet, so this path must
                                    // not keep its old blocking 1500ms hold on first audio.
                                    val details = response.videoDetails
                                    val seqTitle = details?.title
                                    if (seqTitle.isNullOrBlank()) {
                                        racing.end(videoId)
                                        null
                                    } else {
                                        val seqDeferred =
                                            detachedScope.async {
                                                try {
                                                    youTube.resolveJioSaavnStream(
                                                        title = seqTitle,
                                                        artist = details?.author.orEmpty(),
                                                        durationSec = details?.lengthSeconds?.toIntOrNull(),
                                                        album = null,
                                                        isExplicit = saavnSong?.isExplicit?.takeIf { it },
                                                    )
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: SaavnTransientException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    Logger.e("Stream", "JioSaavn resolve error: ${e.message}", e)
                                                    null
                                                }
                                            }
                                        seqDeferred.invokeOnCompletion {
                                            if (!detachedLaunched) racing.end(videoId)
                                        }
                                        var graceTransient = false
                                        val graceResult =
                                            try {
                                                withTimeoutOrNull(SaavnUpgradeBudgets.GRACE_MS) { seqDeferred.await() }
                                            } catch (e: SaavnTransientException) {
                                                graceTransient = true
                                                Logger.d("Stream", "JioSaavn race transient failure: ${e.message}")
                                                null
                                            }
                                        if (graceResult == null && (seqDeferred.isActive || graceTransient)) {
                                            detachedLaunched = true
                                            launchDetachedSettlement(
                                                videoId = videoId,
                                                deferred = seqDeferred,
                                                youtubeBitrateBps = format?.bitrate,
                                                lengthSeconds =
                                                    details?.lengthSeconds?.toIntOrNull()
                                                        ?: saavnSong?.durationSeconds,
                                                origin = origin,
                                            )
                                        }
                                        graceResult
                                    }
                                } else {
                                    // Sequential ask: no deferred to hook completion on, so the
                                    // racing flag (#551) clears in finally — settlement, failure
                                    // and cancellation included.
                                    try {
                                        val details = response.videoDetails
                                        val seqTitle = details?.title
                                        if (seqTitle.isNullOrBlank()) {
                                            null
                                        } else {
                                            withTimeoutOrNull(JioSaavnPolicy.SEQUENTIAL_TIMEOUT_MS) {
                                                try {
                                                    youTube.resolveJioSaavnStream(
                                                        title = seqTitle,
                                                        artist = details?.author.orEmpty(),
                                                        durationSec = details?.lengthSeconds?.toIntOrNull(),
                                                        album = null,
                                                        isExplicit = saavnSong?.isExplicit?.takeIf { it },
                                                    )
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    Logger.e("Stream", "JioSaavn resolve error: ${e.message}", e)
                                                    null
                                                }
                                            }
                                        }
                                    } finally {
                                        racing.end(videoId)
                                    }
                                }
                            if (resolved != null && JioSaavnPolicy.saavnWins(resolved.kbps, format?.bitrate)) {
                                // AutoMix metadata is provider-independent: a JioSaavn-served
                                // track still owes the Tidal BPM/key lookup the YouTube path
                                // runs below, or every swapped play loses its groove data.
                                val saavnDuration = response.videoDetails?.lengthSeconds?.toIntOrNull()
                                val saavnTidal =
                                    if (saavnDuration != null && data.third == MediaType.Song) {
                                        fetchTidalMetadata(
                                            response.videoDetails?.title.orEmpty(),
                                            response.videoDetails?.author.orEmpty(),
                                            saavnDuration,
                                        )
                                    } else {
                                        Triple<Int?, String?, String?>(null, null, null)
                                    }
                                insertNewFormat(
                                    NewFormatEntity(
                                        videoId = videoId,
                                        // No YouTube itag exists for a JioSaavn URL; 0 marks a
                                        // provider-native row (consumers read URL/bitrate).
                                        itag = 0,
                                        mimeType = "audio/mp4",
                                        codecs = "mp4a.40.2",
                                        // Unknown rendition bitrate stays unknown (#551): claiming
                                        // 320 kbps here made every surface downstream print it.
                                        bitrate = resolved.kbps?.times(1000),
                                        sampleRate = null,
                                        contentLength = null,
                                        loudnessDb =
                                            response.playerConfig
                                                ?.audioConfig
                                                ?.loudnessDb
                                                ?.toFloat(),
                                        lengthSeconds =
                                            response.videoDetails?.lengthSeconds?.toIntOrNull()
                                                ?: saavnSong?.durationSeconds,
                                        playbackTrackingVideostatsPlaybackUrl =
                                            response.playbackTracking?.videostatsPlaybackUrl?.baseUrl?.replace(
                                                "https://s.youtube.com",
                                                "https://music.youtube.com",
                                            ),
                                        playbackTrackingAtrUrl =
                                            response.playbackTracking?.atrUrl?.baseUrl?.replace(
                                                "https://s.youtube.com",
                                                "https://music.youtube.com",
                                            ),
                                        playbackTrackingVideostatsWatchtimeUrl =
                                            response.playbackTracking?.videostatsWatchtimeUrl?.baseUrl?.replace(
                                                "https://s.youtube.com",
                                                "https://music.youtube.com",
                                            ),
                                        cpn = data.first,
                                        expiredTime = now().plusSeconds(JioSaavnPolicy.CACHE_SECONDS),
                                        audioUrl = resolved.url,
                                        bpm = saavnTidal.first,
                                        musicKey = saavnTidal.second,
                                        keyScale = saavnTidal.third,
                                        videoUrl = null,
                                    ),
                                )
                                youTube.recordExtractSource(
                                    videoId,
                                    if (resolved.kbps != null) {
                                        "JioSaavn · ${resolved.kbps} kbps AAC"
                                    } else {
                                        "JioSaavn · AAC"
                                    },
                                )
                                // A cold win is a proven identity (ADR-024): store it so
                                // every later play resolves by id, search-free.
                                if (resolved.id.isNotBlank()) {
                                    resolutionStore.putResolution(
                                        SaavnResolution(
                                            videoId = videoId,
                                            saavnId = resolved.id,
                                            kbps = resolved.kbps,
                                            verdict = SaavnVerdict.WON,
                                            matchedAtMs = currentTimeMs(),
                                            ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
                                        ),
                                    )
                                }
                                Logger.i(
                                    "Stream",
                                    "$videoId: JioSaavn ${resolved.kbps} kbps AAC over YouTube ${format?.bitrate?.div(1000)} kbps",
                                )
                                emit(resolved.url)
                                return@onSuccess
                            }
                        }
                        // A launched detached settlement owns the race's outcome now;
                        // cancelling here would kill the late hit it exists to save.
                        if (!detachedLaunched) saavnDeferred?.cancel()
                        val durationSecond = response.videoDetails?.lengthSeconds?.toIntOrNull()
                        // AutoMix metadata from Tidal official API
                        var tidalBpm: Int? = null
                        var tidalMusicKey: String? = null
                        var tidalKeyScale: String? = null
                        if (!isVideo && durationSecond != null && data.third == MediaType.Song) {
                            val (bpm, key, scale) =
                                fetchTidalMetadata(
                                    response.videoDetails?.title.orEmpty(),
                                    response.videoDetails?.author.orEmpty(),
                                    durationSecond,
                                )
                            tidalBpm = bpm
                            tidalMusicKey = key
                            tidalKeyScale = scale
                        }
                        insertNewFormat(
                            NewFormatEntity(
                                videoId = if (VIDEO_QUALITY.itags.contains(format?.itag)) "${MERGING_DATA_TYPE.VIDEO}$videoId" else videoId,
                                itag = format?.itag ?: itag,
                                mimeType =
                                    Regex("""([^;]+);\s*codecs=["']([^"']+)["']""")
                                        .find(
                                            format?.mimeType ?: "",
                                        )?.groupValues
                                        ?.getOrNull(1) ?: format?.mimeType ?: "",
                                codecs =
                                    Regex("""([^;]+);\s*codecs=["']([^"']+)["']""")
                                        .find(
                                            format?.mimeType ?: "",
                                        )?.groupValues
                                        ?.getOrNull(2) ?: format?.mimeType ?: "",
                                bitrate = format?.bitrate,
                                sampleRate = format?.audioSampleRate,
                                contentLength = format?.contentLength,
                                loudnessDb =
                                    response.playerConfig
                                        ?.audioConfig
                                        ?.loudnessDb
                                        ?.toFloat(),
                                lengthSeconds = response.videoDetails?.lengthSeconds?.toInt(),
                                playbackTrackingVideostatsPlaybackUrl =
                                    response.playbackTracking?.videostatsPlaybackUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                                playbackTrackingAtrUrl =
                                    response.playbackTracking?.atrUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                                playbackTrackingVideostatsWatchtimeUrl =
                                    response.playbackTracking?.videostatsWatchtimeUrl?.baseUrl?.replace(
                                        "https://s.youtube.com",
                                        "https://music.youtube.com",
                                    ),
                                cpn = data.first,
                                expiredTime = now().plusSeconds(response.streamingData?.expiresInSeconds?.toLong() ?: 0L),
                                audioUrl = if (muxed) response.streamingData?.hlsManifestUrl else format?.url,
                                videoUrl = if (muxed) response.streamingData?.hlsManifestUrl else videoFormat?.url,
                                bpm = tidalBpm,
                                musicKey = tidalMusicKey,
                                keyScale = tidalKeyScale,
                            ),
                        )
                        if (data.first != null) {
                            emit(
                                if (muxed) {
                                    response.streamingData?.hlsManifestUrl
                                } else {
                                    format?.url?.let { url ->
                                        if (youTube.isManifestUrl(url)) {
                                            url.plus("&cpn=${data.first}")
                                        } else {
                                            url.plus("&cpn=${data.first}&range=0-${format.contentLength ?: 10000000}")
                                        }
                                    }
                                },
                            )
                        } else {
                            emit(
                                if (muxed) {
                                    response.streamingData?.hlsManifestUrl
                                } else {
                                    format?.url?.let { url ->
                                        if (youTube.isManifestUrl(url)) {
                                            url
                                        } else {
                                            url.plus("&range=0-${format.contentLength ?: 10000000}")
                                        }
                                    }
                                },
                            )
                        }
                    }.onFailure {
                        saavnDeferred?.cancel()
                        it.printStackTrace()
                        Logger.e("Stream", "Error: ${it.message}")
                        emit(null)
                    }
            }
        }.flowOn(Dispatchers.IO)

    /**
     * AutoMix BPM/key lookup shared by the YouTube and JioSaavn insert paths,
     * so a swapped stream carries the same groove metadata as a native one.
     * Any failure is the all-null triple — the caller inserts without it.
     */
    private suspend fun fetchTidalMetadata(
        title: String,
        author: String,
        durationSecond: Int,
    ): Triple<Int?, String?, String?> {
        val q =
            "$title $author"
                .replace(
                    Regex("\\((feat\\.|ft.|cùng với|con|mukana|com|avec|合作音乐人: ) "),
                    " ",
                ).replace(
                    Regex("( và | & | и | e | und |, |和| dan)"),
                    " ",
                ).replace("  ", " ")
                .replace(Regex("([()])"), "")
                .replace(".", " ")
                .replace("  ", " ")
        Logger.d("Stream", "Search Tidal metadata for: $q")
        var bpm: Int? = null
        var musicKey: String? = null
        var keyScale: String? = null
        youTube
            .searchTidalMetadata(q, durationSecond)
            .onSuccess { metadata ->
                Logger.d("Stream", "Tidal metadata: $metadata")
                bpm = metadata.bpm
                musicKey = metadata.musicKey
                keyScale = metadata.keyScale
            }.onFailure {
                Logger.e("Stream", "Tidal metadata error: ${it.message}", it)
            }
        return Triple(bpm, musicKey, keyScale)
    }

    override fun initPlayback(
        playback: String,
        atr: String,
        watchTime: String,
        cpn: String,
        playlistId: String?,
    ): Flow<Pair<Int, Float>> =
        flow {
            youTube
                .initPlayback(playback, atr, watchTime, cpn, playlistId)
                .onSuccess { response ->
                    emit(response)
                }.onFailure {
                    Logger.e("InitPlayback", "Error: ${it.message}")
                    emit(Pair(0, 0f))
                }
        }.flowOn(Dispatchers.IO)

    override fun updateWatchTimeFull(
        watchTime: String,
        cpn: String,
        playlistId: String?,
    ): Flow<Int> =
        flow {
            runCatching {
                youTube
                    .updateWatchTimeFull(watchTime, cpn, playlistId)
                    .onSuccess { response ->
                        emit(response)
                    }.onFailure {
                        it.printStackTrace()
                        emit(0)
                    }
            }
        }.flowOn(Dispatchers.IO)

    override fun updateWatchTime(
        playbackTrackingVideostatsWatchtimeUrl: String,
        watchTimeList: ArrayList<Float>,
        cpn: String,
        playlistId: String?,
    ): Flow<Int> =
        flow {
            runCatching {
                youTube
                    .updateWatchTime(
                        playbackTrackingVideostatsWatchtimeUrl,
                        watchTimeList,
                        cpn,
                        playlistId,
                    ).onSuccess { response ->
                        emit(response)
                    }.onFailure {
                        it.printStackTrace()
                        emit(0)
                    }
            }
        }.flowOn(Dispatchers.IO)

    override fun getSkipSegments(videoId: String): Flow<Resource<List<SponsorSkipSegments>>> =
        flow {
            youTube
                .getSkipSegments(videoId)
                .onSuccess { data ->
                    emit(Resource.Success(data.map { it.toSponsorSkipSegments() }))
                }.onFailure {
                    emit(Resource.Error(it.message ?: "Unknown error"))
                }
        }.flowOn(Dispatchers.IO)

    override fun getFullMetadata(videoId: String): Flow<Resource<Track>> =
        flow {
            Logger.w("getFullMetadata", "videoId: $videoId")
            youTube
                .getFullMetadata(videoId)
                .onSuccess {
                    emit(Resource.Success(it.toTrack()))
                }.onFailure {
                    Logger.e("getFullMetadata", "Error: ${it.message}")
                    emit(Resource.Error(it.message ?: "Unknown error"))
                }
        }.flowOn(Dispatchers.IO)

    override fun is403Url(url: String) =
        flow {
            // JioSaavn CDN URLs answer the YouTube HEAD probe with failures that
            // read as dead URLs; they are never probed (see JioSaavnPolicy).
            emit(if (JioSaavnPolicy.isSaavnUrl(url)) false else youTube.is403Url(url))
        }.flowOn(Dispatchers.IO)

    override suspend fun invalidateAllFormats() {
        withContext(Dispatchers.IO) {
            Logger.d("Stream", "Invalidating all cached formats")
            localDataSource.deleteAllNewFormats()
        }
    }

    override suspend fun invalidateFormat(videoId: String) {
        withContext(Dispatchers.IO) {
            localDataSource.getNewFormat(videoId)?.let { format ->
                Logger.d("Stream", "Invalidating cached format for $videoId")
                localDataSource.updateNewFormat(
                    format.copy(expiredTime = now().plusSeconds(-1)),
                )
            }
        }
    }
}