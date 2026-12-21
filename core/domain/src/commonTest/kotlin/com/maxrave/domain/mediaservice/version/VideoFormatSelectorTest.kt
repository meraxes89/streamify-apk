package com.maxrave.domain.mediaservice.version

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VideoFormatSelectorTest {
    private val sampleManifest =
        ResolvedVideoManifest(
            assetId = "test-video",
            durationMs = 200_000L,
            clientProfile = "ANDROID",
            expiresAtEpochSec = 1_700_003_600L,
            requestHeaders = mapOf("User-Agent" to "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"),
            variants =
                listOf(
                    variant(313, VideoCodec.VP9, 3840, 2160, 30, 12_000_000),
                    variant(401, VideoCodec.AV1, 3840, 2160, 30, 9_000_000),
                    variant(137, VideoCodec.H264, 1920, 1080, 30, 3_500_000),
                    variant(248, VideoCodec.VP9, 1920, 1080, 30, 2_200_000),
                    variant(399, VideoCodec.AV1, 1920, 1080, 30, 1_500_000),
                    variant(136, VideoCodec.H264, 1280, 720, 30, 1_800_000),
                    variant(135, VideoCodec.H264, 854, 480, 30, 900_000),
                    variant(244, VideoCodec.VP9, 854, 480, 30, 600_000),
                    variant(134, VideoCodec.H264, 640, 360, 30, 450_000),
                ),
        )

    private val midTierCapabilities =
        DeviceVideoCapabilities(
            maxHardwareHeightByCodec =
                mapOf(
                    VideoCodec.H264 to 1080,
                    VideoCodec.VP9 to 1080,
                    // AV1 absent -> software only, must be rejected when HW alternatives exist.
                ),
        )

    @Test
    fun meteredAutoCapsAt480pAndPicksLowestBitrateHardwareCodec() {
        val selected =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Auto,
                isMetered = true,
                capabilities = midTierCapabilities,
            )
        assertNotNull(selected)
        assertEquals(480, selected.height)
        assertEquals(VideoCodec.VP9, selected.codecFamily)
        assertEquals(600_000, selected.bitrateBps)
    }

    @Test
    fun unmeteredAutoPicks1080pHardwareAndRejectsSoftwareAv1() {
        val selected =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Auto,
                isMetered = false,
                capabilities = midTierCapabilities,
            )
        assertNotNull(selected)
        assertEquals(1080, selected.height)
        assertEquals(VideoCodec.H264, selected.codecFamily)
    }

    @Test
    fun fixedHeightSelectsUnderCapFallsBackToLowestAndBreaksTiesWithH264() {
        val fixed720 =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Fixed(720),
                isMetered = true,
                capabilities = midTierCapabilities,
            )
        assertEquals(720, fixed720?.height)

        // Requesting 144p when lowest available is 360p falls back to 360p.
        val fixed144 =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Fixed(144),
                isMetered = false,
                capabilities = midTierCapabilities,
            )
        assertEquals(360, fixed144?.height)

        // Fixed 1080p prefers H.264 when both H.264 and VP9 are hardware-supported.
        val fixed1080 =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Fixed(1080),
                isMetered = false,
                capabilities = midTierCapabilities,
            )
        assertEquals(1080, fixed1080?.height)
        assertEquals(VideoCodec.H264, fixed1080?.codecFamily)
    }

    @Test
    fun decoderErrorStepDownFrom2160pTo1080pH264ThenLowerHeight() {
        val blacklist = mutableSetOf(2160 to VideoCodec.VP9, 2160 to VideoCodec.AV1)
        val after4kFail =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Fixed(1080),
                isMetered = false,
                capabilities = midTierCapabilities,
                blacklistedVariants = blacklist,
            )
        assertEquals(1080, after4kFail?.height)
        assertEquals(VideoCodec.H264, after4kFail?.codecFamily)

        blacklist.add(1080 to VideoCodec.H264)
        blacklist.add(1080 to VideoCodec.VP9)
        blacklist.add(1080 to VideoCodec.AV1)
        val after1080Fail =
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Fixed(1080),
                isMetered = false,
                capabilities = midTierCapabilities,
                blacklistedVariants = blacklist,
            )
        assertEquals(720, after1080Fail?.height)

        val allBlacklisted = sampleManifest.variants.map { it.height to it.codecFamily }.toSet()
        assertNull(
            VideoFormatSelector.select(
                manifest = sampleManifest,
                preference = VideoQualityPreference.Auto,
                isMetered = false,
                capabilities = midTierCapabilities,
                blacklistedVariants = allBlacklisted,
            ),
        )
    }

    @Test
    fun availableHeightsAreDistinctDescendingAndPreferenceRoundTrips() {
        assertEquals(listOf(2160, 1080, 720, 480, 360), VideoFormatSelector.availableHeights(sampleManifest))
        assertEquals(VideoQualityPreference.Auto, VideoQualityPreference.fromStorageValue("AUTO"))
        assertEquals(VideoQualityPreference.Auto, VideoQualityPreference.fromStorageValue(null))
        assertEquals(VideoQualityPreference.Fixed(1080), VideoQualityPreference.fromStorageValue("1080p"))
        assertEquals("720p", VideoQualityPreference.Fixed(720).toStorageValue())
        assertEquals("AUTO", VideoQualityPreference.Auto.toStorageValue())
    }

    private fun variant(
        itag: Int,
        codec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
    ): VideoVariant =
        VideoVariant(
            itag = itag,
            url = "https://example.googlevideo.com/videoplayback?itag=$itag",
            mimeType = if (codec == VideoCodec.H264) "video/mp4" else "video/webm",
            codecFamily = codec,
            width = width,
            height = height,
            fps = fps,
            bitrateBps = bitrateBps,
        )
}