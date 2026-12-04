package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.drawInteractiveGlass
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.streamify.graphics.api.GlassBackdropLevel
import com.streamify.graphics.api.GlassBackdropSnapshot
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.api.rememberGlassBackdrop
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.telemetry.SovereignGpuLog
import kotlin.math.roundToInt
import kotlin.math.sign
import com.kyant.backdrop.backdrops.layerBackdrop as nativeBackdrop

/**
 * The backdrop a glass surface samples from.
 *
 * This used to be an `expect class` with a real Android actual and a no-op JVM one,
 * because desktop was assumed to have no Kyant backend. It does: `io.github.kyant0:backdrop`
 * is a KMP artifact declared in `commonMain`, and its desktop variant ships the same
 * API backed by `SkikoRuntimeShader`. So there is nothing left to abstract over — the
 * whole effect is plain common code, and the alias only survives so the ~20 call sites
 * keep reading `PlatformBackdrop`.
 */
typealias PlatformBackdrop = LayerBackdrop

/**
 * Pure cadence & trailing-edge flush state machine for the shared backdrop
 * pyramid (S24 Phase 1). Extracted as pure Kotlin so it is unit-testable in
 * `commonTest` without a Compose runtime.
 */
internal class SovereignPyramidPacer(
    private val scheduleVsync: (() -> Unit) -> Unit = ::scheduleSovereignVsyncFlush,
    private val onFlushRequested: () -> Unit = {},
) {
    var sceneVersion: Long = 0L
        private set
    var lastPyramidVersion: Long = -1L
        private set
    private var paceFlip: Boolean = false
    var skippedWhileDirty: Boolean = false
        private set
    var trailingFlushScheduled: Boolean = false
        private set

    fun markSceneDirty() {
        sceneVersion++
    }

    /**
     * Returns `true` if the pyramid should re-record on this frame, or `false`
     * if it is clean or paced-skipped (scheduling a single trailing vsync flush
     * so resting frames never stay 1 frame stale).
     */
    fun shouldUpdatePyramid(paceAt60Hz: Boolean): Boolean {
        if (lastPyramidVersion == sceneVersion) return false
        if (paceAt60Hz) {
            paceFlip = !paceFlip
            if (!paceFlip) {
                skippedWhileDirty = true
                if (!trailingFlushScheduled) {
                    trailingFlushScheduled = true
                    scheduleVsync {
                        trailingFlushScheduled = false
                        if (skippedWhileDirty) {
                            skippedWhileDirty = false
                            onFlushRequested()
                        }
                    }
                }
                return false
            }
        }
        skippedWhileDirty = false
        lastPyramidVersion = sceneVersion
        return true
    }
}

/**
 * Beta-gated Sovereign backdrop capture & shared downsampled pyramid state
 * attached to a [PlatformBackdrop] only while [LocalSovereignGraphicsBeta] is `true`.
 */
