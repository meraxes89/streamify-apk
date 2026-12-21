package com.maxrave.domain.mediaservice.version

import com.maxrave.common.CanonicalTrackKey
import com.maxrave.common.MediaVersion
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/** Effective playback presentation mode for a single queue item. */
enum class MediaVersionMode {
    AUDIO,
    VIDEO,
}

/** Lifecycle phase for an epoch-fenced audio↔video swap. */
enum class SwitchPhase {
    IDLE,
    RESOLVING_STREAM,
    SWAPPING_PLAYER,
    WAITING_FIRST_FRAME,
    FAILED,
}

/** Ephemeral per-track override that never mutates the global DataStore preference. */
data class TrackMediaModeOverride(
    val queueItemId: String,
    val mode: MediaVersionMode,
)

/** Live hardware snapshot sampled at the exact atomic commit instant (never at tap time). */
data class LivePlaybackSnapshot(
    val positionMs: Long,
    val playWhenReady: Boolean,
)

/** Telemetry hooks for Day-2 forensics (ADR-040). */
interface MediaVersionSwitchTelemetry {
    fun onCommitGapMs(
        queueItemId: String,
        durationMs: Long,
    ) = Unit

    fun onFirstFrameTimeout(
        queueItemId: String,
        switchEpoch: Long,
    ) = Unit

    fun onStaleDrop(
        queueItemId: String,
        expectedEpoch: Long,
        currentEpoch: Long,
    ) = Unit

    companion object NoOp : MediaVersionSwitchTelemetry
}

/** Explicit reason when video playback falls back to audio-only. */
enum class VideoFallbackReason {
    VIDEO_UNAVAILABLE,
    STREAM_ERROR,
    LEASE_REJECTED,
    FIRST_FRAME_TIMEOUT,
}

/** Single-source surface state machine driving TextureView mount, shutter, and scrubber pulse. */
sealed interface VideoSurfaceState {
    data object AudioOnly : VideoSurfaceState

    data class PreparingVideo(
        val key: CanonicalTrackKey,
        val showShutter: Boolean = true,
    ) : VideoSurfaceState

    data class VideoRendering(
        val key: CanonicalTrackKey,
        val alignment: VideoAlignmentState = VideoAlignmentState(),
    ) : VideoSurfaceState

    data class VideoFailedFallback(
        val key: CanonicalTrackKey,
        val reason: VideoFallbackReason,
    ) : VideoSurfaceState
}

/** Single-source UI state driving scrubber sheen, backdrop crossfade, and loading shutter. */
data class MediaVersionSwitchState(
    val queueItemId: String? = null,
    val switchEpoch: Long = 0L,
    val targetMode: MediaVersionMode = MediaVersionMode.AUDIO,
    val phase: SwitchPhase = SwitchPhase.IDLE,
    val videoFrameRendered: Boolean = false,
    val isVideoAvailableForCurrentTrack: Boolean = true,
    val failureReason: VideoFallbackReason? = null,
    val alignment: VideoAlignmentState = VideoAlignmentState(),
    /** True only while the user tapped "Sync Audio" to temporarily use YouTube audio for this video session. */
    val isAudioSyncOverrideActive: Boolean = false,
) {
    /** Drives `AppleMusicThinSlider(loading = ...)`. True from Frame 0 until ready + first frame. */
    val isScrubberLoading: Boolean
        get() =
            phase == SwitchPhase.RESOLVING_STREAM ||
                phase == SwitchPhase.SWAPPING_PLAYER ||
                (phase == SwitchPhase.WAITING_FIRST_FRAME && !videoFrameRendered)

    /** Drives `VideoLoadingBackdrop` shutter inside the inline video frame. */
    val showVideoLoadingShutter: Boolean
        get() =
            targetMode == MediaVersionMode.VIDEO &&
                (
                    phase == SwitchPhase.RESOLVING_STREAM ||
                        phase == SwitchPhase.SWAPPING_PLAYER ||
                        (phase == SwitchPhase.WAITING_FIRST_FRAME && !videoFrameRendered)
                )

    /** Unified surface state derived from the single coordinator state. */
    val videoSurfaceState: VideoSurfaceState
        get() {
            val id = queueItemId ?: return VideoSurfaceState.AudioOnly
            val version =
                if (targetMode == MediaVersionMode.VIDEO) MediaVersion.AUDIO_VIDEO else MediaVersion.AUDIO_ONLY
            val key = CanonicalTrackKey(trackId = id, version = version, switchGeneration = switchEpoch)
            return when {
                phase == SwitchPhase.FAILED && failureReason != null -> {
                    VideoSurfaceState.VideoFailedFallback(key = key, reason = failureReason)
                }

                targetMode == MediaVersionMode.VIDEO && showVideoLoadingShutter -> {
                    VideoSurfaceState.PreparingVideo(key = key, showShutter = true)
                }

                targetMode == MediaVersionMode.VIDEO -> {
                    VideoSurfaceState.VideoRendering(key = key, alignment = alignment)
                }

                else -> {
                    VideoSurfaceState.AudioOnly
                }
            }
        }
}

