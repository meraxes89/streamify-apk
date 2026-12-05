package com.streamify.graphics.engine

import androidx.compose.ui.geometry.Offset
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
