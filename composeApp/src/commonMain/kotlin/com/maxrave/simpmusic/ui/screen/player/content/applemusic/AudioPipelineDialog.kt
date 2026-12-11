package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.AudioPipelineInfo
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import com.maxrave.simpmusic.expect.ui.rememberIsReducedMotionEnabled
import com.maxrave.simpmusic.ui.component.SurfaceDarkColors
import com.maxrave.simpmusic.ui.component.rememberSurfaceDarkColors
import com.maxrave.simpmusic.ui.icon.GraphicEq
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Tune
import com.maxrave.simpmusic.ui.icon.VolumeUp
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.audio_output_bluetooth
import simpmusic.composeapp.generated.resources.audio_output_cast
import simpmusic.composeapp.generated.resources.audio_output_hdmi
import simpmusic.composeapp.generated.resources.audio_output_system_default
import simpmusic.composeapp.generated.resources.audio_output_usb
import simpmusic.composeapp.generated.resources.audio_output_wired
import simpmusic.composeapp.generated.resources.audio_pipeline
import simpmusic.composeapp.generated.resources.audio_pipeline_done
import simpmusic.composeapp.generated.resources.audio_pipeline_subtitle
import simpmusic.composeapp.generated.resources.pipeline_active
import simpmusic.composeapp.generated.resources.pipeline_active_stream
import simpmusic.composeapp.generated.resources.pipeline_audio_track
import simpmusic.composeapp.generated.resources.pipeline_bit_exact
import simpmusic.composeapp.generated.resources.pipeline_bitrate
import simpmusic.composeapp.generated.resources.pipeline_bluetooth_profile
import simpmusic.composeapp.generated.resources.pipeline_buffers
import simpmusic.composeapp.generated.resources.pipeline_cast_output
import simpmusic.composeapp.generated.resources.pipeline_channels
import simpmusic.composeapp.generated.resources.pipeline_codec
import simpmusic.composeapp.generated.resources.pipeline_codec_bit_depth
import simpmusic.composeapp.generated.resources.pipeline_codec_bitrate
import simpmusic.composeapp.generated.resources.pipeline_codec_sample_rate
import simpmusic.composeapp.generated.resources.pipeline_decoder
import simpmusic.composeapp.generated.resources.pipeline_decoder_name
import simpmusic.composeapp.generated.resources.pipeline_device_name
import simpmusic.composeapp.generated.resources.pipeline_dsp
import simpmusic.composeapp.generated.resources.pipeline_echo
import simpmusic.composeapp.generated.resources.pipeline_eight_d
import simpmusic.composeapp.generated.resources.pipeline_equalizer
import simpmusic.composeapp.generated.resources.pipeline_flat
import simpmusic.composeapp.generated.resources.pipeline_format
import simpmusic.composeapp.generated.resources.pipeline_frames
import simpmusic.composeapp.generated.resources.pipeline_input_codec
import simpmusic.composeapp.generated.resources.pipeline_io_rate
import simpmusic.composeapp.generated.resources.pipeline_loudness_normalization
import simpmusic.composeapp.generated.resources.pipeline_mono
import simpmusic.composeapp.generated.resources.pipeline_none
import simpmusic.composeapp.generated.resources.pipeline_off
import simpmusic.composeapp.generated.resources.pipeline_output_device
import simpmusic.composeapp.generated.resources.pipeline_passthrough
import simpmusic.composeapp.generated.resources.pipeline_pcm_format
import simpmusic.composeapp.generated.resources.pipeline_quality
import simpmusic.composeapp.generated.resources.pipeline_remote_bypass
import simpmusic.composeapp.generated.resources.pipeline_remote_playback
import simpmusic.composeapp.generated.resources.pipeline_resampled
import simpmusic.composeapp.generated.resources.pipeline_resampler
import simpmusic.composeapp.generated.resources.pipeline_reverb
import simpmusic.composeapp.generated.resources.pipeline_route
import simpmusic.composeapp.generated.resources.pipeline_sample_rate
import simpmusic.composeapp.generated.resources.pipeline_source
import simpmusic.composeapp.generated.resources.pipeline_stereo
import simpmusic.composeapp.generated.resources.pipeline_system
import simpmusic.composeapp.generated.resources.pipeline_system_managed
import simpmusic.composeapp.generated.resources.pipeline_system_mixer
import simpmusic.composeapp.generated.resources.pipeline_track_info
import simpmusic.composeapp.generated.resources.pipeline_type
import simpmusic.composeapp.generated.resources.pipeline_usb_capability
import simpmusic.composeapp.generated.resources.pipeline_verdict_bluetooth
import simpmusic.composeapp.generated.resources.pipeline_verdict_bluetooth_generic
import simpmusic.composeapp.generated.resources.pipeline_verdict_clean
import simpmusic.composeapp.generated.resources.pipeline_verdict_echo
import simpmusic.composeapp.generated.resources.pipeline_verdict_eight_d
import simpmusic.composeapp.generated.resources.pipeline_verdict_equalizer
import simpmusic.composeapp.generated.resources.pipeline_verdict_loudness
import simpmusic.composeapp.generated.resources.pipeline_verdict_resampled
import simpmusic.composeapp.generated.resources.pipeline_verdict_reverb
import simpmusic.composeapp.generated.resources.pipeline_verdict_volume_boost
import simpmusic.composeapp.generated.resources.pipeline_volume_boost
import simpmusic.composeapp.generated.resources.unknown
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

