package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.HazeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlassBackdropTest {
    @Test
    fun unavailableBackdropDisablesLiveBlur() {
        assertFalse(GlassBackdrop.Unavailable.canLiveBlur)
    }

    @Test
    fun liveBlurRequiresBothPlatformSupportAndSource() {
        val haze = HazeState()
        assertFalse(GlassBackdrop(hazeState = haze, windowBackdrop = null, liveBlurSupported = false).canLiveBlur)
        assertFalse(GlassBackdrop(hazeState = null, windowBackdrop = null, liveBlurSupported = true).canLiveBlur)
        assertTrue(GlassBackdrop(hazeState = haze, windowBackdrop = null, liveBlurSupported = true).canLiveBlur)
    }

    @Test
    fun darkAndLightSurfaceTokensPreserveReadabilityFloors() {
        val alphaStep = 1f / 255f
        assertEquals(0.80f, GlassSurfaceTokens.popoverCardFill(dark = true, liveBlur = true).alpha, alphaStep)
        assertEquals(0.94f, GlassSurfaceTokens.popoverCardFill(dark = true, liveBlur = false).alpha, alphaStep)
        assertEquals(0.84f, GlassSurfaceTokens.popoverCardFill(dark = false, liveBlur = true).alpha, alphaStep)
        assertEquals(0.96f, GlassSurfaceTokens.popoverCardFill(dark = false, liveBlur = false).alpha, alphaStep)

        assertEquals(0.86f, GlassSurfaceTokens.heldCardFill(dark = true, liveBlur = true).alpha, alphaStep)
        assertEquals(0.95f, GlassSurfaceTokens.heldCardFill(dark = true, liveBlur = false).alpha, alphaStep)
        assertEquals(0.90f, GlassSurfaceTokens.heldCardFill(dark = false, liveBlur = true).alpha, alphaStep)
        assertEquals(0.96f, GlassSurfaceTokens.heldCardFill(dark = false, liveBlur = false).alpha, alphaStep)

        assertEquals(Color.Black.copy(alpha = 0.38f), GlassSurfaceTokens.popoverScrim(dark = true, liveBlur = true))
        assertEquals(Color.Black.copy(alpha = 0.52f), GlassSurfaceTokens.popoverScrim(dark = true, liveBlur = false))
        assertEquals(Color.Black.copy(alpha = 0.18f), GlassSurfaceTokens.popoverScrim(dark = false, liveBlur = true))
        assertEquals(Color.Black.copy(alpha = 0.28f), GlassSurfaceTokens.popoverScrim(dark = false, liveBlur = false))

        assertEquals(Color.Black.copy(alpha = 0.48f), GlassSurfaceTokens.heldScrim(dark = true, liveBlur = true))
        assertEquals(Color.Black.copy(alpha = 0.66f), GlassSurfaceTokens.heldScrim(dark = true, liveBlur = false))
        assertEquals(Color.Black.copy(alpha = 0.22f), GlassSurfaceTokens.heldScrim(dark = false, liveBlur = true))
        assertEquals(Color.Black.copy(alpha = 0.36f), GlassSurfaceTokens.heldScrim(dark = false, liveBlur = false))
    }

    @Test
    fun opaqueFallbackAlwaysExceedsLiveBlurOpacity() {
        for (dark in listOf(true, false)) {
            assertTrue(
                GlassSurfaceTokens.popoverCardFill(dark, liveBlur = false).alpha >
                    GlassSurfaceTokens.popoverCardFill(dark, liveBlur = true).alpha,
            )
            assertTrue(
                GlassSurfaceTokens.heldCardFill(dark, liveBlur = false).alpha >
                    GlassSurfaceTokens.heldCardFill(dark, liveBlur = true).alpha,
            )
            assertTrue(
                GlassSurfaceTokens.popoverScrim(dark, liveBlur = false).alpha >
                    GlassSurfaceTokens.popoverScrim(dark, liveBlur = true).alpha,
            )
            assertTrue(
                GlassSurfaceTokens.heldScrim(dark, liveBlur = false).alpha >
                    GlassSurfaceTokens.heldScrim(dark, liveBlur = true).alpha,
            )
        }
    }
}
