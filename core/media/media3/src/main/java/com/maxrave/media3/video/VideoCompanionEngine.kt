package com.maxrave.media3.video

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.maxrave.domain.mediaservice.version.AudioClockEvent
import com.maxrave.domain.mediaservice.version.AudioMasterClock
import com.maxrave.domain.mediaservice.version.DeviceVideoCapabilities
import com.maxrave.domain.mediaservice.version.DiscontinuityReason
import com.maxrave.domain.mediaservice.version.ResolvedVideoManifest
import com.maxrave.domain.mediaservice.version.VideoAlignmentState
import com.maxrave.domain.mediaservice.version.VideoCodec
import com.maxrave.domain.mediaservice.version.VideoCompanionController
import com.maxrave.domain.mediaservice.version.VideoCompanionEvent
import com.maxrave.domain.mediaservice.version.VideoFallbackReason
import com.maxrave.domain.mediaservice.version.VideoFormatSelector
import com.maxrave.domain.mediaservice.version.VideoQualityPreference
import com.maxrave.domain.mediaservice.version.VideoQualityState
import com.maxrave.domain.mediaservice.version.VideoSwitchDiagnostic
import com.maxrave.domain.mediaservice.version.VideoVariant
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
import okhttp3.OkHttpClient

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
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val isBlockedByPlatform: (trackId: String) -> Boolean = { false },
    private val okHttpClient: OkHttpClient,
    private val isMeteredProvider: () -> Boolean = { false },
    private val deviceCapabilitiesProvider: () -> DeviceVideoCapabilities = { DeviceVideoCapabilitiesScanner.get() },
    initialQualityPreference: VideoQualityPreference = VideoQualityPreference.Auto,
    private val onQualityPreferenceChanged: (VideoQualityPreference) -> Unit = {},
    private val isSameMasterProvider: (trackId: String, assetId: String) -> Boolean = { trackId, assetId -> trackId == assetId },
    private val onClientRejected: (assetId: String, clientProfile: String?) -> Unit = { _, _ -> },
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

    private val _videoSize = MutableStateFlow(VideoSize.UNKNOWN)

    /** Observable video geometry reported by the silent companion decoder. */
    val videoSize: StateFlow<VideoSize> = _videoSize.asStateFlow()

    private val _qualityState = MutableStateFlow(VideoQualityState(preference = initialQualityPreference))

    /** Unified quality ladder & active variant state consumed by the NowPlaying overlay picker. */
    override val qualityState: StateFlow<VideoQualityState> = _qualityState.asStateFlow()

    private val blacklistedVariants = HashSet<Pair<Int, VideoCodec>>()
    private var currentPreference: VideoQualityPreference = initialQualityPreference

    private val driftController = DriftController()

    private var exoPlayer: ExoPlayer? = null
    private var activeEpoch = 0L
    private var activeTrackId: String? = null
    private var activeAssetId: String? = null
    private var activeManifest: ResolvedVideoManifest? = null
    private var activeVariant: VideoVariant? = null
    private var activeVideoDurationMs: Long? = null
    private var switchStartedAtElapsedMs = 0L
    private var resolveCompletedAtElapsedMs: Long? = null
    private var activeBytesTransferred = 0L
    private var reportedTransferProgress = false
    private var seekStartedAtElapsedMs: Long? = null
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
                recordPendingSeekLanded()
                val trackId = activeTrackId
                if (trackId != null && epoch == activeEpoch) {
                    val now = elapsedRealtimeMs()
                    Logger.i(
                        TAG,
                        VideoSwitchDiagnostic(
                            trackId = trackId,
                            epoch = epoch,
                            clientProfile = activeManifest?.clientProfile,
                            bytesTransferred = activeBytesTransferred,
                            surfaceAttached = true,
                            resolveMs = resolveCompletedAtElapsedMs?.let { (it - switchStartedAtElapsedMs).coerceAtLeast(0L) },
                            firstFrameMs = (now - switchStartedAtElapsedMs).coerceAtLeast(0L),
                        ).toString(),
                    )
                    _events.tryEmit(VideoCompanionEvent.FirstFrame(trackId = trackId, epoch = epoch))
                    callbacks.onFirstFrame(trackId, epoch)
                }
            },
            elapsedRealtimeMs = elapsedRealtimeMs,
        )

    private val playerListener =
        object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (activeTrackId == null) return
                _videoSize.value = videoSize
                _sharedVideoSize.value = videoSize
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val player = exoPlayer ?: return
                val trackId = activeTrackId ?: return
                val epoch = activeEpoch
                val clock = audioMasterClock.snapshot() ?: return

                when (playbackState) {
                    Player.STATE_READY -> {
                        recordPendingSeekLanded()
                        val mediaDuration = player.duration.takeIf { it > 0L }
                        if (mediaDuration != null && activeVideoDurationMs == null) {
                            activeVideoDurationMs = mediaDuration
                            val sameMaster = activeAssetId?.let { isSameMasterProvider(clock.mediaId, it) } ?: true
                            val alignment =
                                classifyVideoAlignment(
                                    audioDurationMs = clock.durationMs,
                                    videoDurationMs = mediaDuration,
                                    isSameMaster = sameMaster,
                                )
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
                            val sameMaster = activeAssetId?.let { isSameMasterProvider(clock.mediaId, it) } ?: true
                            val alignment =
                                classifyVideoAlignment(
                                    audioDurationMs = clock.durationMs,
                                    videoDurationMs = activeVideoDurationMs ?: player.duration.takeIf { it > 0L },
                                    endedEarly = true,
                                    isSameMaster = sameMaster,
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
                val assetId = activeAssetId ?: return
                val epoch = activeEpoch
                val clientProfile = activeManifest?.clientProfile
                val httpCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                if (httpCode != null && CompanionVideoLoadErrorHandlingPolicy.isTerminalClientRejection(httpCode)) {
                    Logger.w(
                        TAG,
                        "epoch=$epoch track=$trackId http=$httpCode client=$clientProfile bytes=$activeBytesTransferred — rotating manifest client",
                    )
                    _events.tryEmit(VideoCompanionEvent.ClientRejected(trackId, epoch, httpCode, clientProfile))
                    onClientRejected(assetId, clientProfile)
                    prepareJob?.cancel()
                    prepareJob =
                        scope.launch(Dispatchers.Main.immediate) {
                            val canRetry = resolver.invalidateAndRotate(assetId, clientProfile)
                            if (epoch != activeEpoch) return@launch
                            if (canRetry) {
                                prepareStream(epoch, trackId, assetId)
                            } else {
                                Logger.w(
                                    TAG,
                                    VideoSwitchDiagnostic(
                                        trackId = trackId,
                                        epoch = epoch,
                                        clientProfile = clientProfile,
                                        httpStatus = httpCode,
                                        bytesTransferred = activeBytesTransferred,
                                        surfaceAttached = true,
                                        resolveMs = resolveCompletedAtElapsedMs?.let { (it - switchStartedAtElapsedMs).coerceAtLeast(0L) },
                                    ).toString(),
                                )
                                releaseInternal()
                                _events.tryEmit(VideoCompanionEvent.Failed(trackId, epoch, VideoFallbackReason.STREAM_ERROR))
                                callbacks.onFailed(trackId, epoch, VideoFallbackReason.STREAM_ERROR)
                            }
                        }
                    return
                }
                if (isDecoderError(error) && activeVariant != null && activeManifest != null) {
                    val failed = activeVariant!!
                    val manifest = activeManifest!!
                    blacklistedVariants.add(failed.height to failed.codecFamily)
                    val stepDownPreference =
                        if (failed.height > VideoFormatSelector.UNMETERED_AUTO_MAX_HEIGHT) {
                            VideoQualityPreference.Fixed(VideoFormatSelector.UNMETERED_AUTO_MAX_HEIGHT)
                        } else {
                            currentPreference
                        }
                    val fallbackVariant =
                        VideoFormatSelector.select(
                            manifest = manifest,
                            preference = stepDownPreference,
                            isMetered = isMeteredProvider(),
                            capabilities = deviceCapabilitiesProvider(),
                            blacklistedVariants = blacklistedVariants,
                        )
                    if (fallbackVariant != null) {
                        Logger.w(
                            TAG,
                            "epoch=$epoch track=$trackId decoder error (${error.errorCodeName}) on ${failed.height}p/${failed.codecFamily} — stepping down to ${fallbackVariant.height}p/${fallbackVariant.codecFamily}",
                        )
                        loadVariantIntoPlayer(epoch, trackId, assetId, manifest, fallbackVariant)
                        return
                    }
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
        activeManifest = null
        activeVariant = null
        activeVideoDurationMs = null
        switchStartedAtElapsedMs = elapsedRealtimeMs()
        resolveCompletedAtElapsedMs = null
        activeBytesTransferred = 0L
        reportedTransferProgress = false
        seekStartedAtElapsedMs = null
        pendingCatchUp = false
        endedEarlyReported = false
        _videoSize.value = VideoSize.UNKNOWN
        _sharedVideoSize.value = VideoSize.UNKNOWN
        driftController.reset()

        prepareJob?.cancel()
        prepareJob =
            scope.launch(Dispatchers.Main.immediate) {
                prepareStream(epoch, trackId, assetId)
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

    override fun setQuality(preference: VideoQualityPreference) {
        currentPreference = preference
        onQualityPreferenceChanged(preference)
        val manifest = activeManifest
        val trackId = activeTrackId
        val assetId = activeAssetId
        if (manifest == null || trackId == null || assetId == null) {
            publishQualityState(manifest = null, activeVariant = null)
            return
        }
        val nextVariant =
            VideoFormatSelector.select(
                manifest = manifest,
                preference = preference,
                isMetered = isMeteredProvider(),
                capabilities = deviceCapabilitiesProvider(),
                blacklistedVariants = blacklistedVariants,
            ) ?: return
        if (nextVariant.itag == activeVariant?.itag && nextVariant.url == activeVariant?.url) {
            publishQualityState(manifest, activeVariant)
            return
        }
        // Pause drift ticks while swapping variants in-place (zero RPCs).
        driftJob?.cancel()
        driftJob = null
        loadVariantIntoPlayer(activeEpoch, trackId, assetId, manifest, nextVariant)
        ensureDriftLoop()
    }

    private suspend fun prepareStream(
        epoch: Long,
        trackId: String,
        assetId: String,
    ) {
        val result =
            try {
                resolver.resolve(assetId)
            } catch (e: CancellationException) {
                throw e
            }
        if (epoch != activeEpoch || activeTrackId != trackId) return

        val manifest = result.getOrNull()
        val variant =
            manifest?.let {
                VideoFormatSelector.select(
                    manifest = it,
                    preference = currentPreference,
                    isMetered = isMeteredProvider(),
                    capabilities = deviceCapabilitiesProvider(),
                    blacklistedVariants = blacklistedVariants,
                )
            }
        if (manifest == null || variant == null) {
            Logger.w(TAG, "epoch=$epoch track=$trackId asset=$assetId resolve returned null/error=${result.exceptionOrNull()?.message}")
            releaseInternal()
            _events.tryEmit(VideoCompanionEvent.Failed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE))
            callbacks.onFailed(trackId, epoch, VideoFallbackReason.VIDEO_UNAVAILABLE)
            return
        }

        val clock = audioMasterClock.snapshot() ?: return
        activeManifest = manifest
        resolveCompletedAtElapsedMs = elapsedRealtimeMs()
        // Pre-buffering alignment metadata: known straight from InnerTube approxDurationMs.
        activeVideoDurationMs = manifest.durationMs
        val sameMaster = isSameMasterProvider(clock.mediaId, assetId)
        val alignment =
            classifyVideoAlignment(
                audioDurationMs = clock.durationMs,
                videoDurationMs = manifest.durationMs,
                isSameMaster = sameMaster,
            )
        _events.tryEmit(VideoCompanionEvent.AlignmentChanged(trackId, epoch, alignment))
        callbacks.onAlignmentChanged(trackId, epoch, alignment)

        loadVariantIntoPlayer(epoch, trackId, assetId, manifest, variant)
    }

    private fun loadVariantIntoPlayer(
        epoch: Long,
        trackId: String,
        assetId: String,
        manifest: ResolvedVideoManifest,
        variant: VideoVariant,
    ) {
        val clock = audioMasterClock.snapshot() ?: return
        activeVariant = variant
        publishQualityState(manifest, variant)

        val player = ensurePlayer()
        val rawStartMs = clock.extrapolatedPositionMs(elapsedRealtimeMs())
        val startPosMs = clampToDuration(rawStartMs + driftController.seekLeadMs, manifest.durationMs)
        val containerMime = normalizeContainerMimeType(variant.mimeType, variant.url)
        val item =
            MediaItem
                .Builder()
                .setMediaId(assetId)
                .setUri(variant.url)
                .apply { containerMime?.let { setMimeType(it) } }
                .build()

        val transferListener =
            object : TransferListener {
                override fun onTransferInitializing(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit

                override fun onTransferStart(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit

                override fun onBytesTransferred(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                    bytesTransferred: Int,
                ) {
                    if (epoch != activeEpoch || bytesTransferred <= 0) return
                    activeBytesTransferred += bytesTransferred
                    if (!reportedTransferProgress) {
                        reportedTransferProgress = true
                        _events.tryEmit(
                            VideoCompanionEvent.TransferProgress(
                                trackId = trackId,
                                epoch = epoch,
                                bytesTransferred = activeBytesTransferred,
                            ),
                        )
                    }
                }

                override fun onTransferEnd(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit
            }
        val upstreamFactory =
            OkHttpDataSource
                .Factory(okHttpClient)
                .setTransferListener(transferListener)
        val rangedFactory =
            BoundedRangeDataSource.Factory(
                upstreamFactory = upstreamFactory,
                chunkSizeBytes = manifest.maxRangeBytes,
                extraHeaders = manifest.requestHeaders,
            )
        val mediaSource =
            ProgressiveMediaSource
                .Factory(rangedFactory)
                .setLoadErrorHandlingPolicy(CompanionVideoLoadErrorHandlingPolicy())
                .createMediaSource(item)

        // Deterministic startup order: apply seek parameters and setMediaSource(startPosMs) BEFORE prepare().
        applySeekParameters(player)
        player.setMediaSource(mediaSource, startPosMs)
        player.playbackParameters = PlaybackParameters(clock.playbackSpeed)
        player.playWhenReady = clock.isPlaying && !clock.isBuffering
        seekStartedAtElapsedMs = elapsedRealtimeMs()
        player.prepare()
        Logger.i(
            TAG,
            "epoch=$epoch track=$trackId asset=$assetId PREPARING client=${manifest.clientProfile} itag=${variant.itag} ${variant.height}p/${variant.codecFamily} mime=$containerMime startPos=$startPosMs lead=${driftController.seekLeadMs}ms playing=${player.playWhenReady}",
        )
    }

    private fun publishQualityState(
        manifest: ResolvedVideoManifest?,
        activeVariant: VideoVariant?,
    ) {
        val state =
            VideoQualityState(
                availableHeights = manifest?.let(VideoFormatSelector::availableHeights).orEmpty(),
                preference = currentPreference,
                activeVariant = activeVariant,
                isMeteredAutoCapActive = currentPreference == VideoQualityPreference.Auto && isMeteredProvider(),
            )
        _qualityState.value = state
        _sharedQualityState.value = state
    }

    private fun isDecoderError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED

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
                    setSeekParameters(SeekParameters.EXACT)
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
                applySeekParameters(player)
                player.playbackParameters = PlaybackParameters(action.resetSpeed)
                seekStartedAtElapsedMs = now
                player.seekTo(action.targetPositionMs)
            }
        }
    }

    private fun applySeekParameters(player: ExoPlayer) {
        val targetParams =
            if (driftController.preferForwardBiasedSeek) {
                FORWARD_BIASED_SEEK_PARAMETERS
            } else {
                SeekParameters.EXACT
            }
        player.setSeekParameters(targetParams)
    }

    private fun recordPendingSeekLanded() {
        val startMs = seekStartedAtElapsedMs ?: return
        seekStartedAtElapsedMs = null
        val latencyMs = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
        driftController.recordSeekLanded(latencyMs)
        exoPlayer?.let { applySeekParameters(it) }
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
        activeManifest = null
        activeVariant = null
        activeVideoDurationMs = null
        resolveCompletedAtElapsedMs = null
        activeBytesTransferred = 0L
        reportedTransferProgress = false
        seekStartedAtElapsedMs = null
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
        _videoSize.value = VideoSize.UNKNOWN
        _sharedVideoSize.value = VideoSize.UNKNOWN
        publishQualityState(manifest = null, activeVariant = null)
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

        private val _sharedVideoSize = MutableStateFlow(VideoSize.UNKNOWN)
        val sharedVideoSize: StateFlow<VideoSize> = _sharedVideoSize.asStateFlow()

        private val _sharedQualityState = MutableStateFlow(VideoQualityState())
        val sharedQualityState: StateFlow<VideoQualityState> = _sharedQualityState.asStateFlow()

        private val FORWARD_BIASED_SEEK_PARAMETERS =
            SeekParameters(
                0L,
                DriftController.FORWARD_BIASED_TOLERANCE_AFTER_US,
            )

        /** Maps raw InnerTube MIME strings or URL query params to explicit container MIME types. */
        internal fun normalizeContainerMimeType(
            rawMimeType: String?,
            url: String? = null,
        ): String? {
            val base = rawMimeType?.substringBefore(';')?.trim()?.lowercase()
            return when {
                base == MimeTypes.VIDEO_MP4 -> {
                    MimeTypes.VIDEO_MP4
                }

                base == MimeTypes.VIDEO_WEBM -> {
                    MimeTypes.VIDEO_WEBM
                }

                !base.isNullOrEmpty() -> {
                    base
                }

                url != null -> {
                    val mimeParam =
                        runCatching { Uri.parse(url).getQueryParameter("mime") }
                            .getOrNull()
                            ?.lowercase()
                    when {
                        mimeParam?.startsWith("video/mp4") == true -> MimeTypes.VIDEO_MP4
                        mimeParam?.startsWith("video/webm") == true -> MimeTypes.VIDEO_WEBM
                        else -> null
                    }
                }

                else -> {
                    null
                }
            }
        }

        private const val TAG = "VideoCompanion"
        private const val MIN_BUFFER_MS = 10_000
        private const val MAX_BUFFER_MS = 25_000
        private const val BUFFER_FOR_PLAYBACK_MS = 1_000
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
        private const val DRIFT_TICK_INTERVAL_MS = 300L
        private const val BACKGROUND_RELEASE_GRACE_MS = 5_000L
    }
}