private val PIPELINE_CARD_SHAPE = RoundedCornerShape(14.dp)
private val PIPELINE_CARD_WIDTH = 320.dp
private val PIPELINE_BODY_MAX_HEIGHT = 420.dp
private val PIPELINE_DONE_HEIGHT = 44.dp
private val PIPELINE_SCRIM_COLOR = Color.Black.copy(alpha = 0.4f)

/**
 * The Audio Pipeline drill-down (#543): the live signal chain from Track Info to Output
 * Device, rendered from [buildPipelineModel] over the player's telemetry plus the served
 * format, extract source and DSP switches. Opened from the output sheet's pipeline row;
 * the sheet owns visibility, this owns only presentation.
 *
 * Data is collected here — and only while the dialog is composed — from the two app-wide
 * singles that already carry it (`SharedViewModel` for format/source/playing state,
 * `DataStoreManager` for the DSP switches), so no call site above the sheet changes shape
 * beyond passing the pipeline snapshot and Cast state it already has.
 */
@Composable
internal fun AudioPipelineDialog(
    pipeline: AudioPipelineInfo?,
    castState: GenericCastState,
    onDismiss: () -> Unit,
) {
    val sharedViewModel = koinInject<SharedViewModel>()
    val dataStoreManager = koinInject<DataStoreManager>()
    val player = koinInject<MediaPlayerHandler>().player

    val format by sharedViewModel.format.collectAsStateWithLifecycle()
    val extractSource by sharedViewModel.extractSource.collectAsStateWithLifecycle()
    val activeQuality by player.activePlaybackQuality.collectAsStateWithLifecycle()
    val controllerState by sharedViewModel.controllerState.collectAsStateWithLifecycle()
    val eightDAvailable by player.eightDAvailable.collectAsStateWithLifecycle()

    val normalizeVolume by dataStoreManager.normalizeVolume.collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val equalizerEnabled by dataStoreManager.equalizerEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val equalizerType by dataStoreManager.equalizerType.collectAsStateWithLifecycle(DataStoreManager.EQUALIZER_TYPE_BUILT_IN)
    val volumeBoostEnabled by dataStoreManager.volumeBoostEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val volumeBoostPercent by dataStoreManager.volumeBoostPercent.collectAsStateWithLifecycle(DataStoreManager.DEFAULT_VOLUME_BOOST_PERCENT)
    val delayEnabled by dataStoreManager.delayEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val reverbEnabled by dataStoreManager.reverbEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val eightDEnabled by dataStoreManager.eightDEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)

    val routeLabel = pipelineRouteLabel(pipeline?.routeKind)
    val inputs =
        AudioPipelineInputs(
            pipeline = pipeline,
            format = format,
            extractSource = extractSource,
            activeQuality = activeQuality,
            isCasting = castState.isRemote,
            castDeviceName = castState.deviceName,
            deviceDisplayName = pipeline?.deviceName?.takeIf { it.isNotBlank() } ?: routeLabel,
            routeDisplayName = routeLabel,
            normalizeEnabled = normalizeVolume == DataStoreManager.TRUE,
            equalizerEnabled = equalizerEnabled == DataStoreManager.TRUE,
            equalizerIsSystem = equalizerType == DataStoreManager.EQUALIZER_TYPE_SYSTEM,
            volumeBoostEnabled = volumeBoostEnabled == DataStoreManager.TRUE,
            volumeBoostPercent = volumeBoostPercent,
            echoEnabled = delayEnabled == DataStoreManager.TRUE,
            reverbEnabled = reverbEnabled == DataStoreManager.TRUE,
            eightDEnabled = eightDEnabled == DataStoreManager.TRUE,
            eightDAvailable = eightDAvailable,
        )
    val labels = pipelineLabels()
    val model = remember(inputs, labels) { buildPipelineModel(inputs, labels) }

    AudioPopupCard(
        title = stringResource(Res.string.audio_pipeline),
        subtitle = stringResource(Res.string.audio_pipeline_subtitle),
        doneLabel = stringResource(Res.string.audio_pipeline_done),
        onDismiss = onDismiss,
    ) {
        PipelineFlowContent(
            model = model,
            isPlaying = controllerState.isPlaying,
            verdictText = model.verdict.localizedText(),
            bitExactLabel = labels.bitExact,
        )
    }
}

