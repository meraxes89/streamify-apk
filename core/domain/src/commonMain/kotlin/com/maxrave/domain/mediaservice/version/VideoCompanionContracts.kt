package com.maxrave.domain.mediaservice.version

import kotlinx.coroutines.flow.SharedFlow
import kotlin.jvm.JvmInline
import kotlin.math.abs

/**
 * Immutable read-only snapshot of the sovereign audio plane's master clock.
 *
 * Consumed by the ephemeral silent video companion engine to extrapolate
 * playback position without mutating or tearing down the main audio player.
 */
data class AudioClockSnapshot(
    val mediaId: String,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val playbackSpeed: Float,
    val capturedAtElapsedMs: Long,
) {
    /** Extrapolated position at [nowElapsedMs] while playing, clamped to >= 0 ms. */
    fun extrapolatedPositionMs(nowElapsedMs: Long): Long {
        if (!isPlaying || isBuffering) return positionMs.coerceAtLeast(0L)
        val deltaMs = (nowElapsedMs - capturedAtElapsedMs).coerceAtLeast(0L)
        return (positionMs + (deltaMs * playbackSpeed).toLong()).coerceAtLeast(0L)
    }
}

/** Reason why the sovereign audio plane emitted a timeline discontinuity. */
enum class DiscontinuityReason {
    USER_SEEK,
    HOT_SWAP_PROMOTION,
    LOOP,
    OTHER,
}

/** Discrete lifecycle and timeline events emitted by [AudioMasterClock]. */
sealed interface AudioClockEvent {
    data class TrackChanged(
        val mediaId: String,
        val videoType: String?,
        val durationMs: Long,
    ) : AudioClockEvent

    data class PositionDiscontinuity(
        val mediaId: String,
        val newPositionMs: Long,
        val reason: DiscontinuityReason,
    ) : AudioClockEvent

    data class PlaybackStateChanged(
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val playbackSpeed: Float,
    ) : AudioClockEvent
}

/** Read-only clock port exposed by the sovereign audio plane. */
interface AudioMasterClock {
    fun snapshot(): AudioClockSnapshot?

    val events: SharedFlow<AudioClockEvent>
}

/** Priority order for competing Compose/Android video surfaces. */
enum class SurfacePriority(
    val rank: Int,
) {
    INLINE(100),
    FULLSCREEN(200),
    PIP(300),
}

/** Ownership token guarding delayed `DisposableEffect.onDispose` releases. */
@JvmInline
value class SurfaceOwnerToken(
    val id: String,
)

/** Classification of timeline alignment between the audio master and companion video. */
enum class VideoAlignmentKind {
    /** Verified same cut/master within duration tolerance. */
    LOCKSTEP_MATCH,

    /** Distinct cut/master (e.g., OMV with cinematic intro or extended credits). */
    DIVERGENT_MASTER,

    /** Video duration metadata unavailable before preparation completes. */
    UNKNOWN,
}

/** Alignment metadata exposed to UI so Hi-Fi audio stays sovereign and honest. */
data class VideoAlignmentState(
    val kind: VideoAlignmentKind = VideoAlignmentKind.UNKNOWN,
    val durationDeltaMs: Long = 0L,
    val timelineOffsetMs: Long = 0L,
    val endedEarly: Boolean = false,
)

/** Pure classifier comparing audio master and video durations without touching ExoPlayer. */
fun classifyVideoAlignment(
    audioDurationMs: Long?,
    videoDurationMs: Long?,
    thresholdMs: Long = DEFAULT_LOCKSTEP_THRESHOLD_MS,
    timelineOffsetMs: Long = 0L,
    endedEarly: Boolean = false,
): VideoAlignmentState {
    if (audioDurationMs == null || videoDurationMs == null || audioDurationMs <= 0L || videoDurationMs <= 0L) {
        return VideoAlignmentState(
            kind = VideoAlignmentKind.UNKNOWN,
            durationDeltaMs = 0L,
            timelineOffsetMs = timelineOffsetMs,
            endedEarly = endedEarly,
        )
    }
    val deltaMs = videoDurationMs - audioDurationMs
    val kind =
        if (abs(deltaMs) <= thresholdMs) {
            VideoAlignmentKind.LOCKSTEP_MATCH
        } else {
            VideoAlignmentKind.DIVERGENT_MASTER
        }
    return VideoAlignmentState(
        kind = kind,
        durationDeltaMs = deltaMs,
        timelineOffsetMs = timelineOffsetMs,
        endedEarly = endedEarly,
    )
}

const val DEFAULT_LOCKSTEP_THRESHOLD_MS = 3_000L

/** Events emitted by [VideoCompanionController] back to [MediaVersionSwitchCoordinator]. */
sealed interface VideoCompanionEvent {
    data class FirstFrame(
        val trackId: String,
        val epoch: Long,
    ) : VideoCompanionEvent

    data class AlignmentChanged(
        val trackId: String,
        val epoch: Long,
        val alignment: VideoAlignmentState,
    ) : VideoCompanionEvent

    data class Failed(
        val trackId: String,
        val epoch: Long,
        val reason: VideoFallbackReason,
    ) : VideoCompanionEvent
}

/**
 * Side-effect port invoked by [MediaVersionSwitchCoordinator] when running in
 * two-plane companion video mode (audio plane untouched).
 */
interface VideoCompanionController {
    val events: SharedFlow<VideoCompanionEvent>?
        get() = null

    fun startVideo(
        epoch: Long,
        trackId: String,
        assetId: String,
    )

    fun stopVideo(epoch: Long)

    fun suspendVideo(epoch: Long) = Unit
}