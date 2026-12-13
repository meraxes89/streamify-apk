package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.isFinished
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.flow.first

/**
 * Skip next/previous conveyor choreography, ported from BitChord's
 * `PlayerSkipMotion` (GPL-3.0; maintainer-directed kang for #538 — behaviour
 * and constants preserved, Streamify `ImageVector` icons in place of Compose
 * Resources drawables).
 *
 * Progress is elapsed time / 600ms on an isolated tap; only a retarget changes
 * its speed. All geometry comes from the existing icon, never a new triangle.
 *
 * Streamify adaptation: `SimpIcons.FastForward`/`FastRewind` open their second
 * contour with a *relative* move, so [SkipArrows] re-anchors that move to the
 * first contour's start point before splitting (BitChord's drawables open with
 * an absolute move and need no fix).
 */
private object SkipMotion {
    const val DURATION_MS = 600

    // Give FRONT 210ms: gentler initial acceleration and smaller adjacent-frame
    // changes at every refresh rate, without retiming SURVIVOR or NEW.
    const val FRONT_GONE = 0.35f
    const val SETTLED = 0.90f
    const val NEW_ONSET = 0.28f
    const val CIRCLE_DIAMETER = 1.7f
    const val CIRCLE_ALPHA = 0.08f

    // A broad, uniform translucent disc; soften only the outer 8% of its radius.
    const val CIRCLE_FEATHER_START = 0.92f
    const val CIRCLE_IN_MS = 45
    const val CIRCLE_OUT_MS = 100
    const val CIRCLE_HOLD_MS = 125

    // A cubic Hermite easing with start slope <= 2 and end slope 1 is monotone.
    const val MAX_START_SLOPE = 2f
    const val MILLIS_PER_SECOND = 1000f
}

/** Visual intent only. The owner still calls its original playback action on click. */
class PlayerSkipMotion internal constructor(
    internal val active: State<Boolean>,
    internal val reduceMotion: State<Boolean>,
) {
    // AnimationState retains the last frame time as well as value/velocity on
    // cancellation. Retargets can continue without another zero-time frame.
    internal var cycles by mutableStateOf(AnimationState(0f))
    internal var requestedCycles by mutableIntStateOf(0)
    internal var targetCycles by mutableStateOf(0f)

    fun onTap() {
        targetCycles = playerSkipTarget(cycles.value, targetCycles)
        requestedCycles++
    }
}

internal fun hasPendingSkipMotion(
    cycles: Float,
    targetCycles: Float,
): Boolean = cycles < targetCycles

/** Keep the interrupted cycle and at most one pending cycle, never a tap backlog. */
internal fun playerSkipTarget(
    cycles: Float,
    target: Float,
): Float {
    val boundary = cycles - cycles % 1f + 1f
    return if (cycles < target) boundary + 1f else boundary
}

@Composable
fun rememberPlayerSkipMotion(
    active: Boolean,
    reduceMotion: Boolean,
): PlayerSkipMotion {
    val foreground by rememberIsForeground()
    val activeState = rememberUpdatedState(active && foreground)
    val reduceMotionState = rememberUpdatedState(reduceMotion)
    val motion = remember { PlayerSkipMotion(activeState, reduceMotionState) }
    LaunchedEffect(motion.requestedCycles, active, foreground, reduceMotion) {
        val cycles = motion.cycles
        val target = motion.targetCycles
        val distance = target - cycles.value
        if (!active || !foreground || reduceMotion) {
            // Consume hidden/reduced-motion taps with no old clock to replay.
            motion.cycles = AnimationState(target)
        } else if (distance > 0f) {
            val continuing = !cycles.isFinished
            val velocity =
                if (continuing && cycles.velocity > 0f) {
                    cycles.velocity
                } else {
                    distance * SkipMotion.MILLIS_PER_SECOND / SkipMotion.DURATION_MS
                }
            // Finish within one tap window, even when several taps coalesce into
            // one frame. Shorten it if needed to retain velocity without overshoot.
            val duration =
                minOf(
                    SkipMotion.DURATION_MS,
                    (SkipMotion.MAX_START_SLOPE * distance * SkipMotion.MILLIS_PER_SECOND / velocity)
                        .toInt(),
                ).coerceAtLeast(1)
            val slope =
                (velocity * duration / (distance * SkipMotion.MILLIS_PER_SECOND))
                    .coerceIn(0f, SkipMotion.MAX_START_SLOPE)
            cycles.animateTo(
                targetValue = target,
                animationSpec =
                    tween(
                        durationMillis = duration,
                        easing =
                            Easing { t ->
                                // Hermite(0, 1, slope, 1). At slope=1 this is exactly linear.
                                (slope - 1f) * t * t * t + 2f * (1f - slope) * t * t + slope * t
                            },
                    ),
                // Use the interrupted frame's timestamp, not a fresh frame at
                // play time zero. The Hermite slope above carries its speed.
                sequentialAnimation = continuing,
            )
        }
    }
    return motion
}