@Composable
private fun pipelineLabels(): PipelineLabels =
    PipelineLabels(
        trackInfo = stringResource(Res.string.pipeline_track_info),
        decoder = stringResource(Res.string.pipeline_decoder),
        resampler = stringResource(Res.string.pipeline_resampler),
        dsp = stringResource(Res.string.pipeline_dsp),
        outputDevice = stringResource(Res.string.pipeline_output_device),
        castOutput = stringResource(Res.string.pipeline_cast_output),
        cast = stringResource(Res.string.audio_output_cast),
        source = stringResource(Res.string.pipeline_source),
        format = stringResource(Res.string.pipeline_format),
        bitrate = stringResource(Res.string.pipeline_bitrate),
        sampleRate = stringResource(Res.string.pipeline_sample_rate),
        channels = stringResource(Res.string.pipeline_channels),
        decoderName = stringResource(Res.string.pipeline_decoder_name),
        inputCodec = stringResource(Res.string.pipeline_input_codec),
        ioRate = stringResource(Res.string.pipeline_io_rate),
        type = stringResource(Res.string.pipeline_type),
        quality = stringResource(Res.string.pipeline_quality),
        pcmFormat = stringResource(Res.string.pipeline_pcm_format),
        loudnessNormalization = stringResource(Res.string.pipeline_loudness_normalization),
        equalizer = stringResource(Res.string.pipeline_equalizer),
        volumeBoost = stringResource(Res.string.pipeline_volume_boost),
        eightD = stringResource(Res.string.pipeline_eight_d),
        echo = stringResource(Res.string.pipeline_echo),
        reverb = stringResource(Res.string.pipeline_reverb),
        buffers = stringResource(Res.string.pipeline_buffers),
        bitExact = stringResource(Res.string.pipeline_bit_exact),
        deviceName = stringResource(Res.string.pipeline_device_name),
        route = stringResource(Res.string.pipeline_route),
        audioTrack = stringResource(Res.string.pipeline_audio_track),
        systemMixer = stringResource(Res.string.pipeline_system_mixer),
        usbCapability = stringResource(Res.string.pipeline_usb_capability),
        bluetoothProfile = stringResource(Res.string.pipeline_bluetooth_profile),
        codec = stringResource(Res.string.pipeline_codec),
        codecSampleRate = stringResource(Res.string.pipeline_codec_sample_rate),
        codecBitDepth = stringResource(Res.string.pipeline_codec_bit_depth),
        codecBitrate = stringResource(Res.string.pipeline_codec_bitrate),
        mono = stringResource(Res.string.pipeline_mono),
        stereo = stringResource(Res.string.pipeline_stereo),
        none = stringResource(Res.string.pipeline_none),
        passthrough = stringResource(Res.string.pipeline_passthrough),
        resampled = stringResource(Res.string.pipeline_resampled),
        off = stringResource(Res.string.pipeline_off),
        active = stringResource(Res.string.pipeline_active),
        flat = stringResource(Res.string.pipeline_flat),
        system = stringResource(Res.string.pipeline_system),
        frames = stringResource(Res.string.pipeline_frames),
        systemManaged = stringResource(Res.string.pipeline_system_managed),
        unknown = stringResource(Res.string.unknown),
        remotePlayback = stringResource(Res.string.pipeline_remote_playback),
        remoteBypass = stringResource(Res.string.pipeline_remote_bypass),
        activeStream = stringResource(Res.string.pipeline_active_stream),
    )

