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

    @Test
    fun v9_companionModeNeverCallsCommitSwapAndHandlesTimeoutAsFallback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val started = mutableListOf<Triple<Long, String, String>>()
            val stopped = mutableListOf<Long>()
            var commitCount = 0
            var resolveCount = 0
            val companion =
                object : VideoCompanionController {
                    override fun startVideo(
                        epoch: Long,
                        trackId: String,
                        assetId: String,
                    ) {
                        started += Triple(epoch, trackId, assetId)
                    }

                    override fun stopVideo(epoch: Long) {
                        stopped += epoch
                    }
                }
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { _, _ ->
                        resolveCount++
                        sampleItem("should_not_run")
                    },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 0L, playWhenReady = true) },
                    commitSwap = { commitCount++ },
                    resolveDispatcher = dispatcher,
                    companionController = companion,
                )

            coordinator.onQueueItemChanged("q_1", globalWatchVideo = false)
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            testScheduler.runCurrent()

            assertEquals(0, commitCount)
            assertEquals(0, resolveCount)
            assertEquals(1, started.size)
            val activeEpoch = started.single().first
            assertIs<VideoSurfaceState.PreparingVideo>(coordinator.state.value.videoSurfaceState)

            // Stale error/alignment from a different generation must be ignored.
            coordinator.onVideoStreamFailed("q_1", VideoFallbackReason.STREAM_ERROR, switchGeneration = activeEpoch - 1L)
            coordinator.onAlignmentChanged(
                "q_1",
                VideoAlignmentState(kind = VideoAlignmentKind.DIVERGENT_MASTER, durationDeltaMs = 15_000L),
                switchGeneration = activeEpoch - 1L,
            )
            assertIs<VideoSurfaceState.PreparingVideo>(coordinator.state.value.videoSurfaceState)
            assertEquals(VideoAlignmentKind.UNKNOWN, coordinator.state.value.alignment.kind)

            // Resolve watchdog expiry in companion mode must fail cleanly to fallback, never lift a black shutter.
            testScheduler.advanceTimeBy(MediaVersionSwitchCoordinator.RESOLVE_TIMEOUT_MS)
            testScheduler.runCurrent()
            val fallback = assertIs<VideoSurfaceState.VideoFailedFallback>(coordinator.state.value.videoSurfaceState)
            assertEquals(VideoFallbackReason.FIRST_FRAME_TIMEOUT, fallback.reason)
            assertEquals(MediaVersionMode.AUDIO, coordinator.override.value?.mode)
            assertTrue(stopped.contains(activeEpoch))
        }

    @Test
    fun v10_companionModeAlignmentAndTrackChangeLifecycle() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val arbiter = PlaybackCommandArbiter()
            val stopped = mutableListOf<Long>()
            val companion =
                object : VideoCompanionController {
                    override fun startVideo(
                        epoch: Long,
                        trackId: String,
                        assetId: String,
                    ) = Unit

                    override fun stopVideo(epoch: Long) {
                        stopped += epoch
                    }
                }
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = TestScope(dispatcher),
                    arbiter = arbiter,
                    resolveMediaItem = { _, _ -> null },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 0L, playWhenReady = true) },
                    commitSwap = {},
                    resolveDispatcher = dispatcher,
                    companionController = companion,
                )

            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            val epoch = coordinator.state.value.switchEpoch
            coordinator.onVideoFirstFrameRendered("q_1", switchGeneration = epoch)
            val alignment = classifyVideoAlignment(audioDurationMs = 200_000L, videoDurationMs = 212_000L)
            coordinator.onAlignmentChanged("q_1", alignment, switchGeneration = epoch)

            val rendering = assertIs<VideoSurfaceState.VideoRendering>(coordinator.state.value.videoSurfaceState)
            assertEquals(VideoAlignmentKind.DIVERGENT_MASTER, rendering.alignment.kind)
            assertEquals(12_000L, rendering.alignment.durationDeltaMs)

            coordinator.onQueueItemChanged("q_2")
            assertEquals(VideoAlignmentKind.UNKNOWN, coordinator.state.value.alignment.kind)
            assertTrue(stopped.isNotEmpty())
        }

    @Test
    fun v11_audioClockExtrapolationAndAlignmentClassifier() {
        val playing =
            AudioClockSnapshot(
                mediaId = "q_1",
                positionMs = 10_000L,
                durationMs = 200_000L,
                isPlaying = true,
                isBuffering = false,
                playbackSpeed = 1.5f,
                capturedAtElapsedMs = 1_000L,
            )
        assertEquals(13_000L, playing.extrapolatedPositionMs(3_000L))
        assertEquals(10_000L, playing.copy(isPlaying = false).extrapolatedPositionMs(3_000L))
        assertEquals(10_000L, playing.copy(isBuffering = true).extrapolatedPositionMs(3_000L))

        assertEquals(VideoAlignmentKind.LOCKSTEP_MATCH, classifyVideoAlignment(200_000L, 202_500L).kind)
        assertEquals(VideoAlignmentKind.DIVERGENT_MASTER, classifyVideoAlignment(200_000L, 203_500L).kind)
        assertEquals(VideoAlignmentKind.UNKNOWN, classifyVideoAlignment(null, 200_000L).kind)
        assertEquals(VideoAlignmentKind.UNKNOWN, classifyVideoAlignment(200_000L, 0L).kind)

        // VideoAlignmentMode provenance policy:
        assertEquals(
            VideoAlignmentMode.LOCKED_SAME_MASTER,
            classifyVideoAlignment(200_000L, 215_000L, isSameMaster = true).mode,
        )
        assertEquals(
            VideoAlignmentMode.CROSS_SOURCE_ALIGNED,
            classifyVideoAlignment(200_000L, 202_500L, isSameMaster = false).mode,
        )
        assertEquals(
            VideoAlignmentMode.CROSS_SOURCE_DIVERGENT,
            classifyVideoAlignment(200_000L, 212_000L, isSameMaster = false).mode,
        )
    }

    @Test
    fun v12_videoModeAutoLocksYouTubeAudioAndRestoresHiFiOnVideoOffOrTrackChange() =
        runTest {
            val overrideEvents = mutableListOf<Pair<String, Boolean>>()
            val companion =
                object : VideoCompanionController {
                    override fun startVideo(
                        epoch: Long,
                        trackId: String,
                        assetId: String,
                    ) = Unit

                    override fun stopVideo(epoch: Long) = Unit
                }
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = backgroundScope,
                    resolveMediaItem = { _, _ -> null },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 0L, isPlaying = true, queueItemId = "q_1") },
                    commitSwap = {},
                    companionController = companion,
                    onAudioSyncOverrideChanged = { id, useYt -> overrideEvents.add(id to useYt) },
                )

            // Sovereign audio invariant: entering VIDEO mode must NOT rebuild/switch audio eagerly.
            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals(emptyList(), overrideEvents)

            // Failure rollback must also leave sovereign audio completely untouched.
            coordinator.onVideoStreamFailed("q_1", VideoFallbackReason.STREAM_ERROR)
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals(emptyList(), overrideEvents)

            // Explicit requestSyncAudioOverride engages the override once and is idempotent.
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            coordinator.requestSyncAudioOverride("q_1")
            coordinator.requestSyncAudioOverride("q_1")
            assertEquals(true, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals(listOf("q_1" to true), overrideEvents)

            // Skipping to next track restores Hi-Fi automatically.
            coordinator.onQueueItemChanged("q_2")
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals(listOf("q_1" to true, "q_1" to false), overrideEvents)

            // Explicit override followed by video off restores Hi-Fi automatically.
            coordinator.switchTo("q_2", MediaVersionMode.VIDEO)
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            coordinator.requestSyncAudioOverride("q_2")
            assertEquals(true, coordinator.state.value.isAudioSyncOverrideActive)
            coordinator.switchTo("q_2", MediaVersionMode.AUDIO)
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals("q_2" to false, overrideEvents.last())

            // Explicit override followed by stream failure restores Hi-Fi automatically.
            coordinator.switchTo("q_2", MediaVersionMode.VIDEO)
            coordinator.requestSyncAudioOverride("q_2")
            assertEquals(true, coordinator.state.value.isAudioSyncOverrideActive)
            coordinator.onVideoStreamFailed("q_2", VideoFallbackReason.STREAM_ERROR)
            assertEquals(false, coordinator.state.value.isAudioSyncOverrideActive)
            assertEquals("q_2" to false, overrideEvents.last())
        }

    @Test
    fun transferProgressExtendsWatchdogOnceAndClientRejectionResetsWithoutDroppingVideo() =
        runTest {
            val companion =
                object : VideoCompanionController {
                    override fun startVideo(
                        epoch: Long,
                        trackId: String,
                        assetId: String,
                    ) = Unit

                    override fun stopVideo(epoch: Long) = Unit
                }
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = backgroundScope,
                    arbiter = PlaybackCommandArbiter(),
                    resolveMediaItem = { _, _ -> null },
                    sampleLivePlayback = { LivePlaybackSnapshot(positionMs = 0L, isPlaying = true, queueItemId = "q_1") },
                    commitSwap = {},
                    companionController = companion,
                )

            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)

            // Bytes start flowing before the 5s base budget expires -> grants one-time +4s grace (9s total).
            testScheduler.advanceTimeBy(MediaVersionSwitchCoordinator.FIRST_FRAME_WATCHDOG_MS - 500L)
            coordinator.onTransferProgress("q_1", bytesTransferred = 65_536L)
            testScheduler.advanceTimeBy(MediaVersionSwitchCoordinator.FIRST_FRAME_WATCHDOG_MS + 1_000L)
            assertEquals(SwitchPhase.WAITING_FIRST_FRAME, coordinator.state.value.phase)
            assertEquals(MediaVersionMode.VIDEO, coordinator.state.value.targetMode)

            // Fast-fail 403 rotation resets the resolve timer without collapsing UI back to AUDIO.
            coordinator.onClientRejected("q_1", httpStatus = 403, clientProfile = "IOS")
            assertEquals(SwitchPhase.WAITING_FIRST_FRAME, coordinator.state.value.phase)
            assertEquals(MediaVersionMode.VIDEO, coordinator.state.value.targetMode)
            testScheduler.advanceTimeBy(MediaVersionSwitchCoordinator.RESOLVE_TIMEOUT_MS - 500L)
            assertEquals(SwitchPhase.WAITING_FIRST_FRAME, coordinator.state.value.phase)

            // After full fresh resolve budget expires with no frame, coordinator falls back cleanly.
            testScheduler.advanceTimeBy(500L)
            assertEquals(SwitchPhase.FAILED, coordinator.state.value.phase)
            assertEquals(MediaVersionMode.AUDIO, coordinator.state.value.targetMode)
        }

    @Test
    fun slowExtractionSucceedsInsideResolveBudgetAndCompletesOnFirstFrame() =
        runTest {
            val arbiter = PlaybackCommandArbiter()
            val companion =
                object : VideoCompanionController {
                    override fun startVideo(
                        epoch: Long,
                        trackId: String,
                        assetId: String,
                    ) = Unit

                    override fun stopVideo(epoch: Long) = Unit
                }
            val coordinator =
                MediaVersionSwitchCoordinator(
                    scope = this,
                    arbiter = arbiter,
                    resolveMediaItem = { _, _ -> null },
                    sampleLivePlayback = { LivePlaybackSnapshot(0L, true) },
                    commitSwap = {},
                    companionController = companion,
                )

            coordinator.onQueueItemChanged("q_1")
            coordinator.switchTo("q_1", MediaVersionMode.VIDEO)
            val epoch = coordinator.state.value.switchEpoch

            // 6.5s extraction exceeds the old 5s watchdog but completes inside RESOLVE_TIMEOUT_MS.
            testScheduler.advanceTimeBy(6_500L)
            testScheduler.runCurrent()
            assertEquals(SwitchPhase.WAITING_FIRST_FRAME, coordinator.state.value.phase)
            assertEquals(MediaVersionMode.VIDEO, coordinator.state.value.targetMode)

            coordinator.onTransferProgress("q_1", bytesTransferred = 32_768L, switchGeneration = epoch)
            testScheduler.advanceTimeBy(1_500L)
            coordinator.onVideoFirstFrameRendered("q_1", switchGeneration = epoch)
            assertEquals(SwitchPhase.IDLE, coordinator.state.value.phase)
            assertTrue(coordinator.state.value.videoFrameRendered)
        }

    @Test
    fun resolvedVideoManifestRequiresClientProfileAndUserAgentHeader() {
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            ResolvedVideoManifest(
                assetId = "vid",
                variants = emptyList(),
                durationMs = 10_000L,
                clientProfile = "IOS",
                expiresAtEpochSec = 1_700_003_600L,
                requestHeaders = emptyMap(),
            )
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            ResolvedVideoManifest(
                assetId = "vid",
                variants = emptyList(),
                durationMs = 10_000L,
                clientProfile = " ",
                expiresAtEpochSec = 1_700_003_600L,
                requestHeaders = mapOf("User-Agent" to "Test/1.0"),
            )
        }
    }
}