package com.maxrave.simpmusic.ui.component

import com.maxrave.simpmusic.expect.ui.SovereignArtBlurCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SovereignArtBlurCacheTest {

    @Test
    fun stackBlurAndGradeClampsPureWhiteAndPureBlackLuminance() {
        val size = 16
        val whitePixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        SovereignArtBlurCache.stackBlurAndGradeArgb(whitePixels, size, size, radius = 4)

        val blackPixels = IntArray(size * size) { 0xFF000000.toInt() }
        SovereignArtBlurCache.stackBlurAndGradeArgb(blackPixels, size, size, radius = 4)

        val whiteCenter = whitePixels[size * size / 2]
        val whiteLuma = lumaOf(whiteCenter)
        assertTrue(whiteLuma <= 0.75f, "pure white should clamp <= ~0.72 luma, got $whiteLuma")
        assertEquals(0xFF, (whiteCenter ushr 24) and 0xFF)

        val blackCenter = blackPixels[size * size / 2]
        val blackLuma = lumaOf(blackCenter)
        assertTrue(blackLuma >= 0.10f, "pure black should lift >= ~0.12 luma, got $blackLuma")
        assertEquals(0xFF, (blackCenter ushr 24) and 0xFF)
    }

    @Test
    fun stackBlurSmoothsSharpStepAcrossImage() {
        val size = 32
        val pixels = IntArray(size * size) { idx ->
            val x = idx % size
            if (x < size / 2) 0xFFCC2222.toInt() else 0xFF2244CC.toInt()
        }
        SovereignArtBlurCache.stackBlurAndGradeArgb(pixels, size, size, radius = 6)

        val left = pixels[(size / 2) * size + 2]
        val seam = pixels[(size / 2) * size + (size / 2)]
        val right = pixels[(size / 2) * size + (size - 3)]

        // Seam pixel should be a smooth blend rather than identical to far right
        assertTrue(left != seam && right != seam, "stack blur should smooth the step boundary")
    }

    private fun lumaOf(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}