@Composable
private fun pipelineRouteLabel(kind: AudioOutputKind?): String? =
    when (kind) {
        AudioOutputKind.DEVICE_SPEAKER -> stringResource(Res.string.audio_output_system_default)
        AudioOutputKind.WIRED -> stringResource(Res.string.audio_output_wired)
        AudioOutputKind.BLUETOOTH -> stringResource(Res.string.audio_output_bluetooth)
        AudioOutputKind.USB -> stringResource(Res.string.audio_output_usb)
        AudioOutputKind.HDMI -> stringResource(Res.string.audio_output_hdmi)
        AudioOutputKind.OTHER -> stringResource(Res.string.audio_output_system_default)
        null -> null
    }

/** The localized signal-integrity sentence for [PipelineVerdictUi] — the model stays UI-free. */
@Composable
private fun PipelineVerdictUi.localizedText(): String =
    when (kind) {
        PipelineVerdictUi.Kind.LOUDNESS -> {
            stringResource(Res.string.pipeline_verdict_loudness)
        }
        PipelineVerdictUi.Kind.EQUALIZER -> {
            stringResource(Res.string.pipeline_verdict_equalizer)
        }
        PipelineVerdictUi.Kind.VOLUME_BOOST -> {
            stringResource(Res.string.pipeline_verdict_volume_boost)
        }
        PipelineVerdictUi.Kind.ECHO -> {
            stringResource(Res.string.pipeline_verdict_echo)
        }
        PipelineVerdictUi.Kind.REVERB -> {
            stringResource(Res.string.pipeline_verdict_reverb)
        }
        PipelineVerdictUi.Kind.EIGHT_D -> {
            stringResource(Res.string.pipeline_verdict_eight_d)
        }
        PipelineVerdictUi.Kind.RESAMPLED -> {
            stringResource(Res.string.pipeline_verdict_resampled, detail.orEmpty())
        }
        PipelineVerdictUi.Kind.BLUETOOTH_LOSSY -> {
            detail?.let { stringResource(Res.string.pipeline_verdict_bluetooth, it) }
                ?: stringResource(Res.string.pipeline_verdict_bluetooth_generic)
        }
        PipelineVerdictUi.Kind.CLEAN -> {
            stringResource(Res.string.pipeline_verdict_clean)
        }
        PipelineVerdictUi.Kind.CAST_REMOTE -> {
            stringResource(Res.string.pipeline_remote_bypass)
        }
    }

/**
 * The card's frost step: translucent on live-blur surfaces (API 31+), solid below. Shared
 * with the signal-flow node discs so they blend into the card instead of reading as darker
 * opaque circles on the translucent card.
 */
private fun pipelineFrostedContainer(container: Color): Color = container.copy(alpha = if (isLiveRenderEffectBlurSupported()) 0.88f else 1f)

/**
 * The frosted card the pipeline opens into: scrim-tap dismiss, a card that swallows its own
 * taps, centered title/subtitle, a scrolling body handed a [BoxScope] so the signal-flow
 * bus can render behind the rows, and a full-width Done footer. Fixed to the player sheet's
 * own dark palette (`SurfaceDarkColors`) rather than the app theme, like every other
 * player-facing surface.
 *
 * The "frost" is a translucent container over the dimmed scrim on live-blur-capable
 * surfaces (API 31+) and the solid container below it. A true backdrop blur would need a
 * Haze source wired through all four Now Playing backdrops, which the sheet family
 * deliberately does not do for any of its surfaces; the alpha step keeps the card reading
 * as glass without a per-style capture change.
 */
