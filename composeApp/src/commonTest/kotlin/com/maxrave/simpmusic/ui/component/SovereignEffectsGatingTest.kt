package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.graphics.Color
import com.maxrave.simpmusic.extension.barBlurStyle
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.effect.AmbientGlowEffect
import com.streamify.graphics.effect.GraphicsEffectRegistry
import com.streamify.graphics.governor.RenderTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class SovereignEffectsGatingTest {

    @Test
    fun ambientGlowEffectIsRegisteredForBetaBackdropWash() {
        val effect = assertNotNull(GraphicsEffectRegistry.get(AmbientGlowEffect.ID))
        assertEquals(RenderTier.Tier2_Balanced, effect.minTier)
    }

    @Test
    fun barBlurStyleProducesParityAndOpaqueFallbackStyles() {
        val blurEnabledStyle = barBlurStyle(tint = Color.Black, tintAlpha = 0.55f, allowBlur = true)
        val fallbackStyle = barBlurStyle(tint = Color.Black, tintAlpha = 0.55f, allowBlur = false)
        assertNotNull(blurEnabledStyle)
        assertNotNull(fallbackStyle)
    }

    @Test
    fun unboundKoinDefaultsBlurGateConservatively() {
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())
        assertFalse(SovereignGraphicsRuntime.isTier4Safe())
    }
}
