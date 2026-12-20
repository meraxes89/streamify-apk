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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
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
    fill = GlassSurfaceTokens.popoverCardFill(dark = true, liveBlur = true),
    solidFill = GlassSurfaceTokens.popoverCardFill(dark = true, liveBlur = false),
    rim = Color.White.copy(alpha = 0.14f),
    solidRim = Color.White.copy(alpha = 0.18f),
    label = Color.White.copy(alpha = 0.92f),
    secondaryLabel = Color.White.copy(alpha = 0.66f),
    separator = Color.White.copy(alpha = 0.11f),
    pressed = Color.White.copy(alpha = 0.16f),
)

private val LightIosMenuColors = IosMenuColors(
    dark = false,
    fill = GlassSurfaceTokens.popoverCardFill(dark = false, liveBlur = true),
    solidFill = GlassSurfaceTokens.popoverCardFill(dark = false, liveBlur = false),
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
private val IosMenuBlurRadius = 24.dp
private val HeldScrimBlurRadius = 20.dp
private val HeldPlateRadius = 20.dp
private val HeldPlatePadding = 8.dp

/**
 * Three-tier KMP frosted glass surface for menu cards driven by [GlassBackdropHost]:
 * 1. Solid high-contrast tinted slab (reduce-motion, active video/canvas, or no live blur).
 * 2. Live vibrancy `drawBackdrop` (preferred when [glassBackdrop]'s `windowBackdrop` is available).
 * 3. Haze 2.0 `hazeBlur` fallback (preferred when [glassBackdrop]'s `hazeState` is available).
 *
 * Callers that already blur a sibling scrim behind the card pass `allowLiveBlur = false`
 * to enforce the max-one-live-blur-per-pixel GPU budget.
 *
 * Shadow is intentionally NOT applied here — callers place a sibling shadow plate behind the
 * scaling glass node so HWUI/Skia do not re-rasterize the 30.dp shadow every frame.
 */
@Composable
fun Modifier.iosMenuGlass(
    colors: IosMenuColors = iosMenuColors(),
    shape: Shape = IosMenuShape,
    preferOpaqueOverVideo: Boolean = false,
    glassBackdrop: GlassBackdrop = LocalGlassBackdrop.current,
    allowLiveBlur: Boolean = true,
    fillOverride: Color? = null,
    rimOverride: Color? = null,
): Modifier {
    val reduceMotion = LocalReduceMotion.current
    val canLiveBlur =
        allowLiveBlur &&
            !reduceMotion &&
            !preferOpaqueOverVideo &&
            glassBackdrop.canLiveBlur
    val backdrop = glassBackdrop.windowBackdrop
    val hazeState = glassBackdrop.hazeState

    val surface = when {
        !canLiveBlur -> {
            this.clip(shape).background(fillOverride ?: colors.solidFill)
        }
        backdrop != null -> {
            val fill = fillOverride ?: colors.fill
            this.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(IosMenuBlurRadius.toPx())
                },
                highlight = null,
                shadow = null,
                onDrawSurface = { drawRect(fill) },
            )
        }
        hazeState != null -> {
            val fill = fillOverride ?: colors.fill
            val style = remember(fill, colors.solidFill) {
                HazeBlurStyle {
                    blurRadius(IosMenuBlurRadius)
                    backgroundColor(colors.solidFill)
                    colorEffects(listOf(HazeColorEffect.tint(fill)))
                    fallbackColorEffect(HazeColorEffect.tint(colors.solidFill))
                }
            }
            // Mandatory tinted coat over hazeBlur guarantees contrast even if haze returns empty frames.
            this
                .clip(shape)
                .hazeBlur(input = HazeInput.Sources(hazeState), style = style)
                .background(fill)
        }
        else -> {
            this.clip(shape).background(fillOverride ?: colors.solidFill)
        }
    }

    val rim = rimOverride ?: if (!canLiveBlur) colors.solidRim else colors.rim
    return surface
        .clip(shape)
        .border(0.5.dp, rim, shape)
}

/** Casts the ambient + spot shadow for a menu card on a dedicated sibling box. */
fun Modifier.iosMenuShadow(shape: Shape = IosMenuShape): Modifier = shadow(
    elevation = 24.dp,
    shape = shape,
    ambientColor = Color.Black.copy(alpha = 0.30f),
    spotColor = Color.Black.copy(alpha = 0.30f),
)

/**
 * Draws a cached top-lit vertical-gradient inner rim hairline (`#FFFFFF` 0.14f -> 0.04f)
 * over dark frosted surfaces without allocating an offscreen FBO.
 */
fun Modifier.additiveChrome(
    enabled: Boolean,
    cornerRadius: Dp = 30.dp,
): Modifier =
    if (!enabled) {
        this
    } else {
        this.drawWithCache {
            val strokePx = 1.dp.toPx()
            val inset = strokePx * 0.5f
            val r = (cornerRadius.toPx() - inset).coerceAtLeast(0f)
            val brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.14f),
                1f to Color.White.copy(alpha = 0.04f),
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

/** Prevents vertical/horizontal drags on empty menu space from reaching `PlayerBottomSheet`. */
fun Modifier.containMenuGestures(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            event.changes.forEach { change ->
                if (change.position != change.previousPosition) {
                    change.consume()
                }
            }
        }
    }
}

/**
 * Absorbs uncaught taps on card padding, dividers, and disabled rows without
 * interfering with child `clickable` rows or `verticalScroll` drags.
 *
 * Runs on [PointerEventPass.Main] (child → parent), so children always handle
 * presses and scroll drags first; only unconsumed down/up events stop here.
 */
