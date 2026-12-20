package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.maxrave.simpmusic.expect.ui.AppHaptic
import com.maxrave.simpmusic.expect.ui.rememberAppHaptics
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pure-KMP color palette for iOS-style frosted menu panels. */
@Immutable
data class IosMenuColors(
    val dark: Boolean,
    val fill: Color,
    val solidFill: Color,
    val rim: Color,
    val solidRim: Color,
    val label: Color,
    val secondaryLabel: Color,
    val separator: Color,
    val pressed: Color,
)

private val DarkIosMenuColors = IosMenuColors(
    dark = true,
    fill = MenuGlassSpecs.popoverCard(dark = true).tintColor,
    solidFill = MenuGlassSpecs.popoverCard(dark = true).fallbackColor,
    rim = Color.White.copy(alpha = 0.14f),
    solidRim = Color.White.copy(alpha = 0.18f),
    label = Color.White.copy(alpha = 0.92f),
    secondaryLabel = Color.White.copy(alpha = 0.66f),
    separator = Color.White.copy(alpha = 0.11f),
    pressed = Color.White.copy(alpha = 0.16f),
)

private val LightIosMenuColors = IosMenuColors(
    dark = false,
    fill = MenuGlassSpecs.popoverCard(dark = false).tintColor,
    solidFill = MenuGlassSpecs.popoverCard(dark = false).fallbackColor,
    rim = Color.Black.copy(alpha = 0.08f),
    solidRim = Color.Black.copy(alpha = 0.10f),
    label = Color(0xFF1A1A1A),
    secondaryLabel = Color(0xFF1A1A1A).copy(alpha = 0.58f),
    separator = Color.Black.copy(alpha = 0.09f),
    pressed = Color.Black.copy(alpha = 0.10f),
)

@Composable
fun iosMenuColors(forceDark: Boolean = false): IosMenuColors =
    if (forceDark || MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        DarkIosMenuColors
    } else {
        LightIosMenuColors
    }

val IosMenuShape: Shape = RoundedCornerShape(30.dp)
val IosMenuWidth = 256.dp
private val HeldPlateRadius = 20.dp
private val HeldPlatePadding = 8.dp

/** Non-recomposition holder for a surface's window-space origin read in draw phase. */
private class WindowOffsetHolder {
    var offset: Offset = Offset.Zero
}

/**
 * Single-owner glass backdrop layer rendered strictly as a sibling behind text/icons
 * so `BlurEffect` never blurs foreground rows and tint alpha is applied **once**.
 *
 * Resolution order:
 * 1. Opaque [GlassSurfaceSpec.fallbackColor] when reduce-motion, video/canvas, or glass unavailable.
 * 2. [BackdropMode.FrozenSnapshot] cached `ImageBitmap` (0 live blur passes per frame; saturation boosted).
 * 3. Haze 2.0 `hazeBlur` fallback with `backgroundColor = Color.Transparent` and zero trailing `.background()`.
 */
