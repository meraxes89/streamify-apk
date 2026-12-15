package com.streamify.analytics

import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.PlaybackTelemetrySink
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.logger.Logger
import com.streamify.playback.PlaybackOriginGate
import com.streamify.sync.synchronizedLock
import com.streamify.telemetry.ExitReason
import com.streamify.telemetry.ListeningTelemetrySpine
import com.streamify.telemetry.PlaybackContextTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/**
 * Application-scoped playback recorder driven by synchronous player callbacks via
 * `PlaybackTelemetryBridge`.
 *
 * Separates `loadedTrack` from `activeSession` (3-state FSM) so replaying an ended track spawns
 * a fresh session and loading while paused never ghost-ticks. Pauses checkpoint to a keyed
 * multi-entry WAL without terminating the session (until [idleExpiryMs] elapses), and finalized
 * commits drain sequentially through a single-consumer channel with key-checked WAL removal.
 */
@OptIn(ExperimentalTime::class)
class PlaybackAnalyticsRecorder(
    private val isTrackingEnabled: suspend () -> Boolean,
    private val lookupSong: suspend (String) -> SongEntity?,
    private val insertEvent: suspend (
        videoId: String,
        channelIds: List<String>,
        albumBrowseId: String?,
        durationSecond: Long,
        listenedSecond: Long,
    ) -> Unit,
    private val invalidationBus: AnalyticsInvalidationBus,
    private val walStore: PendingPlaybackWalStore,
    private val scope: CoroutineScope,
    private val monotonicNowMs: () -> Long = defaultMonotonicClock(),
    private val walIntervalMs: Long = DEFAULT_WAL_INTERVAL_MS,
    private val idleExpiryMs: Long = DEFAULT_IDLE_EXPIRY_MS,
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
    private val telemetrySpine: ListeningTelemetrySpine? = null,
    private val wallClockUtcMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : PlaybackTelemetrySink {

    constructor(
        analyticsRepository: AnalyticsRepository,
        songRepository: SongRepository,
        dataStoreManager: DataStoreManager,
        invalidationBus: AnalyticsInvalidationBus,
        walStore: PendingPlaybackWalStore,
        scope: CoroutineScope,
        monotonicNowMs: () -> Long = defaultMonotonicClock(),
        walIntervalMs: Long = DEFAULT_WAL_INTERVAL_MS,
        idleExpiryMs: Long = DEFAULT_IDLE_EXPIRY_MS,
        retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
        telemetrySpine: ListeningTelemetrySpine? = null,
        wallClockUtcMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    ) : this(
        isTrackingEnabled = { dataStoreManager.localTrackingEnabled.first() == DataStoreManager.TRUE },
        lookupSong = { videoId -> songRepository.getSongById(videoId).firstOrNull() },
        insertEvent = { videoId, channelIds, albumBrowseId, durationSecond, listenedSecond ->
            analyticsRepository.insertPlaybackEvent(
                videoId = videoId,
                channelIds = channelIds,
                albumBrowseId = albumBrowseId,
                durationSecond = durationSecond,
                listenedSecond = listenedSecond,
            ).collect()
        },
        invalidationBus = invalidationBus,
        walStore = walStore,
        scope = scope,
        monotonicNowMs = monotonicNowMs,
        walIntervalMs = walIntervalMs,
        idleExpiryMs = idleExpiryMs,
        retryDelaysMs = retryDelaysMs,
        telemetrySpine = telemetrySpine,
        wallClockUtcMs = wallClockUtcMs,
    )

    private data class LoadedTrack(
        val mediaId: String,
        var durationMs: Long,
    )

    private data class ListeningSession(
        val sessionKey: String,
        val videoId: String,
        var knownDurationMs: Long,
        var isPlaying: Boolean = false,
        var accumulatedActiveMs: Long = 0L,
        var lastTickMonotonicMs: Long? = null,
        var sealedToCommit: Boolean = false,
        val startUtcMs: Long = 0L,
        val tzOffsetMin: Short = 0,
        val telemetrySessionId: String = "",
        val telemetrySessionSeq: Int = 0,
        val consecutiveLoopIndex: Int = 1,
        val playContext: PlaybackContextTracker.ResolvedPlayContext? = null,
    )

    private data class FinalizedTelemetry(
        val session: ListeningSession,
        val qualifiedForCore: Boolean,
        val exitReason: ExitReason,
    )

    private val stateLock = Any()
    private var loadedTrack: LoadedTrack? = null
    private var activeSession: ListeningSession? = null
    private var lastKnownPlaying: Boolean = false
    private var sessionCounter: Long = 0L
    private var telemetrySessionId: String = ""
    private var telemetrySessionSeq: Int = 0
    private var telemetrySessionCounter: Long = 0L
    private var lastSessionEndMonotonicMs: Long? = null
    private var lastJamRoomId: String? = null
    private var lastFinalizedVideoId: String? = null
    private var consecutiveLoopIndex: Int = 0
    private var walHeartbeatJob: Job? = null
    private var idleExpiryJob: Job? = null

    private val commitChannel = Channel<PendingPlaybackWalEntry>(Channel.UNLIMITED)
    private var commitDrainJob: Job? = null

    /**
     * Flushes any qualified plays left in the crash WAL from a previous process kill.
     * Should be launched once on application startup.
     */
    suspend fun recoverPendingWal() {
        val entries = runCatching { walStore.readAll() }.getOrElse { emptyList() }
        if (entries.isEmpty()) return

        val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
        if (!trackingEnabled) {
            runCatching { walStore.clear() }
            return
        }

        for (entry in entries) {
            if (entry.videoId.isBlank() || entry.listenedSecond <= 0L) {
                runCatching { walStore.remove(entry.sessionKey) }
                continue
            }
            commitToDatabaseWithRetry(entry)
        }
    }

    override fun onTrackChanged(mediaId: String?, durationMs: Long) {
        val nowMs = monotonicNowMs()
        val rawCleanId = mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)?.takeIf { it.isNotBlank() }
        val cleanId = if (PlaybackOriginGate.isVaultPrivateMediaId(rawCleanId)) null else rawCleanId
        var finalizedCommit: PendingPlaybackWalEntry? = null
        var discardedSessionKey: String? = null
        var finalizedTelemetry: FinalizedTelemetry? = null

        synchronizedLock(stateLock) {
            cancelTimersLocked()
            val previous = activeSession
            if (previous != null) {
                accumulateLocked(previous, nowMs)
                finalizedCommit = sealCommitIfQualifiedLocked(previous)
                if (finalizedCommit == null && !previous.sealedToCommit) {
                    discardedSessionKey = previous.sessionKey
                }
                lastSessionEndMonotonicMs = nowMs
                lastFinalizedVideoId = previous.videoId
                finalizedTelemetry = FinalizedTelemetry(
                    session = previous.copy(),
                    qualifiedForCore = finalizedCommit != null,
                    exitReason = if (cleanId == null) ExitReason.APP_STOP else ExitReason.USER_REPLACED,
                )
            }

            if (cleanId == null) {
                loadedTrack = null
                activeSession = null
            } else {
                val safeDuration = if (durationMs > 0L) durationMs else 0L
                val track = LoadedTrack(mediaId = cleanId, durationMs = safeDuration)
                loadedTrack = track
                val next = newSessionLocked(track, nowMs, startPlaying = lastKnownPlaying)
                activeSession = next
                if (lastKnownPlaying) {
                    startWalHeartbeatLocked(next.sessionKey)
                }
            }
        }

        finalizedCommit?.let { enqueueDurableCommit(it) }
        discardedSessionKey?.let { key -> scope.launch { runCatching { walStore.remove(key) } } }
        finalizedTelemetry?.let { emitTelemetryAsync(it) }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {
        if (PlaybackOriginGate.isVaultPrivateMediaId(loadedTrack?.mediaId)) return
        val nowMs = monotonicNowMs()
        var sessionToWatch: String? = null
        var pauseCheckpoint: PendingPlaybackWalEntry? = null
        var expirySessionKey: String? = null

        synchronizedLock(stateLock) {
            lastKnownPlaying = isPlaying
            if (durationMs > 0L) {
                loadedTrack?.let { if (it.durationMs <= 0L) it.durationMs = durationMs }
            }

            if (isPlaying) {
                idleExpiryJob?.cancel()
                idleExpiryJob = null
                var session = activeSession
                if (session == null) {
                    val track = loadedTrack ?: return@synchronizedLock
                    session = newSessionLocked(track, nowMs, startPlaying = true)
                    activeSession = session
                } else {
                    if (durationMs > 0L && session.knownDurationMs <= 0L) {
                        session.knownDurationMs = durationMs
                    }
                    if (!session.isPlaying) {
                        session.isPlaying = true
                        session.lastTickMonotonicMs = nowMs
                    } else if (session.lastTickMonotonicMs == null) {
                        session.lastTickMonotonicMs = nowMs
                    }
                }
                if (!session.sealedToCommit) {
                    sessionToWatch = session.sessionKey
                }
            } else {
                walHeartbeatJob?.cancel()
                walHeartbeatJob = null
                val session = activeSession ?: return@synchronizedLock
                if (durationMs > 0L && session.knownDurationMs <= 0L) {
                    session.knownDurationMs = durationMs
                }
                accumulateLocked(session, nowMs)
                session.isPlaying = false
                session.lastTickMonotonicMs = null
                if (!session.sealedToCommit && isQualified(session)) {
                    pauseCheckpoint = snapshotEntryLocked(session)
                }
                if (!session.sealedToCommit) {
                    expirySessionKey = session.sessionKey
                }
            }
        }

        sessionToWatch?.let { key ->
            synchronizedLock(stateLock) {
                if (activeSession?.sessionKey == key && activeSession?.isPlaying == true) {
                    startWalHeartbeatLocked(key)
                }
            }
        }
        pauseCheckpoint?.let { entry ->
            scope.launch {
                val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
                if (trackingEnabled) {
                    runCatching { walStore.upsert(entry) }
                }
            }
        }
        expirySessionKey?.let { key ->
            synchronizedLock(stateLock) {
                if (activeSession?.sessionKey == key && activeSession?.isPlaying == false) {
                    startIdleExpiryLocked(key)
                }
            }
        }
    }

    override fun onTrackEnded(mediaId: String?, durationMs: Long) {
        if (PlaybackOriginGate.isVaultPrivateMediaId(mediaId)) return
        val nowMs = monotonicNowMs()
        var finalizedCommit: PendingPlaybackWalEntry? = null
        var discardedSessionKey: String? = null
        var finalizedTelemetry: FinalizedTelemetry? = null

        synchronizedLock(stateLock) {
            cancelTimersLocked()
            lastKnownPlaying = false
            if (durationMs > 0L) {
                loadedTrack?.let { if (it.durationMs <= 0L) it.durationMs = durationMs }
            }
            val session = activeSession ?: return@synchronizedLock
            if (durationMs > 0L && session.knownDurationMs <= 0L) {
                session.knownDurationMs = durationMs
            }
            accumulateLocked(session, nowMs)
            session.isPlaying = false
            session.lastTickMonotonicMs = null
            finalizedCommit = sealCommitIfQualifiedLocked(session)
            if (finalizedCommit == null && !session.sealedToCommit) {
                discardedSessionKey = session.sessionKey
            }
            lastSessionEndMonotonicMs = nowMs
            lastFinalizedVideoId = session.videoId
            finalizedTelemetry = FinalizedTelemetry(
                session = session.copy(),
                qualifiedForCore = finalizedCommit != null,
                exitReason = ExitReason.ENDED,
            )
            // Clear activeSession while keeping loadedTrack so replay spawns play #2.
            activeSession = null
        }

        finalizedCommit?.let { enqueueDurableCommit(it) }
        discardedSessionKey?.let { key -> scope.launch { runCatching { walStore.remove(key) } } }
        finalizedTelemetry?.let { emitTelemetryAsync(it) }
    }

    /**
     * Flushes the active session if qualified (e.g. on desktop window close / service destroy).
     */
    fun flushPendingOnShutdown() {
        val nowMs = monotonicNowMs()
        var finalizedTelemetry: FinalizedTelemetry? = null
        val finalizedCommit = synchronizedLock(stateLock) {
            cancelTimersLocked()
            val session = activeSession ?: return@synchronizedLock null
            accumulateLocked(session, nowMs)
            session.isPlaying = false
            session.lastTickMonotonicMs = null
            val commit = sealCommitIfQualifiedLocked(session)
            lastSessionEndMonotonicMs = nowMs
            lastFinalizedVideoId = session.videoId
            finalizedTelemetry = FinalizedTelemetry(
                session = session.copy(),
                qualifiedForCore = commit != null,
                exitReason = ExitReason.APP_STOP,
            )
            activeSession = null
            commit
        }
        finalizedCommit?.let { enqueueDurableCommit(it) }
        finalizedTelemetry?.let { emitTelemetryAsync(it) }
    }

    private fun newSessionLocked(
        track: LoadedTrack,
        nowMs: Long,
        startPlaying: Boolean,
    ): ListeningSession {
        sessionCounter += 1L
        val jamRoom = telemetrySpine?.contextTracker?.currentJamRoomId()
        val gapExpired = lastSessionEndMonotonicMs?.let { (nowMs - it) > TELEMETRY_SESSION_GAP_MS } ?: true
        if (telemetrySessionId.isEmpty() || gapExpired || jamRoom != lastJamRoomId) {
            telemetrySessionCounter += 1L
            telemetrySessionId = "ses_${nowMs}_$telemetrySessionCounter"
            telemetrySessionSeq = 0
        } else {
            telemetrySessionSeq += 1
        }
        lastJamRoomId = jamRoom

        consecutiveLoopIndex = if (track.mediaId == lastFinalizedVideoId) {
            consecutiveLoopIndex + 1
        } else {
            1
        }

        val utcMs = wallClockUtcMs()
        val tzOffset = ListeningTelemetrySpine.currentTzOffsetMinutes(utcMs)
        val playContext = telemetrySpine?.contextTracker?.resolvePlayContext(track.mediaId)

        return ListeningSession(
            sessionKey = "${track.mediaId}:$nowMs:$sessionCounter",
            videoId = track.mediaId,
            knownDurationMs = track.durationMs,
            isPlaying = startPlaying,
            lastTickMonotonicMs = if (startPlaying) nowMs else null,
            startUtcMs = utcMs,
            tzOffsetMin = tzOffset,
            telemetrySessionId = telemetrySessionId,
            telemetrySessionSeq = telemetrySessionSeq,
            consecutiveLoopIndex = consecutiveLoopIndex,
            playContext = playContext,
        )
    }

    private fun accumulateLocked(session: ListeningSession, nowMs: Long) {
        val lastTick = session.lastTickMonotonicMs ?: return
        val delta = (nowMs - lastTick).coerceAtLeast(0L)
        session.accumulatedActiveMs += delta
        session.lastTickMonotonicMs = if (session.isPlaying) nowMs else null
    }

    private fun isQualified(session: ListeningSession): Boolean {
        val thresholdMs = qualificationThresholdMs(session.knownDurationMs)
        return session.accumulatedActiveMs >= thresholdMs
    }

    private fun snapshotEntryLocked(session: ListeningSession): PendingPlaybackWalEntry =
        PendingPlaybackWalEntry(
            sessionKey = session.sessionKey,
            videoId = session.videoId,
            durationSecond = (session.knownDurationMs / 1000L).coerceAtLeast(0L),
            listenedSecond = (session.accumulatedActiveMs / 1000L).coerceAtLeast(1L),
        )

    private fun sealCommitIfQualifiedLocked(session: ListeningSession): PendingPlaybackWalEntry? {
        if (session.sealedToCommit) return null
        if (!isQualified(session)) return null
        session.sealedToCommit = true
        return snapshotEntryLocked(session)
    }

    private fun startWalHeartbeatLocked(sessionKey: String) {
        walHeartbeatJob?.cancel()
        walHeartbeatJob = scope.launch {
            while (true) {
                delay(walIntervalMs)
                val entry = synchronizedLock(stateLock) {
                    val s = activeSession ?: return@synchronizedLock null
                    if (s.sessionKey != sessionKey || s.sealedToCommit) return@synchronizedLock null
                    accumulateLocked(s, monotonicNowMs())
                    if (!isQualified(s)) return@synchronizedLock null
                    snapshotEntryLocked(s)
                }
                if (entry != null) {
                    val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
                    if (trackingEnabled) {
                        runCatching { walStore.upsert(entry) }
                    }
                } else {
                    val stillSame = synchronizedLock(stateLock) {
                        activeSession?.sessionKey == sessionKey && activeSession?.sealedToCommit == false
                    }
                    if (!stillSame) break
                }
            }
        }
    }

    private fun startIdleExpiryLocked(sessionKey: String) {
        idleExpiryJob?.cancel()
        idleExpiryJob = scope.launch {
            delay(idleExpiryMs)
            val nowMs = monotonicNowMs()
            var finalizedTelemetry: FinalizedTelemetry? = null
            val finalizedCommit = synchronizedLock(stateLock) {
                val s = activeSession ?: return@synchronizedLock null
                if (s.sessionKey != sessionKey || s.isPlaying) return@synchronizedLock null
                val commit = sealCommitIfQualifiedLocked(s)
                lastSessionEndMonotonicMs = nowMs
                lastFinalizedVideoId = s.videoId
                finalizedTelemetry = FinalizedTelemetry(
                    session = s.copy(),
                    qualifiedForCore = commit != null,
                    exitReason = ExitReason.IDLE_EXPIRED,
                )
                activeSession = null
                commit
            }
            finalizedCommit?.let { enqueueDurableCommit(it) }
            finalizedTelemetry?.let { emitTelemetryAsync(it) }
        }
    }

    private fun emitTelemetryAsync(finalized: FinalizedTelemetry) {
        val spine = telemetrySpine ?: return
        val interactions = spine.contextTracker.consumePerTrackInteractions()
        val s = finalized.session
        val ctx = s.playContext ?: PlaybackContextTracker.ResolvedPlayContext(
            sourceSurface = com.streamify.telemetry.SourceSurface.UNKNOWN,
            sourceEntityId = null,
            isAutoplay = false,
            isOffline = false,
            outputRoute = com.streamify.telemetry.TelemetryOutputRoute.UNKNOWN,
            jamRoomId = null,
            jamPeerIds = emptyList(),
            jamRole = com.streamify.telemetry.JamRole.NONE,
        )
        scope.launch {
            val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
            if (!trackingEnabled) return@launch
            runCatching {
                spine.onPlayFinalized(
                    eventId = "ev_${s.sessionKey}",
                    utcMs = s.startUtcMs,
                    tzOffsetMin = s.tzOffsetMin,
                    videoId = s.videoId,
                    sessionId = s.telemetrySessionId,
                    sessionSeq = s.telemetrySessionSeq,
                    listenedMs = s.accumulatedActiveMs,
                    durationMs = s.knownDurationMs,
                    qualifiedForCore = finalized.qualifiedForCore,
                    exitReason = finalized.exitReason,
                    consecutiveLoopIndex = s.consecutiveLoopIndex,
                    context = ctx,
                    interactions = interactions,
                )
            }
        }
    }

    private fun cancelTimersLocked() {
        walHeartbeatJob?.cancel()
        walHeartbeatJob = null
        idleExpiryJob?.cancel()
        idleExpiryJob = null
    }

    private fun enqueueDurableCommit(entry: PendingPlaybackWalEntry) {
        scope.launch {
            val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
            if (!trackingEnabled) {
                runCatching { walStore.remove(entry.sessionKey) }
                return@launch
            }
            runCatching { walStore.upsert(entry) }
            commitChannel.trySend(entry)
            synchronizedLock(stateLock) {
                if (commitDrainJob?.isActive != true) {
                    commitDrainJob = scope.launch { drainCommitChannel() }
                }
            }
        }
    }

    private suspend fun drainCommitChannel() {
        while (true) {
            val next = commitChannel.tryReceive().getOrNull() ?: break
            commitToDatabaseWithRetry(next)
        }
    }

    private suspend fun commitToDatabaseWithRetry(entry: PendingPlaybackWalEntry) {
        val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
        if (!trackingEnabled) {
            runCatching { walStore.remove(entry.sessionKey) }
            return
        }

        var attempt = 0
        while (true) {
            val result = runCatching { commitSingle(entry) }
            if (result.isSuccess) {
                runCatching { walStore.remove(entry.sessionKey) }
                invalidationBus.notifyChanged(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
                return
            }
            val error = result.exceptionOrNull()
            Logger.w(TAG, "Failed to commit playback event for ${entry.videoId} (attempt ${attempt + 1}): ${error?.message}")
            if (attempt >= retryDelaysMs.size) {
                // Leave intact in keyed WAL for cold-start recovery.
                return
            }
            delay(retryDelaysMs[attempt])
            attempt++
        }
    }

    private suspend fun commitSingle(entry: PendingPlaybackWalEntry) {
        val song = lookupSong(entry.videoId)
        val durationSecond = when {
            entry.durationSecond > 0L -> entry.durationSecond
            song != null && song.durationSeconds > 0 -> song.durationSeconds.toLong()
            else -> 0L
        }
        insertEvent(
            entry.videoId,
            song?.artistId ?: emptyList(),
            song?.albumId,
            durationSecond,
            entry.listenedSecond,
        )
    }

    companion object {
        private const val TAG = "PlaybackAnalyticsRecorder"
        const val DEFAULT_WAL_INTERVAL_MS = 15_000L
        const val DEFAULT_IDLE_EXPIRY_MS = 30L * 60L * 1000L
        const val TELEMETRY_SESSION_GAP_MS = 20L * 60L * 1000L
        val DEFAULT_RETRY_DELAYS_MS = listOf(2_000L, 10_000L, 30_000L)

        fun qualificationThresholdMs(knownDurationMs: Long): Long =
            if (knownDurationMs > 0L) {
                minOf(30_000L, (knownDurationMs * 0.50).toLong()).coerceAtLeast(10_000L)
            } else {
                30_000L
            }

        private fun defaultMonotonicClock(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            return { mark.elapsedNow().inWholeMilliseconds }
        }
    }
}
