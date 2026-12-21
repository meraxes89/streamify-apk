package com.maxrave.domain.mediaservice.version

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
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

/** Provenance & alignment policy between the sovereign audio master and companion video. */
enum class VideoAlignmentMode {
    /** Main audio and companion video share the identical YouTube videoId (100% BitChord parity). */
    LOCKED_SAME_MASTER,

    /** Cross-source audio (e.g. JioSaavn/Tidal Hi-Fi) + YouTube video with `|Δduration| <= 3_000 ms`. */
    CROSS_SOURCE_ALIGNED,

    /** Cross-source audio (or ATV) + YouTube OMV with `|Δduration| > 3_000 ms` (or early end). */
    CROSS_SOURCE_DIVERGENT,
}

/** Alignment metadata exposed to UI so Hi-Fi audio stays sovereign and honest. */
data class VideoAlignmentState(
    val kind: VideoAlignmentKind = VideoAlignmentKind.UNKNOWN,
    val mode: VideoAlignmentMode = VideoAlignmentMode.LOCKED_SAME_MASTER,
    val isSameMaster: Boolean = true,
    val durationDeltaMs: Long = 0L,
    val timelineOffsetMs: Long = 0L,
    val endedEarly: Boolean = false,
)

/** Pure classifier comparing audio master provenance and durations without touching ExoPlayer. */
fun classifyVideoAlignment(
    audioDurationMs: Long?,
    videoDurationMs: Long?,
    thresholdMs: Long = DEFAULT_LOCKSTEP_THRESHOLD_MS,
    timelineOffsetMs: Long = 0L,
    endedEarly: Boolean = false,
    isSameMaster: Boolean = true,
): VideoAlignmentState {
    if (audioDurationMs == null || videoDurationMs == null || audioDurationMs <= 0L || videoDurationMs <= 0L) {
        val mode =
            if (isSameMaster) {
                VideoAlignmentMode.LOCKED_SAME_MASTER
            } else {
                VideoAlignmentMode.CROSS_SOURCE_ALIGNED
            }
        return VideoAlignmentState(
            kind = VideoAlignmentKind.UNKNOWN,
            mode = mode,
            isSameMaster = isSameMaster,
            durationDeltaMs = 0L,
            timelineOffsetMs = timelineOffsetMs,
            endedEarly = endedEarly,
        )
    }
    val deltaMs = videoDurationMs - audioDurationMs
    val withinThreshold = !endedEarly && abs(deltaMs) <= thresholdMs
    val kind =
        if (withinThreshold) {
            VideoAlignmentKind.LOCKSTEP_MATCH
        } else {
            VideoAlignmentKind.DIVERGENT_MASTER
        }
    val mode =
        when {
            isSameMaster -> VideoAlignmentMode.LOCKED_SAME_MASTER
            withinThreshold -> VideoAlignmentMode.CROSS_SOURCE_ALIGNED
            else -> VideoAlignmentMode.CROSS_SOURCE_DIVERGENT
        }
    return VideoAlignmentState(
        kind = kind,
        mode = mode,
        isSameMaster = isSameMaster,
        durationDeltaMs = deltaMs,
        timelineOffsetMs = timelineOffsetMs,
        endedEarly = endedEarly,
    )
}

const val DEFAULT_LOCKSTEP_THRESHOLD_MS = 3_000L

/** Video target gate separating playable OMV/UGC assets from ATV tracks without a video counterpart. */
sealed interface VideoTarget {
    data class Playable(
        val videoId: String,
        val isCounterpartOmv: Boolean,
        val isDivergentMaster: Boolean,
    ) : VideoTarget

    data class Unavailable(
        val reason: String,
    ) : VideoTarget
}

/** Resolves whether a track should enter video extraction before hitting `SingleFlightVideoResolver`. */
fun classifyVideoTarget(
    videoId: String,
    videoType: String?,
    counterpartOmvId: String? = null,
): VideoTarget {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return VideoTarget.Unavailable("EMPTY_VIDEO_ID")
    val isAtv = videoType == "MUSIC_VIDEO_TYPE_ATV"
    if (!isAtv) {
        return VideoTarget.Playable(
            videoId = cleanId,
            isCounterpartOmv = false,
            isDivergentMaster = false,
        )
    }
    val counterpart = counterpartOmvId?.trim()?.takeIf { it.isNotEmpty() }
    return if (counterpart != null) {
        VideoTarget.Playable(
            videoId = counterpart,
            isCounterpartOmv = true,
            isDivergentMaster = counterpart != cleanId,
        )
    } else {
        VideoTarget.Unavailable("ATV_NO_OMV_COUNTERPART")
    }
}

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

    /** Fired when a client-bound URL fails with HTTP 403/404/410 so the coordinator resets its rotation budget. */
    data class ClientRejected(
        val trackId: String,
        val epoch: Long,
        val httpStatus: Int,
        val clientProfile: String?,
    ) : VideoCompanionEvent

    /** Fired when the companion player receives bytes or advances buffered position during startup. */
    data class TransferProgress(
        val trackId: String,
        val epoch: Long,
        val bytesTransferred: Long,
    ) : VideoCompanionEvent

    data class Failed(
        val trackId: String,
        val epoch: Long,
        val reason: VideoFallbackReason,
    ) : VideoCompanionEvent
}