@Composable
internal fun GlassBackdropLayer(
    spec: GlassSurfaceSpec,
    glassBackdrop: GlassBackdrop,
    preferOpaqueOverVideo: Boolean,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val glassAllowed = !reduceMotion && !preferOpaqueOverVideo && glassBackdrop.canRenderGlass
    val frozen = glassBackdrop.frozenBackdrop
    val snapshot = if (glassAllowed && spec.mode == BackdropMode.FrozenSnapshot) frozen?.snapshot else null
    val hazeState = if (glassAllowed) glassBackdrop.hazeState else null

    when {
        !glassAllowed -> {
            Box(modifier.background(spec.fallbackColor))
        }
        snapshot != null && frozen != null -> {
            val offsetHolder = remember { WindowOffsetHolder() }
            val saturationFilter = remember(spec.saturation) {
                if (spec.saturation == 1f) {
                    null
                } else {
                    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(spec.saturation) })
                }
            }
            Box(
                modifier
                    .onGloballyPositioned { offsetHolder.offset = it.positionInWindow() }
                    .graphicsLayer {
                        val blurPx = spec.blurRadius.toPx()
                        renderEffect = if (blurPx > 0f) {
                            BlurEffect(blurPx, blurPx, TileMode.Clamp)
                        } else {
                            null
                        }
                    }
                    .drawWithCache {
                        onDrawBehind {
                            val delta = offsetHolder.offset - frozen.hostOffsetInWindow
                            drawImage(
                                image = snapshot,
                                dstOffset = IntOffset(
                                    (-delta.x).roundToInt(),
                                    (-delta.y).roundToInt(),
                                ),
                                dstSize = IntSize(snapshot.width, snapshot.height),
                                colorFilter = saturationFilter,
                            )
                            drawRect(spec.tintColor)
                        }
                    },
            )
        }
        hazeState != null && spec.blurRadius > 0.dp -> {
            val style = remember(spec.blurRadius, spec.tintColor, spec.fallbackColor) {
                HazeBlurStyle {
                    blurRadius(spec.blurRadius)
                    backgroundColor(Color.Transparent)
                    colorEffects(listOf(HazeColorEffect.tint(spec.tintColor)))
                    fallbackColorEffect(HazeColorEffect.tint(spec.fallbackColor))
                }
            }
            Box(modifier.hazeBlur(input = HazeInput.Sources(hazeState), style = style))
        }
        else -> {
            Box(modifier.background(spec.activeOverlayColor(glassActive = spec.blurRadius == 0.dp)))
        }
    }
}

/**
 * Draws a cached top-lit vertical-gradient hairline border from [spec] without
 * allocating an offscreen FBO.
 */
fun Modifier.glassBorder(
    spec: GlassSurfaceSpec,
    cornerRadius: Dp = 30.dp,
): Modifier =
    if (spec.borderTopColor == Color.Transparent && spec.borderBottomColor == Color.Transparent) {
        this
    } else {
        this.drawWithCache {
            val strokePx = 0.75.dp.toPx()
            val inset = strokePx * 0.5f
            val r = (cornerRadius.toPx() - inset).coerceAtLeast(0f)
            val brush = Brush.verticalGradient(
                0f to spec.borderTopColor,
                1f to spec.borderBottomColor,
            )
            onDrawWithContent {
                drawContent()
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(inset, inset),
                    size = Size(
                        (size.width - strokePx).coerceAtLeast(0f),
                        (size.height - strokePx).coerceAtLeast(0f),
                    ),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = strokePx),
                )
            }
        }
    }

/** Casts the ambient + spot shadow for a menu card on a dedicated sibling box. */
fun Modifier.iosMenuShadow(shape: Shape = IosMenuShape): Modifier = shadow(
    elevation = 24.dp,
    shape = shape,
    ambientColor = Color.Black.copy(alpha = 0.30f),
    spotColor = Color.Black.copy(alpha = 0.30f),
)

private val SwallowAllNestedScroll = object : NestedScrollConnection {
    // Let child verticalScroll consume first; swallow ALL leftover drag & fling
    // so overscroll never leaks to PlayerBottomSheet or LazyColumn underneath.
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = available

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = available
}

/**
 * Deterministic gesture containment matching Compose's input arena:
 * - Never consumes moves on `PointerEventPass.Final` (so `verticalScroll` touch-slop detection works on attempt #1).
 * - Never consumes `ACTION_DOWN` (so child `clickable` rows and `verticalScroll` arbitrate cleanly).
 * - Uses [SwallowAllNestedScroll] to eat overscroll and only consumes unclaimed drags past touch slop
 *   or unclaimed taps on empty card padding/dividers/scrim.
 */
fun Modifier.menuGestureBarrier(): Modifier = this
    .nestedScroll(SwallowAllNestedScroll)
    .pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            val drag = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                if (!change.isConsumed) {
                    change.consume()
                }
            }
            if (drag != null) {
                drag(drag.id) { change ->
                    if (!change.isConsumed) change.consume()
                }
            } else {
                val up = currentEvent.changes.firstOrNull { it.id == down.id }
                if (up != null && !up.pressed && !up.isConsumed) {
                    up.consume()
                }
            }
        }
    }