@Composable
private fun AudioPopupCard(
    title: String,
    subtitle: String,
    doneLabel: String,
    onDismiss: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = rememberSurfaceDarkColors()
    val cardColor = pipelineFrostedContainer(colors.container)
    // Dialog, not Popup: the output sheet's ModalBottomSheet hosts its card in a
    // Dialog window, and a Popup lives in the activity window hierarchy below
    // Dialog windows — the pipeline rendered *behind* the sheet and died with
    // it on dismissal. A Dialog created after the sheet stacks above it (back
    // press dismisses this first); the inner scrim below stays the tap-outside
    // surface. The extra window dim over the sheet scrim is the accepted cost.
    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                // ADR-030 review #11: the window itself dismisses on outside tap
                // (the inner scrim may not cover the screen off Android).
                dismissOnClickOutside = true,
                usePlatformDefaultWidth = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(PIPELINE_SCRIM_COLOR)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = PIPELINE_CARD_WIDTH)
                        .fillMaxWidth()
                        .clip(PIPELINE_CARD_SHAPE)
                        .background(cardColor)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 19.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        style =
                            androidx.compose.material3.MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.W600,
                            ),
                        color = colors.content,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = subtitle,
                        modifier = Modifier.padding(top = 4.dp),
                        style =
                            androidx.compose.material3.MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                            ),
                        color = colors.content.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                    )
                }

                Box(
                    modifier =
                        Modifier
                            .heightIn(max = PIPELINE_BODY_MAX_HEIGHT)
                            .verticalScroll(rememberScrollState()),
                    content = content,
                )

                PipelineRule(Modifier.fillMaxWidth(), colors)
                PipelineDoneAction(label = doneLabel, colors = colors, onClick = onDismiss)
            }
        }
    }
}

/**
 * The stage column with its signal-flow bus behind it. The travelling pulse reads snapshot
 * state only inside the draw phase (the isolated `graphicsLayer` spacer and the section
 * icons' layer blocks), so the text rows never recompose while it runs.
 */
@Composable
private fun BoxScope.PipelineFlowContent(
    model: PipelineUiModel,
    isPlaying: Boolean,
    verdictText: String,
    bitExactLabel: String,
) {
    val colors = rememberSurfaceDarkColors()
    val isReducedMotion = rememberIsReducedMotionEnabled()
    val isSignalActive = isPlaying && !isReducedMotion

    val flowAlpha by
        animateFloatAsState(
            targetValue = if (isSignalActive) 1f else 0f,
            animationSpec =
                tween(
                    durationMillis = if (isSignalActive) 450 else 320,
                    easing = if (isSignalActive) LinearOutSlowInEasing else FastOutLinearInEasing,
                ),
            label = "pipelineFlowAlpha",
        )

    var pulseProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isSignalActive) {
        if (!isSignalActive) {
            pulseProgress = 0f
            return@LaunchedEffect
        }
        pulseProgress = 0f
        val anim = Animatable(0f)
        while (isActive) {
            anim.snapTo(0f)
            anim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 2400, easing = LinearEasing),
            ) { pulseProgress = value }
        }
    }

    var columnCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val stageCenters = remember { mutableStateMapOf<Int, Offset>() }
    val interactionRadiusPx = with(LocalDensity.current) { 24.dp.toPx() }

    // Sorted once per centers change (positions settle in the first frames), never per
    // pulse frame: the draw path below reads this derived snapshot at 60-120 Hz.
    val orderedStageCenters by
        remember {
            derivedStateOf {
                stageCenters.entries.sortedBy { it.key }.map { it.key to it.value }
            }
        }

    val stageActivation: (Int) -> Float = { idx ->
        calculateStageActivation(idx, pulseProgress, flowAlpha, orderedStageCenters, interactionRadiusPx)
    }
    val onStageIconPositioned: (Int, Offset) -> Unit = { idx, center ->
        if (stageCenters[idx] != center) stageCenters[idx] = center
    }

    Spacer(
        Modifier
            .matchParentSize()
            .graphicsLayer {}
            .drawBehind {
                drawSignalFlow(
                    orderedStageCenters = orderedStageCenters,
                    flowAlpha = flowAlpha,
                    pulseProgress = pulseProgress,
                    interactionRadiusPx = interactionRadiusPx,
                    nodeBackingColor = pipelineFrostedContainer(colors.container),
                )
            },
    )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { columnCoordinates = it },
    ) {
        model.stages.forEachIndexed { index, stage ->
            if (index > 0) PipelineRule(colors = colors)
            PipelineSection(
                stageIndex = index,
                icon = stage.icon.imageVector(),
                title = stage.title,
                columnCoordinates = columnCoordinates,
                stageActivationProvider = stageActivation,
                onStageIconPositioned = onStageIconPositioned,
                colors = colors,
            ) {
                stage.rows.forEach { row ->
                    PipelineRow(label = row.label, value = row.value, colors = colors)
                }
                if (stage.icon == PipelineStageIcon.DSP) {
                    PipelineRow(label = bitExactLabel, value = verdictText, colors = colors)
                }
            }
        }
    }
}

