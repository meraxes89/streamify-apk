package com.maxrave.simpmusic.ui.screen.player.content

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.domain.mediaservice.version.SurfacePriority
import com.maxrave.simpmusic.expect.ui.MediaPlayerViewWithSubtitle
import com.maxrave.simpmusic.extension.hsvToColor
import com.maxrave.simpmusic.ui.component.PlayPauseButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlin.math.roundToLong

@Stable
internal data class TimelineProgressState(
    val timeline: TimeLine,
    val sliderValue: Float,
    val onValueChange: (Float) -> Unit,
    val onValueChangeFinished: () -> Unit,
)

/**
 * Pure state machine for seek-bar scrubbing and timeline updates.
 * Keeps [sliderValue] synchronously up-to-date so a tap or quick drag-release
 * in the same frame always commits the latest scrub position rather than a
 * pre-recomposition snapshot.
 */
internal class TimelineScrubController(
    initialSliderValue: Float = 0f,
) {
    var isSliding: Boolean = false
        private set

    var sliderValue: Float = initialSliderValue.coerceIn(0f, 100f)
        private set

    fun onTimelineUpdate(timeline: TimeLine): Float {
        if (!isSliding) {
            sliderValue = progressPercentOf(timeline)
        }
        return sliderValue
    }

    fun onValueChange(newValue: Float): Float {
        isSliding = true
        sliderValue = newValue.coerceIn(0f, 100f)
        return sliderValue
    }

    fun onValueChangeFinished(onSeekCommit: (Float) -> Unit): Float {
        isSliding = false
        val target = sliderValue
        onSeekCommit(target)
        return target
    }

    companion object {
        fun progressPercentOf(timeline: TimeLine): Float =
            if (timeline.total > 0L) {
                (timeline.current.toFloat() * 100f / timeline.total.toFloat()).coerceIn(0f, 100f)
            } else {
                0f
            }
    }
}

/**
 * Throttles a 20 Hz [TimeLine] flow to 1 Hz second-boundary transitions for text labels.
 */
internal fun Flow<TimeLine>.quantizeToSeconds(): Flow<TimeLine> =
    distinctUntilChanged { a, b ->
        (a.current / 1000L) == (b.current / 1000L) &&
            a.total == b.total &&
            a.loading == b.loading &&
            a.isCrossfading == b.isCrossfading
    }

/**
 * Collects [timelineFlow] locally inside a leaf composable so 50 ms playback ticks
 * do not recompose the player shell or sibling controls. When [quantizeToSeconds] is true,
 * emission is throttled to 1 Hz second boundaries.
 */
@Composable
internal fun rememberTimelineProgressState(
    timelineFlow: StateFlow<TimeLine>,
    onSeekCommit: (Float) -> Unit = {},
    quantizeToSeconds: Boolean = false,
): TimelineProgressState {
    val throttledFlow =
        remember(timelineFlow, quantizeToSeconds) {
            if (quantizeToSeconds) timelineFlow.quantizeToSeconds() else timelineFlow
        }
    val timeline by throttledFlow.collectAsStateWithLifecycle(initialValue = timelineFlow.value)
    val controller = remember { TimelineScrubController() }
    var sliderValue by rememberSaveable { mutableFloatStateOf(0f) }

    LaunchedEffect(timeline) {
        sliderValue = controller.onTimelineUpdate(timeline)
    }

    val currentOnSeekCommit by rememberUpdatedState(onSeekCommit)

    return remember(timeline, sliderValue) {
        TimelineProgressState(
            timeline = timeline,
            sliderValue = sliderValue,
            onValueChange = { newValue ->
                sliderValue = controller.onValueChange(newValue)
            },
            onValueChangeFinished = {
                controller.onValueChangeFinished(currentOnSeekCommit)
            },
        )
    }
}

/**
 * Crossfade rainbow color cycling gated behind [isCrossfading] inside the leaf progress bar.
 */
@Composable
internal fun rememberCrossfadeTrackColor(
    isCrossfading: Boolean,
    defaultColor: Color = Color.White,
): Color {
    var rainbowHue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isCrossfading) {
        if (!isCrossfading) return@LaunchedEffect
        while (true) {
            rainbowHue = (rainbowHue + 24f) % 360f
            delay(66L)
        }
    }
    val targetColor =
        if (isCrossfading) {
            hsvToColor(rainbowHue, 1f, 1f)
        } else {
            defaultColor
        }
    val animated by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(300),
        label = "sliderCrossfadeColor",
    )
    return animated
}

/**
 * Crossfade shimmer sweep head (0f..1f) gated behind [isCrossfading] so idle/morphing
 * player styles do not run an unconditional [rememberInfiniteTransition].
 */
@Composable
internal fun rememberCrossfadeSweepHead(isCrossfading: Boolean): State<Float> {
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(isCrossfading) {
        if (isCrossfading) {
            sweep.snapTo(0f)
            sweep.animateTo(
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(3200, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
            )
        } else {
            sweep.stop()
            sweep.snapTo(0f)
        }
    }
    return sweep.asState()
}

/**
 * Leaf progress rail that reads [progressProvider] inside [drawBehind], avoiding layout/composition
 * invalidations on every playback tick.
 */
@Composable
internal fun ProgressRail(
    progressProvider: () -> Float,
    color: Color,
    trackColor: Color = Color.Gray.copy(alpha = 0.4f),
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier =
            modifier.drawBehind {
                val fraction = progressProvider().coerceIn(0f, 1f)
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = trackColor,
                    size = size,
                    cornerRadius = radius,
                )
                if (fraction > 0f) {
                    drawRoundRect(
                        color = color,
                        size = Size(width = size.width * fraction, height = size.height),
                        cornerRadius = radius,
                    )
                }
            },
    )
}

