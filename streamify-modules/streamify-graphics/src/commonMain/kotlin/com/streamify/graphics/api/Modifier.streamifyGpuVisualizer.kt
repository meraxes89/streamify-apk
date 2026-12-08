package com.streamify.graphics.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import com.streamify.graphics.engine.adapter.AgslDialect
import com.streamify.graphics.visualizer.FftDataTexture
import com.streamify.graphics.visualizer.GpuDataTexture
import com.streamify.graphics.visualizer.VisualizerSource
import dev.weft.compose.rememberWeftSlotChannel
import dev.weft.compose.shader.weftShaderDraw
import dev.weft.compose.texture.WeftBitmapTexture
import dev.weft.compose.texture.WeftTextureColorMode
import dev.weft.compose.texture.WeftTextureFormat
import dev.weft.compose.texture.WeftTextureTileMode
import kotlinx.coroutines.isActive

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

    val fftChannel = rememberWeftSlotChannel(slotBytes = VISUALIZER_SLOT_BYTES, maxReaders = 1)
    val fftReader = remember(fftChannel) { fftChannel.createReader() }
    DisposableEffect(fftReader) {
        onDispose { (fftReader as? AutoCloseable)?.close() }
    }
    val fftTexture = remember {
        WeftBitmapTexture(
            width = FftDataTexture.FFT_BIN_COUNT,
            height = 1,
            format = WeftTextureFormat.ARGB_8888,
            colorMode = WeftTextureColorMode.DATA_RAW,
            tileX = WeftTextureTileMode.CLAMP,
            tileY = WeftTextureTileMode.CLAMP,
        )
    }
    DisposableEffect(fftTexture) {
        onDispose { fftTexture.close() }
    }
    val agslSource = remember { AgslDialect.transpile(VisualizerSource.SKSL) }

    LaunchedEffect(fftChannel, fftSource, timeSeconds) {
        while (isActive) {
            withFrameNanos {
                val frame = runCatching { fftSource() }.getOrNull()
                val slot = fftChannel.acquireWriteSlot()
                fftChannel.floatView(slot).put(0, timeSeconds())
                packFftBinsLittleEndian(
                    source = frame,
                    ints = fftChannel.intView(slot),
                    intOffset = VISUALIZER_HEADER_INTS,
                    binCount = FftDataTexture.FFT_BIN_COUNT,
                )
                fftChannel.publishAndNext(payloadBytes = VISUALIZER_SLOT_BYTES)
            }
        }
    }

    return this
        .clip(shape)
        .weftShaderDraw(
            reader = fftReader,
            agslSource = agslSource,
            skslSource = VisualizerSource.SKSL,
            onFallbackDraw = { canvas, _, _, w, h ->
                if (fallbackColor != Color.Unspecified) {
                    val paint = Paint().apply { color = fallbackColor }
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
            },
        ) {
            fftTexture.uploadSlot(
                epoch = prodTimestampNs,
                buf = fftReader.byteView(slotIndex),
                byteOffset = VISUALIZER_HEADER_BYTES,
            )
            setFloat("resolution", widthPx, heightPx)
            setFloat("time", floatAt(0))
            setColor("primaryColor", resolvedPrimary)
            setColor("accentColor", resolvedAccent)
            setInt("style", style.uniformValue)
            setInputBuffer("fftTexture", fftTexture)
        }
}

private const val VISUALIZER_HEADER_BYTES = 16
private const val VISUALIZER_HEADER_INTS = VISUALIZER_HEADER_BYTES / 4
private const val VISUALIZER_SLOT_BYTES = VISUALIZER_HEADER_BYTES + FftDataTexture.FFT_BIN_COUNT * 4

internal fun packFftBinsLittleEndian(
    source: FloatArray?,
    ints: dev.weft.WeftIntView,
    intOffset: Int,
    binCount: Int = FftDataTexture.FFT_BIN_COUNT,
) {
    if (source == null || source.isEmpty()) {
        for (i in 0 until binCount) {
            ints.put(intOffset + i, (0xFF shl 24))
        }
        return
    }
    if (source.size == binCount) {
        for (i in 0 until binCount) {
            val v = source[i].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            val r = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
            // Little-endian 0xAABBGGRR -> byte [R, 0, 0, 255]
            ints.put(intOffset + i, (0xFF shl 24) or r)
        }
        return
    }
    if (source.size == 1) {
        val v = source[0].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val r = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        val packed = (0xFF shl 24) or r
        for (i in 0 until binCount) {
            ints.put(intOffset + i, packed)
        }
        return
    }
    val maxSrc = source.size - 1
    val denom = (binCount - 1).coerceAtLeast(1).toFloat()
    for (i in 0 until binCount) {
        val pos = (i.toFloat() / denom) * maxSrc
        val lo = pos.toInt().coerceIn(0, maxSrc)
        val hi = (lo + 1).coerceAtMost(maxSrc)
        val frac = pos - lo
        val sLo = source[lo].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val sHi = source[hi].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val v = (sLo * (1f - frac) + sHi * frac).coerceIn(0f, 1f)
        val r = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        ints.put(intOffset + i, (0xFF shl 24) or r)
    }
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
