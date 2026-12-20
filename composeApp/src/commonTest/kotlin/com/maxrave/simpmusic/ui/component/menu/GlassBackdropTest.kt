package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import dev.chrisbanes.haze.HazeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlassBackdropTest {
    @Test
    fun unavailableBackdropDisablesGlass() {
        assertFalse(GlassBackdrop.Unavailable.canRenderGlass)
    }

    @Test
    fun renderGlassRequiresBothPlatformSupportAndSource() {
        val haze = HazeState()
        val frozen = FrozenBackdropState()
        assertFalse(GlassBackdrop(hazeState = haze, frozenBackdrop = null, liveBlurSupported = false).canRenderGlass)
        assertFalse(GlassBackdrop(hazeState = null, frozenBackdrop = null, liveBlurSupported = true).canRenderGlass)
        assertTrue(GlassBackdrop(hazeState = haze, frozenBackdrop = null, liveBlurSupported = true).canRenderGlass)
        assertTrue(GlassBackdrop(hazeState = null, frozenBackdrop = frozen, liveBlurSupported = true).canRenderGlass)
    }

    @Test
    fun menuGlassSpecsApplySingleCoatAndVibrancyParity() {
        val alphaStep = 1f / 255f

        val darkPopover = MenuGlassSpecs.popoverCard(dark = true)
        assertEquals(0.60f, darkPopover.tintColor.alpha, alphaStep)
        assertEquals(0.94f, darkPopover.fallbackColor.alpha, alphaStep)
        assertEquals(1.8f, darkPopover.saturation)
        assertEquals(BackdropMode.FrozenSnapshot, darkPopover.mode)
        assertEquals(darkPopover.tintColor, darkPopover.activeOverlayColor(glassActive = true))
        assertEquals(darkPopover.fallbackColor, darkPopover.activeOverlayColor(glassActive = false))

        val lightPopover = MenuGlassSpecs.popoverCard(dark = false)
        assertEquals(0.68f, lightPopover.tintColor.alpha, alphaStep)
        assertEquals(0.96f, lightPopover.fallbackColor.alpha, alphaStep)
        assertEquals(1.8f, lightPopover.saturation)

        val darkHeldCard = MenuGlassSpecs.heldCard(dark = true)
        assertEquals(0.54f, darkHeldCard.tintColor.alpha, alphaStep)
        assertEquals(0.95f, darkHeldCard.fallbackColor.alpha, alphaStep)
        assertEquals(1.8f, darkHeldCard.saturation)
        assertEquals(BackdropMode.FrozenSnapshot, darkHeldCard.mode)

        val lightHeldCard = MenuGlassSpecs.heldCard(dark = false)
        assertEquals(0.66f, lightHeldCard.tintColor.alpha, alphaStep)
        assertEquals(0.96f, lightHeldCard.fallbackColor.alpha, alphaStep)

        val darkHeldScrim = MenuGlassSpecs.heldScrim(dark = true)
        assertEquals(Color.Black.copy(alpha = 0.30f), darkHeldScrim.tintColor)
        assertEquals(Color.Black.copy(alpha = 0.62f), darkHeldScrim.fallbackColor)
        assertEquals(1.35f, darkHeldScrim.saturation)
        assertEquals(Color.Transparent, darkHeldScrim.borderTopColor)
        assertEquals(Color.Transparent, darkHeldScrim.borderBottomColor)

        val lightHeldScrim = MenuGlassSpecs.heldScrim(dark = false)
        assertEquals(Color.Black.copy(alpha = 0.14f), lightHeldScrim.tintColor)
        assertEquals(Color.Black.copy(alpha = 0.34f), lightHeldScrim.fallbackColor)

        val darkPopoverScrim = MenuGlassSpecs.popoverScrim(dark = true)
        assertEquals(Color.Black.copy(alpha = 0.30f), darkPopoverScrim.tintColor)
        assertEquals(Color.Black.copy(alpha = 0.52f), darkPopoverScrim.fallbackColor)

        val lightPopoverScrim = MenuGlassSpecs.popoverScrim(dark = false)
        assertEquals(Color.Black.copy(alpha = 0.14f), lightPopoverScrim.tintColor)
        assertEquals(Color.Black.copy(alpha = 0.28f), lightPopoverScrim.fallbackColor)
    }

    @Test
    fun opaqueFallbackAlwaysExceedsGlassTintOpacity() {
        for (dark in listOf(true, false)) {
            val specs = listOf(
                MenuGlassSpecs.popoverCard(dark),
                MenuGlassSpecs.heldCard(dark),
                MenuGlassSpecs.heldScrim(dark),
                MenuGlassSpecs.popoverScrim(dark),
            )
            for (spec in specs) {
                assertTrue(spec.fallbackColor.alpha > spec.tintColor.alpha)
            }
        }
    }

    @Test
    fun frozenBackdropStateArmsAndReleasesBySessionOwnership() {
        val state = FrozenBackdropState()
        assertFalse(state.isRecordingArmed)
        assertNull(state.ownerSessionId)
        assertNull(state.snapshot)

        state.beginCapture(sessionId = 1L)
        assertTrue(state.isRecordingArmed)
        assertEquals(1L, state.ownerSessionId)

        val bitmap1 = ImageBitmap(4, 4)
        state.installSnapshotForTest(sessionId = 1L, bitmap = bitmap1)
        assertFalse(state.isRecordingArmed)
        assertEquals(bitmap1, state.snapshot)

        // Newer session takes ownership before exiting session 1 finishes.
        state.beginCapture(sessionId = 2L)
        assertEquals(2L, state.ownerSessionId)
        assertTrue(state.isRecordingArmed)

        // Stale release for session 1 must NOT wipe session 2's state.
        state.release(sessionId = 1L)
        assertEquals(2L, state.ownerSessionId)
        assertTrue(state.isRecordingArmed)

        // Matching release clears ownership, snapshot, and recording arm.
        state.release(sessionId = 2L)
        assertNull(state.ownerSessionId)
        assertNull(state.snapshot)
        assertFalse(state.isRecordingArmed)
    }
}
