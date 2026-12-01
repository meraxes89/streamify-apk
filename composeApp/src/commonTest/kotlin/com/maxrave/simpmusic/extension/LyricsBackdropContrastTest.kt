package com.maxrave.simpmusic.extension

import androidx.compose.ui.graphics.Color
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.appleMusicGradientColorAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsBackdropContrastTest {
    @Test
    fun brightBluePaletteColorsAreDarkenedToMeetWcagContrastForWhiteText() {
        val brightBlues =
            listOf(
                Color(0xFF2196F3),
                Color(0xFF42A5F5),
                Color(0xFF64B5F6),
            )
        for (blue in brightBlues) {
            val safe = blue.ensureLyricsBackdropContrast()
            val contrast = wcagContrastRatio(Color.White, safe)
            assertTrue(
                contrast >= 5.5f,
                "Expected >= 5.5:1 contrast for $blue, got $contrast ($safe)",
            )
            assertTrue(
                safe.blue > safe.red && safe.blue > safe.green,
                "Expected blue hue to remain dominant in $safe",
            )
        }
    }

    @Test
    fun pureWhiteIsDarkenedToMeetContrastFloor() {
        val safe = Color.White.ensureLyricsBackdropContrast()
        assertTrue(wcagContrastRatio(Color.White, safe) >= 5.5f)
    }

    @Test
    fun alreadyDarkColorsAreReturnedUnchanged() {
        val darkBlue = Color(0xFF102040)
        assertEquals(darkBlue, darkBlue.ensureLyricsBackdropContrast())
        assertEquals(Color.Black, Color.Black.ensureLyricsBackdropContrast())
    }

    @Test
    fun appleMusicGradientStopsKeepWhiteTextLegibleOnBrightBlueSeed() {
        val brightBlue = Color(0xFF42A5F5)
        for (fraction in listOf(0f, 0.48f, 1f)) {
            val stop = appleMusicGradientColorAt(brightBlue, fraction)
            val contrast = wcagContrastRatio(Color.White, stop)
            assertTrue(
                contrast >= 5.5f,
                "Expected >= 5.5:1 contrast at fraction=$fraction, got $contrast ($stop)",
            )
        }
    }
}