/**
 * Zero-FBO edge feather at the top/bottom of a scrollable menu card.
 * Reads [scrollState] strictly inside `drawWithContent` (0 recompositions per frame,
 * 0 `CompositingStrategy.Offscreen` allocations).
 */
internal fun Modifier.iosMenuEdgeFeather(
    scrollState: ScrollState,
    featherColor: Color,
    featherHeight: Dp = 16.dp,
): Modifier = drawWithContent {
    drawContent()
    if (scrollState.maxValue <= 0) return@drawWithContent
    val h = featherHeight.toPx().coerceAtMost(size.height * 0.25f)
    if (h <= 0f) return@drawWithContent
    if (scrollState.canScrollBackward) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(featherColor, Color.Transparent),
                startY = 0f,
                endY = h,
            ),
            size = Size(size.width, h),
        )
    }
    if (scrollState.canScrollForward) {
        val startY = size.height - h
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, featherColor),
                startY = startY,
                endY = size.height,
            ),
            topLeft = Offset(0f, startY),
            size = Size(size.width, h),
        )
    }
}

/**
 * Zero-recomposition press feedback for [IosMenuRow] and [IosMenuQuickAction].
 * Draws a crisp press tint directly in the draw phase with a 100 ms release fade.
 */
private data class IosMenuRowIndication(val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        IosMenuRowIndicationNode(interactionSource, color)
}

private class IosMenuRowIndicationNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {
    private val alpha = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        launch {
                            alpha.snapTo(1f)
                            invalidateDraw()
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        launch {
                            alpha.animateTo(0f, tween(durationMillis = 100, easing = LinearEasing)) {
                                invalidateDraw()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val currentAlpha = alpha.value
        if (currentAlpha > 0f) {
            drawRect(color = color.copy(alpha = color.alpha * currentAlpha))
        }
        drawContent()
    }
}

/** Inset hairline divider separating action groups (17.dp vertical slot). */
@Composable
fun IosMenuSeparator(colors: IosMenuColors = iosMenuColors()) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(17.dp)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.separator),
        )
    }
}

/** Horizontal strip of 1-4 top quick actions (icon over short label, 66.dp tall). */
@Composable
fun IosMenuQuickActions(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

@Composable
fun RowScope.IosMenuQuickAction(
    icon: ImageVector,
    label: String,
    tint: Color? = null,
    enabled: Boolean = true,
    colors: IosMenuColors = iosMenuColors(),
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val indication = remember(colors.pressed) { IosMenuRowIndication(colors.pressed) }
    val haptics = rememberAppHaptics()
    val color = if (enabled) colors.label else colors.secondaryLabel
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = interaction,
                indication = indication,
                enabled = enabled,
                onClick = {
                    haptics.play(AppHaptic.Select)
                    onClick()
                },
            )
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint ?: color,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Single row inside an iOS-style context menu: 28.dp leading icon lane,
 * 17.sp medium title, optional 14.sp muted subtitle, pressed-highlight pill
 * (no Material ripple).
 */
@Composable
fun IosMenuRow(
    label: String,
    icon: ImageVector?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    description: String? = null,
    value: String? = null,
    iconTint: Color? = null,
    labelColor: Color? = null,
    valueColor: Color? = null,
    enabled: Boolean = true,
    colors: IosMenuColors = iosMenuColors(),
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val indication = remember(colors.pressed) { IosMenuRowIndication(colors.pressed) }
    val haptics = rememberAppHaptics()
    val alpha = if (enabled) 1f else 0.4f
    val foreground = labelColor ?: colors.label
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = indication,
                        enabled = enabled,
                        onClick = {
                            haptics.play(AppHaptic.Select)
                            onClick()
                        },
                    )
                } else {
                    Modifier
                },
            )
            .heightIn(min = 44.dp)
            .padding(start = 12.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = (iconTint ?: foreground).let { it.copy(alpha = it.alpha * alpha) },
                    modifier = Modifier.size(21.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = label,
                color = foreground.copy(alpha = foreground.alpha * alpha),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    lineHeight = 21.sp,
                    letterSpacing = (-0.3).sp,
                    fontWeight = FontWeight.Normal,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (description != null) {
                Text(
                    text = description,
                    color = colors.secondaryLabel.copy(alpha = colors.secondaryLabel.alpha * alpha),
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = value,
                color = (valueColor ?: colors.secondaryLabel).let { it.copy(alpha = it.alpha * alpha) },
                fontSize = 15.sp,
                maxLines = 1,
            )
        }
        trailing?.invoke()
    }
}

