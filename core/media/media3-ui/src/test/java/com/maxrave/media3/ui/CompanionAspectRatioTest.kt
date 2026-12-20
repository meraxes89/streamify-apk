package com.maxrave.media3.ui

import androidx.media3.common.VideoSize
import kotlin.test.Test
import kotlin.test.assertEquals

class CompanionAspectRatioTest {
    @Test
    fun overridesDefault16x9For4x3And21x9AndRespectsPixelRatio() {
        assertEquals(4f / 3f, resolveCompanionAspectRatio(VideoSize(1440, 1080)), absoluteTolerance = 0.001f)
        assertEquals(21f / 9f, resolveCompanionAspectRatio(VideoSize(2520, 1080)), absoluteTolerance = 0.001f)
        assertEquals(
            16f / 9f,
            resolveCompanionAspectRatio(VideoSize(1280, 1080, 0, 1.5f)),
            absoluteTolerance = 0.001f,
        )
    }

    @Test
    fun fallsBackTo16x9WhenUnknownOrZero() {
        assertEquals(16f / 9f, resolveCompanionAspectRatio(null), absoluteTolerance = 0.001f)
        assertEquals(16f / 9f, resolveCompanionAspectRatio(VideoSize.UNKNOWN), absoluteTolerance = 0.001f)
        assertEquals(16f / 9f, resolveCompanionAspectRatio(VideoSize(0, 1080)), absoluteTolerance = 0.001f)
        assertEquals(16f / 9f, resolveCompanionAspectRatio(VideoSize(1920, 0)), absoluteTolerance = 0.001f)
    }
}