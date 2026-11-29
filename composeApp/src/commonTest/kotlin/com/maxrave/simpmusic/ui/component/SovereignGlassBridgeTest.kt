package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.tokens.PrimitiveTokens
import kotlin.test.Test
import kotlin.test.assertEquals

class SovereignGlassBridgeTest {

    @Test
    fun glassInteractionTypealiasSharesModuleRecogniser() {
        assertEquals(
            com.streamify.graphics.api.GlassInteraction::class,
            GlassInteraction::class,
        )
    }

    @Test
    fun requestDefaultsMatchKyantParityTokens() {
        assertEquals(0.12f, PrimitiveTokens.scrimDarkenMin)
        assertEquals(0.5f, PrimitiveTokens.scrimDarkenMax)
        assertEquals(1.12f, PrimitiveTokens.pressScaleSwell)
        assertEquals(0.18f, PrimitiveTokens.pressGlowAlpha)
        assertEquals(1.2f, PrimitiveTokens.pressGlowRadiusFraction)
        // Ensure Offset and CircleShape symbols referenced by LiquidGlassContainer stay valid in commonTest.
        assertEquals(Offset.Zero, Offset(0f, 0f))
        assertEquals(CircleShape, CircleShape)
        assertEquals(Color.Transparent, Color.Transparent)
        // Keep GlassRenderRequest class referenced cleanly.
        assertEquals("GlassRenderRequest", GlassRenderRequest::class.simpleName)
    }
}
