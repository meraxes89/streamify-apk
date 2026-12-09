package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.repeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.isActive

/**
 * Geometry, opacity, and timing tokens for [ExpressiveCornerBackdrop].
 *
 * Mirrors [com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTokens] and
 * [com.maxrave.simpmusic.ui.screen.home.wrapped.WrappedTokens]: zero literal colors or font sizes;
 * all colors resolve dynamically from [MaterialTheme.colorScheme].
 */
object ExpressiveCornerBackdropTokens {
    val StrokeWidth = 1.5.dp

    const val FLOWER_WIDTH_FRACTION = 1.15f
    const val FLOWER_HEIGHT_FRACTION = 0.9f
    const val FLOWER_CENTER_X_FRACTION = 0.8f
    const val FLOWER_TOP_OFFSET_BASE = 0.48f
    const val FLOWER_TOP_OFFSET_DRIFT = 0.12f
    const val FLOWER_ROTATION_DEGREES = 45f

    const val FLOWER_TINT_ALPHA_DARK = 0.10f
    const val FLOWER_TINT_ALPHA_LIGHT = 0.06f

    const val OVAL_WIDTH_FRACTION = 2.3f
    const val OVAL_HEIGHT_FRACTION = 1.3f
    const val OVAL_LEFT_FRACTION = -0.7f
    const val OVAL_TOP_BASE = 0.43f
    const val OVAL_TOP_DRIFT = 0.04f
    const val OVAL_PIVOT_X_FRACTION = 0.2f
    const val OVAL_PIVOT_Y_FRACTION = 0.85f
    const val OVAL_ROTATION_START_DEGREES = -24f
    const val OVAL_ROTATION_DELTA_DEGREES = 8f

    const val ENTRANCE_DURATION_MS = 1000
    const val AMBIENT_CYCLE_DURATION_MS = 9000
    const val IDLE_REPEAT_COUNT = 2

    /** Returns the theme-adaptive primary tint alpha for the corner flower fill. */
    fun flowerTintAlpha(isDark: Boolean): Float =
        if (isDark) FLOWER_TINT_ALPHA_DARK else FLOWER_TINT_ALPHA_LIGHT
}

/** Pure geometric transform snapshot for [ExpressiveCornerBackdrop] at a normalized [progress]. */
@Immutable
internal data class CornerBackdropGeometry(
    val flowerDiameter: Float,
    val flowerTranslateX: Float,
    val flowerTranslateY: Float,
    val flowerRotationDegrees: Float,
    val ovalLeft: Float,
    val ovalTop: Float,
    val ovalWidth: Float,
    val ovalHeight: Float,
    val ovalPivotX: Float,
    val ovalPivotY: Float,
    val ovalRotationDegrees: Float,
)

/**
 * Computes deterministic draw coordinates and rotations for the corner flower and sweeping oval
 * from viewport dimensions `(width, height)` and normalized animation `progress` (`0f..1f`).
 */
internal fun computeCornerBackdropGeometry(
    width: Float,
    height: Float,
    progress: Float,
): CornerBackdropGeometry {
    val p = progress.coerceIn(0f, 1f)
    val diameter =
        minOf(
            width * ExpressiveCornerBackdropTokens.FLOWER_WIDTH_FRACTION,
            height * ExpressiveCornerBackdropTokens.FLOWER_HEIGHT_FRACTION,
        )
    return CornerBackdropGeometry(
        flowerDiameter = diameter,
        flowerTranslateX = width * ExpressiveCornerBackdropTokens.FLOWER_CENTER_X_FRACTION - diameter / 2f,
        flowerTranslateY =
            -diameter * (
                ExpressiveCornerBackdropTokens.FLOWER_TOP_OFFSET_BASE -
                    p * ExpressiveCornerBackdropTokens.FLOWER_TOP_OFFSET_DRIFT
                ),
        flowerRotationDegrees = p * ExpressiveCornerBackdropTokens.FLOWER_ROTATION_DEGREES,
        ovalLeft = width * ExpressiveCornerBackdropTokens.OVAL_LEFT_FRACTION,
        ovalTop =
            height * (
                ExpressiveCornerBackdropTokens.OVAL_TOP_BASE +
                    p * ExpressiveCornerBackdropTokens.OVAL_TOP_DRIFT
                ),
        ovalWidth = width * ExpressiveCornerBackdropTokens.OVAL_WIDTH_FRACTION,
        ovalHeight = height * ExpressiveCornerBackdropTokens.OVAL_HEIGHT_FRACTION,
        ovalPivotX = width * ExpressiveCornerBackdropTokens.OVAL_PIVOT_X_FRACTION,
        ovalPivotY = height * ExpressiveCornerBackdropTokens.OVAL_PIVOT_Y_FRACTION,
        ovalRotationDegrees =
            ExpressiveCornerBackdropTokens.OVAL_ROTATION_START_DEGREES +
                p * ExpressiveCornerBackdropTokens.OVAL_ROTATION_DELTA_DEGREES,
    )
}

