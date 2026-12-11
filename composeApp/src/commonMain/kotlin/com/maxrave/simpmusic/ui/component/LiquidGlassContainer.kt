package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.LocalParentGlassBackdrop
import com.maxrave.simpmusic.expect.ui.ParentGlassBackdrop
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.expect.ui.SovereignBackdropRegistry
import com.maxrave.simpmusic.expect.ui.SovereignBackdropState
import com.maxrave.simpmusic.expect.ui.sovereignShadow
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.streamify.graphics.api.GlassBackdropLevel
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.api.streamifyGlass
import com.streamify.graphics.governor.BackdropResolutionPolicy
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.material.GlassMaterialResolver
import com.streamify.graphics.material.GlassRole
import com.streamify.graphics.material.SovereignGlassTier
import com.streamify.graphics.tokens.PrimitiveTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Applies the SimpMusic liquid-glass effect to any element.
 *
 * This is the single primitive behind the glass buttons that used to be hand-wired
 * inline on every screen. It encapsulates the per-surface
 * [androidx.compose.ui.graphics.layer.GraphicsLayer], the Kyant `drawBackdrop`
 * effect stack and the press/hold "liquid" interaction (a slight scale-up, deeper
 * refraction and a radial glow that follows the pointer, springing back on release).
 * The press gesture is observe-only, so wrapped click handlers keep working.
 *
 * The element MUST be a sibling of the backdrop source (the box carrying
 * [com.maxrave.simpmusic.expect.ui.layerBackdrop]); nesting it inside the source
 * creates a render-feedback loop that crashes the RuntimeShader.
 *
 * Runs on Android and desktop alike: Kyant's backdrop is a KMP artifact whose desktop
 * variant renders through skiko. The press interaction is driven by `pointerInput`, so
 * a mouse button triggers it exactly like a finger.
 *
 * @param interactive set false for a static glass surface.
 */
@Composable
fun Modifier.liquidGlass(
    backdrop: PlatformBackdrop,
    shape: Shape = CircleShape,
    interactive: Boolean = true,
    highlight: Highlight = Highlight.Default,
    glassRole: GlassRole = GlassRole.CHROME_BAR,
): Modifier {
    // With the setting off, every glass surface falls back to the flat translucent pill the detail
    // screens used before the migration (surfaceContainerHighest @ 80%) — shape and hit target
    // unchanged, only the draw. Gated HERE, at the shared primitive, because none of the ~15 call
    // sites across Album/Playlist/Artist/LocalPlaylist/Analytics ever read the setting themselves:
    // the flag used to reach only the nav bar and the MiniPlayer, which branch before composing
    // glass at all. Desktop never takes this path — AppTheme provides true there unconditionally.
    if (!LocalLiquidGlassEnabled.current) {
        return this
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.8f))
    }
    val isDark = LocalIsDarkTheme.current
    val interaction = rememberGlassInteraction()
    return this.drawInteractiveGlass(
        isDark = isDark,
        backdrop = backdrop,
        layer = null,
        luminance = { 0.5f },
        shape = shape,
        interaction = if (interactive) interaction else null,
        highlight = highlight,
        glassRole = glassRole,
    )
}

/**
 * Overload of [liquidGlass] for surfaces that sample their own background luminance
 * (e.g. the MiniPlayer and the bottom bar capsule): the caller owns the [layer] the
 * glass records into and drives [luminance], so the glass keeps adapting to
 * the content behind it — unlike the [liquidGlass] above, which uses a fixed
 * mid-luminance.
 *
 * [blurScale], [minScrim] and [maxScrim] forward to [drawInteractiveGlass]; their
 * defaults reproduce the shared look, so only a caller that wants a denser pane
 * (the Desktop capsule) has to name them.
 */
@Composable
fun Modifier.liquidGlass(
    backdrop: PlatformBackdrop,
    layer: GraphicsLayer,
    luminance: State<Float>,
    shape: Shape = CircleShape,
    interactive: Boolean = true,
    blurScale: Float = 1f,
    minScrim: Float = 0.12f,
    maxScrim: Float = 0.5f,
    glassRole: GlassRole = GlassRole.CHROME_BAR,
    isVisible: Boolean = LocalGlassSurfaceVisible.current,
): Modifier {
    val isDark = LocalIsDarkTheme.current
    val interaction = rememberGlassInteraction()
    return this.drawInteractiveGlass(
        isDark = isDark,
        backdrop = backdrop,
        layer = layer,
        luminance = { luminance.value },
        shape = shape,
        interaction = if (interactive) interaction else null,
        // MiniPlayer (the only caller of this layer + luminance overload) is a wide surface, so the
        // shared 1.12 press scale bulges too hard; use a gentler scale here.
        pressedScale = 1.04f,
        blurScale = blurScale,
        minScrim = minScrim,
        maxScrim = maxScrim,
        glassRole = glassRole,
        isVisible = isVisible,
    )
}

