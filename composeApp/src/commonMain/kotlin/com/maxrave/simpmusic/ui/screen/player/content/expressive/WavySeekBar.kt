package com.maxrave.simpmusic.ui.screen.player.content.expressive

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import dev.weft.compose.weftPlayheadCanvas
import dev.weft.playhead.WeftPlayheadChannel
import dev.weft.playhead.WeftPlayheadConfig
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Seekable wavy progress bar for the M3 Expressive Now Playing style, built on material3's
 * [LinearWavyProgressIndicator] (stable in the pinned material3 1.12.0-alpha01 artifact).
 *
 * Behavior (same pattern as Metrolist / ArchiveTune / PixelPlayer):
 * - The wave amplitude animates to 1f while playing and flattens to 0f when paused or while
 *   the user is scrubbing, so the line is calm under the finger.
 * - A transparent pointer layer maps taps and horizontal drags to a 0..100 percent scale
 *   (the scale [onSliderChange] / UIEvent.UpdateProgress are built around). While the user
 *   is interacting the displayed fraction comes from the drag, not from the player, so the
 *   bar never fights the position updates that keep streaming in mid-scrub.
 * - The thumb morphs from a Ø14dp circle into a 6×22dp rounded bar while dragging.
 *
 * @param progressFraction current playback progress in 0..1 (shell's sliderValue / 100f).
 * @param onSliderChange scrub callback on the 0..100 scale, called during drag and on tap.
 * @param onSliderChangeFinished called once when the interaction ends (commits the seek).
 */
@Composable
fun WavySeekBar(
    progressFraction: Float,
    isPlaying: Boolean,
    activeColor: Color,
    trackColor: Color,
    thumbColor: Color,
    onSliderChange: (Float) -> Unit,
    onSliderChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    playheadChannel: WeftPlayheadChannel? = null,
) {
    var isInteracting by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var widthPx by remember { mutableIntStateOf(0) }
    val currentOnSliderChange by rememberUpdatedState(onSliderChange)
    val currentOnSliderChangeFinished by rememberUpdatedState(onSliderChangeFinished)

    val displayedFraction = (if (isInteracting) dragFraction else progressFraction).coerceIn(0f, 1f)

    // RAW target only — never a pre-animated value. material3 1.5.0-alpha26's wavy node animates
    // amplitude ITSELF (Increasing/DecreasingAmplitudeAnimationSpec) and its update guard drops
    // any new target while that internal animation is still running. Feeding it an externally
    // tweened value therefore froze the wave near full ripple on pause: the first frame started
    // an internal animation towards ~0.97 and every following frame's smaller target was
    // swallowed by the guard (seen on device). A hard 0f/1f flip recomposes once, the fresh
    // lambda invalidates the node's draw cache, and the built-in spec renders the flatten.
    val targetAmplitude = if (isPlaying && !isInteracting) 1f else 0f
    // 0f = idle circle, 1f = dragging tall bar.
    val thumbMorph by animateFloatAsState(
        targetValue = if (isInteracting) 1f else 0f,
        animationSpec = tween(250),
        label = "wavySeekBarThumbMorph",
    )

    fun fractionAt(x: Float): Float = if (widthPx <= 0) 0f else (x / widthPx).coerceIn(0f, 1f)

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier =
            modifier
                .fillMaxWidth()
                // ~40dp hit area — comfortably taller than the wave itself.
                .height(40.dp)
                .onSizeChanged { widthPx = it.width }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val fraction = fractionAt(offset.x)
                        dragFraction = fraction
                        currentOnSliderChange(fraction * 100f)
                        currentOnSliderChangeFinished()
                    }
                }.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isInteracting = true
                            val fraction = fractionAt(offset.x)
                            dragFraction = fraction
                            currentOnSliderChange(fraction * 100f)
                        },
                        onDragEnd = {
                            isInteracting = false
                            currentOnSliderChangeFinished()
                        },
                        onDragCancel = {
                            isInteracting = false
                            currentOnSliderChangeFinished()
                        },
                        onHorizontalDrag = { change, _ ->
                            // Consume so the artwork pager / vertical sheet underneath never
                            // steal a scrub in progress.
                            change.consume()
                            val fraction = fractionAt(change.position.x)
                            dragFraction = fraction
                            currentOnSliderChange(fraction * 100f)
                        },
                    )
                },
    ) {
        if (playheadChannel != null && !isInteracting) {
            val density = LocalDensity.current
            val wavePath = remember { Path() }
            val strokePx = remember(density) { with(density) { 4.dp.toPx() } }
            val waveStroke = remember(strokePx) { Stroke(width = strokePx, cap = StrokeCap.Round) }
            val thumbBaseWidthPx = remember(density) { with(density) { 14.dp.toPx() } }
            val thumbDragWidthPx = remember(density) { with(density) { 6.dp.toPx() } }
            val thumbBaseHeightPx = remember(density) { with(density) { 14.dp.toPx() } }
            val thumbDragHeightPx = remember(density) { with(density) { 22.dp.toPx() } }
            val wavelengthPx = remember(density) { with(density) { 24.dp.toPx() } }
            val ampMaxPx = remember(density) { with(density) { 3.dp.toPx() } }
            Canvas(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .weftPlayheadCanvas(
                            channel = playheadChannel,
                            config = WeftPlayheadConfig.Sweep,
                        ) { positionMs, durationMs, playing ->
                            val frac =
                                if (durationMs > 0L && positionMs >= 0L) {
                                    (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            val cy = size.height * 0.5f
                            val activeEnd = (size.width * frac).coerceIn(0f, size.width)
                            if (activeEnd < size.width) {
                                drawLine(
                                    color = trackColor,
                                    start = Offset(activeEnd, cy),
                                    end = Offset(size.width, cy),
                                    strokeWidth = strokePx,
                                    cap = StrokeCap.Round,
                                )
                            }
                            if (activeEnd > 0f) {
                                if (!playing) {
                                    drawLine(
                                        color = activeColor,
                                        start = Offset(0f, cy),
                                        end = Offset(activeEnd, cy),
                                        strokeWidth = strokePx,
                                        cap = StrokeCap.Round,
                                    )
                                } else {
                                    wavePath.rewind()
                                    val phase = (positionMs % 1600L) * (2.0 * PI / 1600.0)
                                    val stepPx = (wavelengthPx / 8f).coerceAtLeast(8f)
                                    var x = 0f
                                    var first = true
                                    while (x <= activeEnd) {
                                        val y = cy + (ampMaxPx * sin(x / wavelengthPx * 2.0 * PI - phase)).toFloat()
                                        if (first) {
                                            wavePath.moveTo(x, y)
                                            first = false
                                        } else {
                                            wavePath.lineTo(x, y)
                                        }
                                        x += stepPx
                                    }
                                    drawPath(path = wavePath, color = activeColor, style = waveStroke)
                                }
                            }
                            val tw = thumbBaseWidthPx + (thumbDragWidthPx - thumbBaseWidthPx) * thumbMorph
                            val th = thumbBaseHeightPx + (thumbDragHeightPx - thumbBaseHeightPx) * thumbMorph
                            val tx = ((size.width - tw) * frac).coerceIn(0f, (size.width - tw).coerceAtLeast(0f))
                            drawRoundRect(
                                color = thumbColor,
                                topLeft = Offset(tx, cy - th * 0.5f),
                                size = Size(tw, th),
                                cornerRadius = CornerRadius(tw * 0.5f, tw * 0.5f),
                            )
                        },
            ) {}
        } else {
            LinearWavyProgressIndicator(
                progress = { displayedFraction },
                color = activeColor,
                trackColor = trackColor,
                // No wave on the empty part of the track, and none at progress 0.
                amplitude = { p -> if (p > 0f) targetAmplitude else 0f },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.Center),
            )
            // Thumb: Ø14dp circle morphing to a 6×22dp rounded bar while dragging.
            val thumbWidthDp = (14f + (6f - 14f) * thumbMorph).dp
            val thumbHeightDp = (14f + (22f - 14f) * thumbMorph).dp
            Box(
                modifier =
                    Modifier
                        .offset {
                            val thumbWidthPx = thumbWidthDp.toPx()
                            IntOffset(
                                x = ((widthPx - thumbWidthPx) * displayedFraction).roundToInt(),
                                y = 0,
                            )
                        }.size(width = thumbWidthDp, height = thumbHeightDp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(thumbColor),
            )
        }
    }
}