/** Structured one-line diagnostic emitted on companion video switch completion or failure. */
data class VideoSwitchDiagnostic(
    val trackId: String,
    val epoch: Long,
    val clientProfile: String?,
    val httpStatus: Int? = null,
    val bytesTransferred: Long = 0L,
    val surfaceAttached: Boolean = false,
    val resolveMs: Long? = null,
    val firstFrameMs: Long? = null,
)

/** Video codec family extracted from an InnerTube format's MIME/codecs string. */
enum class VideoCodec {
    H264,
    VP9,
    AV1,
    UNKNOWN,
}

/** One selectable video stream rendition inside a [ResolvedVideoManifest]. */
data class VideoVariant(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val codecFamily: VideoCodec,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
)

/**
 * Full extracted video manifest cached once per `assetId` so quality switches
 * and expiry checks incur zero extra network probes.
 *
 * [clientProfile] and [requestHeaders] are mandatory (no defaults) so extraction
 * identity and HTTP chunk transport stay atomically coupled at compile time.
 */
data class ResolvedVideoManifest(
    val assetId: String,
    val variants: List<VideoVariant>,
    val durationMs: Long?,
    val clientProfile: String,
    val expiresAtEpochSec: Long,
    val requestHeaders: Map<String, String>,
    val maxRangeBytes: Long = DEFAULT_RANGE_BYTES,
) {
    init {
        require(clientProfile.isNotBlank()) {
            "clientProfile must be bound to the resolving InnerTube client"
        }
        require(requestHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            "requestHeaders must explicitly carry the resolving client's User-Agent"
        }
    }

    companion object {
        const val DEFAULT_RANGE_BYTES = 1024L * 1024L
        const val NARROW_RANGE_BYTES = 512L * 1024L
    }
}

/** Failure classification driving deterministic client rotation in `SingleFlightVideoResolver`. */
enum class VideoResolveFailureKind {
    REFUSED_OR_403,
    AGE_RESTRICTED,
    TRANSIENT_NETWORK,
    NO_VIDEO_STREAM,
}

/** Typed failure thrown by manifest fetchers so the resolver applies the right escalation rule. */
class VideoResolveException(
    val kind: VideoResolveFailureKind,
    override val message: String,
    val clientProfile: String? = null,
    override val cause: Throwable? = null,
) : Exception(message, cause)

/** Maps an InnerTube `mimeType` string (e.g. `video/mp4; codecs="avc1.640028"`) to [VideoCodec]. */
fun classifyVideoCodec(rawMimeType: String?): VideoCodec {
    val normalized = rawMimeType?.lowercase().orEmpty()
    return when {
        "av01" in normalized || "av1" in normalized -> VideoCodec.AV1
        "vp09" in normalized || "vp9" in normalized -> VideoCodec.VP9
        "avc1" in normalized || "h264" in normalized -> VideoCodec.H264
        else -> VideoCodec.UNKNOWN
    }
}

/** Strips codec parameters from a MIME type so ExoPlayer receives the container MIME directly. */
fun normalizeVideoContainerMimeType(rawMimeType: String?): String =
    when (val base = rawMimeType?.substringBefore(';')?.trim()?.lowercase()) {
        "video/mp4", "video/webm" -> base
        else -> if (!base.isNullOrEmpty()) base else "video/mp4"
    }

private val EXPIRE_QUERY_REGEX = Regex("""[?&]expire=(\d+)""")

/** Parses the Unix `expire=` query param from a googlevideo URL, falling back to [fallbackEpochSec]. */
fun parseExpiresAtEpochSec(
    url: String?,
    fallbackEpochSec: Long,
): Long {
    if (url.isNullOrEmpty()) return fallbackEpochSec
    val match = EXPIRE_QUERY_REGEX.find(url) ?: return fallbackEpochSec
    return match.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: fallbackEpochSec
}

/**
 * Side-effect port invoked by [MediaVersionSwitchCoordinator] when running in
 * two-plane companion video mode (audio plane untouched).
 */
interface VideoCompanionController {
    val events: SharedFlow<VideoCompanionEvent>?
        get() = null

    val qualityState: StateFlow<VideoQualityState>?
        get() = null

    fun startVideo(
        epoch: Long,
        trackId: String,
        assetId: String,
    )

    fun stopVideo(epoch: Long)

    fun suspendVideo(epoch: Long) = Unit

    fun setQuality(preference: VideoQualityPreference) = Unit
}