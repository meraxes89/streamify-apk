package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppleMusicPlayerChromeTest {
    @Test
    fun chromeWhiteDropsAlphaOnlyWhenEnabled() {
        assertEquals(0.55f, chromeWhiteAlpha(0.70f, enabled = true), 0.0001f)
        assertEquals(0.30f, chromeWhiteAlpha(0.45f, enabled = true), 0.0001f)
        assertEquals(0.70f, chromeWhiteAlpha(0.70f, enabled = false), 0.0001f)
        // CHROME_FULL_ALPHA at full strength stays the un-dodged white's strength.
        assertEquals(CHROME_FULL_ALPHA - 0.15f, chromeWhiteAlpha(CHROME_FULL_ALPHA, enabled = true), 0.0001f)
    }

    @Test
    fun vibrantInkIsNeutralGreyAtReducedAlpha() {
        assertEquals(Color(0xFF999999), VibrantChromeInk.copy(alpha = 1f))
        // Packed sRGB alpha quantizes to 8 bit: 0.85f reads back as 217/255 = 0.851.
        assertEquals(0.85f, VibrantChromeInk.alpha, 0.004f)
    }

    @Test
    fun brightRowInkSoftensOverMesh() {
        assertEquals(Color(0xFFAAAAAA), brightRowInkFor(softened = false))
        assertEquals(Color(0xFFA2A2A2), brightRowInkFor(softened = true))
    }

    @Test
    fun sliderInkNullWhenChromeOff() {
        assertNull(sliderInkFor(chrome = false, softened = false))
        assertNull(sliderInkFor(chrome = false, softened = true))
    }

    @Test
    fun sliderInkTiers() {
        val full = sliderInkFor(chrome = true, softened = false)
        assertEquals(Color(0xFFB0B0B0), full?.active)
        assertEquals(0.6f, full?.inactive?.alpha ?: -1f, 0.004f)
        assertEquals(Color(0xFFB0B0B0), full?.inactive?.copy(alpha = 1f))
        // 0.75f packs to 191/255 = 0.749 in 8-bit sRGB.
        assertEquals(0.75f, full?.marker?.alpha ?: -1f, 0.004f)

        val softened = sliderInkFor(chrome = true, softened = true)
        assertEquals(Color(0xFFA8A8A8), softened?.active)
        assertTrue(softened != null && full != null && softened.active != full.active)
    }

    @Test
    fun sliderChromeVibrantRequiresInkAndNoCrossfade() {
        val ink = sliderInkFor(chrome = true, softened = true)
        assertTrue(isSliderChromeVibrant(ink, isCrossfading = false))
        assertFalse(isSliderChromeVibrant(ink, isCrossfading = true))
        assertFalse(isSliderChromeVibrant(null, isCrossfading = false))
        assertFalse(isSliderChromeVibrant(null, isCrossfading = true))
    }

    @Test
    fun chromeDiscFillUsesNeutralInkWhenEnabledAndDarkFallbackWhenOff() {
        val enabled = chromeDiscFill(chrome = true)
        assertEquals(Color(0xFF999999), enabled.copy(alpha = 1f))
        assertEquals(0.45f, enabled.alpha, 0.004f)

        val disabled = chromeDiscFill(chrome = false)
        assertEquals(Color.Black.copy(alpha = 0.45f), disabled)
    }
}