/** Determines whether backdrop motion should run given activity lifecycle and system motion scale. */
internal fun isBackdropMotionAllowed(
    lifecycleResumed: Boolean,
    motionDurationScale: Float,
): Boolean = lifecycleResumed && motionDurationScale > 0f

/** Returns true when [nextProgress] differs enough from [lastProgress] to require re-tessellating the morph path. */
internal fun shouldRebuildMorphPath(
    lastProgress: Float,
    nextProgress: Float,
    epsilon: Float = 0.0005f,
): Boolean = lastProgress.isNaN() || kotlin.math.abs(nextProgress - lastProgress) > epsilon

/**
 * Drives normalized `0f..1f` progress for [ExpressiveCornerBackdrop].
 *
 * Runs a fast entrance sweep (`0f -> 1f` over [entranceDurationMs]) or bounded ambient cycle, and
 * keeps gently oscillating while [keepAliveWhileBusy] is true (e.g., background auth/init).
 * Respects both [Lifecycle.State.RESUMED] and system [MotionDurationScale].
 */
@Composable
fun rememberCornerBackdropProgress(
    keepAliveWhileBusy: Boolean,
    runEntranceFirst: Boolean,
    entranceDurationMs: Int = ExpressiveCornerBackdropTokens.ENTRANCE_DURATION_MS,
): Float =
    rememberCornerBackdropProgressState(
        keepAliveWhileBusy = keepAliveWhileBusy,
        runEntranceFirst = runEntranceFirst,
        entranceDurationMs = entranceDurationMs,
    ).value

/**
 * Drives normalized `0f..1f` progress for [ExpressiveCornerBackdrop] as a [State] so callers can
 * read `.value` strictly inside draw-phase modifiers without triggering recomposition per frame.
 */
@Composable
fun rememberCornerBackdropProgressState(
    keepAliveWhileBusy: Boolean,
    runEntranceFirst: Boolean,
    entranceDurationMs: Int = ExpressiveCornerBackdropTokens.ENTRANCE_DURATION_MS,
): State<Float> {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val motionEnabled =
        isBackdropMotionAllowed(
            lifecycleResumed = lifecycleState == Lifecycle.State.RESUMED,
            motionDurationScale = motionScale,
        )
    val motion = remember { Animatable(0f) }

    LaunchedEffect(motionEnabled, keepAliveWhileBusy, runEntranceFirst) {
        if (!motionEnabled) return@LaunchedEffect

        if (runEntranceFirst && motion.value < 1f) {
            val remainingMs = ((1f - motion.value) * entranceDurationMs).toInt().coerceAtLeast(1)
            motion.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = remainingMs, easing = FastOutSlowInEasing),
            )
        } else if (!runEntranceFirst && !keepAliveWhileBusy) {
            if (motion.value > 0f) {
                motion.animateTo(
                    targetValue = 0f,
                    animationSpec =
                        tween(
                            durationMillis = (ExpressiveCornerBackdropTokens.AMBIENT_CYCLE_DURATION_MS * motion.value).toInt(),
                            easing = FastOutSlowInEasing,
                        ),
                )
            }
            motion.animateTo(
                targetValue = 1f,
                animationSpec =
                    repeatable(
                        iterations = ExpressiveCornerBackdropTokens.IDLE_REPEAT_COUNT,
                        animation =
                            tween(
                                durationMillis = ExpressiveCornerBackdropTokens.AMBIENT_CYCLE_DURATION_MS,
                                easing = FastOutSlowInEasing,
                            ),
                        repeatMode = RepeatMode.Reverse,
                    ),
            )
        }

        while (isActive && keepAliveWhileBusy) {
            val nextTarget = if (motion.value >= 0.5f) 0f else 1f
            motion.animateTo(
                targetValue = nextTarget,
                animationSpec =
                    tween(
                        durationMillis = ExpressiveCornerBackdropTokens.AMBIENT_CYCLE_DURATION_MS,
                        easing = FastOutSlowInEasing,
                    ),
            )
        }
    }

    return motion.asState()
}

