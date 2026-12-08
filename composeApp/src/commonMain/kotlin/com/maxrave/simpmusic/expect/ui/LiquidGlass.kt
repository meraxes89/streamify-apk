package com.maxrave.simpmusic.expect.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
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
import dev.weft.compose.backdrop.WeftBackdropConfig
import dev.weft.compose.backdrop.WeftBackdropGate
import com.streamify.graphics.api.GlassBackdropLevel
import com.streamify.graphics.api.GlassBackdropSnapshot
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.api.rememberGlassBackdrop
import com.streamify.graphics.governor.BackdropResolutionPolicy
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.telemetry.SovereignGpuLog
import dev.weft.compose.pacer.WeftClaimGate
import dev.weft.weftNanoTime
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
 * pyramid (S24 Phase 1), backed by Weft's zero-alloc [WeftClaimGate] for
 * epoch gating and adaptive frame-budget backoff.
 */
internal class SovereignPyramidPacer(
    private val scheduleVsync: (() -> Unit) -> Unit = ::scheduleSovereignVsyncFlush,
    private val onFlushRequested: () -> Unit = {},
) {
    private val gate60 = WeftClaimGate(cadenceDivisor = 2, frameBudgetNanos = 8_333_333L)
    private val gate30 = WeftClaimGate(cadenceDivisor = 3, frameBudgetNanos = 8_333_333L)

    var sceneVersion: Long = 0L
        private set
    var lastPyramidVersion: Long = -1L
        private set
    var skippedWhileDirty: Boolean = false
        private set
    var trailingFlushScheduled: Boolean = false
        private set

    fun markSceneDirty() {
        sceneVersion++
    }

    /** Advances [sceneVersion] for downstream consumers after a capture without re-dirtying the pacer. */
    fun markSceneCaptured() {
        sceneVersion++
        lastPyramidVersion = sceneVersion
        skippedWhileDirty = false
    }

    fun reportFrameDurationNanos(durationNanos: Long) {
        gate60.reportFrameDurationNanos(durationNanos)
        gate30.reportFrameDurationNanos(durationNanos)
    }

    /**
     * Returns `true` if the crop should re-record on this frame, or `false`
     * if it is clean or paced-skipped (scheduling a single trailing vsync flush
     * so resting frames never stay 1 frame stale).
     */
    fun shouldUpdatePyramid(
        paceAt60Hz: Boolean,
        scrollCaptureHz: Int = if (paceAt60Hz) 60 else 120,
    ): Boolean {
        if (lastPyramidVersion == sceneVersion) return false
        val nowNs = weftNanoTime()
        val allowed = when {
            scrollCaptureHz <= 30 -> {
                val ok = gate30.shouldRecord(sceneVersion, nowNs)
                if (ok) gate30.markRecorded(sceneVersion, nowNs)
                ok
            }
            paceAt60Hz || scrollCaptureHz <= 60 -> {
                val ok = gate60.shouldRecord(sceneVersion, nowNs)
                if (ok) gate60.markRecorded(sceneVersion, nowNs)
                ok
            }
            else -> true
        }
        if (!allowed) {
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
        skippedWhileDirty = false
        lastPyramidVersion = sceneVersion
        return true
    }
}

/**
 * Shared parent-container glass backdrop (S24 v2 Section 1C): lets child glass
 * surfaces (e.g. the sliding TabBar blob) sample their parent capsule's frozen
 * padded crop with 0 extra scene captures and 0 blur passes.
 */
internal data class ParentGlassBackdrop(
    val layer: GraphicsLayer,
    val capsuleWindowPos: () -> Offset,
    val scale: Float,
    val padPx: Float,
)

internal val LocalParentGlassBackdrop = staticCompositionLocalOf<ParentGlassBackdrop?> { null }

/** True while a primary feed `LazyColumn` is actively flinging/scrolling. */
internal val LocalContentScrollInProgress = compositionLocalOf { false }

/**
 * Beta-gated Sovereign backdrop capture state attached to a [PlatformBackdrop]
 * only while [LocalSovereignGraphicsBeta] is `true`.
 *
 * S24 v2 deletes the full-screen `clearLayer` / `frostedLayer` pyramid FBOs and
 * keeps a single full-screen `RenderNode` display list ([layer]) consumed by
 * per-widget padded crops (`widgetCropLayer`).
 */
internal class SovereignBackdropState(
    var backgroundColor: Color,
    val layer: GraphicsLayer,
    val snapshot: GlassBackdropSnapshot?,
    val pyramidSupported: Boolean,
) {
    var sourceCoordinates: LayoutCoordinates? = null
    var isRecording: Boolean = false
    var clearConsumerCount: Int = 0
        private set
    var frostedConsumerCount: Int = 0
        private set
    var activeFullOpticsCount: Int = 0
        private set
    private val opticsSlotTick: MutableIntState = mutableIntStateOf(0)

    fun readOpticsSlotTick(): Int = opticsSlotTick.intValue

    fun tryAcquireFullOpticsSlot(): Boolean {
        if (activeFullOpticsCount >= MAX_FULL_OPTICS_SURFACES) {
            SovereignGpuLog.d(
                "optics cap_reached active=$activeFullOpticsCount max=$MAX_FULL_OPTICS_SURFACES",
            )
            return false
        }
        activeFullOpticsCount++
        return true
    }

    fun releaseFullOpticsSlot() {
        val prev = activeFullOpticsCount
        activeFullOpticsCount = (prev - 1).coerceAtLeast(0)
        if (activeFullOpticsCount < prev) {
            opticsSlotTick.intValue++
        }
    }

    companion object {
        /** S24 v2 Section 5: cap simultaneous full-optics shader crops to 3 surfaces. */
        const val MAX_FULL_OPTICS_SURFACES = 3
    }

    private val flushTick: MutableIntState = mutableIntStateOf(0)

    val pacer = SovereignPyramidPacer(
        onFlushRequested = { flushTick.intValue++ },
    )

    val backdropGate = WeftBackdropGate(
        WeftBackdropConfig(
            scale = 0.25f,
            quantizePx = 32,
            minIntervalNanos = 33_333_333L,
        ),
    )

    val sceneVersion: Long
        get() = pacer.sceneVersion

    var captureAllowedThisFrame: Boolean = true
        private set

    fun evaluateFramePacing() {
        val refreshHz = SovereignGraphicsRuntime.currentRefreshRateHz()
        val currentTier = SovereignGraphicsRuntime.currentTier() ?: RenderTier.Tier2_Balanced
        val paceAt60Hz = refreshHz >= 90.0 && currentTier != RenderTier.Tier1_Ultra
        val scrollHz = BackdropResolutionPolicy.scrollCaptureHz(currentTier, refreshHz)
        captureAllowedThisFrame = pacer.shouldUpdatePyramid(paceAt60Hz, scrollHz)
    }

    fun hasConsumers(): Boolean = clearConsumerCount > 0 || frostedConsumerCount > 0

    fun acquireLevel(level: GlassBackdropLevel) {
        when (level) {
            GlassBackdropLevel.CLEAR -> clearConsumerCount++
            GlassBackdropLevel.FROSTED -> frostedConsumerCount++
        }
        SovereignGpuLog.d(
            "crop mount level=$level clear=$clearConsumerCount frosted=$frostedConsumerCount",
        )
    }

    fun releaseLevel(level: GlassBackdropLevel) {
        when (level) {
            GlassBackdropLevel.CLEAR -> clearConsumerCount = (clearConsumerCount - 1).coerceAtLeast(0)
            GlassBackdropLevel.FROSTED -> frostedConsumerCount = (frostedConsumerCount - 1).coerceAtLeast(0)
        }
        SovereignGpuLog.d(
            "crop unmount level=$level clear=$clearConsumerCount frosted=$frostedConsumerCount",
        )
    }

    fun readFlushTick(): Int = flushTick.intValue

    fun requestTrailingFlush() {
        flushTick.intValue++
    }
}

/**
 * Pure commonMain reference-identity registry pairing active [LayerBackdrop] instances
 * with their beta-gated [SovereignBackdropState]. Empty whenever `sovereignGraphicsBeta`
 * or `liquidGlassEnabled` is `false`, guaranteeing zero capture/readback overhead on the off path.
 */
internal object SovereignBackdropRegistry {
    private val entries = mutableListOf<Pair<LayerBackdrop, SovereignBackdropState>>()
    var isScrollInProgress: Boolean = false
        private set

    fun setScrollInProgress(active: Boolean) {
        if (isScrollInProgress == active) return
        isScrollInProgress = active
        for (i in entries.indices) {
            entries[i].second.backdropGate.setScrollInProgress(active)
            if (!active) {
                entries[i].second.requestTrailingFlush()
            }
        }
    }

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
        if (SovereignGraphicsRuntime.isTier4Safe()) {
            return this
        }
        return this.nativeBackdrop(backdrop)
    }
    return this
        .onGloballyPositioned { coordinates ->
            sovereignState.sourceCoordinates = coordinates
        }
        .drawWithContent {
            // Read flushTick in draw phase so trailing-edge vsync flush invalidates draw cleanly.
            sovereignState.readFlushTick()
            if (SovereignGraphicsRuntime.isTier4Safe() || !dev.weft.boot.WeftBootGate.isWarmed) {
                drawContent()
            } else if (sovereignState.isRecording || (!sovereignState.hasConsumers() && sovereignState.snapshot == null)) {
                drawContent()
            } else {
                val flingFreeze =
                    (SovereignBackdropRegistry.isScrollInProgress || sovereignState.backdropGate.isFlingFrozen) &&
                        sovereignState.pacer.lastPyramidVersion >= 0L
                if (!flingFreeze) {
                    sovereignState.evaluateFramePacing()
                    if (sovereignState.captureAllowedThisFrame || sovereignState.pacer.lastPyramidVersion < 0L) {
                        sovereignState.isRecording = true
                        try {
                            sovereignState.layer.record {
                                drawRect(sovereignState.backgroundColor)
                                this@drawWithContent.drawContent()
                            }
                            sovereignState.pacer.markSceneCaptured()
                            sovereignState.snapshot?.requestCapture()
                        } finally {
                            sovereignState.isRecording = false
                        }
                    }
                }
                // Always draw live content directly so child animations (e.g. NavHost Fade/Slide)
                // and draw-phase snapshot observations never freeze on a paced backdrop frame.
                drawContent()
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
    // Android AGSL / RenderEffect lanes consume GraphicsLayer directly on GPU;
    // only Skiko targets need the offscreen ImageBitmap snapshot bridge.
    val snapshot = if (getPlatform() != Platform.Android) {
        rememberGlassBackdrop(sovereignLayer, captureOnDemand = true)
    } else {
        null
    }
    // Never key on `color` (async palette updates would recreate state and wipe sourceCoordinates).
    val state = remember(native, sovereignLayer, snapshot, pyramidSupported) {
        SovereignBackdropState(
            backgroundColor = color,
            layer = sovereignLayer,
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
    if (SovereignGraphicsRuntime.isTier4Safe()) {
        return this
            .background(Color.Black.copy(alpha = 0.72f), shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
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