/**
 * Collapsed-sheet gate (#587): hidden player surfaces stop collecting playback ticks entirely.
 * On expand the original flow replays its current [StateFlow] value, so visuals are unchanged.
 */
internal fun <T> Flow<T>.skipWhenCollapsed(collapsed: Boolean): Flow<T> =
    if (collapsed) emptyFlow() else this

/** Loading flips only: collectors of this flow recompose solely when buffering starts/stops. */
internal fun Flow<TimeLine>.distinctLoading(): Flow<Boolean> =
    map { it.loading }.distinctUntilChanged()

/**
 * Toolbar play/pause + loading spinner as a leaf (#587): collects only the distinct loading
 * flag, so the surrounding toolbar row no longer re-executes on every 50ms playback tick.
 * Geometry and crossfade are identical to the former inline toolbar blocks in both styles.
 */
@Composable
internal fun ToolbarPlayPauseLeaf(
    timelineFlow: StateFlow<TimeLine>,
    isSheetCollapsed: Boolean,
    isPlaying: Boolean,
    loadingColor: Color,
    playPauseTint: Color = Color.White,
    onPlayPause: () -> Unit,
) {
    val loadingFlow =
        remember(timelineFlow, isSheetCollapsed) {
            timelineFlow.distinctLoading().skipWhenCollapsed(isSheetCollapsed)
        }
    val loading by loadingFlow.collectAsStateWithLifecycle(initialValue = timelineFlow.value.loading)
    Crossfade(targetState = loading, label = "") {
        if (it) {
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = loadingColor,
                    strokeWidth = 3.dp,
                )
            }
        } else {
            PlayPauseButton(isPlaying = isPlaying, tint = playPauseTint, modifier = Modifier.size(48.dp)) {
                onPlayPause()
            }
        }
    }
}

/**
 * Subtitle video surface as a leaf (#587): the only composition that reads playback ticks is
 * this leaf itself (the core surface takes a [TimeLine] value); former inline wrappers in each
 * style recomposed their parent boxes per tick as well. Shared by all styles and fullscreen.
 */
@Composable
internal fun TimelineMediaPlayerViewWithSubtitle(
    timelineFlow: StateFlow<TimeLine>,
    isSheetCollapsed: Boolean,
    playerName: String,
    modifier: Modifier,
    shouldPip: Boolean = false,
    shouldShowSubtitle: Boolean,
    shouldScaleDownSubtitle: Boolean = false,
    lyricsData: Lyrics?,
    translatedLyricsData: Lyrics?,
    isInPipMode: Boolean,
    mainTextStyle: TextStyle,
    translatedTextStyle: TextStyle,
    useTextureView: Boolean = false,
    onFirstFrame: () -> Unit = {},
    surfacePriority: SurfacePriority = SurfacePriority.INLINE,
    showVideoShutter: Boolean? = null,
    useCompanionVideoEngine: Boolean = false,
) {
    val gatedFlow =
        remember(timelineFlow, isSheetCollapsed) { timelineFlow.skipWhenCollapsed(isSheetCollapsed) }
    val timelineState by gatedFlow.collectAsStateWithLifecycle(initialValue = timelineFlow.value)
    MediaPlayerViewWithSubtitle(
        playerName = playerName,
        modifier = modifier,
        shouldPip = shouldPip,
        shouldShowSubtitle = shouldShowSubtitle,
        shouldScaleDownSubtitle = shouldScaleDownSubtitle,
        timelineState = timelineState,
        lyricsData = lyricsData,
        translatedLyricsData = translatedLyricsData,
        isInPipMode = isInPipMode,
        mainTextStyle = mainTextStyle,
        translatedTextStyle = translatedTextStyle,
        useTextureView = useTextureView,
        onFirstFrame = onFirstFrame,
        surfacePriority = surfacePriority,
        showVideoShutter = showVideoShutter,
        useCompanionVideoEngine = useCompanionVideoEngine,
    )
}

/**
 * Whole-second label values for the fullscreen time labels (#587), derived inside the leaf so
 * it recomposes only when the displayed second flips. A negative return is the sentinel for
 * `formatDuration`'s negative input (the "na" string), matching `TimeLine.elapsedLabel` /
 * `lengthLabel` behaviour for unknown/negative totals at any slider fraction.
 */
internal fun timelineTotalLabelSeconds(totalMs: Long): Long =
    if (totalMs < 0L) -1L else totalMs / 1000L

internal fun timelineElapsedLabelSeconds(
    totalMs: Long,
    progressFraction: Float,
): Long {
    val elapsedMs = (totalMs * progressFraction.coerceIn(0f, 1f)).roundToLong()
    return if (elapsedMs < 0L) -1L else elapsedMs / 1000L
}
