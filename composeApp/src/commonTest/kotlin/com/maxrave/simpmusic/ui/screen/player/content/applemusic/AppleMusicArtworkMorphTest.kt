package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppleMusicArtworkMorphTest {
    private val from = AppleMusicMorphRect(left = 0f, top = 40f, width = 400f, height = 400f)
    private val to = AppleMusicMorphRect(left = 20f, top = 60f, width = 55f, height = 55f)

    @Test
    fun endpointsMatchSourceAndTargetRectsExactly() {
        val start = assertNotNull(computeArtworkMorphPose(from, to, progress = 0f))
        assertEquals(0f, start.translationX, 1e-3f)
        assertEquals(0f, start.translationY, 1e-3f)
        assertEquals(1f, start.scaleX, 1e-3f)
        assertEquals(1f, start.scaleY, 1e-3f)
        assertEquals(0f, start.cornerRadiusDp, 1e-3f)

        val end = assertNotNull(computeArtworkMorphPose(from, to, progress = 1f))
        assertEquals(20f, end.translationX, 1e-3f)
        assertEquals(20f, end.translationY, 1e-3f)
        assertEquals(55f / 400f, end.scaleX, 1e-4f)
        assertEquals(55f / 400f, end.scaleY, 1e-4f)
        assertEquals(8f, end.cornerRadiusDp, 1e-3f)
    }

    @Test
    fun midpointInterpolatesLinearlyAndClampsOutOfRangeProgress() {
        val mid = assertNotNull(computeArtworkMorphPose(from, to, progress = 0.5f))
        assertEquals(10f, mid.translationX, 1e-3f)
        assertEquals(10f, mid.translationY, 1e-3f)
        assertEquals(1f + (55f / 400f - 1f) * 0.5f, mid.scaleX, 1e-4f)
        assertEquals(4f, mid.cornerRadiusDp, 1e-3f)

        val below = assertNotNull(computeArtworkMorphPose(from, to, progress = -0.5f))
        assertEquals(0f, below.translationX, 1e-3f)
        assertEquals(1f, below.scaleX, 1e-3f)

        val above = assertNotNull(computeArtworkMorphPose(from, to, progress = 1.5f))
        assertEquals(20f, above.translationX, 1e-3f)
        assertEquals(55f / 400f, above.scaleX, 1e-4f)
    }

    @Test
    fun negativeOriginRectsProduceValidWorldSpaceTranslations() {
        val offscreenFrom = AppleMusicMorphRect(left = -32f, top = -18f, width = 400f, height = 400f)
        val start = assertNotNull(computeArtworkMorphPose(offscreenFrom, to, progress = 0f))
        assertEquals(offscreenFrom.left, offscreenFrom.left + start.translationX, 1e-3f)
        assertEquals(offscreenFrom.top, offscreenFrom.top + start.translationY, 1e-3f)

        val mid = assertNotNull(computeArtworkMorphPose(offscreenFrom, to, progress = 0.5f))
        assertEquals((offscreenFrom.left + to.left) / 2f, offscreenFrom.left + mid.translationX, 1e-3f)
        assertEquals((offscreenFrom.top + to.top) / 2f, offscreenFrom.top + mid.translationY, 1e-3f)

        val end = assertNotNull(computeArtworkMorphPose(offscreenFrom, to, progress = 1f))
        assertEquals(to.left, offscreenFrom.left + end.translationX, 1e-3f)
        assertEquals(to.top, offscreenFrom.top + end.translationY, 1e-3f)
    }

    @Test
    fun degenerateRectsReturnNull() {
        assertNull(computeArtworkMorphPose(AppleMusicMorphRect(0f, 0f, 0f, 400f), to, 0.5f))
        assertNull(computeArtworkMorphPose(from, AppleMusicMorphRect(0f, 0f, 55f, 0f), 0.5f))
    }

    @Test
    fun durationScalesProportionallyWithRemainingDistance() {
        assertEquals(APPLE_MUSIC_ART_MORPH_MS, morphDurationMs(from = 0f, target = 1f))
        assertEquals(APPLE_MUSIC_ART_MORPH_MS / 2, morphDurationMs(from = 0.5f, target = 1f))
        assertEquals(1, morphDurationMs(from = 1f, target = 1f))
    }
}
