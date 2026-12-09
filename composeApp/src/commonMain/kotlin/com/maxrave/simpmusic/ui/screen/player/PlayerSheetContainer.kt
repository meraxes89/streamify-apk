package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.streamify.motion.PlayerSheetState
import kotlin.math.roundToInt

val LocalPlayerSheetContainer = staticCompositionLocalOf<PlayerSheetContainerState?> { null }
val LocalPlayerSheetState = staticCompositionLocalOf<PlayerSheetState?> { null }

class PlayerSheetContainerState {
    var coordinates: LayoutCoordinates? = null
    var bounds by mutableStateOf<Rect?>(null)
    var style by mutableStateOf<PlayerSheetContainerStyle?>(null)
}

data class PlayerSheetContainerStyle(
    val color: Color,
    val cornerRadius: Dp,
    val elevation: Dp,
    val border: BorderStroke?,
) {
    fun shape(progress: Float): Shape {
        val clamped = progress.coerceIn(0f, 1f)
        val radius = cornerRadius * (1f - clamped)
        return RoundedCornerShape(radius)
    }
}

/**
 * Reports an external MiniPlayer surface's exact on-screen [Rect] and [PlayerSheetContainerStyle]
 * to [LocalPlayerSheetContainer] without altering the MiniPlayer's own surface/glass rendering.
 */
@Composable
fun Modifier.reportPlayerSheetBounds(
    color: Color,
    cornerRadius: Dp,
    elevation: Dp = 0.dp,
    border: BorderStroke? = null,
): Modifier {
    val container = LocalPlayerSheetContainer.current ?: return this
    val style = remember(color, cornerRadius, elevation, border) {
        PlayerSheetContainerStyle(color, cornerRadius, elevation, border)
    }
    SideEffect { container.style = style }
    return this.onGloballyPositioned { child ->
        container.coordinates?.takeIf { it.isAttached }?.let { parent ->
            container.bounds = Rect(
                parent.localPositionOf(child, Offset.Zero),
                parent.localPositionOf(child, Offset(child.size.width.toFloat(), child.size.height.toFloat())),
            )
        }
    }
}

/**
 * Wraps the collapsed MiniPlayer surface so [PlayerBottomSheet] can measure its exact on-screen
 * [Rect] and morph its container bounds, corner radius, elevation, and border to full screen.
 */
@Composable
fun PlayerSheetSurface(
    modifier: Modifier = Modifier,
    color: Color,
    cornerRadius: Dp,
    elevation: Dp = 0.dp,
    border: BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val container = LocalPlayerSheetContainer.current
    val style = remember(color, cornerRadius, elevation, border) {
        PlayerSheetContainerStyle(color, cornerRadius, elevation, border)
    }
    SideEffect { container?.style = style }
    val shape = remember(style) { style.shape(0f) }
    val surfaceModifier = modifier.then(
        if (container == null) {
            Modifier
        } else {
            Modifier.onGloballyPositioned { child ->
                container.coordinates?.takeIf { it.isAttached }?.let { parent ->
                    container.bounds = Rect(
                        parent.localPositionOf(child, Offset.Zero),
                        parent.localPositionOf(child, Offset(child.size.width.toFloat(), child.size.height.toFloat())),
                    )
                }
            }
        },
    )
    val surfaceColor = if (container == null) color else Color.Transparent
    val surfaceElevation = if (container == null) elevation else 0.dp
    val surfaceBorder = if (container == null) border else null
    if (onClick == null) {
        Surface(
            modifier = surfaceModifier,
            shape = shape,
            color = surfaceColor,
            shadowElevation = surfaceElevation,
            border = surfaceBorder,
            content = content,
        )
    } else {
        Surface(
            onClick = onClick,
            modifier = surfaceModifier,
            shape = shape,
            color = surfaceColor,
            shadowElevation = surfaceElevation,
            border = surfaceBorder,
            content = content,
        )
    }
}

fun playerSheetBounds(
    collapsed: Rect,
    expanded: Size,
    progress: Float,
): Rect = lerp(collapsed, Rect(Offset.Zero, expanded), progress.coerceIn(0f, 1f))

class PlayerSheetClipShape(
    private val bounds: Rect,
    private val style: PlayerSheetContainerStyle,
    private val progress: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val rect = playerSheetBounds(bounds, size, progress)
        return when (val outline = style.shape(progress).createOutline(rect.size, layoutDirection, density)) {
            is Outline.Rectangle -> Outline.Rectangle(outline.rect.translate(rect.topLeft))
            is Outline.Rounded -> {
                Outline.Rounded(
                    with(outline.roundRect) {
                        RoundRect(rect, topLeftCornerRadius, topRightCornerRadius, bottomRightCornerRadius, bottomLeftCornerRadius)
                    },
                )
            }
            is Outline.Generic -> {
                Outline.Generic(Path().apply { addPath(outline.path, rect.topLeft) })
            }
        }
    }
}

