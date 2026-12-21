package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.extractor.VideoTransportSpec
import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoClientWireContractTest {
    @Test
    fun nativeClientsUseYouTubeHostWithoutOriginRefererOrLogin() {
        listOf(YouTubeClient.ANDROID_VR, YouTubeClient.IOS, YouTubeClient.ANDROID).forEach { client ->
            assertEquals(YouTubeClient.HOST_YOUTUBE, client.apiHost)
            assertNull(client.origin)
            assertNull(client.referer)
            assertFalse(client.supportsLogin)
        }
    }

    @Test
    fun browserAndMusicClientsCarryMatchingHostsAndOrigins() {
        assertEquals(YouTubeClient.HOST_YOUTUBE, YouTubeClient.WEB.apiHost)
        assertEquals("https://www.youtube.com", YouTubeClient.WEB.origin)
        assertEquals("https://www.youtube.com/", YouTubeClient.WEB.referer)
        assertTrue(YouTubeClient.WEB.requiresPoToken)

        assertEquals(YouTubeClient.HOST_YOUTUBE, YouTubeClient.TVHTML5.apiHost)
        assertEquals("https://www.youtube.com", YouTubeClient.TVHTML5.origin)
        assertEquals("https://www.youtube.com/", YouTubeClient.TVHTML5.referer)

        assertEquals(YouTubeClient.HOST_YOUTUBE_MUSIC, YouTubeClient.WEB_REMIX.apiHost)
        assertEquals("https://music.youtube.com", YouTubeClient.WEB_REMIX.origin)
        assertEquals("https://music.youtube.com/", YouTubeClient.WEB_REMIX.referer)
    }

    @Test
    fun videoPlayerSkipsNewPipeFallbackWhenFirstClientReturnsDirectVideo() =
        runTest {
            var fallbackCalls = 0
            val youTube = YouTube()
            val result =
                youTube
                    .videoPlayer(
                        videoId = "abc123",
                        playerInvoker = { client ->
                            assertEquals(YouTubeClient.ANDROID_VR.clientName, client.clientName)
                            200 to fakePlayerResponse(status = "OK", directUrl = "https://example.googlevideo.com/v.mp4")
                        },
                        newPipeFallback = {
                            fallbackCalls++
                            null
                        },
                    ).getOrThrow()

            assertEquals(YouTubeClient.ANDROID_VR.clientName, result.client.clientName)
            assertEquals(0, fallbackCalls)
            assertEquals(1, result.attempts.size)
            assertEquals(1, result.attempts.first().directVideoUrlCount)
        }

    @Test
    fun videoPlayerRunsNewPipeFallbackExactlyOnceAndRecordsCipheredTraceOnFailure() =
        runTest {
            var fallbackCalls = 0
            val triedClients = mutableListOf<String>()
            val youTube = YouTube()
            val result =
                youTube.videoPlayer(
                    videoId = "xyz789",
                    playerInvoker = { client ->
                        triedClients += client.clientName
                        200 to fakePlayerResponse(status = "OK", directUrl = null, signatureCipher = "s=sig")
                    },
                    newPipeFallback = {
                        fallbackCalls++
                        null
                    },
                )

            assertTrue(result.isFailure)
            assertEquals(1, fallbackCalls)
            assertEquals(YouTubeClient.ANDROID_VR.clientName, triedClients.first())
            val error = result.exceptionOrNull() as YouTube.VideoExtractionException
            assertTrue(error.message.orEmpty().contains("cipheredVideo=1"))
            assertTrue(error.message.orEmpty().contains("NEWPIPE_FALLBACK"))
        }

    @Test
    fun allVideoClientsDefineNonBlankApiKey() {
        listOf(
            YouTubeClient.ANDROID_VR,
            YouTubeClient.IOS,
            YouTubeClient.TVHTML5_SIMPLY,
            YouTubeClient.TVHTML5,
            YouTubeClient.ANDROID,
            YouTubeClient.WEB_REMIX,
            YouTubeClient.WEB,
        ).forEach { client ->
            assertTrue(client.api_key.isNotBlank(), "${client.clientName} must define api_key")
        }
    }

    @Test
    fun videoTransportSpecBindsHeadersAndRangeCapsFromStreamUrl() {
        val vr = VideoTransportSpec.fromStreamUrl("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10")
        assertEquals("ANDROID_VR", vr.clientName)
        assertEquals("1.65.10", vr.clientVersion)
        assertEquals(VideoTransportSpec.NARROW_RANGE_BYTES, vr.maxRangeBytes)
        assertNull(vr.origin)
        assertNull(vr.referer)

        val tvSimply =
            VideoTransportSpec.fromStreamUrl("https://rr2.googlevideo.com/videoplayback?c=TVHTML5_SIMPLY_EMBEDDED_PLAYER&cver=2.0")
        assertEquals("TVHTML5_SIMPLY_EMBEDDED_PLAYER", tvSimply.clientName)
        assertEquals(VideoTransportSpec.NARROW_RANGE_BYTES, tvSimply.maxRangeBytes)
        assertEquals("https://www.youtube.com", tvSimply.origin)

        val web = VideoTransportSpec.fromStreamUrl("https://rr3.googlevideo.com/videoplayback?c=WEB&cver=2.20260708.00.00")
        assertEquals("WEB", web.clientName)
        assertEquals(VideoTransportSpec.DEFAULT_RANGE_BYTES, web.maxRangeBytes)
        assertEquals("https://www.youtube.com", web.origin)
        assertEquals("https://www.youtube.com/", web.referer)

        val unknown = VideoTransportSpec.fromStreamUrl("https://rr4.googlevideo.com/videoplayback?expire=9999999")
        assertEquals("IOS", unknown.clientName)
        assertEquals(VideoTransportSpec.DEFAULT_RANGE_BYTES, unknown.maxRangeBytes)
    }

    @Test
    fun videoPlayerInfersTransportSpecForNewPipeFallbackUrl() =
        runTest {
            val youTube = YouTube()
            val result =
                youTube
                    .videoPlayer(
                        videoId = "np123",
                        playerInvoker = { _ ->
                            200 to fakePlayerResponse(status = "OK", directUrl = null, signatureCipher = "s=sig")
                        },
                        newPipeFallback = {
                            fakePlayerResponse(
                                status = "OK",
                                directUrl = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10",
                            )
                        },
                    ).getOrThrow()

            val spec = result.transportSpec
            assertEquals("ANDROID_VR", spec?.clientName)
            assertEquals(VideoTransportSpec.NARROW_RANGE_BYTES, spec?.maxRangeBytes)
        }

    @Test
    fun videoPlayerRethrowsCancellationExceptionWithoutSwallowing() =
        runTest {
            val youTube = YouTube()
            assertFailsWith<CancellationException> {
                youTube.videoPlayer(
                    videoId = "cancel123",
                    playerInvoker = { _ -> throw CancellationException("watchdog timeout") },
                )
            }
        }

    private fun fakePlayerResponse(
        status: String,
        directUrl: String?,
        signatureCipher: String? = null,
    ): PlayerResponse =
        PlayerResponse(
            responseContext = ResponseContext(visitorData = null, serviceTrackingParams = null),
            playabilityStatus = PlayerResponse.PlayabilityStatus(status = status, reason = null),
            playerConfig = null,
            streamingData =
                PlayerResponse.StreamingData(
                    formats = emptyList(),
                    adaptiveFormats =
                        listOf(
                            PlayerResponse.StreamingData.Format(
                                itag = 136,
                                url = directUrl,
                                mimeType = "video/mp4; codecs=\"avc1.4d401f\"",
                                bitrate = 1_000_000,
                                width = 1280,
                                height = 720,
                                contentLength = 10_000L,
                                quality = "hd720",
                                fps = 30,
                                qualityLabel = "720p",
                                averageBitrate = 900_000,
                                audioQuality = null,
                                approxDurationMs = "180000",
                                audioSampleRate = null,
                                audioChannels = null,
                                loudnessDb = null,
                                lastModified = 0L,
                                signatureCipher = signatureCipher,
                            ),
                        ),
                    expiresInSeconds = 21_600,
                    hlsManifestUrl = null,
                ),
            videoDetails = null,
            playbackTracking = null,
            captions = null,
        )
}