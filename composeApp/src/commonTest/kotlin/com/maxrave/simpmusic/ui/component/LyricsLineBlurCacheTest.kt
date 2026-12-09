package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pure blur/radius coverage for the API 26–30 line cache (#538 P4). */
class LyricsLineBlurCacheTest {
    @Test
    fun solidFieldIsUnchangedByBlur() {
        val pixels = IntArray(8 * 8) { 0xFF804020.toInt() }
        boxBlurArgb(pixels, 8, 8, radius = 2)
        assertTrue(pixels.all { it == 0xFF804020.toInt() })
    }

    @Test
    fun impulseSpreadsWithoutCreatingAlpha() {
        // One opaque white pixel in transparent black: after blur the center
        // must lose alpha, neighbours must gain some, total alpha roughly
        // conserved (edges clamped, no creation), RGB stays premultiplied-white.
        val w = 9
        val pixels = IntArray(w * w)
        pixels[4 * w + 4] = 0xFFFFFFFF.toInt()
        boxBlurArgb(pixels, w, w, radius = 2)
        val centerAlpha = (pixels[4 * w + 4] ushr 24) and 0xFF
        val neighborAlpha = (pixels[4 * w + 6] ushr 24) and 0xFF
        assertTrue(centerAlpha in 1..200, "center alpha $centerAlpha")
        assertTrue(neighborAlpha > 0, "neighbour alpha $neighborAlpha")
        val total = pixels.sumOf { ((it ushr 24) and 0xFF).toLong() }
        assertTrue(total <= 255L * w * w / 4, "alpha invented: total $total")
        // Premultiplied white stays white wherever alpha landed.
        for (p in pixels) {
            val a = (p ushr 24) and 0xFF
            if (a > 0) {
                assertEquals(a, (p ushr 16) and 0xFF)
                assertEquals(a, (p ushr 8) and 0xFF)
                assertEquals(a, p and 0xFF)
            }
        }
    }

    @Test
    fun zeroRadiusIsNoOp() {
        val pixels = intArrayOf(0xFF000000.toInt(), 0x7F112233)
        boxBlurArgb(pixels, 2, 1, radius = 0)
        assertEquals(0xFF000000.toInt(), pixels[0])
        assertEquals(0x7F112233, pixels[1])
    }

    @Test
    fun bitmapRadiusScalesQuarterWithFloor() {
        assertEquals(0, bitmapBlurRadiusPx(0f))
        assertEquals(1, bitmapBlurRadiusPx(4f))
        assertEquals(1, bitmapBlurRadiusPx(5f))
        assertEquals(2, bitmapBlurRadiusPx(8f))
        assertEquals(3, bitmapBlurRadiusPx(12f))
        // Panel falloff top step: 2.4dp at 3x density = 7.2px -> 1 bitmap px.
        assertEquals(1, bitmapBlurRadiusPx(7.2f))
    }
}