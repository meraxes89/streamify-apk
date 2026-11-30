package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Configuration for [FelicityIndication], modelled on Felicity's `FelicityRippleDrawable`:
 * slow sticky growth while pressed (`pressGrowDurationMs`, `pressTargetFraction`) and
 * an adaptive burst + fade on release (`minReleaseDurationMs..maxReleaseDurationMs`).
 */
data class FelicityRippleConfig(
    val startColor: Color = Color(0xFF808080),
    val endColor: Color = Color.White,
    val cornerRadius: Dp = 0.dp,
    val pressGrowDurationMs: Int = 850,
    val minReleaseDurationMs: Int = 360,
    val maxReleaseDurationMs: Int = 420,
    val pressTargetFraction: Float = 0.75f,
    val pressInitialFraction: Float = 0.25f,
    val minVisibleFraction: Float = 0.12f,
    val maxAlpha: Float = 0.25f,
)

/**
 * Computes the adaptive release duration based on remaining distance to `maxRadius`
 * using `sqrt` for perceptual uniformity, matching `FelicityRippleDrawable.startRelease`.
 */
internal fun computeAdaptiveReleaseDurationMs(
    currentRadius: Float,
    maxRadius: Float,
    minMs: Int,
    maxMs: Int,
): Int {
    if (maxRadius <= 0f) return minMs
    val remaining = (maxRadius - currentRadius).coerceAtLeast(0f)
    val remainingFraction = (remaining / maxRadius).coerceIn(0f, 1f)
    val scaled = minMs + (maxMs - minMs) * sqrt(remainingFraction)
    return scaled.roundToInt().coerceIn(minMs, maxMs)
}

/**
 * Two-stage sticky ripple [IndicationNodeFactory] matching Felicity's `FelicityRippleDrawable`.
 */
class FelicityIndication(
    private val config: FelicityRippleConfig = FelicityRippleConfig(),
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode =
        FelicityIndicationNode(interactionSource, config)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FelicityIndication) return false
        return config == other.config
    }

    override fun hashCode(): Int = config.hashCode()
}

private class FelicityIndicationNode(
    private val interactionSource: InteractionSource,
    private val config: FelicityRippleConfig,
) : Modifier.Node(), DrawModifierNode {

    private val radiusAnim = Animatable(0f)
    private val releaseProgress = Animatable(0f)
    private val pressColorFraction = Animatable(0f)

    private var hotspot: Offset? = null
    private var lastMaxRadius: Float = 0f
    private var isPressed: Boolean = false
    private var isReleasing: Boolean = false
    private var releaseStartRadius: Float = 0f
    private var releaseStartColor: Color = config.startColor
    private var reachedTargetColor: Boolean = false
    private var activeJob: Job? = null

    private val clipPath = Path()

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> startPress(interaction.pressPosition)
                    is PressInteraction.Release -> startRelease()
                    is PressInteraction.Cancel -> startRelease()
                }
            }
        }
    }

    private fun startPress(position: Offset) {
        activeJob?.cancel()
        hotspot = position
        isPressed = true
        isReleasing = false
        val maxR = lastMaxRadius
        activeJob = coroutineScope.launch {
            pressColorFraction.snapTo(0f)
            if (maxR > 0f) {
                launch {
                    radiusAnim.snapTo(maxR * config.pressInitialFraction)
                    radiusAnim.animateTo(
                        targetValue = maxR * config.pressTargetFraction,
                        animationSpec = tween(
                            durationMillis = config.pressGrowDurationMs,
                            easing = PRESS_GROW_EASING,
                        ),
                    )
                }
            }
            pressColorFraction.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = config.pressGrowDurationMs,
                    easing = PRESS_GROW_EASING,
                ),
            )
        }
        invalidateDraw()
    }

    private fun startRelease() {
        if (!isPressed && !isReleasing) return
        activeJob?.cancel()
        isPressed = false
        isReleasing = true
        val maxR = lastMaxRadius
        val minVisible = maxR * config.minVisibleFraction
        val startR = max(radiusAnim.value, minVisible)
        releaseStartRadius = startR
        releaseStartColor = lerp(config.startColor, config.endColor, pressColorFraction.value)
        reachedTargetColor = maxR > 0f && startR >= maxR * config.pressTargetFraction * 0.98f

        val duration = computeAdaptiveReleaseDurationMs(
            currentRadius = startR,
            maxRadius = maxR,
            minMs = config.minReleaseDurationMs,
            maxMs = config.maxReleaseDurationMs,
        )

        activeJob = coroutineScope.launch {
            releaseProgress.snapTo(0f)
            releaseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = duration,
                    easing = MotionCurves.DecelerateCubicEasing,
                ),
            )
            isReleasing = false
            radiusAnim.snapTo(0f)
            pressColorFraction.snapTo(0f)
            invalidateDraw()
        }
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()

        val center = hotspot ?: Offset(size.width / 2f, size.height / 2f)
        val dx = max(center.x, size.width - center.x)
        val dy = max(center.y, size.height - center.y)
        val maxR = hypot(dx, dy)
        lastMaxRadius = maxR

        if (!isPressed && !isReleasing) return

        val currentRadius: Float
        val drawColor: Color

        if (isReleasing) {
            val t = releaseProgress.value
            currentRadius = releaseStartRadius + (maxR - releaseStartRadius) * t
            drawColor = if (!reachedTargetColor) {
                val blendPortion = 0.35f
                if (t < blendPortion) {
                    val bt = (t / blendPortion).coerceIn(0f, 1f)
                    lerp(releaseStartColor, config.endColor, bt).copy(alpha = config.maxAlpha)
                } else {
                    val fadeT = ((t - blendPortion) / (1f - blendPortion)).coerceIn(0f, 1f)
                    config.endColor.copy(alpha = config.maxAlpha * (1f - fadeT))
                }
            } else {
                config.endColor.copy(alpha = config.maxAlpha * (1f - t))
            }
        } else {
            // While held: if radiusAnim hasn't started with maxR yet (first frame), use minVisible
            val targetR = radiusAnim.value
            currentRadius = if (targetR > 0f) targetR else maxR * config.minVisibleFraction
            drawColor = lerp(config.startColor, config.endColor, pressColorFraction.value)
                .copy(alpha = config.maxAlpha)
        }

        if (currentRadius <= 0f || drawColor.alpha <= 0f) return

        val cornerPx = config.cornerRadius.toPx()
        clipPath.reset()
        if (cornerPx > 0f) {
            clipPath.addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                ),
            )
        } else {
            clipPath.addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        }

        clipPath(clipPath) {
            drawCircle(
                color = drawColor,
                radius = currentRadius,
                center = center,
            )
        }
    }
}

private val PRESS_GROW_EASING = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
