package com.streamify.analytics

import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.PlaybackTelemetrySink
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Companion.TRUE
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.logger.Logger
import com.streamify.sync.synchronizedLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * Application-scoped playback recorder driven by synchronous player callbacks via
 * `PlaybackTelemetryBridge`.
 *
 * Accumulates active wall-clock time on a monotonic clock (immune to seeking, NTP jumps, and
 * `durationSeconds <= 0` metadata races), enforces a single-commit latch per session, and
 * maintains a tiny crash-recovery WAL so force-closes neither lose qualified plays nor
 * double-record them.
 */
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
    private val idlePauseCommitDelayMs: Long = DEFAULT_IDLE_PAUSE_COMMIT_DELAY_MS,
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
        idlePauseCommitDelayMs: Long = DEFAULT_IDLE_PAUSE_COMMIT_DELAY_MS,
    ) : this(
        isTrackingEnabled = { dataStoreManager.localTrackingEnabled.first() == TRUE },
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
        idlePauseCommitDelayMs = idlePauseCommitDelayMs,
    )

    private data class ListeningSession(
        val sessionKey: String,
        val videoId: String,
        var knownDurationMs: Long,
        var isPlaying: Boolean = false,
        var accumulatedActiveMs: Long = 0L,
        var lastTickMonotonicMs: Long? = null,
        var committed: Boolean = false,
    )

    private data class CommitPayload(
        val sessionKey: String,
        val videoId: String,
        val durationSecond: Long,
        val listenedSecond: Long,
    )

    private val stateLock = Any()
    private var currentSession: ListeningSession? = null
    private var lastKnownPlaying: Boolean = false
    private var walHeartbeatJob: Job? = null
    private var idlePauseJob: Job? = null

    /**
     * Flushes any qualified play left in the crash WAL from a previous process kill.
     * Should be launched once on application startup.
     */
    suspend fun recoverPendingWal() {
        val pending = runCatching { walStore.read() }.getOrNull() ?: return
        if (pending.videoId.isBlank() || pending.listenedSecond <= 0L) {
            runCatching { walStore.clear() }
            return
        }
        val trackingEnabled = runCatching { isTrackingEnabled() }.getOrDefault(false)
        if (!trackingEnabled) {
            runCatching { walStore.clear() }
            return
        }
        commitToDatabase(
            CommitPayload(
                sessionKey = pending.sessionKey,
                videoId = pending.videoId,
                durationSecond = pending.durationSecond,
                listenedSecond = pending.listenedSecond,
            ),
        )
    }

    override fun onTrackChanged(mediaId: String?, durationMs: Long) {
        val nowMs = monotonicNowMs()
        val cleanId = mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)?.takeIf { it.isNotBlank() }
        var toCommit: CommitPayload? = null
        var shouldClearWal = false

        synchronizedLock(stateLock) {
            cancelTimersLocked()
            val previous = currentSession
            if (previous != null) {
                accumulateLocked(previous, nowMs)
                toCommit = buildCommitIfQualifiedLocked(previous)
                if (toCommit == null && !previous.committed) {
                    shouldClearWal = true
                }
            }
            if (cleanId == null) {
                currentSession = null
            } else {
                val safeDuration = if (durationMs > 0L) durationMs else 0L
                val next = ListeningSession(
                    sessionKey = "$cleanId:$nowMs",
                    videoId = cleanId,
                    knownDurationMs = safeDuration,
                    isPlaying = lastKnownPlaying,
                    lastTickMonotonicMs = if (lastKnownPlaying) nowMs else null,
                )
                currentSession = next
                if (lastKnownPlaying) {
                    startWalHeartbeatLocked(next.sessionKey)
                }
            }
        }

        if (toCommit != null) {
            launchCommit(toCommit!!)
        } else if (shouldClearWal) {
            scope.launch { runCatching { walStore.clear() } }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {
        val nowMs = monotonicNowMs()
        var sessionToWatch: String? = null
        var idleSessionKey: String? = null

        synchronizedLock(stateLock) {
            lastKnownPlaying = isPlaying
            val session = currentSession ?: return@synchronizedLock
            if (durationMs > 0L && session.knownDurationMs <= 0L) {
                session.knownDurationMs = durationMs
            }
            if (isPlaying) {
                idlePauseJob?.cancel()
                idlePauseJob = null
                if (!session.isPlaying) {
                    session.isPlaying = true
                    session.lastTickMonotonicMs = nowMs
                } else if (session.lastTickMonotonicMs == null) {
                    session.lastTickMonotonicMs = nowMs
                }
                if (!session.committed) {
                    sessionToWatch = session.sessionKey
                }
            } else {
                accumulateLocked(session, nowMs)
                session.isPlaying = false
                session.lastTickMonotonicMs = null
                walHeartbeatJob?.cancel()
                walHeartbeatJob = null
                if (!session.committed && isQualified(session)) {
                    idleSessionKey = session.sessionKey
                }
            }
        }

        sessionToWatch?.let { key ->
            synchronizedLock(stateLock) {
                if (currentSession?.sessionKey == key && currentSession?.isPlaying == true) {
                    startWalHeartbeatLocked(key)
                }
            }
        }
        idleSessionKey?.let { key ->
            synchronizedLock(stateLock) {
                if (currentSession?.sessionKey == key && currentSession?.isPlaying == false) {
                    startIdlePauseCommitLocked(key)
                }
            }
        }
    }

    override fun onTrackEnded(mediaId: String?, durationMs: Long) {
        val nowMs = monotonicNowMs()
        var toCommit: CommitPayload? = null
        var shouldClearWal = false

        synchronizedLock(stateLock) {
            cancelTimersLocked()
            val session = currentSession ?: return@synchronizedLock
            if (durationMs > 0L && session.knownDurationMs <= 0L) {
                session.knownDurationMs = durationMs
            }
            accumulateLocked(session, nowMs)
            session.isPlaying = false
            session.lastTickMonotonicMs = null
            toCommit = buildCommitIfQualifiedLocked(session)
            if (toCommit == null && !session.committed) {
                shouldClearWal = true
            }
        }

        if (toCommit != null) {
            launchCommit(toCommit!!)
        } else if (shouldClearWal) {
            scope.launch { runCatching { walStore.clear() } }
        }
    }

    /**
     * Flushes the active session if qualified (e.g. on desktop window close / service destroy).
     */
    fun flushPendingOnShutdown() {
        val nowMs = monotonicNowMs()
        val toCommit = synchronizedLock(stateLock) {
            cancelTimersLocked()
            val session = currentSession ?: return@synchronizedLock null
            accumulateLocked(session, nowMs)
            session.isPlaying = false
            session.lastTickMonotonicMs = null
            buildCommitIfQualifiedLocked(session)
        } ?: return
        launchCommit(toCommit)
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

    private fun buildCommitIfQualifiedLocked(session: ListeningSession): CommitPayload? {
        if (session.committed) return null
        if (!isQualified(session)) return null
        session.committed = true
        val durationSec = (session.knownDurationMs / 1000L).coerceAtLeast(0L)
        val listenedSec = (session.accumulatedActiveMs / 1000L).coerceAtLeast(1L)
        return CommitPayload(
            sessionKey = session.sessionKey,
            videoId = session.videoId,
            durationSecond = durationSec,
            listenedSecond = listenedSec,
        )
    }

    private fun startWalHeartbeatLocked(sessionKey: String) {
        walHeartbeatJob?.cancel()
        walHeartbeatJob = scope.launch {
            while (true) {
                delay(walIntervalMs)
                val entry = synchronizedLock(stateLock) {
                    val s = currentSession ?: return@synchronizedLock null
                    if (s.sessionKey != sessionKey || s.committed) return@synchronizedLock null
                    accumulateLocked(s, monotonicNowMs())
                    if (!isQualified(s)) return@synchronizedLock null
                    PendingPlaybackWalEntry(
                        sessionKey = s.sessionKey,
                        videoId = s.videoId,
                        durationSecond = (s.knownDurationMs / 1000L).coerceAtLeast(0L),
                        listenedSecond = (s.accumulatedActiveMs / 1000L).coerceAtLeast(1L),
                    )
                }
                if (entry != null) {
                    val trackingEnabled = runCatching {
                        isTrackingEnabled()
                    }.getOrDefault(false)
                    if (trackingEnabled) {
                        runCatching { walStore.write(entry) }
                    }
                } else {
                    val stillSame = synchronizedLock(stateLock) {
                        currentSession?.sessionKey == sessionKey && currentSession?.committed == false
                    }
                    if (!stillSame) break
                }
            }
        }
    }

    private fun startIdlePauseCommitLocked(sessionKey: String) {
        idlePauseJob?.cancel()
        idlePauseJob = scope.launch {
            delay(idlePauseCommitDelayMs)
            val toCommit = synchronizedLock(stateLock) {
                val s = currentSession ?: return@synchronizedLock null
                if (s.sessionKey != sessionKey || s.isPlaying) return@synchronizedLock null
                buildCommitIfQualifiedLocked(s)
            } ?: return@launch
            commitToDatabaseWithFlagCheck(toCommit)
        }
    }

    private fun cancelTimersLocked() {
        walHeartbeatJob?.cancel()
        walHeartbeatJob = null
        idlePauseJob?.cancel()
        idlePauseJob = null
    }

    private fun launchCommit(payload: CommitPayload) {
        scope.launch {
            commitToDatabaseWithFlagCheck(payload)
        }
    }

    private suspend fun commitToDatabaseWithFlagCheck(payload: CommitPayload) {
        val trackingEnabled = runCatching {
            isTrackingEnabled()
        }.getOrDefault(false)
        if (!trackingEnabled) {
            runCatching { walStore.clear() }
            return
        }
        commitToDatabase(payload)
    }

    private suspend fun commitToDatabase(payload: CommitPayload) {
        runCatching {
            val song = lookupSong(payload.videoId)
            val durationSecond = when {
                payload.durationSecond > 0L -> payload.durationSecond
                song != null && song.durationSeconds > 0 -> song.durationSeconds.toLong()
                else -> 0L
            }
            insertEvent(
                payload.videoId,
                song?.artistId ?: emptyList(),
                song?.albumId,
                durationSecond,
                payload.listenedSecond,
            )
            walStore.clear()
            invalidationBus.notifyChanged(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
        }.onFailure { error ->
            Logger.w(TAG, "Failed to commit playback event for ${payload.videoId}: ${error.message}")
        }
    }

    companion object {
        private const val TAG = "PlaybackAnalyticsRecorder"
        const val DEFAULT_WAL_INTERVAL_MS = 15_000L
        const val DEFAULT_IDLE_PAUSE_COMMIT_DELAY_MS = 15_000L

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