internal data class SkipPose(
    val frontScale: Float,
    val frontAlpha: Float,
    val survivorTravel: Float,
    val newScale: Float,
    val newAlpha: Float,
)

/** Pure, non-overshooting conveyor pose; endpoint contours are the original slots. */
internal fun playerSkipPose(progress: Float): SkipPose {
    val p = progress.coerceIn(0f, 1f)
    val contraction = (p / SkipMotion.FRONT_GONE).coerceIn(0f, 1f)
    val frontScale = 1f - skipSmoothStep(contraction)
    // Scale already reduces visible area quadratically. Fade later so FRONT
    // remains a recognizable triangle through the middle of its contraction.
    val frontAlpha = 1f - skipSmoothStep(contraction * contraction)
    val travel = skipTravel(p / SkipMotion.SETTLED)
    val growth =
        skipSmoothStep(
            (p - SkipMotion.NEW_ONSET) / (SkipMotion.SETTLED - SkipMotion.NEW_ONSET),
        )
    return SkipPose(frontScale, frontAlpha, travel, growth, growth)
}

private fun skipSmoothStep(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun skipTravel(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    // One cubic Hermite trip (start slope 1, end slope 0): less front-loaded
    // than the old quadratic, without a midpoint stop or endpoint overshoot.
    return t + t * t * (1f - t)
}

/**
 * Use the original icon at rest, including the final 10% of each cycle.
 * During motion, split its actual contours, not clipped halves of the icon.
 */
@Composable
fun PlayerSkipGlyph(
    motion: PlayerSkipMotion,
    vector: ImageVector,
    contentDescription: String,
    tint: Color,
    modifier: Modifier = Modifier,
    previous: Boolean = false,
) {
    // A vector whose root is empty would crash the split below; the untouched
    // icon is the safe surface during any such placeholder state.
    val pathNode = vector.root.firstOrNull() as? VectorPath
    if (pathNode == null || vector.viewportWidth <= 0f || vector.viewportHeight <= 0f) {
        Icon(
            imageVector = vector,
            contentDescription = contentDescription,
            tint = tint,
            modifier = modifier,
        )
        return
    }
    val nodes = pathNode.pathData
    // Built once per vector and kept across recompositions.
    val arrows = remember(nodes, previous) { SkipArrows(nodes, previous) }
    Icon(
        imageVector = vector,
        contentDescription = contentDescription,
        tint = tint,
        modifier =
            modifier
                // Isolate per-frame path redraws strictly to the glyph layer so parent press
                // disc / IconButton / Row layers never re-record during the 600ms conveyor.
                .graphicsLayer()
                .drawWithContent {
                val p = motion.cycles.value % 1f
                if (!motion.active.value || motion.reduceMotion.value || p == 0f || p >= SkipMotion.SETTLED) {
                    drawContent()
                } else {
                    val pose = playerSkipPose(p)
                    // Nothing here allocates or rebuilds a Path: every frame is three
                    // draws of two cached paths under canvas transforms.
                    scale(size.width / vector.viewportWidth, size.height / vector.viewportHeight, pivot = Offset.Zero) {
                        if (pose.frontAlpha > 0f && pose.frontScale > 0f) {
                            scale(pose.frontScale, pivot = arrows.frontCenter) {
                                drawPath(arrows.front, tint, alpha = pose.frontAlpha)
                            }
                        }
                        // The two arrowheads are the same contour shifted along the
                        // travel axis, so the trailing one is translated rather than
                        // re-interpolated node by node.
                        translate(arrows.shiftX * pose.survivorTravel, arrows.shiftY * pose.survivorTravel) {
                            drawPath(arrows.back, tint)
                        }
                        if (pose.newAlpha > 0f && pose.newScale > 0f) {
                            scale(pose.newScale, pivot = arrows.backCenter) {
                                drawPath(arrows.back, tint, alpha = pose.newAlpha)
                            }
                        }
                    }
                }
            },
    )
}

/**
 * The icon's two arrowhead contours, split once at its last move.
 *
 * [previous] picks the leading contour by travel direction (rightmost for
 * next, leftmost for previous) rather than trusting node order. Streamify's
 * icons open the second contour with a relative move from the first contour's
 * close point, so that move is re-anchored to an absolute one first.
 */
internal class SkipArrows(
    nodes: List<PathNode>,
    previous: Boolean,
) {
    val back: Path
    val front: Path
    val backCenter: Offset
    val frontCenter: Offset
    val shiftX: Float
    val shiftY: Float

    init {
        val split = nodes.indexOfLast { it is PathNode.MoveTo || it is PathNode.RelativeMoveTo }
        val firstNodes = nodes.subList(0, split)
        val secondNodes = reanchoredSecondContour(firstNodes, nodes.subList(split, nodes.size))
        val firstPath = firstNodes.toPath()
        val secondPath = secondNodes.toPath()
        val firstCenter = firstPath.getBounds().center
        val secondCenter = secondPath.getBounds().center
        // Leading contour = the one furthest along the travel direction.
        val leadingIsSecond = if (previous) secondCenter.x < firstCenter.x else secondCenter.x > firstCenter.x
        back = if (leadingIsSecond) firstPath else secondPath
        front = if (leadingIsSecond) secondPath else firstPath
        backCenter = if (leadingIsSecond) firstCenter else secondCenter
        frontCenter = if (leadingIsSecond) secondCenter else firstCenter
        shiftX = frontCenter.x - backCenter.x
        shiftY = frontCenter.y - backCenter.y
    }
}

/**
 * Re-anchors a leading relative move to the first contour's start point (the
 * point the first contour closes back to). Absolute opens pass through as-is.
 */
private fun reanchoredSecondContour(
    firstNodes: List<PathNode>,
    secondNodes: List<PathNode>,
): List<PathNode> {
    val head = secondNodes.firstOrNull() as? PathNode.RelativeMoveTo ?: return secondNodes
    val start = firstNodes.firstOrNull() as? PathNode.MoveTo ?: return secondNodes
    val anchored = PathNode.MoveTo(start.x + head.dx, start.y + head.dy)
    return listOf(anchored) + secondNodes.subList(1, secondNodes.size)
}

/** Expanded player only. No pointer handler, touch target, or semantics changes. */
@Composable
internal fun Modifier.playerSkipPressCircle(
    motion: PlayerSkipMotion,
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
    tint: Color,
    glyphSize: Dp,
    diameter: Dp,
): Modifier =
    playerPressCircle(
        interactionSource = interactionSource,
        trigger = motion.requestedCycles,
        enabled = enabled && motion.active.value,
        reduceMotion = motion.reduceMotion.value,
        tint = tint,
        glyphSize = glyphSize,
        diameter = diameter,
        // Keep the short press response (~270ms), not a 600ms pressed disc.
        minimumHoldMs = SkipMotion.CIRCLE_HOLD_MS,
        // Read targetCycles inside the lambda so tapping never forces a composition read here.
        hasMotion = { hasPendingSkipMotion(motion.cycles.value, motion.targetCycles) },
        settled = { true },
    )

/** Draw-only feedback shared by expanded transport controls, never mini buttons. */
@Composable
internal fun Modifier.playerPressCircle(
    interactionSource: MutableInteractionSource,
    trigger: Int,
    enabled: Boolean,
    reduceMotion: Boolean,
    tint: Color,
    glyphSize: Dp,
    diameter: Dp,
    hasMotion: () -> Boolean,
    settled: () -> Boolean,
    minimumHoldMs: Int = 0,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val foreground by rememberIsForeground()
    val opacity = remember { Animatable(0f) }
    val hold = remember { Animatable(0f) }
    var consumedTrigger by remember { mutableIntStateOf(trigger) }
    // Updated lambdas let playback change while the same press response awaits
    // the morph's first rise, without restarting the circle or its minimum hold.
    val currentSettled by rememberUpdatedState(settled)
    LaunchedEffect(pressed, trigger, foreground, enabled, reduceMotion) {
        val clicked = trigger != consumedTrigger
        consumedTrigger = trigger
        if (!foreground || !enabled || reduceMotion) {
            opacity.snapTo(0f)
        } else if (pressed || clicked || hasMotion()) {
            opacity.animateTo(1f, tween(SkipMotion.CIRCLE_IN_MS, easing = LinearOutSlowInEasing))
            if (!pressed) {
                if (minimumHoldMs > 0) {
                    // An animation-clock hold, not wall-clock delay: duration
                    // scale zero must collapse the whole response immediately.
                    hold.snapTo(0f)
                    hold.animateTo(1f, tween(minimumHoldMs))
                }
                snapshotFlow { currentSettled() }.first { it }
                opacity.animateTo(0f, tween(SkipMotion.CIRCLE_OUT_MS))
            }
        } else {
            // Cancelled presses never request a conveyor cycle or playback.
            opacity.animateTo(0f, tween(SkipMotion.CIRCLE_OUT_MS))
        }
    }
    return drawWithCache {
        // The transport row leaves room for a disc just outside the skip touch
        // box. Enlarge drawing only, never the glyph, layout, or hit target.
        val circleSize = minOf(diameter.toPx(), glyphSize.toPx() * SkipMotion.CIRCLE_DIAMETER)
        val radius = circleSize / 2f
        val fill = tint.copy(alpha = tint.alpha * SkipMotion.CIRCLE_ALPHA)
        val brush =
            Brush.radialGradient(
                0f to fill,
                SkipMotion.CIRCLE_FEATHER_START to fill,
                1f to tint.copy(alpha = 0f),
                center = Offset(size.width / 2f, size.height / 2f),
                radius = radius,
            )
        onDrawBehind {
            if (enabled && foreground && !reduceMotion) {
                drawCircle(brush, radius = radius, alpha = opacity.value)
            }
        }
    }
}