/**
 * Theme-adaptive decorative corner backdrop featuring a morphing 7-to-9-petal flower
 * ([MaterialShapes.Cookie7Sided] -> [MaterialShapes.Cookie9Sided]) in the top-right corner over
 * a counter-rotating sweeping oval hairline.
 *
 * Uses [MaterialTheme.colorScheme] (`background` mask, `primary` tint, `outlineVariant` stroke)
 * so it integrates seamlessly across Streamify's Light, Dark, Wallpaper, and Custom seed themes.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExpressiveCornerBackdrop(
    progress: Float,
    modifier: Modifier = Modifier,
    maskColor: Color = MaterialTheme.colorScheme.background,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    outlineColor: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    ExpressiveCornerBackdrop(
        progressProvider = { progress },
        modifier = modifier,
        maskColor = maskColor,
        accentColor = accentColor,
        outlineColor = outlineColor,
    )
}

/**
 * Zero-allocation draw-phase overload of [ExpressiveCornerBackdrop] reading [progressProvider]
 * strictly inside [drawWithCache] and skipping CPU `morph.toPath` tessellation on settled frames.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExpressiveCornerBackdrop(
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
    maskColor: Color = MaterialTheme.colorScheme.background,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    outlineColor: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    val isDark = LocalIsDarkTheme.current && maskColor.luminance() <= 0.5f
    val morph = remember { Morph(MaterialShapes.Cookie7Sided, MaterialShapes.Cookie9Sided) }
    val tintAlpha = ExpressiveCornerBackdropTokens.flowerTintAlpha(isDark)
    val tintColor = remember(accentColor, tintAlpha) { accentColor.copy(alpha = tintAlpha) }

    Spacer(
        modifier =
            modifier
                .fillMaxSize()
                .drawWithCache {
                    val flowerPath = Path()
                    val strokePx = ExpressiveCornerBackdropTokens.StrokeWidth.toPx()
                    val ovalStrokeStyle = Stroke(width = strokePx)
                    var lastProgress = Float.NaN
                    var cachedDiameter = -1f
                    var flowerStrokeStyle = Stroke(width = strokePx)

                    onDrawBehind {
                        if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
                        val p = progressProvider().coerceIn(0f, 1f)
                        val geometry = computeCornerBackdropGeometry(size.width, size.height, p)
                        if (geometry.flowerDiameter <= 0f) return@onDrawBehind

                        if (geometry.flowerDiameter != cachedDiameter) {
                            cachedDiameter = geometry.flowerDiameter
                            flowerStrokeStyle = Stroke(width = strokePx / geometry.flowerDiameter)
                        }

                        rotate(
                            degrees = geometry.ovalRotationDegrees,
                            pivot = Offset(geometry.ovalPivotX, geometry.ovalPivotY),
                        ) {
                            drawOval(
                                color = outlineColor,
                                topLeft = Offset(geometry.ovalLeft, geometry.ovalTop),
                                size = Size(geometry.ovalWidth, geometry.ovalHeight),
                                style = ovalStrokeStyle,
                            )
                        }

                        if (shouldRebuildMorphPath(lastProgress, p)) {
                            flowerPath.rewind()
                            morph.toPath(p, flowerPath)
                            lastProgress = p
                        }

                        withTransform({
                            translate(left = geometry.flowerTranslateX, top = geometry.flowerTranslateY)
                            scale(scaleX = geometry.flowerDiameter, scaleY = geometry.flowerDiameter, pivot = Offset.Zero)
                            rotate(degrees = geometry.flowerRotationDegrees, pivot = Offset(0.5f, 0.5f))
                        }) {
                            // Opaque page fill keeps the underlying oval stroke from cutting through the translucent flower.
                            drawPath(path = flowerPath, color = maskColor)
                            drawPath(path = flowerPath, color = tintColor)
                            drawPath(
                                path = flowerPath,
                                color = outlineColor,
                                style = flowerStrokeStyle,
                            )
                        }
                    }
                },
    )
}