/**
 * A liquid-glass surface wrapping arbitrary [content] (e.g. a pill of icon
 * buttons). Thin convenience over [liquidGlass].
 */
@Composable
fun LiquidGlassContainer(
    backdrop: PlatformBackdrop,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    interactive: Boolean = true,
    highlight: Highlight = Highlight.Default,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.liquidGlass(backdrop, shape, interactive, highlight),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * Convenience wrapper around [LiquidGlassContainer] for the common single-icon
 * case (e.g. the circular back button shared by the detail screens).
 */
@Composable
fun LiquidGlassIconButton(
    backdrop: PlatformBackdrop,
    imageVector: ImageVector,
    modifier: Modifier = Modifier.size(48.dp),
    shape: Shape = CircleShape,
    tint: Color = Color.White,
    contentDescription: String? = null,
    stateDescription: String? = null,
    interactive: Boolean = true,
    highlight: Highlight = Highlight.Default,
    onClick: () -> Unit,
) {
    LiquidGlassContainer(
        backdrop = backdrop,
        modifier = modifier,
        shape = shape,
        interactive = interactive,
        highlight = highlight,
    ) {
        RippleIconButton(
            imageVector = imageVector,
            tint = tint,
            contentDescription = contentDescription,
            stateDescription = stateDescription,
            onClick = onClick,
        )
    }
}

/**
 * Press/hold state holder for a single liquid-glass surface.
 *
 * Project-local, dependency-light reimplementation of Kyant's catalog
 * `InteractiveHighlight`: instead of the library-internal AGSL highlight shader
 * (whose public helpers are not exposed in backdrop 2.0.0) we drive a plain
 * [Brush.radialGradient] from [touchPosition] and a spring-animated
 * [pressProgress]. The drag detection is observe-only so wrapped buttons keep
 * receiving their own clicks.
 */
typealias GlassInteraction = com.streamify.graphics.api.GlassInteraction

@Composable
fun rememberGlassInteraction(): GlassInteraction =
    com.streamify.graphics.api.rememberGlassInteraction()

/**
 * Draws the liquid-glass effect with the same look as the legacy
 * `drawBackdropCustomShape`, plus an optional press response driven by
 * [interaction]: the surface scales up a touch, the refraction/blur deepen and a
 * radial glow follows the pointer. Pass `interaction = null` for a static surface.
 *
 * [luminance] is read during drawing, so adapting the tint does not recompose the surface.
 * [layer] is only needed for surfaces that sample their background.
 *
 * [blurScale] multiplies the luminance-driven blur radius and [minScrim]/[maxScrim]
 * are the ends of the darkening ramp. The defaults are the values this surface has
 * always drawn with, so every existing caller is unaffected; the Desktop capsule
 * raises both because at the shared settings (7–11dp of blur over a 0.12 scrim floor)
 * the artwork behind it stays legible instead of dissolving the way Apple's does.
 */
@Composable
fun Modifier.drawInteractiveGlass(
    isDark: Boolean,
    backdrop: PlatformBackdrop,
    layer: GraphicsLayer?,
    luminance: () -> Float,
    shape: Shape,
    interaction: GlassInteraction?,
    pressedScale: Float = 1.12f,
    highlight: Highlight = Highlight.Default,
    blurScale: Float = 1f,
    minScrim: Float = 0.12f,
    maxScrim: Float = 0.5f,
    backdropLevel: GlassBackdropLevel = GlassBackdropLevel.FROSTED,
    refractDepthDp: Float = 8f,
    pressProgressOverride: (() -> Float)? = null,
    localOffsetInParent: (() -> Offset)? = null,
    glassRole: GlassRole = GlassRole.CHROME_BAR,
    isVisible: Boolean = LocalGlassSurfaceVisible.current,
): Modifier {
    if (!LocalSovereignGraphicsBeta.current) {
        return drawKyantInteractiveGlass(
            isDark = isDark,
            backdrop = backdrop,
            layer = layer,
            luminance = luminance,
            shape = shape,
            interaction = interaction,
            pressedScale = pressedScale,
            highlight = highlight,
            blurScale = blurScale,
            minScrim = minScrim,
            maxScrim = maxScrim,
        )
    }
    return drawSovereignInteractiveGlass(
        isDark = isDark,
        backdrop = backdrop,
        layer = layer,
        luminance = luminance,
        shape = shape,
        interaction = interaction,
        pressedScale = pressedScale,
        blurScale = blurScale,
        minScrim = minScrim,
        maxScrim = maxScrim,
        backdropLevel = backdropLevel,
        refractDepthDp = refractDepthDp,
        pressProgressOverride = pressProgressOverride,
        localOffsetInParent = localOffsetInParent,
        glassRole = glassRole,
        isVisible = isVisible,
    )
}

internal class SovereignParentBackdropHandle(
    val backdrop: ParentGlassBackdrop,
    val captureModifier: Modifier,
)

/**
 * Captures one padded raw crop of `sovereignLayer` for a container (e.g. TabBar capsule)
 * so child glass overlays (e.g. the sliding TabBar blob) can read [LocalParentGlassBackdrop]
 * with 0 extra scene captures and 0 drag lag.
 */
@Composable
internal fun rememberParentGlassBackdrop(
    backdrop: PlatformBackdrop,
    backdropLevel: GlassBackdropLevel = GlassBackdropLevel.FROSTED,
    refractDepthDp: Float = 6f,
    blurScale: Float = 1f,
): SovereignParentBackdropHandle? {
    val isAndroid = getPlatform() == Platform.Android
    val backdropState = SovereignBackdropRegistry.get(backdrop) ?: return null
    if (!isAndroid || !backdropState.pyramidSupported) return null

    val currentTier by SovereignGraphicsRuntime.tierFlow.collectAsState()
    val activeTier = currentTier ?: RenderTier.Tier2_Balanced
    val cropScale = when (backdropLevel) {
        GlassBackdropLevel.FROSTED -> BackdropResolutionPolicy.frostedCropScale(activeTier)
        GlassBackdropLevel.CLEAR -> BackdropResolutionPolicy.clearCropScale(activeTier)
    }
    if (cropScale <= 0f) return null

    val density = LocalDensity.current
    val blurRadiusPx = with(density) { (PrimitiveTokens.blurRadiusMedium.toPx() * blurScale).coerceAtLeast(0f) }
    val refractPx = with(density) { refractDepthDp.dp.toPx().coerceAtLeast(0f) }
    val padPx = with(density) { minOf(maxOf(blurRadiusPx, refractPx), 16.dp.toPx()).coerceAtLeast(1f) }

    val rawCropLayer = rememberGraphicsLayer()
    val posHolder = remember { SovereignOffsetHolder() }
    val cropCache = remember { SovereignCropCache() }

    val parentBackdrop = remember(rawCropLayer, cropScale, padPx) {
        ParentGlassBackdrop(
            layer = rawCropLayer,
            capsuleWindowPos = { posHolder.offset },
            scale = cropScale,
            padPx = padPx,
        )
    }

    val captureMod = Modifier
        .onGloballyPositioned { coords ->
            val state = SovereignBackdropRegistry.get(backdrop) ?: return@onGloballyPositioned
            val srcCoords = state.sourceCoordinates
            if (srcCoords != null && srcCoords.isAttached && coords.isAttached) {
                val pos = srcCoords.localPositionOf(coords, Offset.Zero)
                posHolder.offset = pos
                posHolder.isInViewport =
                    coords.size.width > 0 &&
                    coords.size.height > 0 &&
                    srcCoords.size.width > 0 &&
                    srcCoords.size.height > 0 &&
                    pos.x < srcCoords.size.width &&
                    pos.x + coords.size.width > 0f &&
                    pos.y < srcCoords.size.height &&
                    pos.y + coords.size.height > 0f
            } else {
                posHolder.isInViewport = false
            }
        }
        .drawBehind {
            if (!posHolder.isInViewport || size.width <= 0.5f || size.height <= 0.5f) return@drawBehind
            val state = SovereignBackdropRegistry.get(backdrop) ?: return@drawBehind
            val captureTick = state.readCaptureTick()
            if (state.isRecording || state.layer.size.width <= 0 || state.layer.size.height <= 0) return@drawBehind
            val offset = posHolder.offset
            val currentSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
            val shouldCapture = shouldCaptureDedicatedCrop(
                lastCapturedVersion = cropCache.lastCapturedVersion,
                lastWindowPos = cropCache.lastWindowPos,
                lastCropScale = cropCache.lastCropScale,
                lastSize = cropCache.lastSize,
                sceneVersion = state.sceneVersion,
                offset = offset,
                cropScale = cropScale,
                currentSize = currentSize,
                captureAllowedThisFrame = state.captureAllowedThisFrame,
                captureTickChanged = captureTick != cropCache.lastCaptureTick,
            )
            if (shouldCapture) {
                val cropW = ((size.width + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                val cropH = ((size.height + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                rawCropLayer.record(
                    density = this,
                    layoutDirection = layoutDirection,
                    size = IntSize(cropW, cropH),
                ) {
                    scale(cropScale, cropScale, pivot = Offset.Zero) {
                        translate(-offset.x + padPx, -offset.y + padPx) {
                            drawLayer(state.layer)
                        }
                    }
                }
                cropCache.lastCapturedVersion = state.sceneVersion
                cropCache.lastWindowPos = offset
                cropCache.lastCropScale = cropScale
                cropCache.lastSize = currentSize
                cropCache.lastCaptureTick = captureTick
            }
        }

    return remember(parentBackdrop, captureMod) {
        SovereignParentBackdropHandle(parentBackdrop, captureMod)
    }
}

val LocalGlassSurfaceVisible = compositionLocalOf { true }

private class SovereignOffsetHolder {
    var offset: Offset = Offset.Zero
    var isInViewport: Boolean = false
}

private class SovereignCropCache {
    var lastCapturedVersion: Long = -1L
    var lastWindowPos: Offset = Offset(Float.NaN, Float.NaN)
    var lastCropScale: Float = -1f
    var lastSize: IntSize = IntSize.Zero
    var lastCaptureTick: Int = -1

    fun reset() {
        lastCapturedVersion = -1L
        lastWindowPos = Offset(Float.NaN, Float.NaN)
        lastCropScale = -1f
        lastSize = IntSize.Zero
        lastCaptureTick = -1
    }
}

internal fun shouldConsumeFullOpticsSlot(
    hasParentBackdrop: Boolean,
    activeTier: RenderTier = RenderTier.Tier2_Balanced,
    cropScale: Float = 1f,
): Boolean = !hasParentBackdrop && activeTier != RenderTier.Tier4_Safe && cropScale > 0f

/**
 * Pure gate for recording a dedicated padded widget crop (Phase 7: all
 * platforms). Both GPU lanes require an owned, recorded crop before they may
 * attach a layer effect — Android AGSL and the Skiko layer-effect lane share
 * this contract via `shouldDegradeToAcrylicScrim` in `:streamify-graphics` —
 * so the gate is intentionally platform-free (the Android-only parent-blob
 * pyramid in [rememberParentGlassBackdrop] stays gated separately).
 */
internal fun shouldUseDedicatedCropLayer(
    isActivePill: Boolean,
    activeTier: RenderTier,
    cropScale: Float,
    hasFullOpticsSlot: Boolean,
): Boolean = !isActivePill && activeTier != RenderTier.Tier4_Safe && cropScale > 0f && hasFullOpticsSlot

/**
 * Pure decision helper for whether a dedicated widget backdrop crop must be re-recorded.
 * Geometry changes (morphing size, position, or crop scale) and newly-captured source ticks
 * bypass pacer throttling so animated or newly returned surfaces never render stale crops.
 */
internal fun shouldCaptureDedicatedCrop(
    lastCapturedVersion: Long,
    lastWindowPos: Offset,
    lastCropScale: Float,
    lastSize: IntSize,
    sceneVersion: Long,
    offset: Offset,
    cropScale: Float,
    currentSize: IntSize,
    captureAllowedThisFrame: Boolean,
    captureTickChanged: Boolean = false,
): Boolean {
    if (lastCapturedVersion < 0L || captureTickChanged) return true
    if (lastWindowPos != offset || lastCropScale != cropScale || lastSize != currentSize) {
        return true
    }
    return lastCapturedVersion != sceneVersion && captureAllowedThisFrame
}

/**
 * Lifecycle-safe lease on one full-optics slot of [O] (a
 * `SovereignBackdropState` in production). The lease object is remembered
 * without keys, so its [held] state survives recompositions that recreate
 * keyed `remember` state: [sync] acquires at most once per owner, releases
 * when the surface stops wanting the slot (hidden, slot-capped tier, or a
 * different owner), and [release] is idempotent — the three transitions the
 * previous `DisposableEffect` release missed when its captured state was
 * recreated on visibility flips, leaking the slot until composition died
 * (#552).
 */
internal class OpticsSlotLease<O : Any>(
    private val tryAcquire: (O) -> Boolean,
    private val releaseSlot: (O) -> Unit,
) {
    private var owner: O? = null

    var held: Boolean = false
        private set

    /** Acquires from [ownerState] when wanted and not already held there; releases otherwise. */
    fun sync(
        wantsSlot: Boolean,
        ownerState: O?,
    ): Boolean {
        if (!wantsSlot || ownerState == null) {
            release()
            return false
        }
        if (held && owner === ownerState) return true
        release()
        held = tryAcquire(ownerState)
        owner = if (held) ownerState else null
        return held
    }

    /** Releases the held slot, if any. Safe to call repeatedly. */
    fun release() {
        if (held) owner?.let(releaseSlot)
        held = false
        owner = null
    }
}

@Composable
private fun Modifier.drawSovereignInteractiveGlass(
    isDark: Boolean,
    backdrop: PlatformBackdrop,
    layer: GraphicsLayer?,
    luminance: () -> Float,
    shape: Shape,
    interaction: GlassInteraction?,
    pressedScale: Float,
    blurScale: Float,
    minScrim: Float,
    maxScrim: Float,
    backdropLevel: GlassBackdropLevel,
    refractDepthDp: Float,
    pressProgressOverride: (() -> Float)?,
    localOffsetInParent: (() -> Offset)? = null,
    glassRole: GlassRole = GlassRole.CHROME_BAR,
    isVisible: Boolean = LocalGlassSurfaceVisible.current,
): Modifier {
    val currentTier by SovereignGraphicsRuntime.tierFlow.collectAsState()
    val manualOverride by SovereignGraphicsRuntime.manualTierOverrideFlow.collectAsState()
    val activeTier = currentTier ?: RenderTier.Tier2_Balanced
    val cropScale = when (backdropLevel) {
        GlassBackdropLevel.FROSTED -> BackdropResolutionPolicy.frostedCropScale(activeTier)
        GlassBackdropLevel.CLEAR -> BackdropResolutionPolicy.clearCropScale(activeTier)
    }
    val parentBackdrop = LocalParentGlassBackdrop.current
    val isActivePill = glassRole == GlassRole.ACTIVE_PILL
    val consumesOpticsSlot =
        isVisible &&
            !isActivePill &&
            shouldConsumeFullOpticsSlot(
                hasParentBackdrop = parentBackdrop != null,
                activeTier = activeTier,
                cropScale = cropScale,
            )
    val dedicatedSurfaceLayer = rememberGraphicsLayer()
    val offsetHolder = remember { SovereignOffsetHolder() }
    val cropCache = remember { SovereignCropCache() }
    val backdropState = SovereignBackdropRegistry.get(backdrop)
    // The lease is remembered without keys so acquire/release survives the
    // recompositions that recreate keyed state on visibility/tier flips;
    // `opticsSlotHeld` only mirrors the lease into composition (#552).
    val opticsSlotLease = remember {
        OpticsSlotLease<SovereignBackdropState>(
            tryAcquire = { it.tryAcquireFullOpticsSlot() },
            releaseSlot = { it.releaseFullOpticsSlot() },
        )
    }
    var opticsSlotHeld by remember { mutableStateOf(false) }
    val hasFullOpticsSlot = !consumesOpticsSlot || backdropState == null || opticsSlotHeld
    val slotRetryTick = if (isVisible && consumesOpticsSlot && !hasFullOpticsSlot) {
        backdropState?.readOpticsSlotTick() ?: 0
    } else {
        0
    }

    LaunchedEffect(backdropState, consumesOpticsSlot, slotRetryTick, isVisible) {
        opticsSlotHeld = opticsSlotLease.sync(
            wantsSlot = isVisible && consumesOpticsSlot,
            ownerState = backdropState,
        )
    }

    DisposableEffect(opticsSlotLease) {
        onDispose {
            opticsSlotLease.release()
            opticsSlotHeld = false
        }
    }

    DisposableEffect(backdropState, consumesOpticsSlot, backdropLevel, isActivePill, isVisible) {
        if (isVisible && !isActivePill) {
            backdropState?.acquireLevel(backdropLevel)
        }
        onDispose {
            if (isVisible && !isActivePill) {
                backdropState?.releaseLevel(backdropLevel)
            }
        }
    }

    val density = LocalDensity.current
    val blurRadiusPx = with(density) {
        (PrimitiveTokens.blurRadiusMedium.toPx() * blurScale).coerceAtLeast(0f)
    }
    val refractPx = with(density) { refractDepthDp.dp.toPx().coerceAtLeast(0f) }
    val padPx = with(density) {
        minOf(maxOf(blurRadiusPx, refractPx), 16.dp.toPx()).coerceAtLeast(1f)
    }
    val inlineBlurPx = if (backdropLevel == GlassBackdropLevel.CLEAR || activeTier == RenderTier.Tier3_Legacy) {
        with(density) { 4.dp.toPx() * blurScale }.coerceAtLeast(1f)
    } else {
        0f
    }

    val sourceLayer = parentBackdrop?.layer ?: backdropState?.layer ?: layer ?: dedicatedSurfaceLayer
    val useDedicatedCropLayer = shouldUseDedicatedCropLayer(
        isActivePill = isActivePill,
        activeTier = activeTier,
        cropScale = cropScale,
        hasFullOpticsSlot = hasFullOpticsSlot,
    )
    DisposableEffect(useDedicatedCropLayer, isVisible, activeTier) {
        if (!useDedicatedCropLayer || !isVisible) {
            cropCache.reset()
        }
        onDispose {
            cropCache.reset()
        }
    }
    val requestLayer = if (useDedicatedCropLayer) {
        dedicatedSurfaceLayer
    } else {
        sourceLayer
    }
    val scrimColor = if (isDark) Color.Black else Color.White
    val snapshot = if (parentBackdrop == null && !isActivePill) backdropState?.snapshot else null
    val surfaceAnchor = MaterialTheme.colorScheme.surfaceContainerLow

    // Draw-phase EMA smoother for backdropLuma prevents strobe pumping during fast feed scrolls.
    // Seeded lazily on the first draw pass so composition never subscribes to tweened luminance.
    val smoothedLumaState = remember { floatArrayOf(Float.NaN) }
    val smoothedLuminance = remember(luminance) {
        {
            val raw = luminance().coerceIn(0f, 1f)
            val prev = smoothedLumaState[0]
            val next = if (prev.isNaN()) raw else prev + (raw - prev) * 0.18f
            smoothedLumaState[0] = next
            next
        }
    }

    val request = remember(
        requestLayer,
        backdropState,
        snapshot,
        shape,
        scrimColor,
        minScrim,
        maxScrim,
        blurScale,
        useDedicatedCropLayer,
        backdropLevel,
        cropScale,
        padPx,
        inlineBlurPx,
        refractDepthDp,
        pressProgressOverride,
        interaction,
        glassRole,
        isDark,
        surfaceAnchor,
        activeTier,
        manualOverride,
    ) {
        GlassRenderRequest(
            backdrop = requestLayer,
            shape = shape,
            tint = Color.Transparent,
            snapshot = snapshot,
            luminance = smoothedLuminance,
            scrimColor = scrimColor,
            minScrim = minScrim,
            maxScrim = maxScrim,
            blurScale = blurScale,
            sourceOffset = if (useDedicatedCropLayer || requestLayer !== sourceLayer) {
                { Offset.Zero }
            } else {
                { offsetHolder.offset }
            },
            ownsBackdropLayer = useDedicatedCropLayer,
            backdropLevel = backdropLevel,
            backdropScale = if (useDedicatedCropLayer) cropScale else 1f,
            backdropPreBlurred = false,
            pressProgress = { pressProgressOverride?.invoke() ?: interaction?.pressProgress ?: 0f },
            refractDepthDp = refractDepthDp,
            padPx = if (useDedicatedCropLayer) padPx else 0f,
            inlineBlurPx = inlineBlurPx,
            cropScale = if (useDedicatedCropLayer) cropScale else 1f,
            glassRole = glassRole,
            isDarkTheme = isDark,
            surfaceAnchor = surfaceAnchor,
            useMaterialResolver = true,
            renderTier = activeTier,
        )
    }

    val resolvedShadowMaterial = remember(glassRole, isDark, surfaceAnchor, activeTier, manualOverride) {
        val baseGlassTier = when (activeTier) {
            RenderTier.Tier1_Ultra -> SovereignGlassTier.TIER_1_FULL_GAUSSIAN
            RenderTier.Tier2_Balanced -> SovereignGlassTier.TIER_2_SCALED_GAUSSIAN
            RenderTier.Tier3_Legacy -> SovereignGlassTier.TIER_3_KAWASE_INLINE
            RenderTier.Tier4_Safe -> SovereignGlassTier.TIER_4_SOLID_TINT
        }
        GlassMaterialResolver.resolve(
            role = glassRole,
            isDarkTheme = isDark,
            surfaceAnchor = surfaceAnchor,
            backdropLuma = 0.5f,
            tier = SovereignGraphicsRuntime.effectiveGlassTier(baseGlassTier),
        )
    }

    // Measure position outside our press-scale graphicsLayer and compute via center-invariant
    // coordinates so external center-pivot scaling (e.g. LiquidGlassTabBar drag stretch) does
    // not shift the sampled backdrop crop.
    val positioned = this.onGloballyPositioned { glassCoords ->
        val state = SovereignBackdropRegistry.get(backdrop) ?: return@onGloballyPositioned
        val srcCoords = state.sourceCoordinates
        if (srcCoords != null && srcCoords.isAttached && glassCoords.isAttached) {
            val halfSize = Offset(glassCoords.size.width / 2f, glassCoords.size.height / 2f)
            val pos = srcCoords.localPositionOf(glassCoords, halfSize) - halfSize
            offsetHolder.offset = pos
            offsetHolder.isInViewport =
                glassCoords.size.width > 0 &&
                glassCoords.size.height > 0 &&
                srcCoords.size.width > 0 &&
                srcCoords.size.height > 0 &&
                pos.x < srcCoords.size.width &&
                pos.x + glassCoords.size.width > 0f &&
                pos.y < srcCoords.size.height &&
                pos.y + glassCoords.size.height > 0f
        } else {
            offsetHolder.isInViewport = false
        }
    }

    val scaled = if (interaction != null) {
        positioned.graphicsLayer {
            val scale = lerp(1f, pressedScale, interaction.pressProgress)
            scaleX = scale
            scaleY = scale
        }
    } else {
        positioned
    }

    val needsSharedLayerRecord = !useDedicatedCropLayer &&
        layer != null &&
        layer !== sourceLayer &&
        layer !== dedicatedSurfaceLayer
    val prepared = if (isVisible && (useDedicatedCropLayer || needsSharedLayerRecord)) {
        scaled.drawBehind {
            if (!offsetHolder.isInViewport || size.width <= 0.5f || size.height <= 0.5f) return@drawBehind
            val state = SovereignBackdropRegistry.get(backdrop)
            // Read captureTick in draw phase so captured source changes invalidate widget crops
            // without waking consumers on source-only trailing flushes.
            val captureTick = state?.readCaptureTick() ?: -1
            if (state != null &&
                !state.isRecording &&
                sourceLayer.size.width > 0 &&
                sourceLayer.size.height > 0
            ) {
                val offset = offsetHolder.offset
                val targetLayer = if (useDedicatedCropLayer) dedicatedSurfaceLayer else layer
                val wInt = size.width.roundToInt().coerceAtLeast(1)
                val hInt = size.height.roundToInt().coerceAtLeast(1)
                val currentSize = IntSize(wInt, hInt)
                if (targetLayer != null && targetLayer !== sourceLayer) {
                    if (parentBackdrop != null) {
                        // Shared Container Backdrop (S24 v2 Section 1C): sample parent capsule's
                        // frozen padded crop with 0 scene captures and 0 blur passes.
                        val relOffset = localOffsetInParent?.invoke() ?: run {
                            val parentPos = parentBackdrop.capsuleWindowPos()
                            Offset(offset.x - parentPos.x, offset.y - parentPos.y)
                        }
                        val relX = relOffset.x
                        val relY = relOffset.y
                        val cropW = ((size.width + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                        val cropH = ((size.height + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                        val relScale = if (parentBackdrop.scale > 0f) cropScale / parentBackdrop.scale else cropScale
                        targetLayer.record(
                            density = this,
                            layoutDirection = layoutDirection,
                            size = IntSize(cropW, cropH),
                        ) {
                            scale(relScale, relScale, pivot = Offset.Zero) {
                                translate(
                                    -(relX + parentBackdrop.padPx - padPx) * parentBackdrop.scale,
                                    -(relY + parentBackdrop.padPx - padPx) * parentBackdrop.scale,
                                ) {
                                    drawLayer(parentBackdrop.layer)
                                }
                            }
                        }
                    } else {
                        val shouldCapture = shouldCaptureDedicatedCrop(
                            lastCapturedVersion = cropCache.lastCapturedVersion,
                            lastWindowPos = cropCache.lastWindowPos,
                            lastCropScale = cropCache.lastCropScale,
                            lastSize = cropCache.lastSize,
                            sceneVersion = state.sceneVersion,
                            offset = offset,
                            cropScale = cropScale,
                            currentSize = currentSize,
                            captureAllowedThisFrame = state.captureAllowedThisFrame,
                            captureTickChanged = captureTick != cropCache.lastCaptureTick,
                        )
                        if (shouldCapture) {
                            val cropW = ((size.width + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                            val cropH = ((size.height + 2f * padPx) * cropScale).roundToInt().coerceAtLeast(1)
                            targetLayer.record(
                                density = this,
                                layoutDirection = layoutDirection,
                                size = IntSize(cropW, cropH),
                            ) {
                                scale(cropScale, cropScale, pivot = Offset.Zero) {
                                    translate(-offset.x + padPx, -offset.y + padPx) {
                                        drawLayer(sourceLayer)
                                    }
                                }
                            }
                            cropCache.lastCapturedVersion = state.sceneVersion
                            cropCache.lastWindowPos = offset
                            cropCache.lastCropScale = cropScale
                            cropCache.lastSize = currentSize
                            cropCache.lastCaptureTick = captureTick
                        }
                    }
                }
            }
        }
    } else {
        scaled
    }

    if (!isVisible) {
        return scaled
    }

    val shadowed = if (resolvedShadowMaterial.outerShadowElevation > 0.dp && resolvedShadowMaterial.outerShadowAlpha > 0f) {
        val shadowColor = Color.Black.copy(alpha = resolvedShadowMaterial.outerShadowAlpha)
        prepared.sovereignShadow(
            elevation = resolvedShadowMaterial.outerShadowElevation,
            shape = shape,
            clip = false,
            spotColor = shadowColor,
            ambientColor = shadowColor.copy(alpha = shadowColor.alpha * 0.65f),
        )
    } else {
        prepared
    }

    return shadowed
        .streamifyGlass(request = request, interaction = interaction)
        .then(
            if (interaction != null) {
                Modifier.pointerInput(interaction) { interaction.detectPress(this) }
            } else {
                Modifier
            },
        )
}

private fun Modifier.drawKyantInteractiveGlass(
    isDark: Boolean,
    backdrop: PlatformBackdrop,
    layer: GraphicsLayer?,
    luminance: () -> Float,
    shape: Shape,
    interaction: GlassInteraction?,
    pressedScale: Float,
    highlight: Highlight,
    blurScale: Float,
    minScrim: Float,
    maxScrim: Float,
): Modifier =
    this
        .drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            // Kyant's own default is Highlight.Default, whose HighlightStyle.Default is a
            // DIRECTIONAL rim (angle 45°, falloff 1f) — it lights one side rather than the
            // whole outline. That reads well on an elongated pill, whose long edge catches
            // the sweep, and is nearly invisible on a small circle. Pass Highlight.Plain for
            // a uniform rim all the way round.
            highlight = { highlight },
            effects = {
                val l = (luminance() * 2f - 1f).let { sign(it) * it * it }
                val press = interaction?.pressProgress ?: 0f
                vibrancy()
                colorControls(
                    // Neutral brightness/contrast: the old curve brightened + washed the glass out
                    // to white on bright backgrounds ("đục trắng"). Darkening is done in onDrawSurface.
                    brightness = 0.05f,
                    contrast = 1f,
                    saturation = 1.5f,
                )
                blur(
                    (
                        if (l > 0f) {
                            lerp(8f.dp.toPx(), 16f.dp.toPx(), l)
                        } else {
                            lerp(8f.dp.toPx(), 2f.dp.toPx(), -l)
                        }
                    ) * blurScale + 2f.dp.toPx() * press,
                )
                // refractionHeight stays below the stadium inradius (minDimension / 2) so the
                // top and bottom refraction never meet at the medial axis — that meeting point on
                // a wide pill is what produced the dark horizontal seam. depthEffect is off to
                // match the crisp Kyant demo look and avoid the radial discontinuity at the centre.
                lens(size.minDimension / 4f + 2f.dp.toPx() * press, size.minDimension / 2f, false)
            },
            onDrawBackdrop = { drawBackdrop ->
                if (layer != null) {
                    layer.record { drawBackdrop() }
                    drawLayer(layer)
                } else {
                    drawBackdrop()
                }
            },
            onDrawSurface = {
                // Stay "đục đen": darken more as the background brightens so the glass never washes
                // out to white (shared by the bottom bar capsule, search FAB and detail-screen pills).
                val darken = lerp(minScrim, maxScrim, ((luminance() - 0.3f) / 0.5f).coerceIn(0f, 1f))
                drawRect((if (isDark) Color.Black else Color.White).copy(alpha = darken))
                val press = interaction?.pressProgress ?: 0f
                if (press > 0f) {
                    drawRect(
                        brush =
                            Brush.radialGradient(
                                colors =
                                    listOf(
                                        Color.White.copy(alpha = 0.18f * press),
                                        Color.Transparent,
                                    ),
                                center = interaction?.touchPosition ?: Offset(size.width / 2f, size.height / 2f),
                                radius = size.minDimension * 1.2f,
                            ),
                        blendMode = BlendMode.Plus,
                    )
                }
            },
            layerBlock =
                if (interaction != null) {
                    {
                        val scale = lerp(1f, pressedScale, interaction.pressProgress)
                        scaleX = scale
                        scaleY = scale
                    }
                } else {
                    null
                },
        ).then(
            if (interaction != null) {
                Modifier.pointerInput(interaction) { interaction.detectPress(this) }
            } else {
                Modifier
            },
        )

/**
 * Observe-only drag/press recogniser ported from Kyant's catalog
 * `DragGestureInspector`. It never consumes events, so a glass surface can react
 * to a press while the buttons it wraps still handle their own taps.
 */
internal suspend fun PointerInputScope.inspectDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)

        val down = awaitFirstDown(requireUnconsumed = false)

        onDragStart(down)
        onDrag(down, Offset.Zero)
        val upEvent =
            drag(
                pointerId = down.id,
                onDrag = { onDrag(it, it.positionChange()) },
            )
        if (upEvent == null) {
            onDragCancel()
        } else {
            onDragEnd(upEvent)
        }
    }
}

private suspend inline fun AwaitPointerEventScope.drag(
    pointerId: PointerId,
    onDrag: (PointerInputChange) -> Unit,
): PointerInputChange? {
    val isPointerUp = currentEvent.changes.fastFirstOrNull { it.id == pointerId }?.pressed != true
    if (isPointerUp) {
        return null
    }
    var pointer = pointerId
    while (true) {
        val change = awaitDragOrUp(pointer) ?: return null
        if (change.isConsumed) {
            return null
        }
        if (change.changedToUpIgnoreConsumed()) {
            return change
        }
        onDrag(change)
        pointer = change.id
    }
}

private suspend inline fun AwaitPointerEventScope.awaitDragOrUp(pointerId: PointerId): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent()
        val dragEvent = event.changes.fastFirstOrNull { it.id == pointer } ?: return null
        if (dragEvent.changedToUpIgnoreConsumed()) {
            val otherDown = event.changes.fastFirstOrNull { it.pressed }
            if (otherDown == null) {
                return dragEvent
            } else {
                pointer = otherDown.id
            }
        } else {
            val hasDragged = dragEvent.previousPosition != dragEvent.position
            if (hasDragged) {
                return dragEvent
            }
        }
    }
}
