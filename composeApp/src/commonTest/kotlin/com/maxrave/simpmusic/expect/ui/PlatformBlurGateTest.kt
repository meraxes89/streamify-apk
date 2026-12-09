package com.maxrave.simpmusic.expect.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * API gate for the live GPU blur path (#538 P2): `RenderEffect`-backed blur
 * exists from Android 12 (API 31); below that surfaces must use the
 * pre-blurred fallbacks instead of live passes.
 */
class PlatformBlurGateTest {
    @Test
    fun apiBelow31HasNoLiveBlur() {
        assertFalse(isLiveRenderEffectBlurSupportedForSdk(26))
        assertFalse(isLiveRenderEffectBlurSupportedForSdk(29))
        assertFalse(isLiveRenderEffectBlurSupportedForSdk(30))
    }

    @Test
    fun api31AndAboveHasLiveBlur() {
        assertTrue(isLiveRenderEffectBlurSupportedForSdk(31))
        assertTrue(isLiveRenderEffectBlurSupportedForSdk(34))
        assertTrue(isLiveRenderEffectBlurSupportedForSdk(35))
    }
}