/**
 * Anchored frosted popover opened by `⋯` / `⋮` taps (or fallback bottom-end).
 * Rendered inside [IosMenuOverlayHost] in the same Compose window as its source.
 */
@Composable
fun <T : Any> IosMenuPopover(
    item: T?,
    anchor: MenuOrigin.AnchoredButton?,
    onDismiss: () -> Unit,
    isActive: Boolean = item != null,
    onExitComplete: (() -> Unit)? = null,
    preferOpaqueOverVideo: Boolean = false,
    forceDark: Boolean = false,
    glassBackdrop: GlassBackdrop = LocalGlassBackdrop.current,
    content: @Composable (T) -> Unit,
) {
    var last by remember { mutableStateOf<Pair<T, MenuOrigin.AnchoredButton?>?>(null) }
    val requested = item?.let { it to anchor }
    if (requested != null && requested.first != last?.first) {
        SideEffect { last = requested }
    }
    val shown = requested ?: last ?: return
    val (menuItem, menuAnchor) = shown
    val open = item != null && isActive

    val reduceMotion = LocalReduceMotion.current
    val haptics = rememberAppHaptics()
    val colors = iosMenuColors(forceDark = forceDark)
    val progress = remember { Animatable(0f) }

    LaunchedEffect(open) {
        if (open) {
            if (progress.value == 0f) {
                haptics.play(AppHaptic.Tap)
            }
            progress.animateTo(
                1f,
                if (reduceMotion) {
                    tween(durationMillis = 120, easing = LinearEasing)
                } else {
                    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f)
                },
            )
        } else {
            progress.animateTo(
                0f,
                tween(durationMillis = if (reduceMotion) 100 else 170, easing = FastOutSlowInEasing),
            )
            last = null
            onExitComplete?.invoke()
        }
    }

    val cardSpec = remember(colors.dark) { MenuGlassSpecs.popoverCard(dark = colors.dark) }
    val scrimSpec = remember(colors.dark) { MenuGlassSpecs.popoverScrim(dark = colors.dark) }
    val useGlass = !reduceMotion && !preferOpaqueOverVideo && glassBackdrop.canRenderGlass
    val scrim = scrimSpec.activeOverlayColor(glassActive = useGlass)
    val featherColor = remember(cardSpec, useGlass) {
        val base = cardSpec.activeOverlayColor(glassActive = useGlass)
        base.copy(alpha = (base.alpha + 0.14f).coerceAtMost(0.85f))
    }
    val insets = WindowInsets.safeDrawing
    var overlayOffset by remember { mutableStateOf(Offset.Zero) }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOffset = it.positionInWindow() }
            .then(if (open) Modifier.menuGestureBarrier() else Modifier),
        content = {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                    .background(scrim)
                    .then(
                        if (open) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismiss,
                            )
                        } else {
                            Modifier
                        },
                    ),
            )
            // Dedicated sibling shadow plate so scaling does not re-rasterize the glass corner mask.
            Box(Modifier.iosMenuShadow(IosMenuShape))
            Box(
                Modifier
                    .clip(IosMenuShape)
                    .then(if (open) Modifier.menuGestureBarrier() else Modifier)
                    .glassBorder(cardSpec, cornerRadius = 30.dp),
                propagateMinConstraints = true,
            ) {
                GlassBackdropLayer(
                    spec = cardSpec,
                    glassBackdrop = glassBackdrop,
                    preferOpaqueOverVideo = preferOpaqueOverVideo,
                    modifier = Modifier.matchParentSize(),
                )
                val menuScrollState = rememberScrollState()
                Column(
                    Modifier
                        .iosMenuEdgeFeather(menuScrollState, featherColor = featherColor)
                        .verticalScroll(menuScrollState)
                        .padding(vertical = 8.dp),
                ) {
                    content(menuItem)
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = 12.dp.roundToPx()
        val topSafe = insets.getTop(this) + 8.dp.roundToPx()
        val bottomSafe = insets.getBottom(this) + 12.dp.roundToPx()

        val scrimPlaceable = measurables[0].measure(Constraints.fixed(width, height))
        val panelWidth = IosMenuWidth.roundToPx().coerceAtMost((width - margin * 2).coerceAtLeast(0))
        val maxPanelHeight = (height * 0.62f).roundToInt()
            .coerceAtMost((height - topSafe - bottomSafe).coerceAtLeast(0))
        val panel = measurables[2].measure(
            Constraints(minWidth = panelWidth, maxWidth = panelWidth, maxHeight = maxPanelHeight),
        )
        val shadowPlate = measurables[1].measure(Constraints.fixed(panel.width, panel.height))

        val placement = computeIosMenuPlacement(
            containerWidthPx = width,
            containerHeightPx = height,
            panelWidthPx = panel.width,
            panelHeightPx = panel.height,
            anchorBoundsLocal = menuAnchor?.anchorBoundsInWindow?.translate(-overlayOffset),
            edgeMarginPx = margin,
            topSafePx = topSafe,
            bottomSafePx = bottomSafe,
        )

        val growth: GraphicsLayerScope.() -> Unit = {
            val p = progress.value
            alpha = (p * 2.5f).coerceIn(0f, 1f)
            if (!reduceMotion) {
                transformOrigin = TransformOrigin(placement.transformOriginX, placement.transformOriginY)
                val s = lerp(0.30f, 1f, p)
                scaleX = s
                scaleY = s
            }
        }

        layout(width, height) {
            scrimPlaceable.place(0, 0)
            shadowPlate.placeWithLayer(placement.xPx, placement.yPx, layerBlock = growth)
            panel.placeWithLayer(placement.xPx, placement.yPx) {
                growth()
                compositingStrategy = if (progress.value < 0.999f) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
        }
    }
}

/**
 * Long-press lifted context menu: lifts the exact snapshotted row onto a 20.dp
 * frosted plate over a blurred/dimmed scrim and pops the action card with an
 * under-damped spring.
 */
@Composable
fun <T : Any> HeldContextMenu(
    item: T?,
    held: MenuOrigin.HeldItem?,
    onDismiss: () -> Unit,
    isActive: Boolean = item != null && held != null,
    onExitComplete: (() -> Unit)? = null,
    preferOpaqueOverVideo: Boolean = false,
    forceDark: Boolean = false,
    glassBackdrop: GlassBackdrop = LocalGlassBackdrop.current,
    onPreviewClick: ((T) -> Unit)? = null,
    content: @Composable (T) -> Unit,
) {
    val requested = if (item != null && held != null) item to held else null
    var last by remember { mutableStateOf<Pair<T, MenuOrigin.HeldItem>?>(null) }
    if (requested != null && requested != last) {
        val previousHeld = last?.second
        SideEffect {
            if (previousHeld != null && previousHeld !== requested.second) {
                previousHeld.dispose()
            }
            last = requested
        }
    }
    val shown = requested ?: last ?: return
    val (menuItem, heldItem) = shown
    val open = requested != null && isActive

    val reduceMotion = LocalReduceMotion.current
    val haptics = rememberAppHaptics()
    val colors = iosMenuColors(forceDark = forceDark)
    val registry = LocalMenuOriginRegistry.current
    val progress = remember { Animatable(0f) }

    DisposableEffect(heldItem) {
        val bounds = heldItem.anchorBoundsInWindow
        registry.activeHeldBounds = bounds
        onDispose {
            if (registry.activeHeldBounds == bounds) {
                registry.activeHeldBounds = null
            }
        }
    }

    LaunchedEffect(open, heldItem) {
        if (open) {
            registry.activeHeldBounds = heldItem.anchorBoundsInWindow
            haptics.play(AppHaptic.Expand)
            progress.animateTo(
                1f,
                if (reduceMotion) {
                    tween(durationMillis = 140, easing = LinearEasing)
                } else {
                    spring(dampingRatio = 0.72f, stiffness = 420f)
                },
            )
        } else {
            progress.animateTo(
                0f,
                tween(durationMillis = if (reduceMotion) 110 else 230, easing = FastOutSlowInEasing),
            )
            if (registry.activeHeldBounds == heldItem.anchorBoundsInWindow) {
                registry.activeHeldBounds = null
            }
            last?.second?.dispose()
            last = null
            onExitComplete?.invoke()
        }
    }

    val cardSpec = remember(colors.dark) { MenuGlassSpecs.heldCard(dark = colors.dark) }
    val scrimSpec = remember(colors.dark) { MenuGlassSpecs.heldScrim(dark = colors.dark) }
    val useGlass = !reduceMotion && !preferOpaqueOverVideo && glassBackdrop.canRenderGlass
    val featherColor = remember(cardSpec, useGlass) {
        val base = cardSpec.activeOverlayColor(glassActive = useGlass)
        base.copy(alpha = (base.alpha + 0.14f).coerceAtMost(0.85f))
    }

    val plateShape = RoundedCornerShape(HeldPlateRadius)
    val pictureShape = RoundedCornerShape(HeldPlateRadius - HeldPlatePadding)
    val insets = WindowInsets.safeDrawing
    var overlayOffset by remember { mutableStateOf(Offset.Zero) }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOffset = it.positionInWindow() }
            .then(if (open) Modifier.menuGestureBarrier() else Modifier),
        content = {
            // Single-owner frosted scrim sampling the cached FrozenSnapshot (or Haze fallback).
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                    .then(
                        if (open) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismiss,
                            )
                        } else {
                            Modifier
                        },
                    ),
            ) {
                GlassBackdropLayer(
                    spec = scrimSpec,
                    glassBackdrop = glassBackdrop,
                    preferOpaqueOverVideo = preferOpaqueOverVideo,
                    modifier = Modifier.matchParentSize(),
                )
            }
            // Lifted row on frosted plate sharing the exact same cached snapshot.
            Box(
                Modifier
                    .then(if (reduceMotion) Modifier else Modifier.shadow(20.dp, plateShape, clip = false))
                    .clip(plateShape)
                    .then(if (open) Modifier.menuGestureBarrier() else Modifier)
                    .glassBorder(cardSpec, cornerRadius = HeldPlateRadius)
                    .then(
                        if (open && onPreviewClick != null) {
                            Modifier.clickable { onPreviewClick(menuItem) }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                GlassBackdropLayer(
                    spec = cardSpec,
                    glassBackdrop = glassBackdrop,
                    preferOpaqueOverVideo = preferOpaqueOverVideo,
                    modifier = Modifier.matchParentSize(),
                )
                Box(Modifier.fillMaxSize().padding(HeldPlatePadding)) {
                    heldItem.snapshot?.let { image ->
                        Image(
                            bitmap = image,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize().clip(pictureShape),
                        )
                    }
                }
            }
            // Dedicated sibling shadow plate for the action card.
            Box(Modifier.iosMenuShadow(IosMenuShape))
            // Action card sharing the frosted FrozenSnapshot material (0 extra live blur passes).
            Box(
                Modifier
                    .clip(IosMenuShape)
                    .then(if (open) Modifier.menuGestureBarrier() else Modifier)
                    .glassBorder(cardSpec, cornerRadius = 30.dp),
                propagateMinConstraints = true,
            ) {
                GlassBackdropLayer(
                    spec = cardSpec,
                    glassBackdrop = glassBackdrop,
                    preferOpaqueOverVideo = preferOpaqueOverVideo,
                    modifier = Modifier.matchParentSize(),
                )
                val menuScrollState = rememberScrollState()
                Column(
                    Modifier
                        .iosMenuEdgeFeather(menuScrollState, featherColor = featherColor)
                        .verticalScroll(menuScrollState)
                        .padding(vertical = 8.dp),
                ) {
                    content(menuItem)
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = 12.dp.roundToPx()
        val gap = 10.dp.roundToPx()
        val pad = HeldPlatePadding.roundToPx()
        val topSafe = insets.getTop(this) + 12.dp.roundToPx()
        val bottomSafe = height - insets.getBottom(this) - 12.dp.roundToPx()
        val minMenuHeightPx = 220.dp.roundToPx()

        val scrimPlaceable = measurables[0].measure(Constraints.fixed(width, height))
        val itemBounds = heldItem.anchorBoundsInWindow.translate(-overlayOffset)

        val heldConstraints = computeHeldMenuConstraints(
            containerWidthPx = width,
            anchorBoundsLocal = itemBounds,
            platePaddingPx = pad,
            edgeMarginPx = margin,
            cardMenuGapPx = gap,
            safeTopPx = topSafe,
            safeBottomPx = bottomSafe,
            desiredMenuWidthPx = IosMenuWidth.roundToPx(),
            minMenuHeightPx = minMenuHeightPx,
        )

        val cardPlaceable = measurables[1].measure(
            Constraints.fixed(heldConstraints.plateWidthPx, heldConstraints.plateHeightPx),
        )
        val menuPlaceable = measurables[3].measure(
            Constraints(
                minWidth = heldConstraints.menuWidthPx,
                maxWidth = heldConstraints.menuWidthPx,
                maxHeight = heldConstraints.menuMaxHeightPx,
            ),
        )
        val shadowPlaceable = measurables[2].measure(
            Constraints.fixed(menuPlaceable.width, menuPlaceable.height),
        )

        val solved = finalizeHeldMenuLayout(
            containerWidthPx = width,
            anchorBoundsLocal = itemBounds,
            constraints = heldConstraints,
            measuredMenuHeightPx = menuPlaceable.height,
            edgeMarginPx = margin,
            cardMenuGapPx = gap,
            safeTopPx = topSafe,
            safeBottomPx = bottomSafe,
        )

        val fitScale = solved.fitScale
        val menuBelow = solved.placeMenuBelow
        val menuX = solved.menuXPx
        val menuY = solved.menuYPx
        val cardX = solved.cardXPx
        val cardY = solved.cardYPx
        val fromDx = solved.fromDxPx
        val fromDy = solved.fromDyPx

        val menuGrowth: GraphicsLayerScope.() -> Unit = {
            val p = progress.value
            alpha = (p * 2.2f).coerceIn(0f, 1f)
            if (!reduceMotion) {
                transformOrigin = TransformOrigin(0.5f, if (menuBelow) 0f else 1f)
                val s = lerp(0.55f, 1f, p)
                scaleX = s
                scaleY = s
                translationX = lerp(fromDx, 0f, p)
                translationY = lerp(fromDy, 0f, p)
            }
        }

        layout(width, height) {
            scrimPlaceable.place(0, 0)
            cardPlaceable.placeWithLayer(cardX, cardY) {
                val p = progress.value
                if (reduceMotion) {
                    scaleX = fitScale
                    scaleY = fitScale
                    alpha = p.coerceIn(0f, 1f)
                } else {
                    val s = lerp(fitScale, fitScale * 1.03f, p)
                    scaleX = s
                    scaleY = s
                    translationX = lerp(fromDx, 0f, p)
                    translationY = lerp(fromDy, 0f, p)
                    alpha = (p * 3f).coerceIn(0f, 1f)
                }
            }
            shadowPlaceable.placeWithLayer(menuX, menuY, layerBlock = menuGrowth)
            menuPlaceable.placeWithLayer(menuX, menuY) {
                menuGrowth()
                compositingStrategy = if (progress.value < 0.999f) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
        }
    }
}