private fun PipelineStageIcon.imageVector(): ImageVector =
    when (this) {
        PipelineStageIcon.TRACK -> SimpIcons.MusicNote
        PipelineStageIcon.DECODER -> SimpIcons.Memory
        PipelineStageIcon.RESAMPLER -> SimpIcons.Tune
        PipelineStageIcon.DSP -> SimpIcons.GraphicEq
        PipelineStageIcon.OUTPUT -> SimpIcons.VolumeUp
        PipelineStageIcon.CAST -> SimpIcons.MusicCast
    }

/** The signal bus, the travelling pulse and the node rings behind the stage icons. */
private fun DrawScope.drawSignalFlow(
    orderedStageCenters: List<Pair<Int, Offset>>,
    flowAlpha: Float,
    pulseProgress: Float,
    interactionRadiusPx: Float,
    nodeBackingColor: Color,
) {
    if (orderedStageCenters.size < 2) return
    val stagePoints = orderedStageCenters.map { it.second }

    val first = stagePoints.first()
    val last = stagePoints.last()
    val xCenter = first.x
    val y0 = first.y
    val y4 = last.y
    val totalHeight = y4 - y0
    if (totalHeight <= 0f) return

    val currentFlowAlpha = flowAlpha
    val currentProgress = pulseProgress
    val nodeRadius = 11.5.dp.toPx()

    // Static node-to-node signal bus (~2dp, butt caps at the node rims), with a subtle
    // ambient under-glow along each segment while the signal is powered.
    val busAlpha = if (currentFlowAlpha > 0f) 0.22f + 0.06f * currentFlowAlpha else 0.18f
    val busStroke = 2.dp.toPx()
    for (i in 0 until stagePoints.size - 1) {
        val yStart = stagePoints[i].y + nodeRadius
        val yEnd = stagePoints[i + 1].y - nodeRadius
        if (yEnd > yStart) {
            drawLine(
                color = Color.White.copy(alpha = busAlpha),
                start = Offset(xCenter, yStart),
                end = Offset(xCenter, yEnd),
                strokeWidth = busStroke,
                cap = StrokeCap.Butt,
            )
            if (currentFlowAlpha > 0f) {
                drawLine(
                    color = Color.White.copy(alpha = 0.05f * currentFlowAlpha),
                    start = Offset(xCenter, yStart),
                    end = Offset(xCenter, yEnd),
                    strokeWidth = 4.5.dp.toPx(),
                    cap = StrokeCap.Butt,
                )
            }
        }
    }

    // Travelling pulse along the segments while playing: soft halo, bright core, and a
    // micro-photon pip at the head. Fades out over the last 10% of the cycle.
    if (currentFlowAlpha > 0f && currentProgress <= 0.95f) {
        val pulseVisibility =
            if (currentProgress <= 0.85f) {
                1f
            } else {
                (1f - (currentProgress - 0.85f) / 0.10f).coerceIn(0f, 1f)
            } * currentFlowAlpha

        if (pulseVisibility > 0.01f) {
            val s = (currentProgress / 0.85f).coerceIn(0f, 1f)
            val yPulse = y0 + s * totalHeight
            val tailLength = 38.dp.toPx()
            val leadLength = 8.dp.toPx()

            for (i in 0 until stagePoints.size - 1) {
                val yStart = stagePoints[i].y + nodeRadius
                val yEnd = stagePoints[i + 1].y - nodeRadius
                if (yEnd <= yStart) continue

                val pStart = maxOf(yStart, yPulse - tailLength)
                val pEnd = minOf(yEnd, yPulse + leadLength)
                if (pEnd > pStart) {
                    val haloBrush =
                        Brush.verticalGradient(
                            colorStops =
                                arrayOf(
                                    0.0f to Color.Transparent,
                                    0.60f to Color.White.copy(alpha = 0.14f * pulseVisibility),
                                    0.88f to Color.White.copy(alpha = 0.28f * pulseVisibility),
                                    1.0f to Color.Transparent,
                                ),
                            startY = yPulse - tailLength,
                            endY = yPulse + leadLength,
                        )
                    drawLine(
                        brush = haloBrush,
                        start = Offset(xCenter, pStart),
                        end = Offset(xCenter, pEnd),
                        strokeWidth = 6.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )

                    val coreBrush =
                        Brush.verticalGradient(
                            colorStops =
                                arrayOf(
                                    0.0f to Color.Transparent,
                                    0.50f to Color.White.copy(alpha = 0.45f * pulseVisibility),
                                    0.86f to Color.White.copy(alpha = 0.98f * pulseVisibility),
                                    1.0f to Color.Transparent,
                                ),
                            startY = yPulse - tailLength,
                            endY = yPulse + leadLength,
                        )
                    drawLine(
                        brush = coreBrush,
                        start = Offset(xCenter, pStart),
                        end = Offset(xCenter, pEnd),
                        strokeWidth = 2.25.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )

                    if (yPulse in yStart..yEnd) {
                        val headCenter = Offset(xCenter, yPulse)
                        drawCircle(
                            brush =
                                Brush.radialGradient(
                                    colors =
                                        listOf(
                                            Color.White.copy(alpha = 0.35f * pulseVisibility),
                                            Color.Transparent,
                                        ),
                                    center = headCenter,
                                    radius = 7.dp.toPx(),
                                ),
                            radius = 7.dp.toPx(),
                            center = headCenter,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.98f * pulseVisibility),
                            radius = 1.75.dp.toPx(),
                            center = headCenter,
                        )
                    }
                }
            }
        }
    }

    // Node anchors behind each stage icon: dark backing disc, ambient halo, a flare ring
    // as the pulse arrives, a crisp outline, and a bright core at peak activation.
    for (i in stagePoints.indices) {
        val stageCenter = Offset(xCenter, stagePoints[i].y)
        val act =
            calculateStageActivation(
                orderedStageCenters[i].first,
                currentProgress,
                currentFlowAlpha,
                orderedStageCenters,
                interactionRadiusPx,
            )

        drawCircle(color = nodeBackingColor, radius = nodeRadius, center = stageCenter)

        val haloAlpha = 0.10f + 0.24f * act * currentFlowAlpha
        drawCircle(
            brush =
                Brush.radialGradient(
                    colorStops =
                        arrayOf(
                            0.0f to Color.White.copy(alpha = haloAlpha * 0.40f),
                            0.45f to Color.White.copy(alpha = haloAlpha),
                            1.0f to Color.Transparent,
                        ),
                    center = stageCenter,
                    radius = nodeRadius + 5.dp.toPx(),
                ),
            radius = nodeRadius + 5.dp.toPx(),
            center = stageCenter,
        )

        if (currentFlowAlpha > 0f && act > 0.02f) {
            drawCircle(
                color = Color.White.copy(alpha = 0.20f * act * currentFlowAlpha),
                radius = nodeRadius + 1.2.dp.toPx(),
                center = stageCenter,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        val ringAlpha = (0.35f + 0.55f * act * currentFlowAlpha).coerceIn(0f, 1f)
        drawCircle(
            color = Color.White.copy(alpha = ringAlpha),
            radius = nodeRadius,
            center = stageCenter,
            style = Stroke(width = 1.dp.toPx()),
        )

        if (currentFlowAlpha > 0f && act > 0.05f) {
            drawCircle(
                color = Color.White.copy(alpha = 0.60f * act * currentFlowAlpha),
                radius = nodeRadius + 1.5.dp.toPx(),
                center = stageCenter,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}

/** Cosine falloff around the pulse head, absorbed over the final stage as the pulse ends. */
private fun calculateStageActivation(
    stageIndex: Int,
    progress: Float,
    flowAlpha: Float,
    orderedStageCenters: List<Pair<Int, Offset>>,
    interactionRadiusPx: Float,
): Float {
    if (flowAlpha <= 0.001f || orderedStageCenters.size < 2) return 0f
    val first = orderedStageCenters.first()
    val last = orderedStageCenters.last()
    val totalHeight = last.second.y - first.second.y
    if (totalHeight <= 0f) return 0f

    val targetY = orderedStageCenters.firstOrNull { it.first == stageIndex }?.second?.y ?: return 0f

    val yPulse =
        if (progress <= 0.85f) {
            val s = (progress / 0.85f).coerceIn(0f, 1f)
            first.second.y + s * totalHeight
        } else {
            last.second.y
        }

    val dy = abs(yPulse - targetY)
    if (dy > interactionRadiusPx) return 0f

    val p = 1f - (dy / interactionRadiusPx)
    val raw = (0.5f - 0.5f * cos(p * PI.toFloat())).coerceIn(0f, 1f)

    val absorption =
        if (stageIndex == last.first && progress > 0.85f) {
            if (progress >= 0.95f) 0f else 1f - ((progress - 0.85f) / 0.10f)
        } else {
            1f
        }

    return (raw * absorption * flowAlpha).coerceIn(0f, 1f)
}

/** One pipeline stage: an icon in the signal lane, its title, and the label/value rows under it. */
@Composable
private fun PipelineSection(
    stageIndex: Int,
    icon: ImageVector,
    title: String,
    columnCoordinates: LayoutCoordinates?,
    stageActivationProvider: (Int) -> Float,
    onStageIconPositioned: (Int, Offset) -> Unit,
    colors: SurfaceDarkColors,
    content: @Composable () -> Unit,
) {
    var iconCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun reportCenter(
        child: LayoutCoordinates?,
        parent: LayoutCoordinates?,
    ) {
        if (child == null || parent == null || !child.isAttached || !parent.isAttached) return
        val center =
            parent.localPositionOf(
                child,
                Offset(child.size.width / 2f, child.size.height / 2f),
            )
        onStageIconPositioned(stageIndex, center)
    }

    // Covers the first pass, when the column may not have reported yet.
    LaunchedEffect(iconCoordinates, columnCoordinates) {
        reportCenter(iconCoordinates, columnCoordinates)
    }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.content,
                modifier =
                    Modifier
                        .size(15.dp)
                        .onGloballyPositioned { coords ->
                            iconCoordinates = coords
                            reportCenter(coords, columnCoordinates)
                        }.graphicsLayer {
                            val act = stageActivationProvider(stageIndex)
                            alpha = (0.80f + 0.20f * act).coerceIn(0f, 1f)
                        },
            )
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title.uppercase(),
                style =
                    androidx.compose.material3.MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.W600,
                        letterSpacing = 0.5.sp,
                    ),
                color = colors.content,
                modifier =
                    Modifier
                        .padding(top = 3.dp)
                        .graphicsLayer {
                            val act = stageActivationProvider(stageIndex)
                            alpha = (0.65f + 0.32f * act).coerceIn(0f, 1f)
                        },
            )
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun PipelineRow(
    label: String,
    value: String,
    colors: SurfaceDarkColors,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 1.dp),
    ) {
        val text =
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.content)) {
                    append("$label: ")
                }
                withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.Normal,
                        color = colors.content.copy(alpha = 0.82f),
                    ),
                ) {
                    append(value)
                }
            }
        Text(
            text = text,
            style =
                androidx.compose.material3.MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                ),
        )
    }
}

/** Hairline separator between stages, indented to align with the text column past the signal lane. */
@Composable
private fun PipelineRule(
    modifier: Modifier = Modifier.padding(start = 52.dp, end = 16.dp),
    colors: SurfaceDarkColors,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(colors.content.copy(alpha = 0.14f)),
    )
}

/** Full-bleed closing action in the sheet's own dark palette. */
@Composable
private fun PipelineDoneAction(
    label: String,
    colors: SurfaceDarkColors,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(PIPELINE_DONE_HEIGHT)
                .background(if (pressed) colors.content.copy(alpha = 0.09f) else Color.Transparent)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style =
                androidx.compose.material3.MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.W600,
                ),
            color = colors.content,
        )
    }
}