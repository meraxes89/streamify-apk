package com.maxrave.data.repository

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JioSaavnPolicyTest {
    private val highOpus = "High Opus - 256kps (YT Premium)"
    private val highAac = "High AAC - 256kps (YT Premium)"
    private val low = "Low - 66kps"
    private val medium = "Medium - 129kps"

    @Test
    fun gateAllowsHighQualityAudio() {
        assertTrue(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, highOpus))
        assertTrue(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, highAac))
        // Legacy label stored by older builds normalizes to the High Opus entry.
        assertTrue(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, "High - 256kps (YT Premium)"))
    }

    @Test
    fun gateRejectsLowAndMedium() {
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, low))
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, medium))
        // Unknown labels normalize to Low, so they never attempt either.
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, null))
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = false, "garbage"))
    }

    @Test
    fun gateRejectsVideoMuxedAndDisabled() {
        assertFalse(JioSaavnPolicy.shouldTry(false, isVideo = false, muxed = false, highOpus))
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = true, muxed = false, highOpus))
        assertFalse(JioSaavnPolicy.shouldTry(true, isVideo = false, muxed = true, highOpus))
    }

    @Test
    fun winRuleNeedsGainOf96OverServedBitrate() {
        assertTrue(JioSaavnPolicy.saavnWins(320, 160_000))
        assertTrue(JioSaavnPolicy.saavnWins(320, 224_000))
        assertFalse(JioSaavnPolicy.saavnWins(320, 256_000))
        assertFalse(JioSaavnPolicy.saavnWins(320, 225_000))
        assertFalse(JioSaavnPolicy.saavnWins(160, 160_000))
        assertTrue(JioSaavnPolicy.saavnWins(192, 96_000))
        assertFalse(JioSaavnPolicy.saavnWins(191, 96_000))
    }

    @Test
    fun winRuleFloorAndUnknowns() {
        assertFalse(JioSaavnPolicy.saavnWins(96, 0))
        assertFalse(JioSaavnPolicy.saavnWins(97, 96_000))
        assertFalse(JioSaavnPolicy.saavnWins(null, null))
        assertFalse(JioSaavnPolicy.saavnWins(null, 128_000))
        assertTrue(JioSaavnPolicy.saavnWins(320, null))
    }

    @Test
    fun sequentialBoundIsTighterThanParallel() {
        assertTrue(JioSaavnPolicy.SEQUENTIAL_TIMEOUT_MS < JioSaavnPolicy.TIMEOUT_MS)
    }

    @Test
    fun purgeRunsOnceWhenJioSaavnEnabled() {
        assertTrue(JioSaavnPolicy.shouldPurgeYouTubeCache(jioSaavnEnabled = true, alreadyPurged = false))
        assertFalse(JioSaavnPolicy.shouldPurgeYouTubeCache(jioSaavnEnabled = true, alreadyPurged = true))
        assertFalse(JioSaavnPolicy.shouldPurgeYouTubeCache(jioSaavnEnabled = false, alreadyPurged = false))
        assertFalse(JioSaavnPolicy.shouldPurgeYouTubeCache(jioSaavnEnabled = false, alreadyPurged = true))
    }

    @Test
    fun saavnCdnUrlsAreRecognised() {
        assertTrue(JioSaavnPolicy.isSaavnUrl("https://aac.saavncdn.com/123/abc_320.mp4"))
        assertTrue(JioSaavnPolicy.isSaavnUrl("https://ACCDN.SAAVNCDN.COM/x"))
        assertFalse(JioSaavnPolicy.isSaavnUrl("https://rr1---sn.googlevideo.com/videoplayback?expire=1"))
        assertFalse(JioSaavnPolicy.isSaavnUrl("https://example.com/saavncdn.mp4"))
    }
}