internal fun quantizeOutlineProgress(progress: Float): Int =
    (progress.coerceIn(0f, 1f) * 256f).roundToInt()

class PlayerSheetOutlineCache {
    private var lastBounds: Rect? = null
    private var lastStyle: PlayerSheetContainerStyle? = null
    private var lastQuantizedProgress: Int = -1
    private var lastShape: Shape? = null

    private var lastOutlineSize: Size = Size.Unspecified
    private var lastOutlineLayoutDirection: LayoutDirection? = null
    private var lastOutlineDensity: Float = Float.NaN
    private var lastOutlineShape: Shape? = null
    private var lastOutline: Outline? = null

    private var lastFallbackCornerPx: Float = Float.NaN
    private var lastFallbackSize: Size = Size.Unspecified
    private var lastFallbackLayoutDirection: LayoutDirection? = null
    private var lastFallbackOutline: Outline? = null

    private var lastBorderWidthPx: Float = Float.NaN
    private var lastBorderStroke: Stroke? = null

    fun shape(
        bounds: Rect,
        style: PlayerSheetContainerStyle,
        progress: Float,
    ): Shape {
        val qProgress = quantizeOutlineProgress(progress)
        val cached = lastShape
        if (cached != null && lastBounds == bounds && lastStyle == style && lastQuantizedProgress == qProgress) {
            return cached
        }
        return PlayerSheetClipShape(bounds, style, qProgress / 256f).also {
            lastBounds = bounds
            lastStyle = style
            lastQuantizedProgress = qProgress
            lastShape = it
        }
    }

    fun outline(
        bounds: Rect,
        style: PlayerSheetContainerStyle,
        progress: Float,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val targetShape = shape(bounds, style, progress)
        val cached = lastOutline
        if (
            cached != null &&
            lastOutlineShape === targetShape &&
            lastOutlineSize == size &&
            lastOutlineLayoutDirection == layoutDirection &&
            lastOutlineDensity == density.density
        ) {
            return cached
        }
        return targetShape.createOutline(size, layoutDirection, density).also {
            lastOutlineShape = targetShape
            lastOutlineSize = size
            lastOutlineLayoutDirection = layoutDirection
            lastOutlineDensity = density.density
            lastOutline = it
        }
    }

    fun fallbackOutline(
        cornerRadius: Dp,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cornerPx = with(density) { cornerRadius.toPx() }
        val cached = lastFallbackOutline
        if (
            cached != null &&
            lastFallbackCornerPx == cornerPx &&
            lastFallbackSize == size &&
            lastFallbackLayoutDirection == layoutDirection
        ) {
            return cached
        }
        return RoundedCornerShape(cornerRadius).createOutline(size, layoutDirection, density).also {
            lastFallbackCornerPx = cornerPx
            lastFallbackSize = size
            lastFallbackLayoutDirection = layoutDirection
            lastFallbackOutline = it
        }
    }

    fun borderStroke(widthPx: Float): Stroke {
        val cached = lastBorderStroke
        if (cached != null && lastBorderWidthPx == widthPx) {
            return cached
        }
        return Stroke(widthPx).also {
            lastBorderWidthPx = widthPx
            lastBorderStroke = it
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class PlayerSheetMotion(
    scheme: MotionScheme,
) {
    private val effects = TargetBasedAnimation(scheme.fastEffectsSpec(), Float.VectorConverter, 0f, 1f)

    private fun alpha(phase: Float): Float =
        effects.getValueFromNanos((phase.coerceIn(0f, 1f) * effects.durationNanos).toLong()).coerceIn(0f, 1f)

    fun expandedAlpha(progress: Float): Float = alpha((progress - 0.5f) * 2f)

    fun collapsedAlpha(progress: Float): Float = alpha(1f - progress * 2f)
}

internal fun externalContainerFillAlpha(progress: Float): Float =
    ((progress.coerceIn(0f, 1f) - 0.05f) / 0.35f).coerceIn(0f, 1f)

internal fun externalExpandedAlpha(progress: Float): Float =
    ((progress.coerceIn(0f, 1f) - 0.15f) / 0.50f).coerceIn(0f, 1f)

internal fun externalContentTranslationY(
    collapsedTopPx: Float,
    progress: Float,
): Float = collapsedTopPx * (1f - progress.coerceIn(0f, 1f))