fun Modifier.absorbUncaughtCardTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        if (!down.isConsumed) {
            down.consume()
        }
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val allUp = event.changes.all { !it.pressed }
            event.changes.forEach { change ->
                if (!change.pressed && !change.isConsumed) {
                    change.consume()
                }
            }
            if (allUp) break
        }
    }
}

/**
 * Applies a soft `BlendMode.DstIn` fade at the top/bottom edges of a scrollable menu card
 * only when items actually overflow (`scrollState.maxValue > 0`), emitting zero offscreen
 * layer for menus that fit without scrolling.
 */
@Composable
internal fun Modifier.iosMenuScrollFade(
    scrollState: ScrollState,
    edgeDp: Dp = 18.dp,
): Modifier {
    val needsFade by remember(scrollState) { derivedStateOf { scrollState.maxValue > 0 } }
    if (!needsFade) return this
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = size.height
            if (h <= 0f) return@drawWithContent
            val edgePx = edgeDp.toPx().coerceAtMost(h * 0.25f)
            if (edgePx <= 0f) return@drawWithContent
            if (scrollState.canScrollBackward) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black,
                        startY = 0f,
                        endY = edgePx,
                    ),
                    size = Size(size.width, edgePx),
                    blendMode = BlendMode.DstIn,
                )
            }
            if (scrollState.canScrollForward) {
                val startY = h - edgePx
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Black,
                        1f to Color.Transparent,
                        startY = startY,
                        endY = h,
                    ),
                    topLeft = Offset(0f, startY),
                    size = Size(size.width, edgePx),
                    blendMode = BlendMode.DstIn,
                )
            }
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

    val useLiveBlur = !reduceMotion && !preferOpaqueOverVideo && glassBackdrop.canLiveBlur
    val scrim = GlassSurfaceTokens.popoverScrim(dark = colors.dark, liveBlur = useLiveBlur)
    val insets = WindowInsets.safeDrawing
    var overlayOffset by remember { mutableStateOf(Offset.Zero) }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOffset = it.positionInWindow() }
            .then(if (open) Modifier.containMenuGestures() else Modifier),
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
                    .then(if (open) Modifier.absorbUncaughtCardTaps() else Modifier)
                    .iosMenuGlass(
                        colors = colors,
                        shape = IosMenuShape,
                        preferOpaqueOverVideo = preferOpaqueOverVideo,
                        glassBackdrop = glassBackdrop,
                        allowLiveBlur = true,
                    )
                    .additiveChrome(colors.dark),
                propagateMinConstraints = true,
            ) {
                val menuScrollState = rememberScrollState()
                Column(
                    Modifier
                        .iosMenuScrollFade(menuScrollState)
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

    val hazeState = glassBackdrop.hazeState
    val useBlur = !reduceMotion && !preferOpaqueOverVideo && glassBackdrop.liveBlurSupported && hazeState != null
    // Single live blur per pixel: the scrim blurs the full background, so the card and
    // lifted plate use high-opacity frosted fills without stacking a second blur pass.
    val plateColor = GlassSurfaceTokens.heldCardFill(dark = colors.dark, liveBlur = useBlur)
    val hairline = if (colors.dark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val scrimColor = GlassSurfaceTokens.heldScrim(dark = colors.dark, liveBlur = useBlur)

    val plateShape = RoundedCornerShape(HeldPlateRadius)
    val pictureShape = RoundedCornerShape(HeldPlateRadius - HeldPlatePadding)
    val insets = WindowInsets.safeDrawing
    var overlayOffset by remember { mutableStateOf(Offset.Zero) }

    val scrimStyle = remember(scrimColor) {
        HazeBlurStyle {
            blurRadius(HeldScrimBlurRadius)
            backgroundColor(Color.Black.copy(alpha = 0.25f))
            colorEffects(listOf(HazeColorEffect.tint(scrimColor)))
            fallbackColorEffect(HazeColorEffect.tint(scrimColor))
        }
    }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOffset = it.positionInWindow() }
            .then(if (open) Modifier.containMenuGestures() else Modifier),
        content = {
            // Backdrop blur + mandatory dim scrim so background rows & nav bar never bleed through.
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                    .then(
                        if (useBlur && hazeState != null) {
                            Modifier.hazeBlur(input = HazeInput.Sources(hazeState), style = scrimStyle)
                        } else {
                            Modifier
                        },
                    )
                    .background(scrimColor)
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
            // Lifted row on frosted plate.
            Box(
                Modifier
                    .then(if (reduceMotion) Modifier else Modifier.shadow(20.dp, plateShape, clip = false))
                    .then(if (open) Modifier.absorbUncaughtCardTaps() else Modifier)
                    .clip(plateShape)
                    .background(plateColor)
                    .border(0.5.dp, hairline, plateShape)
                    .then(
                        if (open && onPreviewClick != null) {
                            Modifier.clickable { onPreviewClick(menuItem) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(HeldPlatePadding),
            ) {
                heldItem.snapshot?.let { image ->
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize().clip(pictureShape),
                    )
                }
            }
            // Dedicated sibling shadow plate for the action card.
            Box(Modifier.iosMenuShadow(IosMenuShape))
            // Action card sharing the frosted plate material (no second blur pass over the blurred scrim).
            Box(
                Modifier
                    .then(if (open) Modifier.absorbUncaughtCardTaps() else Modifier)
                    .iosMenuGlass(
                        colors = colors,
                        shape = IosMenuShape,
                        preferOpaqueOverVideo = preferOpaqueOverVideo,
                        glassBackdrop = glassBackdrop,
                        allowLiveBlur = false,
                        fillOverride = plateColor,
                        rimOverride = hairline,
                    )
                    .additiveChrome(colors.dark),
                propagateMinConstraints = true,
            ) {
                val menuScrollState = rememberScrollState()
                Column(
                    Modifier
                        .iosMenuScrollFade(menuScrollState)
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
