package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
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
import com.streamify.graphics.api.GlassBackdropSnapshot
import com.streamify.graphics.api.rememberGlassBackdrop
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
 * Beta-gated Sovereign backdrop capture state attached to a [PlatformBackdrop]
 * only while [LocalSovereignGraphicsBeta] is `true`.
 */
internal class SovereignBackdropState(
    var backgroundColor: Color,
    val layer: GraphicsLayer,
    val snapshot: GlassBackdropSnapshot?,
) {
    var sourceCoordinates: LayoutCoordinates? = null
    var isRecording: Boolean = false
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
fun Modifier.layerBackdrop(backdrop: PlatformBackdrop): Modifier =
    this
        .nativeBackdrop(backdrop)
        .onGloballyPositioned { coordinates ->
            SovereignBackdropRegistry.get(backdrop)?.sourceCoordinates = coordinates
        }
        .drawWithContent {
            val state = SovereignBackdropRegistry.get(backdrop)
            if (state == null || state.isRecording) {
                drawContent()
            } else {
                state.isRecording = true
                try {
                    state.layer.record {
                        drawRect(state.backgroundColor)
                        this@drawWithContent.drawContent()
                    }
                    state.snapshot?.requestCapture()
                } finally {
                    state.isRecording = false
                }
                drawLayer(state.layer)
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
    val sovereignLayer = rememberGraphicsLayer()
    // Android AGSL / RenderEffect lanes consume GraphicsLayer directly on GPU;
    // only Skiko targets need the offscreen ImageBitmap snapshot bridge.
    val snapshot = if (getPlatform() != Platform.Android) {
        rememberGlassBackdrop(sovereignLayer, captureOnDemand = true)
    } else {
        null
    }
    // Never key on `color` (async palette updates would recreate state and wipe sourceCoordinates).
    val state = remember(native, sovereignLayer, snapshot) {
        SovereignBackdropState(
            backgroundColor = color,
            layer = sovereignLayer,
            snapshot = snapshot,
        ).also { created ->
            SovereignBackdropRegistry.register(native, created)
        }
    }
    if (state.backgroundColor != color) {
        state.backgroundColor = color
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
