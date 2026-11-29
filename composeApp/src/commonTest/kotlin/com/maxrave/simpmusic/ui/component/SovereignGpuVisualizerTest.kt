package com.maxrave.simpmusic.ui.component

import com.streamify.graphics.api.VisualizerStyle
import com.streamify.graphics.effect.GraphicsEffectRegistry
import com.streamify.graphics.effect.VisualizerEffect
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.visualizer.FftDataTexture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SovereignGpuVisualizerTest {

    @Test
    fun gpuVisualizerLaneUsesRegisteredVisualizerEffectAndFftDataTexture() {
        val effect = assertNotNull(GraphicsEffectRegistry.get(VisualizerEffect.id))
        assertEquals(RenderTier.Tier2_Balanced, effect.minTier)
        assertEquals(1, VisualizerStyle.SPECTRUM_BARS.uniformValue)

        val texture = FftDataTexture()
        val bins = FloatArray(FftDataTexture.FFT_BIN_COUNT)
        bins[10] = 0.5f
        texture.update(bins)
        assertEquals(1L, texture.frameStamp)
        assertEquals(0.5f, texture.magnitude(10), 0.01f)

        texture.clear()
        assertEquals(2L, texture.frameStamp)
        assertEquals(0f, texture.magnitude(10), 1e-6f)
    }
}
