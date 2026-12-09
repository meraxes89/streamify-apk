package com.maxrave.simpmusic.ui.component

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExpressiveCornerBackdropTest {
    @Test
    fun computeCornerBackdropGeometryCapsDiameterAndInterpolatesProgress() {
        val portraitAtStart = computeCornerBackdropGeometry(width = 1080f, height = 2400f, progress = 0f)
        // Portrait width * 1.15 (1242) < height * 0.9 (2160)
        assertNear(1080f * 1.15f, portraitAtStart.flowerDiameter)
        assertNear(0f, portraitAtStart.flowerRotationDegrees)
        assertNear(-24f, portraitAtStart.ovalRotationDegrees)

        val portraitAtEnd = computeCornerBackdropGeometry(width = 1080f, height = 2400f, progress = 1f)
        assertNear(45f, portraitAtEnd.flowerRotationDegrees)
        assertNear(-16f, portraitAtEnd.ovalRotationDegrees)
        assertTrue(portraitAtEnd.flowerTranslateY > portraitAtStart.flowerTranslateY)
        assertTrue(portraitAtEnd.ovalTop > portraitAtStart.ovalTop)

        // Wide desktop window caps diameter by height * 0.9
        val wideDesktop = computeCornerBackdropGeometry(width = 1920f, height = 1080f, progress = 0.5f)
        assertNear(1080f * 0.9f, wideDesktop.flowerDiameter)
        assertNear(22.5f, wideDesktop.flowerRotationDegrees)
        assertNear(-20f, wideDesktop.ovalRotationDegrees)
    }

    @Test
    fun computeCornerBackdropGeometryClampsOutOfRangeProgress() {
        val under = computeCornerBackdropGeometry(width = 1000f, height = 1000f, progress = -0.5f)
        val zero = computeCornerBackdropGeometry(width = 1000f, height = 1000f, progress = 0f)
        assertEquals(zero, under)

        val over = computeCornerBackdropGeometry(width = 1000f, height = 1000f, progress = 1.5f)
        val one = computeCornerBackdropGeometry(width = 1000f, height = 1000f, progress = 1f)
        assertEquals(one, over)
    }

    @Test
    fun themeTintAlphaAndMotionGatingRespectDarkThemeAndReducedMotion() {
        assertNear(0.10f, ExpressiveCornerBackdropTokens.flowerTintAlpha(isDark = true))
        assertNear(0.06f, ExpressiveCornerBackdropTokens.flowerTintAlpha(isDark = false))

        assertTrue(isBackdropMotionAllowed(lifecycleResumed = true, motionDurationScale = 1f))
        assertFalse(isBackdropMotionAllowed(lifecycleResumed = false, motionDurationScale = 1f))
        assertFalse(isBackdropMotionAllowed(lifecycleResumed = true, motionDurationScale = 0f))
        assertFalse(isBackdropMotionAllowed(lifecycleResumed = true, motionDurationScale = -1f))
        assertEquals(1000, ExpressiveCornerBackdropTokens.ENTRANCE_DURATION_MS)
    }

    @Test
    fun skipsMorphPathRebuildWhenSettledWithinEpsilon() {
        assertTrue(shouldRebuildMorphPath(lastProgress = Float.NaN, nextProgress = 0f))
        assertTrue(shouldRebuildMorphPath(lastProgress = 0.50f, nextProgress = 0.51f))
        assertFalse(shouldRebuildMorphPath(lastProgress = 1.0f, nextProgress = 1.0f))
        assertFalse(shouldRebuildMorphPath(lastProgress = 0.75f, nextProgress = 0.7501f))
    }

    private fun assertNear(
        expected: Float,
        actual: Float,
        epsilon: Float = 1e-4f,
    ) {
        assertTrue(abs(expected - actual) <= epsilon, "Expected $expected ± $epsilon but got $actual")
    }
}
