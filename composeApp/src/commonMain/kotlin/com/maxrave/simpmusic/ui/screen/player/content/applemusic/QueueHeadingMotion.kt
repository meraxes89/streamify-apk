package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal const val QUEUE_HANDOFF_OUT_MS = 80
internal const val QUEUE_HANDOFF_IN_MS = 120
internal const val QUEUE_HANDOFF_MS = QUEUE_HANDOFF_OUT_MS + QUEUE_HANDOFF_IN_MS
private val queueGeometryEasing = CubicBezierEasing(0.35f, 0f, 0.65f, 1f)

internal data class QueueHeadingWidths(
    val target: Int,
    val available: Int,
)

/**
 * Pure-KMP port of BitChord's `QueueHeadingLayout`.
 * Measures the final action strip footprint separately from the animating strip so the heading
 * never ellipsizes or jumps mid-handoff.
 */
@Composable
internal fun QueueHeadingLayout(
    modifier: Modifier,
    reduceAnimation: Boolean,
    textEndGap: Dp = 0.dp,
    anchorTextToTop: Boolean = false,
    actions: @Composable (animate: Boolean) -> Unit,
    text: @Composable (width: QueueHeadingWidths) -> Unit,
) {
    val minimumTouch = LocalMinimumInteractiveComponentSize.current
    val actionLine = if (minimumTouch.value > 40f) minimumTouch else 40.dp
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val actionStrip = subcompose("actions") { Box { actions(!reduceAnimation) } }.single().measure(loose)
        val targetWidth =
            if (reduceAnimation) {
                actionStrip.width
            } else {
                subcompose("action target") { Box(Modifier.clearAndSetSemantics {}) { actions(false) } }
                    .single()
                    .measure(loose)
                    .width
            }
        val endGap = textEndGap.roundToPx()
        val textWidth = (constraints.maxWidth - targetWidth - endGap).coerceAtLeast(0)
        val visibleWidth = (constraints.maxWidth - actionStrip.width - endGap).coerceAtLeast(0)
        val widths = QueueHeadingWidths(target = textWidth, available = visibleWidth)
        val copy = subcompose("text") { Box { text(widths) } }.single().measure(loose)
        if (anchorTextToTop) {
            val center = maxOf(copy.height, actionLine.roundToPx()) / 2
            val textY = (center - copy.height / 2).coerceAtLeast(0)
            val actionY = (center - actionStrip.height / 2).coerceAtLeast(0)
            val height =
                maxOf(textY + copy.height, actionY + actionStrip.height)
                    .coerceIn(constraints.minHeight, constraints.maxHeight)
            return@SubcomposeLayout layout(constraints.maxWidth, height) {
                copy.placeRelative(0, textY)
                actionStrip.placeRelative(constraints.maxWidth - actionStrip.width, actionY)
            }
        }
        val height = maxOf(copy.height, actionStrip.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(constraints.maxWidth, height) {
            copy.placeRelative(0, (height - copy.height) / 2)
            actionStrip.placeRelative(constraints.maxWidth - actionStrip.width, (height - actionStrip.height) / 2)
        }
    }
}

private data class QueueTextKey(
    val text: String,
    val lineEnds: List<Int>,
)

private data class QueueTextFrame(
    val key: QueueTextKey,
    val layout: TextLayoutResult,
)

/**
 * Pure-KMP port of BitChord's `QueueHeadingText`.
 * Fades the previous label out over 80 ms (`FastOutLinearInEasing`), then reveals the incoming
 * label over 120 ms (`LinearOutSlowInEasing`) once space is actually available.
 */
