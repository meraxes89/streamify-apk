package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HedgedVideoExtractionPipelineTest {
    @Test
    fun fastPrimaryWinsWithoutLaunchingHedge() =
        runTest {
            var hedgeCalled = false
            val pipeline =
                HedgedVideoExtractionPipeline(
                    primaryExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                delay(200L)
                                return Result.success(fakeResult(YouTubeClient.ANDROID_VR))
                            }
                        },
                    hedgeExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                hedgeCalled = true
                                return Result.success(fakeResult(YouTubeClient.IOS))
                            }
                        },
                    hedgeDelayMs = 2_500L,
                )

            val result = pipeline.resolveVideoStreams("vid1").getOrThrow()
            assertEquals("ANDROID_VR", result.client.clientName)
            assertFalse(hedgeCalled)
        }

    @Test
    fun slowPrimaryTriggersHedgeAndCancelsPrimaryWhenHedgeWins() =
        runTest {
            var primaryCancelled = false
            var hedgeStarted = false
            val pipeline =
                HedgedVideoExtractionPipeline(
                    primaryExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                try {
                                    delay(6_000L)
                                    return Result.success(fakeResult(YouTubeClient.ANDROID_VR))
                                } catch (e: CancellationException) {
                                    primaryCancelled = true
                                    throw e
                                }
                            }
                        },
                    hedgeExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                hedgeStarted = true
                                delay(100L)
                                return Result.success(fakeResult(YouTubeClient.IOS))
                            }
                        },
                    hedgeDelayMs = 2_500L,
                )

            val result = pipeline.resolveVideoStreams("vid2").getOrThrow()
            assertTrue(hedgeStarted)
            assertTrue(primaryCancelled)
            assertEquals("IOS", result.client.clientName)
        }

    @Test
    fun fallbackRunsOnceWhenPrimaryAndHedgeBothFail() =
        runTest {
            var fallbackCalls = 0
            val pipeline =
                HedgedVideoExtractionPipeline(
                    primaryExtractor = failingExtractor("primary down"),
                    hedgeExtractor = failingExtractor("hedge down"),
                    fallbackExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                fallbackCalls++
                                return Result.success(fakeResult(YouTubeClient.WEB))
                            }
                        },
                    hedgeDelayMs = 2_500L,
                )

            val result = pipeline.resolveVideoStreams("vid3").getOrThrow()
            assertEquals(1, fallbackCalls)
            assertEquals("WEB", result.client.clientName)
        }

    @Test
    fun cancellationPropagatesCleanly() =
        runTest {
            val pipeline =
                HedgedVideoExtractionPipeline(
                    primaryExtractor =
                        object : VideoStreamExtractor {
                            override suspend fun resolveVideoStreams(
                                videoId: String,
                                skipClients: Set<String>,
                                noLogIn: Boolean,
                                preferredAudioLanguage: String?,
                            ): Result<YouTube.PlayerClientResult> {
                                throw CancellationException("caller cancelled")
                            }
                        },
                    hedgeExtractor = null,
                )

            assertFailsWith<CancellationException> {
                pipeline.resolveVideoStreams("vid4")
            }
        }

    private fun failingExtractor(message: String): VideoStreamExtractor =
        object : VideoStreamExtractor {
            override suspend fun resolveVideoStreams(
                videoId: String,
                skipClients: Set<String>,
                noLogIn: Boolean,
                preferredAudioLanguage: String?,
            ): Result<YouTube.PlayerClientResult> = Result.failure(RuntimeException(message))
        }

    private fun fakeResult(client: YouTubeClient): YouTube.PlayerClientResult =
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
            client = client,
            attempts = listOf(YouTube.ClientAttemptTrace(clientName = client.clientName, playabilityStatus = "OK", directVideoUrlCount = 1)),
            transportSpec = VideoTransportSpec.forClient(client),
        )
}