/** Resolves effective mode for [queueItemId] without mutating global watch-video preference. */
fun resolveEffectiveMediaMode(
    queueItemId: String?,
    globalWatchVideo: Boolean,
    override: TrackMediaModeOverride?,
): MediaVersionMode {
    if (queueItemId != null && override?.queueItemId == queueItemId) {
        return override.mode
    }
    return if (globalWatchVideo) MediaVersionMode.VIDEO else MediaVersionMode.AUDIO
}

/**
 * Epoch-fenced coordinator for per-track audio↔video swaps (ADR-040).
 *
 * - Never writes the global `watchVideoInsteadOfPlayingAudio` setting.
 * - Samples live playback position right at commit time (eliminates resolution-RTT rewind).
 * - Dispatches every commit through [PlaybackCommandArbiter] under `CommandSource.UI`.
 * - Drops stale resolutions whenever the user skips or starts a newer switch.
 * - Lifts the video shutter on [onVideoFirstFrameRendered] or after [firstFrameWatchdogMs].
 */
class MediaVersionSwitchCoordinator(
    private val scope: CoroutineScope,
    private val arbiter: PlaybackCommandArbiter,
    private val resolveMediaItem: suspend (queueItemId: String, targetMode: MediaVersionMode) -> GenericMediaItem?,
    private val sampleLivePlayback: () -> LivePlaybackSnapshot,
    private val commitSwap: (PlaybackCommand.SwapMediaVersion) -> Unit,
    private val onToast: (String) -> Unit = {},
    private val telemetry: MediaVersionSwitchTelemetry = MediaVersionSwitchTelemetry.NoOp,
    private val resolveDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val firstFrameWatchdogMs: Long = FIRST_FRAME_WATCHDOG_MS,
    private val bufferingGraceExtensionMs: Long = BUFFERING_FIRST_FRAME_GRACE_MS,
    private val resolveTimeoutMs: Long = RESOLVE_TIMEOUT_MS,
    private val monotonicMillis: () -> Long = defaultMonotonicClock(),
    private val companionController: VideoCompanionController? = null,
    private val onAudioSyncOverrideChanged: (queueItemId: String, useYouTubeAudio: Boolean) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow(MediaVersionSwitchState())
    val state: StateFlow<MediaVersionSwitchState> = _state.asStateFlow()

    private val _override = MutableStateFlow<TrackMediaModeOverride?>(null)
    val override: StateFlow<TrackMediaModeOverride?> = _override.asStateFlow()

    private var switchEpoch: Long = 0L
    private var currentQueueItemId: String? = null
    private var audioSyncOverrideTrackId: String? = null
    private var resolveJob: Job? = null
    private var watchdogJob: Job? = null
    private var graceExtensionGranted: Boolean = false
    private var commitStartedMonoMs: Long? = null

    /** Updates active track identity and auto-clears any previous track's ephemeral override. */
    fun onQueueItemChanged(
        newQueueItemId: String?,
        globalWatchVideo: Boolean = false,
        isVideoAvailable: Boolean = true,
    ) {
        if (newQueueItemId == currentQueueItemId) return
        clearAudioSyncOverride()
        currentQueueItemId = newQueueItemId
        switchEpoch++
        resolveJob?.cancel()
        resolveJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        graceExtensionGranted = false
        commitStartedMonoMs = null
        companionController?.stopVideo(switchEpoch)
        if (_override.value?.queueItemId != newQueueItemId) {
            _override.value = null
        }
        val mode = resolveEffectiveMediaMode(newQueueItemId, globalWatchVideo, _override.value)
        _state.value =
            MediaVersionSwitchState(
                queueItemId = newQueueItemId,
                switchEpoch = switchEpoch,
                targetMode = mode,
                phase = SwitchPhase.IDLE,
                videoFrameRendered = false,
                isVideoAvailableForCurrentTrack = isVideoAvailable,
            )
    }

    /** Convenience toggle for the 3-dots menu row. */
    fun toggleForCurrentTrack(globalWatchVideo: Boolean) {
        val queueItemId = currentQueueItemId ?: return
        val currentMode = resolveEffectiveMediaMode(queueItemId, globalWatchVideo, _override.value)
        val requested = if (currentMode == MediaVersionMode.VIDEO) MediaVersionMode.AUDIO else MediaVersionMode.VIDEO
        if (requested == MediaVersionMode.VIDEO && !_state.value.isVideoAvailableForCurrentTrack) {
            return
        }
        switchTo(queueItemId = queueItemId, requestedMode = requested, globalWatchVideo = globalWatchVideo)
    }

    /** Starts an epoch-fenced audio↔video swap for [queueItemId]. */
    fun switchTo(
        queueItemId: String,
        requestedMode: MediaVersionMode,
        globalWatchVideo: Boolean = false,
    ) {
        if (currentQueueItemId != queueItemId) {
            currentQueueItemId = queueItemId
            if (_override.value?.queueItemId != queueItemId) {
                _override.value = null
            }
        }
        val previousMode = resolveEffectiveMediaMode(queueItemId, globalWatchVideo, _override.value)
        val epoch = ++switchEpoch
        resolveJob?.cancel()
        watchdogJob?.cancel()
        watchdogJob = null
        graceExtensionGranted = false
        commitStartedMonoMs = null

        val companion = companionController
        if (companion != null) {
            _override.value = TrackMediaModeOverride(queueItemId = queueItemId, mode = requestedMode)
            if (requestedMode == MediaVersionMode.VIDEO) {
                commitStartedMonoMs = monotonicMillis()
                // Sovereign audio invariant: never tear down or rebuild the audio player on video
                // toggle (nor on failure rollback). Audio stays read-only until the user explicitly
                // requests an audio-sync override via requestSyncAudioOverride().
                _state.value =
                    MediaVersionSwitchState(
                        queueItemId = queueItemId,
                        switchEpoch = epoch,
                        targetMode = MediaVersionMode.VIDEO,
                        phase = SwitchPhase.WAITING_FIRST_FRAME,
                        videoFrameRendered = false,
                        isVideoAvailableForCurrentTrack = _state.value.isVideoAvailableForCurrentTrack,
                        isAudioSyncOverrideActive = audioSyncOverrideTrackId == queueItemId,
                    )
                companion.startVideo(epoch = epoch, trackId = queueItemId, assetId = queueItemId)
                // Phase 1 budget: extraction + hedged VISIONOS lane gets resolveTimeoutMs,
                // never the shorter first-frame render watchdog.
                startFirstFrameWatchdog(queueItemId = queueItemId, epoch = epoch, timeoutMs = resolveTimeoutMs)
            } else {
                clearAudioSyncOverride()
                companion.stopVideo(epoch = epoch)
                _state.value =
                    MediaVersionSwitchState(
                        queueItemId = queueItemId,
                        switchEpoch = epoch,
                        targetMode = MediaVersionMode.AUDIO,
                        phase = SwitchPhase.IDLE,
                        videoFrameRendered = false,
                        isVideoAvailableForCurrentTrack = _state.value.isVideoAvailableForCurrentTrack,
                    )
            }
            return
        }

        _state.value =
            MediaVersionSwitchState(
                queueItemId = queueItemId,
                switchEpoch = epoch,
                targetMode = requestedMode,
                phase = SwitchPhase.RESOLVING_STREAM,
                videoFrameRendered = false,
                isVideoAvailableForCurrentTrack = _state.value.isVideoAvailableForCurrentTrack,
            )

        resolveJob =
            scope.launch {
                val resolved =
                    try {
                        withContext(resolveDispatcher) {
                            resolveMediaItem(queueItemId, requestedMode)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }

                if (epoch != switchEpoch || currentQueueItemId != queueItemId) {
                    telemetry.onStaleDrop(
                        queueItemId = queueItemId,
                        expectedEpoch = epoch,
                        currentEpoch = switchEpoch,
                    )
                    return@launch
                }

                if (resolved == null) {
                    onToast(
                        if (requestedMode == MediaVersionMode.VIDEO) {
                            "Video unavailable for this track"
                        } else {
                            "Audio version unavailable for this track"
                        },
                    )
                    _state.value =
                        _state.value.copy(
                            targetMode = previousMode,
                            phase = SwitchPhase.IDLE,
                            videoFrameRendered = false,
                        )
                    return@launch
                }

                _state.value = _state.value.copy(phase = SwitchPhase.SWAPPING_PLAYER)

                // Sample live playback position right at the commit instant — never at tap time.
                val live = sampleLivePlayback()
                val command =
                    PlaybackCommand.SwapMediaVersion(
                        queueItemId = queueItemId,
                        mediaItem = resolved,
                        startPositionMs = live.positionMs.coerceAtLeast(0L),
                        playWhenReady = live.playWhenReady,
                        targetMode = requestedMode,
                    )

                commitStartedMonoMs = monotonicMillis()
                val result =
                    arbiter.dispatch(
                        CommandEnvelope(
                            source = CommandSource.UI,
                            command = command,
                        ),
                    ) {
                        commitSwap(command)
                    }

                when (result) {
                    is CommandResult.Rejected -> {
                        commitStartedMonoMs = null
                        _state.value =
                            _state.value.copy(
                                targetMode = previousMode,
                                phase = SwitchPhase.IDLE,
                                videoFrameRendered = false,
                            )
                    }

                    is CommandResult.Accepted -> {
                        _override.value = TrackMediaModeOverride(queueItemId = queueItemId, mode = requestedMode)
                        if (requestedMode == MediaVersionMode.VIDEO) {
                            _state.value =
                                _state.value.copy(
                                    targetMode = MediaVersionMode.VIDEO,
                                    phase = SwitchPhase.WAITING_FIRST_FRAME,
                                    videoFrameRendered = false,
                                )
                            startFirstFrameWatchdog(queueItemId = queueItemId, epoch = epoch)
                        } else {
                            commitStartedMonoMs?.let { started ->
                                telemetry.onCommitGapMs(queueItemId, (monotonicMillis() - started).coerceAtLeast(0L))
                            }
                            commitStartedMonoMs = null
                            _state.value =
                                _state.value.copy(
                                    targetMode = MediaVersionMode.AUDIO,
                                    phase = SwitchPhase.IDLE,
                                    videoFrameRendered = false,
                                )
                        }
                    }
                }
            }
    }

    /** Lifts the loading shutter once the video surface renders its first frame for the active generation. */
    fun onVideoFirstFrameRendered(
        queueItemId: String,
        switchGeneration: Long? = null,
    ) {
        val current = _state.value
        if (current.queueItemId != queueItemId) return
        if (switchGeneration != null && switchGeneration != current.switchEpoch) return
        if (current.phase != SwitchPhase.WAITING_FIRST_FRAME) return
        watchdogJob?.cancel()
        watchdogJob = null
        commitStartedMonoMs?.let { started ->
            telemetry.onCommitGapMs(queueItemId, (monotonicMillis() - started).coerceAtLeast(0L))
        }
        commitStartedMonoMs = null
        _state.value = current.copy(phase = SwitchPhase.IDLE, videoFrameRendered = true, failureReason = null)
    }

    /** Updates alignment metadata for the active video generation without touching audio. */
    fun onAlignmentChanged(
        queueItemId: String,
        alignment: VideoAlignmentState,
        switchGeneration: Long? = null,
    ) {
        val current = _state.value
        if (current.queueItemId != queueItemId) return
        if (switchGeneration != null && switchGeneration != current.switchEpoch) return
        _state.value = current.copy(alignment = alignment)
    }

    /**
     * Temporarily switches the active track's audio stream to the matching YouTube video master
     * strictly for this video session. Automatically reverts to Hi-Fi on track change or video off.
     */
    fun requestSyncAudioOverride(queueItemId: String) {
        val current = _state.value
        if (current.queueItemId != queueItemId || current.targetMode != MediaVersionMode.VIDEO) return
        if (audioSyncOverrideTrackId == queueItemId) return
        audioSyncOverrideTrackId = queueItemId
        _state.value = current.copy(isAudioSyncOverrideActive = true)
        onAudioSyncOverrideChanged(queueItemId, true)
    }

    private fun clearAudioSyncOverride() {
        val previous = audioSyncOverrideTrackId ?: return
        audioSyncOverrideTrackId = null
        onAudioSyncOverrideChanged(previous, false)
    }

    /** Transitions the active track to [VideoSurfaceState.VideoFailedFallback] after a video-leg error. */
    fun onVideoStreamFailed(
        queueItemId: String,
        reason: VideoFallbackReason = VideoFallbackReason.STREAM_ERROR,
        switchGeneration: Long? = null,
    ) {
        val current = _state.value
        if (current.queueItemId != queueItemId) return
        if (switchGeneration != null && switchGeneration != current.switchEpoch) return
        watchdogJob?.cancel()
        watchdogJob = null
        commitStartedMonoMs = null
        clearAudioSyncOverride()
        companionController?.stopVideo(current.switchEpoch)
        _override.value = TrackMediaModeOverride(queueItemId = queueItemId, mode = MediaVersionMode.AUDIO)
        _state.value =
            current.copy(
                targetMode = MediaVersionMode.AUDIO,
                phase = SwitchPhase.FAILED,
                videoFrameRendered = false,
                failureReason = reason,
                isAudioSyncOverrideActive = false,
            )
    }

    /**
     * Extends the first-frame watchdog once when bytes actually start arriving so cold
     * `MediaCodec` startup or a large first GOP never gets killed mid-download.
     */
    fun onTransferProgress(
        queueItemId: String,
        bytesTransferred: Long,
        switchGeneration: Long? = null,
    ) {
        if (bytesTransferred <= 0L || graceExtensionGranted) return
        val current = _state.value
        if (current.queueItemId != queueItemId) return
        if (switchGeneration != null && switchGeneration != current.switchEpoch) return
        if (current.phase != SwitchPhase.WAITING_FIRST_FRAME) return
        graceExtensionGranted = true
        startFirstFrameWatchdog(
            queueItemId = queueItemId,
            epoch = current.switchEpoch,
            timeoutMs = firstFrameWatchdogMs + bufferingGraceExtensionMs,
        )
    }

    /**
     * Resets the buffering watchdog when `VideoCompanionEngine` rotates past a fast-failed
     * HTTP 403/404/410 client without dropping the UI back to `AUDIO`.
     */
    fun onClientRejected(
        queueItemId: String,
        httpStatus: Int,
        clientProfile: String?,
        switchGeneration: Long? = null,
    ) {
        val current = _state.value
        if (current.queueItemId != queueItemId) return
        if (switchGeneration != null && switchGeneration != current.switchEpoch) return
        if (current.phase != SwitchPhase.WAITING_FIRST_FRAME) return
        graceExtensionGranted = false
        startFirstFrameWatchdog(queueItemId = queueItemId, epoch = current.switchEpoch, timeoutMs = resolveTimeoutMs)
    }

    private fun startFirstFrameWatchdog(
        queueItemId: String,
        epoch: Long,
        timeoutMs: Long = firstFrameWatchdogMs,
    ) {
        watchdogJob?.cancel()
        watchdogJob =
            scope.launch {
                delay(timeoutMs)
                if (epoch != switchEpoch || currentQueueItemId != queueItemId) return@launch
                if (_state.value.phase != SwitchPhase.WAITING_FIRST_FRAME) return@launch
                telemetry.onFirstFrameTimeout(queueItemId = queueItemId, switchEpoch = epoch)
                commitStartedMonoMs = null
                val companion = companionController
                if (companion != null) {
                    clearAudioSyncOverride()
                    companion.stopVideo(epoch)
                    _override.value = TrackMediaModeOverride(queueItemId = queueItemId, mode = MediaVersionMode.AUDIO)
                    _state.value =
                        _state.value.copy(
                            targetMode = MediaVersionMode.AUDIO,
                            phase = SwitchPhase.FAILED,
                            videoFrameRendered = false,
                            failureReason = VideoFallbackReason.FIRST_FRAME_TIMEOUT,
                            isAudioSyncOverrideActive = false,
                        )
                } else {
                    _state.value = _state.value.copy(phase = SwitchPhase.IDLE, videoFrameRendered = true)
                }
            }
    }

    companion object {
        const val RESOLVE_TIMEOUT_MS = 12_000L
        const val FIRST_FRAME_WATCHDOG_MS = 5_000L
        const val BUFFERING_FIRST_FRAME_GRACE_MS = 4_000L

        private fun defaultMonotonicClock(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            return { mark.elapsedNow().inWholeMilliseconds }
        }
    }
}