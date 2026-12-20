package com.maxrave.media3.video

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.maxrave.common.StreamLeg
import com.maxrave.domain.mediaservice.version.AudioClockEvent
import com.maxrave.domain.mediaservice.version.AudioMasterClock
import com.maxrave.domain.mediaservice.version.DiscontinuityReason
import com.maxrave.domain.mediaservice.version.VideoAlignmentState
import com.maxrave.domain.mediaservice.version.VideoCompanionController
import com.maxrave.domain.mediaservice.version.VideoCompanionEvent
import com.maxrave.domain.mediaservice.version.VideoFallbackReason
import com.maxrave.domain.mediaservice.version.classifyVideoAlignment
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Ephemeral, silent companion video engine implementing [VideoCompanionController].
 *
 * - Never touches the main audio ExoPlayer, AudioSessionId, DSP/EQ, or `swapDelegate()`.
 * - Lazily allocates a silent ExoPlayer (no audio renderers, audio track disabled,
 *   no audio focus, no wake lock, capped video buffer) only while video mode is active.
 * - Resolves URLs through [SingleFlightVideoResolver], sets `startPositionMs` BEFORE
 *   `prepare()`, retries at most once on 403/410, and follows [AudioMasterClock] via
 *   [DriftController] with asymmetric buffering (video never pauses or stalls audio).
 */
