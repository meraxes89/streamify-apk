package com.streamify.telemetry

import com.streamify.sync.synchronizedLock
import kotlin.time.TimeSource

/**
 * Lightweight, allocation-minimal context tracker in `composeApp` so [PlaybackAnalyticsRecorder]
 * can attach `sourceSurface`, `isAutoplay`, `isOffline`, `outputRoute`, seek counts, lyrics dwell
 * time, and `ListenTogether` jam state without adding parameters to `core/`'s `PlaybackTelemetryBridge`.
 */
class PlaybackContextTracker(
    private val monotonicNowMs: () -> Long = defaultMonotonicClock(),
) {
    data class ResolvedPlayContext(
        val sourceSurface: SourceSurface,
        val sourceEntityId: String?,
        val isAutoplay: Boolean,
        val isOffline: Boolean,
        val outputRoute: TelemetryOutputRoute,
        val jamRoomId: String?,
        val jamPeerIds: List<String>,
        val jamRole: JamRole,
    )

    data class PerTrackInteractions(
        val seekForwardCount: Int,
        val seekBackCount: Int,
        val lyricsActiveMs: Long,
        val lyricsLineSeekCount: Int,
        val flags: Int,
    )

    private data class PendingTap(
        val videoId: String,
        val surface: SourceSurface,
        val sourceEntityId: String?,
        val tappedAtMonotonicMs: Long,
    )

    private val lock = Any()
    private var pendingTap: PendingTap? = null
    private var activeQueueSurface: SourceSurface = SourceSurface.UNKNOWN
    private var activeQueueEntityId: String? = null

    private var currentOffline: Boolean = false
    private var currentOutputRoute: TelemetryOutputRoute = TelemetryOutputRoute.UNKNOWN
    private var currentJamRoomId: String? = null
    private var currentJamPeerIds: List<String> = emptyList()
    private var currentJamRole: JamRole = JamRole.NONE

    private var seekForwardCount: Int = 0
    private var seekBackCount: Int = 0
    private var lyricsActiveMs: Long = 0L
    private var lyricsLineSeekCount: Int = 0
    private var flags: Int = 0
    private var activeVideoId: String? = null

    fun markUserInitiatedPlay(
        videoId: String,
        surface: SourceSurface,
        sourceEntityId: String? = null,
    ) {
        val nowMs = monotonicNowMs()
        synchronizedLock(lock) {
            pendingTap = PendingTap(
                videoId = videoId,
                surface = surface,
                sourceEntityId = sourceEntityId,
                tappedAtMonotonicMs = nowMs,
            )
            activeQueueSurface = surface
            activeQueueEntityId = sourceEntityId
        }
    }

    fun resolvePlayContext(videoId: String): ResolvedPlayContext {
        val nowMs = monotonicNowMs()
        return synchronizedLock(lock) {
            activeVideoId = videoId
            val tap = pendingTap
            val isDirectTap = tap != null &&
                tap.videoId == videoId &&
                (nowMs - tap.tappedAtMonotonicMs) in 0L..TAP_MATCH_WINDOW_MS
            val surface: SourceSurface
            val entityId: String?
            val isAutoplay: Boolean
            if (isDirectTap && tap != null) {
                surface = tap.surface
                entityId = tap.sourceEntityId
                isAutoplay = false
                pendingTap = null
            } else if (currentJamRoomId != null) {
                surface = SourceSurface.JAM
                entityId = currentJamRoomId
                isAutoplay = false
            } else {
                surface = activeQueueSurface
                entityId = activeQueueEntityId
                isAutoplay = true
            }
            ResolvedPlayContext(
                sourceSurface = surface,
                sourceEntityId = entityId,
                isAutoplay = isAutoplay,
                isOffline = currentOffline,
                outputRoute = currentOutputRoute,
                jamRoomId = currentJamRoomId,
                jamPeerIds = currentJamPeerIds,
                jamRole = currentJamRole,
            )
        }
    }

    fun currentJamRoomId(): String? = synchronizedLock(lock) { currentJamRoomId }

    fun currentActiveVideoId(): String? = synchronizedLock(lock) { activeVideoId }

    fun recordSeek(forward: Boolean) {
        synchronizedLock(lock) {
            if (forward) seekForwardCount++ else seekBackCount++
        }
    }

    fun addLyricsActiveMs(deltaMs: Long) {
        if (deltaMs <= 0L) return
        synchronizedLock(lock) {
            lyricsActiveMs += deltaMs
        }
    }

    fun recordLyricsLineSeek() {
        synchronizedLock(lock) {
            lyricsLineSeekCount++
        }
    }

    fun markFlag(flagBit: Int) {
        synchronizedLock(lock) {
            flags = flags or flagBit
        }
    }

    fun updateOffline(isOffline: Boolean) {
        synchronizedLock(lock) {
            currentOffline = isOffline
        }
    }

    fun updateOutputRoute(route: TelemetryOutputRoute) {
        synchronizedLock(lock) {
            currentOutputRoute = route
        }
    }

    fun updateJamState(
        roomId: String?,
        peerIds: List<String>,
        role: JamRole,
    ) {
        synchronizedLock(lock) {
            currentJamRoomId = roomId
            currentJamPeerIds = peerIds.take(MAX_JAM_PEERS)
            currentJamRole = role
        }
    }

    fun consumePerTrackInteractions(): PerTrackInteractions = synchronizedLock(lock) {
        PerTrackInteractions(
            seekForwardCount = seekForwardCount,
            seekBackCount = seekBackCount,
            lyricsActiveMs = lyricsActiveMs,
            lyricsLineSeekCount = lyricsLineSeekCount,
            flags = flags,
        ).also {
            seekForwardCount = 0
            seekBackCount = 0
            lyricsActiveMs = 0L
            lyricsLineSeekCount = 0
            flags = 0
        }
    }

    companion object {
        const val TAP_MATCH_WINDOW_MS = 10_000L
        const val MAX_JAM_PEERS = 8

        private fun defaultMonotonicClock(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            return { mark.elapsedNow().inWholeMilliseconds }
        }
    }
}
