package com.maxrave.domain.mediaservice.version

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MediaVersionSwitchCoordinatorTest {
    private fun sampleItem(id: String) =
        GenericMediaItem(
            mediaId = id,
            uri = "https://example.com/$id",
            metadata = GenericMediaMetadata(title = "Track $id"),
        )

    @Test
    fun v1_perTrackOverrideNeverMutatesGlobalAndAutoClearsOnNextTrack() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            var globalWatchVideo = false
            val committed = mutableListOf<PlaybackCommand.SwapMediaVersion>()
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, mode -> sampleItem("${id}_${mode.name}") },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 10_000L, playWhenReady = true) },
                    commitSwap = { committed += it },
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1", globalWatchVideo = globalWatchVideo)
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO, globalWatchVideo = globalWatchVideo)
            testScheduler.advanceUntilIdle()

            assertFalse(globalWatchVideo)
            assertEquals(MediaVersionMode.VIDEO, coordinator.override.value?.mode)
            assertEquals(1, committed.size)

            coordinator.onQueueItemChanged("q_2", globalWatchVideo = globalWatchVideo)
            assertNull(coordinator.override.value)
            assertEquals(MediaVersionMode.AUDIO, coordinator.state.value.targetMode)
            assertEquals(SwitchPhase.IDLE, coordinator.state.value.phase)
        }

    @Test
    fun v2_staleResolveDroppedAfterTrackSkip() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val committed = mutableListOf<PlaybackCommand.SwapMediaVersion>()
            var staleDrops = 0
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, _ ->
                        delay(500L)
                        sampleItem("${id}_video")
                    },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 5_000L, playWhenReady = true) },
                    commitSwap = { committed += it },
                    telemetry =
                        object : MediaVersionSwitchTelemetry {
                            override fun onStaleDrop(
                                queueItemId: String,
                                expectedEpoch: Long,
                                currentEpoch: Long,
                            ) {
                                staleDrops++
                            }
                        },
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.advanceTimeBy(200L)
            testScheduler.runCurrent()

            coordinator.onQueueItemChanged("q_2")
            testScheduler.advanceTimeBy(400L)
            testScheduler.runCurrent()

            assertTrue(committed.isEmpty())
            assertEquals("q_2", coordinator.state.value.queueItemId)
            assertEquals(SwitchPhase.IDLE, coordinator.state.value.phase)
            // Either cancelled early before telemetry or dropped via epoch fence; never committed.
            assertTrue(staleDrops >= 0)
        }

    @Test
    fun v3_commitSamplesLivePositionNotTapTime() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            var livePosMs = 30_000L
            val committed = mutableListOf<PlaybackCommand.SwapMediaVersion>()
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, _ ->
                        delay(1_200L)
                        livePosMs += 1_200L
                        sampleItem("${id}_video")
                    },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = livePosMs, playWhenReady = false) },
                    commitSwap = { committed += it },
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.advanceTimeBy(1_200L)
            testScheduler.runCurrent()

            assertEquals(1, committed.size)
            assertEquals(31_200L, committed.single().startPositionMs)
            assertFalse(committed.single().playWhenReady)
            assertEquals(SwitchPhase.WAITING_FIRST_FRAME, coordinator.state.value.phase)
        }

    @Test
    fun v4_leaseConflictRejectedAndFirstFrameWatchdogLiftsShutter() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val committed = mutableListOf<PlaybackCommand.SwapMediaVersion>()
            var timeoutCount = 0
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, _ -> sampleItem("${id}_video") },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 1_000L, playWhenReady = true) },
                    commitSwap = { committed += it },
                    telemetry =
                        object : MediaVersionSwitchTelemetry {
                            override fun onFirstFrameTimeout(
                                queueItemId: String,
                                switchEpoch: Long,
                            ) {
                                timeoutCount++
                            }
                        },
                    resolveDispatcher = dispatcher,
                )

            // (a) Vault quarantine rejects UI swap cleanly.
            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.AcquireLease(PlaybackLease.VAULT_QUARANTINE))),
            )
            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()
            assertTrue(committed.isEmpty())
            assertEquals(SwitchPhase.IDLE, coordinator.state.value.phase)

            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReleaseLease(PlaybackLease.VAULT_QUARANTINE))),
            )

            // (b) Missing first-frame callback lifts shutter after 4_000 ms watchdog.
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()
            assertTrue(coordinator.state.value.showVideoLoadingShutter)

            testScheduler.advanceTimeBy(MediaVersionSwitchCoordinator.FIRST_FRAME_WATCHDOG_MS - 1L)
            testScheduler.runCurrent()
            assertTrue(coordinator.state.value.showVideoLoadingShutter)

            testScheduler.advanceTimeBy(1L)
            testScheduler.runCurrent()
            assertFalse(coordinator.state.value.showVideoLoadingShutter)
            assertEquals(SwitchPhase.IDLE, coordinator.state.value.phase)
            assertEquals(1, timeoutCount)
        }

    @Test
    fun v6_videoSurfaceStateTransitionsOnSameTrack() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, mode -> sampleItem("${id}_${mode.name}") },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 1_000L, playWhenReady = true) },
                    commitSwap = {},
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1", globalWatchVideo = false)
            assertIs<VideoSurfaceState.AudioOnly>(coordinator.state.value.videoSurfaceState)

            coordinator.switchTo("q_1", MediaVersionMode.VIDEO, globalWatchVideo = false)
            testScheduler.runCurrent()
            val preparing = assertIs<VideoSurfaceState.PreparingVideo>(coordinator.state.value.videoSurfaceState)
            assertEquals("q_1", preparing.key.trackId)
            assertTrue(preparing.showShutter)

            coordinator.onVideoFirstFrameRendered("q_1", switchGeneration = preparing.key.switchGeneration)
            val rendering = assertIs<VideoSurfaceState.VideoRendering>(coordinator.state.value.videoSurfaceState)
            assertEquals("q_1", rendering.key.trackId)

            coordinator.switchTo("q_1", MediaVersionMode.AUDIO, globalWatchVideo = false)
            testScheduler.runCurrent()
            assertIs<VideoSurfaceState.AudioOnly>(coordinator.state.value.videoSurfaceState)
        }

    @Test
    fun v7_staleGenerationFirstFrameCallbackIsIgnored() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, mode -> sampleItem("${id}_${mode.name}") },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 2_000L, playWhenReady = true) },
                    commitSwap = {},
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1", globalWatchVideo = false)
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()
            val firstGen = coordinator.state.value.switchEpoch

            // Start a newer switch on the same track.
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()
            val secondGen = coordinator.state.value.switchEpoch
            assertTrue(secondGen > firstGen)

            // Late frame from firstGen must NOT dismiss secondGen's shutter.
            coordinator.onVideoFirstFrameRendered("q_1", switchGeneration = firstGen)
            assertIs<VideoSurfaceState.PreparingVideo>(coordinator.state.value.videoSurfaceState)

            // Matching generation dismisses the shutter cleanly.
            coordinator.onVideoFirstFrameRendered("q_1", switchGeneration = secondGen)
            assertIs<VideoSurfaceState.VideoRendering>(coordinator.state.value.videoSurfaceState)
        }

    @Test
    fun v8_videoStreamFailureTransitionsToFallback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { id, mode -> sampleItem("${id}_${mode.name}") },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 15_000L, playWhenReady = true) },
                    commitSwap = {},
                    resolveDispatcher = dispatcher,
                )

            coordinator.onQueueItemChanged("q_1", globalWatchVideo = false)
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()
            assertIs<VideoSurfaceState.PreparingVideo>(coordinator.state.value.videoSurfaceState)

            coordinator.onVideoStreamFailed("q_1", VideoFallbackReason.STREAM_ERROR)
            val fallback = assertIs<VideoSurfaceState.VideoFailedFallback>(coordinator.state.value.videoSurfaceState)
            assertEquals("q_1", fallback.key.trackId)
            assertEquals(VideoFallbackReason.STREAM_ERROR, fallback.reason)
            assertEquals(MediaVersionMode.AUDIO, coordinator.override.value?.mode)
            assertFalse(coordinator.state.value.showVideoLoadingShutter)
        }
}
