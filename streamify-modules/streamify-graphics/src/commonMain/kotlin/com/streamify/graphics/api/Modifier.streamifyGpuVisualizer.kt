package com.streamify.graphics.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import com.streamify.graphics.effect.VisualizerEffect
import com.streamify.graphics.visualizer.FftDataTexture
import com.streamify.graphics.visualizer.GpuDataTexture

/**
 * Render modes supported by the canonical `VisualizerShader.sksl` fragment shader.
 */
enum class VisualizerStyle(val uniformValue: Int) {
    /** Style 0 — waveform fluid line modulated by local FFT energy. */
    WAVEFORM(0),

    /** Style 1 — 64 spectrum bars with peak-riding accent caps. */
    SPECTRUM_BARS(1),

    /** Style 2 — bass-driven glowing radial ring + halo. */
    GLOWING_AURA(2),
}

/**
 * GPU data-texture audio visualizer facade backed by [VisualizerEffect],
 * [FftDataTexture], and [Modifier.streamifyEffect].
 *
 * Unlike [Modifier.streamifyVisualizer] (the CPU `drawSpectrum` lane), this
 * modifier uploads a 1024x1 `RGBA_8888` [FftDataTexture] through
 * [EffectUniformSlot.DataTexture] and evaluates `VisualizerShader.sksl` on the
 * GPU during the draw pass (Tier 1 / Tier 2), falling back to [fallbackColor]
 * on Tier 3 / Tier 4 or shader compile failure.
 *
 * All dynamic inputs ([fftSource], [timeSeconds]) are evaluated strictly inside
 * the draw pass with pre-allocated staging buffers so steady-state playback
 * triggers zero recompositions and zero per-frame heap allocations.
 */
@Composable
fun Modifier.streamifyGpuVisualizer(
    fftSource: () -> FloatArray,
    style: VisualizerStyle = VisualizerStyle.SPECTRUM_BARS,
    timeSeconds: () -> Float = { 0f },
    primaryColor: Color = Color.Unspecified,
    accentColor: Color = Color.Unspecified,
    shape: Shape = RectangleShape,
    fallbackColor: Color = Color.Unspecified,
): Modifier {
    val resolvedPrimary = if (primaryColor == Color.Unspecified) GpuVisualizerDefaults.primaryColor else primaryColor
    val resolvedAccent = if (accentColor == Color.Unspecified) GpuVisualizerDefaults.accentColor else accentColor

    val dataTexture = remember { FftDataTexture() }
    val scratch = remember { FloatArray(FftDataTexture.FFT_BIN_COUNT) }

    val uniforms = remember(dataTexture, scratch, fftSource, style, timeSeconds, resolvedPrimary, resolvedAccent) {
        listOf(
            EffectUniformSlot.DataTexture("fftTexture") {
                val frame = runCatching { fftSource() }.getOrNull()
                stageFftIntoTexture(frame, dataTexture, scratch)
            },
            EffectUniformSlot.Float1("time") { timeSeconds() },
            EffectUniformSlot.Color4("primaryColor") { resolvedPrimary },
            EffectUniformSlot.Color4("accentColor") { resolvedAccent },
            EffectUniformSlot.Int1("style") { style.uniformValue },
        )
    }

    return this.streamifyEffect(
        effectId = VisualizerEffect.id,
        shape = shape,
        fallbackColor = fallbackColor,
        resolutionUniform = "resolution",
        uniforms = uniforms,
    )
}

/**
 * Stages [source] into [texture] with zero per-frame heap allocation:
 *  - `null` or empty source stages a silence frame via [FftDataTexture.clear];
 *  - canonical 1024-bin frames update [texture] directly;
 *  - shorter/longer frames resample linearly into [scratch] (`1024` bins)
 *    before calling [FftDataTexture.update].
 */
internal fun stageFftIntoTexture(
    source: FloatArray?,
    texture: FftDataTexture,
    scratch: FloatArray,
): GpuDataTexture {
    if (source == null || source.isEmpty()) {
        texture.clear()
        return texture
    }
    if (source.size == texture.binCount) {
        texture.update(source)
        return texture
    }
    val targetCount = scratch.size
    if (source.size == 1) {
        scratch.fill(source[0])
    } else {
        val maxSrc = source.size - 1
        val denom = (targetCount - 1).coerceAtLeast(1).toFloat()
        for (i in 0 until targetCount) {
            val pos = (i.toFloat() / denom) * maxSrc
            val lo = pos.toInt().coerceIn(0, maxSrc)
            val hi = (lo + 1).coerceAtMost(maxSrc)
            val frac = pos - lo
            scratch[i] = source[lo] * (1f - frac) + source[hi] * frac
        }
    }
    texture.update(scratch)
    return texture
}

private object GpuVisualizerDefaults {
    val primaryColor: Color = Color(red = 0.13f, green = 0.83f, blue = 0.75f)
    val accentColor: Color = Color(red = 0.96f, green = 0.45f, blue = 0.11f)
}
