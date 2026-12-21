package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoStreamExtractorTest {
    @Test
    fun healthScorerDemotesRefusedClientsAndExpiresAfterCooldown() {
        var now = 1_000L
        val scorer =
            ClientHealthScorer(
                cooldownMs = 15L * 60L * 1_000L,
                nowMs = { now },
            )

        scorer.recordTraces(
            attempts =
                listOf(
                    YouTube.ClientAttemptTrace(clientName = "ANDROID_VR", httpCode = 403),
                    YouTube.ClientAttemptTrace(clientName = "IOS", playabilityStatus = "LOGIN_REQUIRED"),
                    YouTube.ClientAttemptTrace(clientName = "ANDROID", error = "IOException: timeout"),
                ),
            winningClientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        )

        val demoted = scorer.demotedClients()
        assertTrue("ANDROID_VR" in demoted)
        assertTrue("IOS" in demoted)
        assertFalse("ANDROID" in demoted)
        assertFalse("TVHTML5_SIMPLY_EMBEDDED_PLAYER" in demoted)

        // Advance just before cooldown expiry: still demoted.
        now += 15L * 60L * 1_000L - 1L
        assertTrue("ANDROID_VR" in scorer.demotedClients())

        // Advance past cooldown expiry: recovered automatically.
        now += 2L
        assertTrue(scorer.demotedClients().isEmpty())
    }

    @Test
    fun healthScorerClearsDemotionOnSuccess() {
        val scorer = ClientHealthScorer(nowMs = { 10_000L })
        scorer.recordRefusal("ANDROID_VR")
        assertTrue("ANDROID_VR" in scorer.demotedClients())

        scorer.recordSuccess("ANDROID_VR")
        assertFalse("ANDROID_VR" in scorer.demotedClients())
    }

    @Test
    fun customVideoStreamExtractorPlugsIntoYouTubeSeam() =
        runTest {
            val youTube = YouTube()
            var receivedSkip: Set<String> = emptySet()
            val expected =
                YouTube.PlayerClientResult(
                    response =
                        PlayerResponse(
                            responseContext = ResponseContext(visitorData = null, serviceTrackingParams = null),
                            playabilityStatus = PlayerResponse.PlayabilityStatus(status = "OK", reason = null),
                            playerConfig = null,
                            streamingData = null,
                            videoDetails = null,
                            playbackTracking = null,
                            captions = null,
                        ),
                    client = YouTubeClient.WEB,
                )
            youTube.videoStreamExtractor =
                object : VideoStreamExtractor {
                    override suspend fun resolveVideoStreams(
                        videoId: String,
                        skipClients: Set<String>,
                        noLogIn: Boolean,
                        preferredAudioLanguage: String?,
                    ): Result<YouTube.PlayerClientResult> {
                        receivedSkip = skipClients
                        return Result.success(expected)
                    }
                }

            val result =
                youTube.videoStreamExtractor
                    .resolveVideoStreams(
                        videoId = "test123",
                        skipClients = setOf("ANDROID_VR"),
                        noLogIn = true,
                    ).getOrThrow()

            assertEquals(setOf("ANDROID_VR"), receivedSkip)
            assertEquals("WEB", result.client.clientName)
        }
}