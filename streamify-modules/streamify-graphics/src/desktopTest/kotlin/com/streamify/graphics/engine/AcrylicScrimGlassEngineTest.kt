package com.streamify.graphics.engine

import androidx.compose.ui.geometry.Offset
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
