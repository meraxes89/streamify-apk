package com.streamify.graphics.engine

import androidx.compose.ui.geometry.Offset
import com.streamify.graphics.api.resolveEffectiveRenderTier
import com.streamify.graphics.governor.RenderTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AcrylicScrimGlassEngineTest {
    @Test
    fun translateOffsetSubtractsPadPxOnlyWhenOwningDedicatedLayer() {
        val dedicated = acrylicBackdropTranslateOffset(
            sourceOffset = Offset.Zero,
            ownsBackdropLayer = true,
            padPx = 24f,
        )
        assertEquals(Offset(-24f, -24f), dedicated)

        val shared = acrylicBackdropTranslateOffset(
            sourceOffset = Offset(100f, 400f),
            ownsBackdropLayer = false,
            padPx = 24f,
        )
        assertEquals(Offset(-100f, -400f), shared)
    }

    @Test
    fun resolveEffectiveRenderTierPinsCompositionTierOverLiveEngineSwitch() {
        assertEquals(
            RenderTier.Tier2_Balanced,
            resolveEffectiveRenderTier(
                requestTier = RenderTier.Tier2_Balanced,
                engineTier = RenderTier.Tier3_Legacy,
            ),
        )
        assertEquals(
            RenderTier.Tier3_Legacy,
            resolveEffectiveRenderTier(
                requestTier = null,
                engineTier = RenderTier.Tier3_Legacy,
            ),
        )
    }

    @Test
    fun unrecordedDedicatedCropDegradesToAcrylicScrim() {
        // Capped surface (not owning dedicated crop and not pre-blurred) degrades.
        assertTrue(
            shouldDegradeToAcrylicScrim(
                ownsBackdropLayer = false,
                backdropPreBlurred = false,
                backdropWidth = 200,
                backdropHeight = 100,
            ),
        )

        // Unrecorded 0x0 dedicated crop must degrade instead of feeding solid black to AGSL.
        assertTrue(
            shouldDegradeToAcrylicScrim(
                ownsBackdropLayer = true,
                backdropPreBlurred = false,
                backdropWidth = 0,
                backdropHeight = 0,
            ),
        )
        assertTrue(
            shouldDegradeToAcrylicScrim(
                ownsBackdropLayer = true,
                backdropPreBlurred = false,
                backdropWidth = 200,
                backdropHeight = 0,
            ),
        )

        // Recorded dedicated crop runs full AGSL optics.
        assertFalse(
            shouldDegradeToAcrylicScrim(
                ownsBackdropLayer = true,
                backdropPreBlurred = false,
                backdropWidth = 200,
                backdropHeight = 100,
            ),
        )
    }

    @Test
    fun agslUniformStateInvalidatesOnWidthOrUniformChangeEvenWhenBlurRadiusMatches() {
        val state = AgslUniformState()

        // First bind always reports changed so RenderEffect is created.
        assertFalse(
            state.matchesAndUpdate(
                width = 480f,
                height = 112f,
                padPx = 16f,
                tr = 32f,
                br = 32f,
                bl = 32f,
                tl = 32f,
                rimWidthPx = 28f,
                refractPx = 16f,
                dispersion = 0f,
                inlineBlurPx = 0f,
                pressProgress = 0f,
                vibrancy = 1.5f,
                adaptiveDarkStrength = 0f,
                tintR = 0.08f,
                tintG = 0.08f,
                tintB = 0.1f,
                tintA = 0.7f,
                blurRadiusPx = 12f,
            ),
        )

        // Identical uniforms on steady-state frame return true (skip RenderEffect rebuild).
        assertTrue(
            state.matchesAndUpdate(
                width = 480f,
                height = 112f,
                padPx = 16f,
                tr = 32f,
                br = 32f,
                bl = 32f,
                tl = 32f,
                rimWidthPx = 28f,
                refractPx = 16f,
                dispersion = 0f,
                inlineBlurPx = 0f,
                pressProgress = 0f,
                vibrancy = 1.5f,
                adaptiveDarkStrength = 0f,
                tintR = 0.08f,
                tintG = 0.08f,
                tintB = 0.1f,
                tintA = 0.7f,
                blurRadiusPx = 12f,
            ),
        )

        // Expanding MiniPlayer width (480f -> 600f) with identical blurRadiusPx must invalidate.
        assertFalse(
            state.matchesAndUpdate(
                width = 600f,
                height = 112f,
                padPx = 16f,
                tr = 32f,
                br = 32f,
                bl = 32f,
                tl = 32f,
                rimWidthPx = 28f,
                refractPx = 16f,
                dispersion = 0f,
                inlineBlurPx = 0f,
                pressProgress = 0f,
                vibrancy = 1.5f,
                adaptiveDarkStrength = 0f,
                tintR = 0.08f,
                tintG = 0.08f,
                tintB = 0.1f,
                tintA = 0.7f,
                blurRadiusPx = 12f,
            ),
        )
    }
}