internal class SovereignBackdropState(
    var backgroundColor: Color,
    val layer: GraphicsLayer,
    val clearLayer: GraphicsLayer?,
    val frostedLayer: GraphicsLayer?,
    val snapshot: GlassBackdropSnapshot?,
    val pyramidSupported: Boolean,
) {
    var sourceCoordinates: LayoutCoordinates? = null
    var isRecording: Boolean = false
    var clearConsumerCount: Int = 0
        private set
    var frostedConsumerCount: Int = 0
        private set

    private val flushTick: MutableIntState = mutableIntStateOf(0)
    private var clearBlurRadiusPx: Float = -1f
    private var frostedBlurRadiusPx: Float = -1f

    val pacer = SovereignPyramidPacer(
        onFlushRequested = { flushTick.intValue++ },
    )

    fun hasConsumers(): Boolean = clearConsumerCount > 0 || frostedConsumerCount > 0

    fun acquireLevel(level: GlassBackdropLevel) {
        when (level) {
            GlassBackdropLevel.CLEAR -> clearConsumerCount++
            GlassBackdropLevel.FROSTED -> frostedConsumerCount++
        }
        SovereignGpuLog.d(
            "pyramid mount level=$level clear=$clearConsumerCount frosted=$frostedConsumerCount",
        )
    }

    fun releaseLevel(level: GlassBackdropLevel) {
        when (level) {
            GlassBackdropLevel.CLEAR -> clearConsumerCount = (clearConsumerCount - 1).coerceAtLeast(0)
            GlassBackdropLevel.FROSTED -> frostedConsumerCount = (frostedConsumerCount - 1).coerceAtLeast(0)
        }
        SovereignGpuLog.d(
            "pyramid unmount level=$level clear=$clearConsumerCount frosted=$frostedConsumerCount",
        )
    }

    fun readFlushTick(): Int = flushTick.intValue

    fun resolveLayerFor(level: GlassBackdropLevel): Pair<GraphicsLayer, Float> {
        if (!pyramidSupported) return layer to 1f
        return when (level) {
            GlassBackdropLevel.CLEAR -> (clearLayer ?: layer) to if (clearLayer != null) 0.5f else 1f
            GlassBackdropLevel.FROSTED -> (frostedLayer ?: layer) to if (frostedLayer != null) 0.25f else 1f
        }
    }

    fun updatePyramidIfDirty(
        density: Density,
        layoutDirection: LayoutDirection,
    ) {
        if (!pyramidSupported || !hasConsumers()) return
        val sceneSize = layer.size
        if (sceneSize.width <= 0 || sceneSize.height <= 0) return

        val refreshHz = SovereignGraphicsRuntime.currentRefreshRateHz()
        val currentTier = SovereignGraphicsRuntime.currentTier()
        val paceAt60Hz = refreshHz >= 90.0 && currentTier != RenderTier.Tier1_Ultra
        if (!pacer.shouldUpdatePyramid(paceAt60Hz)) return

        if (clearConsumerCount > 0 && clearLayer != null) {
            val clearRadiusPx = with(density) { 5.dp.toPx() * 0.5f }
            if (clearBlurRadiusPx != clearRadiusPx) {
                clearBlurRadiusPx = clearRadiusPx
                clearLayer.renderEffect = BlurEffect(clearRadiusPx, clearRadiusPx, TileMode.Clamp)
            }
            val w = (sceneSize.width * 0.5f).roundToInt().coerceAtLeast(1)
            val h = (sceneSize.height * 0.5f).roundToInt().coerceAtLeast(1)
            clearLayer.record(
                density = density,
                layoutDirection = layoutDirection,
                size = IntSize(w, h),
            ) {
                scale(0.5f, 0.5f, Offset.Zero) {
                    drawLayer(layer)
                }
            }
        }

        if (frostedConsumerCount > 0 && frostedLayer != null) {
            val frostedRadiusPx = with(density) { 18.dp.toPx() * 0.25f }
            if (frostedBlurRadiusPx != frostedRadiusPx) {
                frostedBlurRadiusPx = frostedRadiusPx
                frostedLayer.renderEffect = BlurEffect(frostedRadiusPx, frostedRadiusPx, TileMode.Clamp)
            }
            val w = (sceneSize.width * 0.25f).roundToInt().coerceAtLeast(1)
            val h = (sceneSize.height * 0.25f).roundToInt().coerceAtLeast(1)
            frostedLayer.record(
                density = density,
                layoutDirection = layoutDirection,
                size = IntSize(w, h),
            ) {
                scale(0.25f, 0.25f, Offset.Zero) {
                    drawLayer(layer)
                }
            }
        }
    }
}

/**
 * Pure commonMain reference-identity registry pairing active [LayerBackdrop] instances
 * with their beta-gated [SovereignBackdropState]. Empty whenever `sovereignGraphicsBeta`
 * or `liquidGlassEnabled` is `false`, guaranteeing zero capture/readback overhead on the off path.
 */
internal object SovereignBackdropRegistry {
    private val entries = mutableListOf<Pair<LayerBackdrop, SovereignBackdropState>>()

    fun register(backdrop: LayerBackdrop, state: SovereignBackdropState) {
        val idx = entries.indexOfFirst { it.first === backdrop }
        if (idx >= 0) {
            entries[idx] = backdrop to state
        } else {
            entries.add(backdrop to state)
        }
    }

    fun unregister(backdrop: LayerBackdrop, state: SovereignBackdropState) {
        entries.removeAll { it.first === backdrop && it.second === state }
    }

    fun get(backdrop: LayerBackdrop): SovereignBackdropState? =
        entries.firstOrNull { it.first === backdrop }?.second
}