@Composable
internal fun QueueHeadingText(
    text: String,
    width: QueueHeadingWidths,
    style: TextStyle,
    color: Color,
    reduceAnimation: Boolean,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    modifier: Modifier = Modifier,
) {
    if (reduceAnimation) {
        Text(
            text = text,
            modifier = modifier.widthIn(max = with(LocalDensity.current) { width.target.toDp() }),
            color = color,
            style = style,
            maxLines = maxLines,
            overflow = overflow,
        )
        return
    }
    val measurer = rememberTextMeasurer()
    val measured =
        measurer.measure(
            text = text,
            style = style,
            maxLines = maxLines,
            overflow = overflow,
            constraints = Constraints(maxWidth = width.target),
        )
    val target =
        remember(text, measured) {
            QueueTextFrame(
                key = QueueTextKey(text, List(measured.lineCount) { measured.getLineEnd(it, visibleEnd = true) }),
                layout = measured,
            )
        }
    var shown by remember { mutableStateOf(target) }
    val opacity = remember { Animatable(1f) }
    val height = remember { Animatable(measured.size.height.toFloat()) }
    val available by rememberUpdatedState(width.available)
    val frame = if (shown.key == target.key) target else shown
    SideEffect { if (shown.key == target.key) shown = target }

    LaunchedEffect(target.key, width.target, measured.size.height) {
        val targetHeight = target.layout.size.height.toFloat()
        if (shown.key != target.key) {
            coroutineScope {
                launch {
                    height.animateTo(
                        maxOf(height.value, targetHeight),
                        tween(QUEUE_HANDOFF_OUT_MS, easing = queueGeometryEasing),
                    )
                }
                opacity.animateTo(0f, tween(QUEUE_HANDOFF_OUT_MS, easing = FastOutLinearInEasing))
            }
            shown = target
        }
        coroutineScope {
            if (height.value != targetHeight) {
                launch {
                    height.animateTo(targetHeight, tween(QUEUE_HANDOFF_IN_MS, easing = queueGeometryEasing))
                }
            }
            if (opacity.value < 1f) {
                if (available > 0 && available < target.layout.size.width) {
                    kotlinx.coroutines.withTimeoutOrNull(QUEUE_HANDOFF_IN_MS.toLong()) {
                        snapshotFlow { available >= target.layout.size.width || available <= 0 }.first { it }
                    }
                }
                opacity.animateTo(1f, tween(QUEUE_HANDOFF_IN_MS, easing = LinearOutSlowInEasing))
            }
        }
    }

    val label = AnnotatedString(text)
    Layout(
        modifier
            .semantics { this.text = label }
            .drawBehind {
                val alpha = opacity.value
                val glyphSize = frame.layout.size
                if (alpha > 0f && glyphSize.width <= size.width && glyphSize.height <= size.height) {
                    drawText(frame.layout, color = color, alpha = alpha)
                }
            },
    ) { _, constraints ->
        val frameSize = frame.layout.size
        val layoutWidth = frameSize.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight =
            maxOf(frameSize.height, height.value.roundToInt())
                .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {}
    }
}

/**
 * Animates a trailing contextual action's footprint width (80 ms out / 120 ms in) and scales the
 * button cleanly inside its own bounds (`0.84f + 0.16f * p`).
 */
@Composable
internal fun QueueHeadingAction(
    visible: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (interactive: Boolean) -> Unit,
) {
    if (!animate) {
        if (visible) Box(modifier) { content(true) }
        return
    }
    val occupancy =
        animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec =
                tween(
                    durationMillis = if (visible) QUEUE_HANDOFF_IN_MS else QUEUE_HANDOFF_OUT_MS,
                    delayMillis = if (visible) QUEUE_HANDOFF_OUT_MS else 0,
                    easing = queueGeometryEasing,
                ),
            label = "queueActionFootprint",
        )
    val occupied by remember(occupancy) { derivedStateOf { occupancy.value > 0f } }
    if (!visible && !occupied) return
    Box(
        modifier.layout { measurable, constraints ->
            val button = measurable.measure(constraints)
            val p = occupancy.value
            val w = (button.width * p).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
            val h = button.height.coerceIn(constraints.minHeight, constraints.maxHeight)
            val origin = TransformOrigin(if (layoutDirection == LayoutDirection.Ltr) 1f else 0f, 0.5f)
            layout(w, h) {
                if (p == 1f) {
                    button.placeRelative(0, 0)
                } else if (w > 0 && h > 0 && button.width > 0 && button.height > 0) {
                    button.placeRelativeWithLayer(w - button.width, (h - button.height) / 2) {
                        alpha = p
                        val s = 0.84f + 0.16f * p
                        scaleX = s
                        scaleY = s
                        transformOrigin = origin
                    }
                }
            }
        },
    ) {
        Box(if (visible) Modifier else Modifier.clearAndSetSemantics {}) { content(visible && occupied) }
    }
}

/**
 * Animates a queue section row's real layout height and alpha smoothly (200 ms `FastOutSlowInEasing`)
 * so entering/retiring sections never overlap live rows.
 */
internal fun Modifier.queueSectionPresence(
    visible: Boolean,
    reduceAnimation: Boolean,
): Modifier =
    composed {
        val target = if (visible) 1f else 0f
        val presence by
            if (reduceAnimation) {
                rememberUpdatedState(target)
            } else {
                animateFloatAsState(
                    targetValue = target,
                    animationSpec = tween(durationMillis = QUEUE_HANDOFF_MS, easing = FastOutSlowInEasing),
                    label = "queueSectionPresence",
                )
            }
        clipToBounds()
            .layout { measurable, constraints ->
                val row = measurable.measure(constraints)
                val h = (row.height * presence).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
                layout(row.width, h) { row.placeRelative(0, 0) }
            }.graphicsLayer { alpha = presence }
    }
