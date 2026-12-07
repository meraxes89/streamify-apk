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
}
