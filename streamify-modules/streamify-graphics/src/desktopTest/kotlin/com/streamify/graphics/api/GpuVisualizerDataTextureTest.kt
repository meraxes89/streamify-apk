package com.streamify.graphics.api

import com.streamify.graphics.effect.GraphicsEffectRegistry
import com.streamify.graphics.effect.VisualizerEffect
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.visualizer.FftDataTexture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/**
 * Phase 4 tests for the GPU data-texture visualizer seam
 * (`FftDataTexture.update` + `VisualizerEffect` + `EffectUniformSlot.DataTexture`).
 */
class GpuVisualizerDataTextureTest {

    @Test
    fun visualizerStyleAndRegistryContractMatchShader() {
        assertEquals(0, VisualizerStyle.WAVEFORM.uniformValue)
        assertEquals(1, VisualizerStyle.SPECTRUM_BARS.uniformValue)
        assertEquals(2, VisualizerStyle.GLOWING_AURA.uniformValue)

        val effect = assertNotNull(GraphicsEffectRegistry.get(VisualizerEffect.id))
        assertEquals(RenderTier.Tier2_Balanced, effect.minTier)
    }

    @Test
    fun stageFftIntoTextureHandlesEmptyCanonicalAndResampledFrames() {
        val texture = FftDataTexture()
        val scratch = FloatArray(FftDataTexture.FFT_BIN_COUNT)

        // Canonical 1024-bin frame updates directly.
        val canonical = FloatArray(FftDataTexture.FFT_BIN_COUNT)
        canonical[512] = 0.75f
        val gpuTex1 = stageFftIntoTexture(canonical, texture, scratch)
        assertSame(texture, gpuTex1)
        assertEquals(1L, texture.frameStamp)
        assertEquals(FftDataTexture.PAYLOAD_BYTES, texture.payload.size)
        assertEquals(0.75f, texture.magnitude(512), 0.01f)

        // Short 3-bin app spectrum resamples linearly into scratch with zero heap churn.
        val shortSpectrum = floatArrayOf(0.2f, 0.8f, 0.4f)
        val gpuTex2 = stageFftIntoTexture(shortSpectrum, texture, scratch)
        assertSame(texture, gpuTex2)
        assertEquals(2L, texture.frameStamp)
        assertEquals(0.2f, texture.magnitude(0), 0.01f)
        assertEquals(0.8f, texture.magnitude(511), 0.02f)
        assertEquals(0.4f, texture.magnitude(1023), 0.01f)

        // Empty / null clears to silence.
        stageFftIntoTexture(FloatArray(0), texture, scratch)
        assertEquals(3L, texture.frameStamp)
        assertEquals(0f, texture.magnitude(511), 1e-6f)
    }
}