/** Marks a composable as the source layer that sibling glass surfaces refract. */
fun Modifier.layerBackdrop(backdrop: PlatformBackdrop): Modifier {
    val sovereignState = SovereignBackdropRegistry.get(backdrop)
    if (sovereignState == null) {
        return this.nativeBackdrop(backdrop)
    }
    return this
        .onGloballyPositioned { coordinates ->
            sovereignState.sourceCoordinates = coordinates
        }
        .drawWithContent {
            // Read flushTick in draw phase so trailing-edge vsync flush invalidates draw cleanly.
            sovereignState.readFlushTick()
            if (sovereignState.isRecording || (!sovereignState.hasConsumers() && sovereignState.snapshot == null)) {
                drawContent()
            } else {
                sovereignState.isRecording = true
                try {
                    sovereignState.layer.record {
                        drawRect(sovereignState.backgroundColor)
                        this@drawWithContent.drawContent()
                    }
                    sovereignState.pacer.markSceneDirty()
                    sovereignState.updatePyramidIfDirty(this, layoutDirection)
                    sovereignState.snapshot?.requestCapture()
                } finally {
                    sovereignState.isRecording = false
                }
                drawLayer(sovereignState.layer)
            }
        }
}

@Composable
fun rememberBackdrop(color: Color): PlatformBackdrop {
    val native = rememberLayerBackdrop {
        drawRect(color)
        drawContent()
    }
    if (!LocalSovereignGraphicsBeta.current || !LocalLiquidGlassEnabled.current) {
        return native
    }
    val pyramidSupported = remember { isSovereignPyramidSupported() }
    val sovereignLayer = rememberGraphicsLayer()
    val clearLayer = if (pyramidSupported) rememberGraphicsLayer() else null
    val frostedLayer = if (pyramidSupported) rememberGraphicsLayer() else null
    // Android AGSL / RenderEffect lanes consume GraphicsLayer directly on GPU;
    // only Skiko targets need the offscreen ImageBitmap snapshot bridge.
    val snapshot = if (getPlatform() != Platform.Android) {
        rememberGlassBackdrop(sovereignLayer, captureOnDemand = true)
    } else {
        null
    }
    // Never key on `color` (async palette updates would recreate state and wipe sourceCoordinates).
    val state = remember(native, sovereignLayer, clearLayer, frostedLayer, snapshot, pyramidSupported) {
        SovereignBackdropState(
            backgroundColor = color,
            layer = sovereignLayer,
            clearLayer = clearLayer,
            frostedLayer = frostedLayer,
            snapshot = snapshot,
            pyramidSupported = pyramidSupported,
        ).also { created ->
            SovereignBackdropRegistry.register(native, created)
        }
    }
    if (state.backgroundColor != color) {
        state.backgroundColor = color
        state.pacer.markSceneDirty()
        state.snapshot?.requestCapture()
    }
    DisposableEffect(native, state) {
        SovereignBackdropRegistry.register(native, state)
        onDispose { SovereignBackdropRegistry.unregister(native, state) }
    }
    return native
}

@Composable
fun Modifier.drawBackdropCustomShape(
    backdrop: PlatformBackdrop,
    layer: GraphicsLayer,
    luminanceAnimation: Float,
    shape: Shape,
): Modifier {
    if (LocalSovereignGraphicsBeta.current) {
        return this.drawInteractiveGlass(
            isDark = true,
            backdrop = backdrop,
            layer = layer,
            luminance = { luminanceAnimation },
            shape = shape,
            interaction = null,
        )
    }
    return this.drawBackdrop(
        backdrop = backdrop,
        effects = {
            val l = (luminanceAnimation * 2f - 1f).let { sign(it) * it * it }
            vibrancy()
            colorControls(
                // Neutral brightness/contrast: the old curve washed the glass out to white on bright
                // backgrounds ("đục trắng"). Darkening is done in onDrawSurface (keeps "đục đen").
                brightness = 0.05f,
                contrast = 1f,
                saturation = 1.5f,
            )
            blur(
                if (l > 0f) {
                    lerp(8f.dp.toPx(), 16f.dp.toPx(), l)
                } else {
                    lerp(8f.dp.toPx(), 2f.dp.toPx(), -l)
                },
            )
            lens(24f.dp.toPx(), size.minDimension / 2f, true)
        },
        onDrawBackdrop = { drawBackdrop ->
            drawBackdrop()
            layer.record { drawBackdrop() }
        },
        shape = { shape },
        onDrawSurface = {
            val darken = lerp(0.12f, 0.5f, ((luminanceAnimation - 0.3f) / 0.5f).coerceIn(0f, 1f))
            drawRect(Color.Black.copy(alpha = darken))
        },
    )
}