@UnstableApi
class VideoCompanionEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val audioMasterClock: AudioMasterClock,
    private val resolver: SingleFlightVideoResolver,
    private val callbacks: Callbacks = Callbacks(),
    private val qualityCapProvider: () -> VideoQualityCap = { VideoQualityCap.AUTO },
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val isBlockedByPlatform: (trackId: String) -> Boolean = { false },
) : VideoCompanionController {
    /** Events pushed back to `MediaVersionSwitchCoordinator` (always fenced by `epoch`). */
    class Callbacks(
        val onFirstFrame: (trackId: String, epoch: Long) -> Unit = { _, _ -> },
        val onAlignmentChanged: (trackId: String, epoch: Long, alignment: VideoAlignmentState) -> Unit = { _, _, _ -> },
        val onFailed: (trackId: String, epoch: Long, reason: VideoFallbackReason) -> Unit = { _, _, _ -> },
    )

    private val _events = MutableSharedFlow<VideoCompanionEvent>(extraBufferCapacity = 32)
    override val events: SharedFlow<VideoCompanionEvent> = _events.asSharedFlow()

    private val _activePlayer = MutableStateFlow<Player?>(null)

    /** Observable silent player bound to `SurfaceRegistry` by the host UI layer. */
    val activePlayer: StateFlow<Player?> = _activePlayer.asStateFlow()

    private val driftController = DriftController()

    private var exoPlayer: ExoPlayer? = null
    private var activeEpoch = 0L
    private var activeTrackId: String? = null
    private var activeAssetId: String? = null
    private var activeKey: VideoStreamCacheKey? = null
    private var activeVideoDurationMs: Long? = null
    private var switchStartedAtElapsedMs = 0L
    private var retried403 = false
    private var pendingCatchUp = false
    private var endedEarlyReported = false

    private var prepareJob: Job? = null
    private var driftJob: Job? = null
    private var eventsJob: Job? = null
    private var suspendReleaseJob: Job? = null

    private val diagnostics =
        VideoDiagnosticsListener(
            epochProvider = { activeEpoch },
            trackIdProvider = { activeTrackId },
            assetIdProvider = { activeAssetId },
            switchStartedAtElapsedMsProvider = { switchStartedAtElapsedMs },
            onFirstFrameCallback = { epoch, _ ->
                val trackId = activeTrackId
                if (trackId != null && epoch == activeEpoch) {
                    _events.tryEmit(VideoCompanionEvent.FirstFrame(trackId = trackId, epoch = epoch))
                    callbacks.onFirstFrame(trackId, epoch)
                }
            },
            elapsedRealtimeMs = elapsedRealtimeMs,
        )

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val player = exoPlayer ?: return
                val trackId = activeTrackId ?: return
                val epoch = activeEpoch
                val clock = audioMasterClock.snapshot() ?: return

                when (playbackState) {
                    Player.STATE_READY -> {
                        val mediaDuration = player.duration.takeIf { it > 0L }
                        if (mediaDuration != null && activeVideoDurationMs == null) {
                            activeVideoDurationMs = mediaDuration
                            val alignment = classifyVideoAlignment(clock.durationMs, mediaDuration)
                            _events.tryEmit(VideoCompanionEvent.AlignmentChanged(trackId, epoch, alignment))
                            callbacks.onAlignmentChanged(trackId, epoch, alignment)
                        }
                        if (pendingCatchUp && clock.isPlaying && !clock.isBuffering) {
                            pendingCatchUp = false
                            snapToClock(player, clock, forceImmediate = true, bypassCooldown = true)
                        }
                    }

                    Player.STATE_BUFFERING -> {
                        if (clock.isPlaying && !clock.isBuffering) {
                            pendingCatchUp = true
                        }
                    }

                    Player.STATE_ENDED -> {
                        if (!endedEarlyReported && clock.isPlaying) {
                            endedEarlyReported = true
                            val alignment =
                                classifyVideoAlignment(
                                    audioDurationMs = clock.durationMs,
                                    videoDurationMs = activeVideoDurationMs ?: player.duration.takeIf { it > 0L },
                                    endedEarly = true,
                                )
                            _events.tryEmit(VideoCompanionEvent.AlignmentChanged(trackId, epoch, alignment))
                            callbacks.onAlignmentChanged(trackId, epoch, alignment)
                        }
                    }

                    Player.STATE_IDLE -> {
                        Unit
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val trackId = activeTrackId ?: return
                val epoch = activeEpoch
                val key = activeKey
                val httpCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                if ((httpCode == 403 || httpCode == 410) && !retried403 && key != null) {
                    retried403 = true
                    Logger.w(TAG, "epoch=$epoch track=$trackId http=$httpCode — invalidating cache and retrying once")
                    prepareJob?.cancel()
                    prepareJob =
                        scope.launch(Dispatchers.Main.immediate) {
                            resolver.invalidate(key)
                            if (epoch != activeEpoch) return@launch
                            prepareStream(epoch, trackId, key.assetId, key)
                        }
                    return
                }
                releaseInternal()
                _events.tryEmit(VideoCompanionEvent.Failed(trackId, epoch, VideoFallbackReason.STREAM_ERROR))
                callbacks.onFailed(trackId, epoch, VideoFallbackReason.STREAM_ERROR)
            }
        }

    override fun startVideo(
        epoch: Long,
        trackId: String,
        assetId: String,
    ) {
        suspendReleaseJob?.cancel()
        suspendReleaseJob = null
        if (isBlockedByPlatform(trackId)) {
            Logger.i(TAG, "epoch=$epoch track=$trackId skipped (live or cast active)")
            stopVideo(epoch)
            _events.tryEmit(VideoCompanionEvent.Failed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE))
            callbacks.onFailed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE)
            return
        }
        activeEpoch = epoch
        activeTrackId = trackId
        activeAssetId = assetId
        activeVideoDurationMs = null
        switchStartedAtElapsedMs = elapsedRealtimeMs()
        retried403 = false
        pendingCatchUp = false
        endedEarlyReported = false
        driftController.reset()

        val key = VideoStreamCacheKey(assetId = assetId, leg = StreamLeg.VIDEO, qualityCap = qualityCapProvider())
        activeKey = key

        prepareJob?.cancel()
        prepareJob =
            scope.launch(Dispatchers.Main.immediate) {
                prepareStream(epoch, trackId, assetId, key)
            }
        ensureEventsCollector()
        ensureDriftLoop()
    }

    override fun stopVideo(epoch: Long) {
        if (epoch < activeEpoch) return
        activeEpoch = epoch
        suspendReleaseJob?.cancel()
        suspendReleaseJob = null
        releaseInternal()
    }

    override fun suspendVideo(epoch: Long) {
        if (epoch < activeEpoch) return
        suspendReleaseJob?.cancel()
        suspendReleaseJob =
            scope.launch(Dispatchers.Main.immediate) {
                delay(BACKGROUND_RELEASE_GRACE_MS)
                if (epoch == activeEpoch) {
                    releaseInternal()
                }
            }
    }

    private suspend fun prepareStream(
        epoch: Long,
        trackId: String,
        assetId: String,
        key: VideoStreamCacheKey,
    ) {
        val result =
            try {
                resolver.resolve(key)
            } catch (e: CancellationException) {
                throw e
            }
        if (epoch != activeEpoch || activeTrackId != trackId) return

        val resolved = result.getOrNull()
        if (resolved == null) {
            Logger.w(TAG, "epoch=$epoch track=$trackId asset=$assetId resolve returned null/error=${result.exceptionOrNull()?.message}")
            releaseInternal()
            _events.tryEmit(VideoCompanionEvent.Failed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE))
            callbacks.onFailed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE)
            return
        }

        val clock = audioMasterClock.snapshot() ?: return
        activeVideoDurationMs = resolved.durationMs
        val alignment = classifyVideoAlignment(audioDurationMs = clock.durationMs, videoDurationMs = resolved.durationMs)
        _events.tryEmit(VideoCompanionEvent.AlignmentChanged(trackId, epoch, alignment))
        callbacks.onAlignmentChanged(trackId, epoch, alignment)

        val player = ensurePlayer()
        val rawStartMs = clock.extrapolatedPositionMs(elapsedRealtimeMs())
        val startPosMs = clampToDuration(rawStartMs, resolved.durationMs)
        val item =
            MediaItem
                .Builder()
                .setMediaId(assetId)
                .setUri(resolved.url)
                .apply { resolved.mimeType?.let { setMimeType(it) } }
                .build()

        // Deterministic startup order: setMediaItem(item, startPosMs) ALWAYS before prepare().
        player.setMediaItem(item, startPosMs)
        player.playbackParameters = PlaybackParameters(clock.playbackSpeed)
        player.playWhenReady = clock.isPlaying && !clock.isBuffering
        player.prepare()
        Logger.i(
            TAG,
            "epoch=$epoch track=$trackId asset=$assetId PREPARING itag=${resolved.itag} startPos=$startPosMs playing=${player.playWhenReady}",
        )
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val loadControl =
            DefaultLoadControl
                .Builder()
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                ).build()
        val player =
            ExoPlayer
                .Builder(context, VideoOnlyRenderersFactory(context))
                .setLoadControl(loadControl)
                .setAudioAttributes(AudioAttributes.DEFAULT, false)
                .setHandleAudioBecomingNoisy(false)
                .setWakeMode(C.WAKE_MODE_NONE)
                .setLooper(Looper.getMainLooper())
                .build()
                .apply {
                    volume = 0f
                    setSeekParameters(SeekParameters.CLOSEST_SYNC)
                    trackSelectionParameters =
                        trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                    addListener(playerListener)
                    addAnalyticsListener(diagnostics)
                }
        exoPlayer = player
        _activePlayer.value = player
        _sharedActivePlayer.value = player
        return player
    }

    private fun ensureEventsCollector() {
        if (eventsJob?.isActive == true) return
        eventsJob =
            scope.launch(Dispatchers.Main.immediate) {
                audioMasterClock.events.collect { event ->
                    val player = exoPlayer ?: return@collect
                    when (event) {
                        is AudioClockEvent.PlaybackStateChanged -> {
                            val shouldPlay = event.isPlaying && !event.isBuffering
                            player.playWhenReady = shouldPlay
                            if (!shouldPlay) {
                                player.playbackParameters = PlaybackParameters(event.playbackSpeed)
                            }
                        }

                        is AudioClockEvent.PositionDiscontinuity -> {
                            val clock = audioMasterClock.snapshot() ?: return@collect
                            when (event.reason) {
                                DiscontinuityReason.USER_SEEK,
                                DiscontinuityReason.LOOP,
                                -> {
                                    endedEarlyReported = false
                                    snapToClock(player, clock, forceImmediate = true, bypassCooldown = true)
                                }

                                // Seamless JioSaavn hot-swap promotion must not trigger a needless seek.
                                DiscontinuityReason.HOT_SWAP_PROMOTION,
                                DiscontinuityReason.OTHER,
                                -> {
                                    snapToClock(player, clock, forceImmediate = false, bypassCooldown = false)
                                }
                            }
                        }

                        is AudioClockEvent.TrackChanged -> {
                            // Track transitions are governed by MediaVersionSwitchCoordinator's epoch fence.
                            Unit
                        }
                    }
                }
            }
    }

    private fun ensureDriftLoop() {
        if (driftJob?.isActive == true) return
        driftJob =
            scope.launch(Dispatchers.Main.immediate) {
                while (isActive) {
                    delay(DRIFT_TICK_INTERVAL_MS)
                    val player = exoPlayer ?: continue
                    val clock = audioMasterClock.snapshot() ?: continue
                    if (!clock.isPlaying || clock.isBuffering || player.playbackState != Player.STATE_READY) {
                        continue
                    }
                    snapToClock(player, clock, forceImmediate = false, bypassCooldown = false)
                }
            }
    }

    private fun snapToClock(
        player: ExoPlayer,
        clock: com.maxrave.domain.mediaservice.version.AudioClockSnapshot,
        forceImmediate: Boolean,
        bypassCooldown: Boolean,
    ) {
        val now = elapsedRealtimeMs()
        val targetMs = clock.extrapolatedPositionMs(now)
        val driftMs = player.currentPosition - targetMs
        when (
            val action =
                driftController.evaluate(
                    videoPositionMs = player.currentPosition,
                    targetPositionMs = targetMs,
                    baseSpeed = clock.playbackSpeed,
                    nowElapsedMs = now,
                    videoDurationMs = activeVideoDurationMs,
                    forceImmediateSnap = forceImmediate,
                    bypassCooldown = bypassCooldown,
                )
        ) {
            is DriftAction.Locked -> {
                if (player.playbackParameters.speed != action.speed) {
                    player.playbackParameters = PlaybackParameters(action.speed)
                }
            }

            is DriftAction.RateNudge -> {
                if (player.playbackParameters.speed != action.speed) {
                    player.playbackParameters = PlaybackParameters(action.speed)
                }
            }

            is DriftAction.HardSnap -> {
                diagnostics.logHardSnap(driftMs = driftMs, targetPositionMs = action.targetPositionMs)
                player.playbackParameters = PlaybackParameters(action.resetSpeed)
                player.seekTo(action.targetPositionMs)
            }
        }
    }

    private fun releaseInternal() {
        prepareJob?.cancel()
        prepareJob = null
        driftJob?.cancel()
        driftJob = null
        eventsJob?.cancel()
        eventsJob = null
        activeTrackId = null
        activeAssetId = null
        activeKey = null
        activeVideoDurationMs = null
        pendingCatchUp = false
        endedEarlyReported = false
        driftController.reset()
        exoPlayer?.let { player ->
            player.removeListener(playerListener)
            player.removeAnalyticsListener(diagnostics)
            player.clearVideoSurface()
            player.release()
        }
        exoPlayer = null
        _activePlayer.value = null
        _sharedActivePlayer.value = null
    }

    private fun clampToDuration(
        positionMs: Long,
        durationMs: Long?,
    ): Long {
        val nonNegative = positionMs.coerceAtLeast(0L)
        return if (durationMs != null && durationMs > 0L) {
            nonNegative.coerceAtMost((durationMs - 1L).coerceAtLeast(0L))
        } else {
            nonNegative
        }
    }

    init {
        _isEngineRegistered.value = true
    }

    companion object {
        private val _isEngineRegistered = MutableStateFlow(false)
        val isEngineRegistered: StateFlow<Boolean> = _isEngineRegistered.asStateFlow()

        private val _sharedActivePlayer = MutableStateFlow<Player?>(null)
        val sharedActivePlayer: StateFlow<Player?> = _sharedActivePlayer.asStateFlow()

        private const val TAG = "VideoCompanion"
        private const val MIN_BUFFER_MS = 10_000
        private const val MAX_BUFFER_MS = 25_000
        private const val BUFFER_FOR_PLAYBACK_MS = 1_000
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
        private const val DRIFT_TICK_INTERVAL_MS = 300L
        private const val BACKGROUND_RELEASE_GRACE_MS = 5_000L
    }
}