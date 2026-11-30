package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HomeBrainConcurrencyTest {

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var dispatchCount: Int = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount++
            delegate.dispatch(context, block)
        }
    }

    @Test
    fun refreshDispatchesWorkOntoInjectedComputeDispatcher() = runTest {
        val computeDispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = computeDispatcher,
        )
        harness.library.favoritesList = listOf(
            testCandidate("fav_1", artistId = "art_1", origin = OriginTag.FAVORITES),
        )

        harness.brain.refresh()

        assertTrue(computeDispatcher.dispatchCount > 0, "refresh() must dispatch onto computeDispatcher instead of running on caller dispatcher")
        assertEquals(FeedPhase.HYDRATED, harness.brain.feed.value.phase)
    }

    @Test
    fun cancelledLocalRefreshDoesNotSwallowCancellationOrPublishSnapshot() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.library.favoritesList = listOf(
            testCandidate("fav_1", artistId = "art_1", origin = OriginTag.FAVORITES),
        )
        harness.catalog.loggedIn = false
        val originalCatalog = harness.catalog
        val suspendingBrain = com.streamify.brain.engine.DefaultHomeBrain(
            signalLog = harness.signalLog,
            library = harness.library,
            catalog = object : com.streamify.brain.spi.CatalogPort by originalCatalog {
                override suspend fun isYouTubeLoggedIn(): Boolean {
                    started.complete(Unit)
                    gate.await()
                    return true
                }
            },
            exposureStore = harness.exposureStore,
            candidateCache = harness.candidateCache,
            tasteStore = harness.tasteStore,
            clock = harness.clock,
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = launch {
            suspendingBrain.refresh()
        }
        started.await()
        job.cancel(CancellationException("user navigated away"))
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(HomeFeedSnapshot.Empty.phase, suspendingBrain.feed.value.phase)
        assertTrue(suspendingBrain.feed.value.shelves.isEmpty(), "Cancelled Phase 0 refresh must never publish shelves")
    }

    @Test
    fun cancelledRemoteRefreshStopsBeforePublishingHydratedSnapshot() = runTest {
        val remoteStarted = CompletableDeferred<Unit>()
        val remoteGate = CompletableDeferred<Unit>()
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.library.favoritesList = listOf(
            testCandidate("fav_1", artistId = "art_1", origin = OriginTag.FAVORITES),
        )
        harness.catalog.regionalChartsProvider = { region, _ ->
            remoteStarted.complete(Unit)
            remoteGate.await()
            ProviderOutcome.Ok(
                ChartSummary(
                    regionCode = region,
                    tracks = listOf(testCandidate("chart_1", artistId = "c_art", pool = SlotPool.FRESHNESS, origin = OriginTag.REGIONAL_CHART)),
                ),
            )
        }

        val job = launch {
            harness.brain.refresh()
        }
        remoteStarted.await()
        assertEquals(FeedPhase.LOCAL_READY, harness.brain.feed.value.phase)

        job.cancel(CancellationException("superseded refresh"))
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(FeedPhase.LOCAL_READY, harness.brain.feed.value.phase, "Cancelled Phase 1 must not publish HYDRATED snapshot")
    }

    @Test
    fun nullCandidateCacheOnColdStartIsNotRecordedAsTimedOutProvider() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.candidateCache.stored = null
        harness.library.favoritesList = listOf(
            testCandidate("fav_1", artistId = "art_1", origin = OriginTag.FAVORITES),
        )

        harness.brain.refresh(forceRemote = false)

        val feed = harness.brain.feed.value
        assertFalse(
            "candidateCache.read" in feed.degradedProviders,
            "A cache miss (null) must be treated as Ok(null), not TimedOut",
        )
    }

    @Test
    fun boundedEventQueueAndCloseHandleBurstsAndIgnorePostCloseEvents() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )

        // Emit more events than the bounded channel capacity (256) before refreshing.
        repeat(320) { idx ->
            harness.brain.onEvent(
                HomeEvent.TrackLiked(
                    trackKey = TrackKey("trk_$idx"),
                    artistIds = listOf(ArtistId("art_$idx")),
                    isLiked = true,
                ),
            )
        }
        harness.brain.refresh()

        val cursorBeforeClose = harness.signalLog.latestCursor()
        assertTrue(cursorBeforeClose > 0L)

        harness.brain.close()
        harness.brain.close() // Idempotent
        harness.brain.onEvent(
            HomeEvent.TrackLiked(
                trackKey = TrackKey("after_close"),
                artistIds = listOf(ArtistId("art_after")),
                isLiked = true,
            ),
        )
        advanceUntilIdle()

        assertEquals(cursorBeforeClose, harness.signalLog.latestCursor(), "Events sent after close() must be ignored")
    }

    @Test
    fun impressionEventsFilterBelowHalfVisibilityAndRecordVisibleImpressions() = runTest {
        val eagerDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        val harness = BrainTestHarness(
            scope = kotlinx.coroutines.CoroutineScope(eagerDispatcher),
            computeDispatcher = eagerDispatcher,
        )
        harness.brain.onEvent(
            HomeEvent.TrackImpression(
                trackKey = TrackKey("hidden_imp"),
                artistIds = listOf(ArtistId("a_1")),
                shelfId = "quick_picks",
                slotIndex = 0,
                visibleFraction = 0.25f,
            ),
        )
        harness.brain.onEvent(
            HomeEvent.TrackImpression(
                trackKey = TrackKey("visible_imp"),
                artistIds = listOf(ArtistId("a_1")),
                shelfId = "quick_picks",
                slotIndex = 1,
                visibleFraction = 0.75f,
            ),
        )
        advanceUntilIdle()
        val recorded = harness.exposureStore.readRecent(0L)
        assertEquals(listOf(TrackKey("visible_imp")), recorded.map { it.trackKey })
    }

    @Test
    fun refreshAndApplyStagedRefreshDoNotPublishAfterClose() = runTest {
        val remoteGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.library.favoritesList = listOf(testCandidate("local_1", origin = OriginTag.FAVORITES))
        harness.catalog.newReleasesProvider = { _, _, _ ->
            remoteGate.await()
            com.streamify.brain.api.ProviderOutcome.Ok(
                listOf(testCandidate("remote_1", origin = OriginTag.NEW_RELEASE)),
            )
        }

        val refreshJob = launch {
            harness.brain.refresh()
        }
        // Let Phase 0 publish LOCAL_READY and suspend inside remote harvest.
        testScheduler.advanceUntilIdle()
        val revisionAfterLocal = harness.brain.feed.value.revision
        assertTrue(revisionAfterLocal > 0L)

        // Close while refresh is still in-flight, then unblock the remote provider.
        harness.brain.close()
        remoteGate.complete(Unit)
        refreshJob.join()

        assertEquals(
            revisionAfterLocal,
            harness.brain.feed.value.revision,
            "In-flight refresh must not publish HYDRATED snapshot after close()",
        )

        // Subsequent refresh() and applyStagedRefresh() after close() must be no-ops.
        harness.brain.refresh(forceRemote = true)
        harness.brain.applyStagedRefresh()
        assertEquals(revisionAfterLocal, harness.brain.feed.value.revision)
    }

    @Test
    fun overflowBeyond256PendingEventsCancelsEvictedJobsSoNoneLeakPastRefresh() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )

        repeat(320) { idx ->
            harness.brain.onEvent(
                HomeEvent.TrackLiked(
                    trackKey = TrackKey("ov_$idx"),
                    artistIds = listOf(ArtistId("ov_art_$idx")),
                    isLiked = true,
                ),
            )
        }
        harness.brain.refresh()

        val cursorImmediatelyAfterRefresh = harness.signalLog.latestCursor()
        // Advance scheduler; no evicted/untracked event jobs may still be running and appending.
        advanceUntilIdle()
        assertEquals(
            cursorImmediatelyAfterRefresh,
            harness.signalLog.latestCursor(),
            "Evicted event jobs must be cancelled instead of mutating signalLog after refresh()",
        )
    }
}
