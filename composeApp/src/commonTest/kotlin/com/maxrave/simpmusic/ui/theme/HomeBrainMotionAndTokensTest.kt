package com.maxrave.simpmusic.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import com.maxrave.simpmusic.ui.screen.home.calibrationStepSlideSign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HomeBrainMotionAndTokensTest {

    @Test
    fun resolveMotionSpecCollapsesToSnapWhenReduceMotionIsEnabled() {
        val baseSpec = tween<Float>(durationMillis = 320)
        assertIs<SnapSpec<Float>>(resolveMotionSpec(reduceMotion = true, spec = baseSpec))
        val active = assertIs<TweenSpec<Float>>(resolveMotionSpec(reduceMotion = false, spec = baseSpec))
        assertEquals(320, active.durationMillis)
    }

    @Test
    fun calibrationStepSlideSignMirrorsForRtl() {
        assertEquals(1, calibrationStepSlideSign(forward = true, isRtl = false))
        assertEquals(-1, calibrationStepSlideSign(forward = false, isRtl = false))
        assertEquals(-1, calibrationStepSlideSign(forward = true, isRtl = true))
        assertEquals(1, calibrationStepSlideSign(forward = false, isRtl = true))
    }

    @Test
    fun brainAccentPalettesProvideOpaqueDarkAndLightVariants() {
        assertEquals(6, brainAccentPaletteDark.size)
        assertEquals(6, brainAccentPaletteLight.size)
        assertTrue(brainAccentPaletteDark.all { it.alpha == 1f })
        assertTrue(brainAccentPaletteLight.all { it.alpha == 1f })
    }
}
