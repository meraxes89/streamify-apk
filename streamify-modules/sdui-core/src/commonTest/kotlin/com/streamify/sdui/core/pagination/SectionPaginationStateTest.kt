/**
 * Tests for [SectionPaginationState]: page loads and exhaustion (source-exhausted and
 * maxPages), single-flight fling protection under 50 concurrent callers, generation-guarded
 * filter changes (superseded loads, resetTo re-seeding), failure backoff with its 500ms base /
 * 8000ms cap / attempt reset, prefetch boundary math and generation monotonicity.
 */
package com.streamify.sdui.core.pagination

import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeNetworkException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SectionPaginationStateTest {

    private fun spec(
        maxPages: Int = 10,
        initialPageCount: Int = 1,
        prefetchDistance: Int = 4,
    ): SduiPaginationSpec = SduiPaginationSpec(
        sourceKey = "tracks",
        pageSize = 2,
        maxPages = maxPages,
        initialPageCount = initialPageCount,
        prefetchDistance = prefetchDistance,
    )

    // ------------------------------------------------------------- happy path & exhaustion

    @Test
    fun `loadNext fetches page 1, appends items and returns to Idle`() = runTest {
        val clock = FakeClock()
        val fetchedPages = mutableListOf<Int>()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { page, generation ->
            fetchedPages.add(page)
            assertEquals(0L, generation, "a fresh actor fetches under generation 0")
            SduiPageResult(listOf("a$page", "b$page"), hasMore = true)
        }

        val outcome = state.loadNext()

        assertEquals(SduiPaginationOutcome.Loaded(listOf("a1", "b1"), 1), outcome)
        assertEquals(listOf(1), fetchedPages)
        assertEquals(SduiPaginationStatus.Idle, state.status)
        assertEquals(1, state.loadedPages)
        assertEquals(2, state.itemCount)
        assertTrue(state.canRetryNow())
    }

    @Test
    fun `loadNext continues to page 2 and accumulates the item count`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { page, _ ->
            SduiPageResult(listOf("x$page"), hasMore = true)
        }

        state.loadNext()
        val second = state.loadNext()

        assertEquals(SduiPaginationOutcome.Loaded(listOf("x2"), 2), second)
        assertEquals(2, state.loadedPages)
        assertEquals(2, state.itemCount)
        assertEquals(SduiPaginationStatus.Idle, state.status)
    }

    @Test
    fun `a source reporting hasMore false exhausts the actor`() = runTest {
        val clock = FakeClock()
        var fetchCalls = 0
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            fetchCalls++
            SduiPageResult(listOf("only"), hasMore = false)
        }

        assertEquals(SduiPaginationOutcome.Loaded(listOf("only"), 1), state.loadNext())
        assertEquals(SduiPaginationStatus.Exhausted, state.status)
        assertEquals(SduiPaginationOutcome.NoOp, state.loadNext(), "loads on an exhausted actor are NoOps")
        assertEquals(1, fetchCalls, "no further fetch happens after exhaustion")
        assertFalse(state.canRetryNow())
    }

    @Test
    fun `reaching spec maxPages exhausts the actor even when the source has more`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(maxPages = 2), clock) { page, _ ->
            SduiPageResult(listOf("p$page"), hasMore = true)
        }

        assertEquals(SduiPaginationOutcome.Loaded(listOf("p1"), 1), state.loadNext())
        assertEquals(SduiPaginationStatus.Idle, state.status)
        assertEquals(SduiPaginationOutcome.Loaded(listOf("p2"), 2), state.loadNext())
        assertEquals(SduiPaginationStatus.Exhausted, state.status, "loadedPages reached maxPages")
        assertEquals(2, state.loadedPages)
        assertEquals(SduiPaginationOutcome.NoOp, state.loadNext())
    }

    // ------------------------------------------------------------- single-flight (fling race)

    @Test
    fun `50 concurrent loadNext calls trigger exactly one fetch`() = runTest {
        val clock = FakeClock()
        val gate = CompletableDeferred<SduiPageResult<String>>()
        var fetchCalls = 0
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            fetchCalls++
            gate.await()
        }

        val calls = List(50) { async { state.loadNext() } }
        advanceUntilIdle() // one caller suspends inside the fetcher; the other 49 see Loading

        assertEquals(1, fetchCalls, "the suspending fetcher is invoked exactly once")
        assertEquals(SduiPaginationStatus.Loading(1), state.status)
        assertFalse(state.canRetryNow(), "a load in flight is not retryable")

        gate.complete(SduiPageResult(listOf("late"), hasMore = false))
        advanceUntilIdle()

        val outcomes = calls.map { it.await() }
        assertEquals(1, outcomes.count { it is SduiPaginationOutcome.Loaded }, "exactly one caller wins the flight")
        assertEquals(49, outcomes.count { it == SduiPaginationOutcome.DuplicateInFlight }, "the fling duplicates are rejected")
        assertEquals(SduiPaginationStatus.Exhausted, state.status)
    }

    // ------------------------------------------------------------- generation guard

    @Test
    fun `a generation bump mid-flight supersedes the result and appends nothing`() = runTest {
        val clock = FakeClock()
        val gate = CompletableDeferred<SduiPageResult<String>>()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ -> gate.await() }
        val flight = async { state.loadNext() }
        advanceUntilIdle()

        val newGeneration = state.onGenerationBumped()

        assertEquals(1L, newGeneration)
        assertEquals(0, state.loadedPages, "the bump resets the page bookkeeping")
        assertEquals(0, state.itemCount)
        assertEquals(SduiPaginationStatus.Idle, state.status, "the bumper's reset owns the status")

        gate.complete(SduiPageResult(listOf("stale"), hasMore = true))
        advanceUntilIdle()

        assertEquals(SduiPaginationOutcome.Superseded, flight.await(), "the stale page is discarded")
        assertEquals(0, state.itemCount, "superseded items are never appended")
        assertEquals(0, state.loadedPages)
    }

    @Test
    fun `after a generation bump resetTo re-seeds the actor and numbering continues`() = runTest {
        val clock = FakeClock()
        val seen = mutableListOf<Pair<Int, Long>>()
        val state = SectionPaginationState<String>("tracks", spec(initialPageCount = 2), clock) { page, generation ->
            seen.add(page to generation)
            SduiPageResult(listOf("g$generation-p$page"), hasMore = false)
        }

        state.onGenerationBumped()
        state.resetTo(initialItems = listOf("seed-1", "seed-2", "seed-3"), hasMore = true)

        assertEquals(3, state.itemCount)
        assertEquals(2, state.loadedPages, "resetTo assumes the seeds cover initialPageCount pages")
        assertEquals(SduiPaginationStatus.Idle, state.status)

        assertEquals(SduiPaginationOutcome.Loaded(listOf("g1-p3"), 3), state.loadNext())
        assertEquals(listOf(3 to 1L), seen, "the next load is page initialPageCount+1 under the new generation")
    }

    @Test
    fun `resetTo honors hasMore and the page budget`() = runTest {
        val clock = FakeClock()
        val exhausted = SectionPaginationState<String>("tracks", spec(initialPageCount = 2), clock) { _, _ ->
            SduiPageResult(emptyList(), hasMore = true)
        }
        exhausted.resetTo(listOf("a"), hasMore = false)
        assertEquals(SduiPaginationStatus.Exhausted, exhausted.status, "hasMore false exhausts immediately")

        val budgetedOut = SectionPaginationState<String>("tracks", spec(maxPages = 2, initialPageCount = 2), clock) { _, _ ->
            SduiPageResult(emptyList(), hasMore = true)
        }
        budgetedOut.resetTo(listOf("a"), hasMore = true)
        assertEquals(SduiPaginationStatus.Exhausted, budgetedOut.status, "initialPageCount at maxPages exhausts")
    }

    @Test
    fun `generations increase monotonically`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            SduiPageResult(emptyList(), hasMore = false)
        }
        assertEquals(0L, state.generation)
        assertEquals(1L, state.onGenerationBumped())
        assertEquals(2L, state.onGenerationBumped())
        assertEquals(2L, state.generation)
    }

    // ------------------------------------------------------------- failure & backoff

    @Test
    fun `a throwing fetcher records Failed with 500ms backoff on attempt 1`() = runTest {
        val clock = FakeClock()
        val boom = FakeNetworkException("network down")
        var fail = true
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            if (fail) throw boom else SduiPageResult(listOf("ok"), hasMore = true)
        }

        val outcome = state.loadNext() as? SduiPaginationOutcome.Failure

        assertNotNull(outcome, "the fetch error surfaces as a Failure outcome")
        assertEquals(boom, outcome.error)
        val failed = state.status as SduiPaginationStatus.Failed
        assertEquals(1, failed.page)
        assertEquals(1, failed.attempt)
        assertEquals(clock.now + 500, failed.nextRetryAtMs, "attempt 1 backs off min(500 * 2^0, 8000) ms")
    }

    @Test
    fun `an immediate retry during backoff returns RetryBackoff`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            throw FakeNetworkException("still down")
        }

        assertTrue(state.loadNext() is SduiPaginationOutcome.Failure)
        assertFalse(state.canRetryNow(), "the backoff window is not over yet")
        assertEquals(SduiPaginationOutcome.RetryBackoff, state.loadNext())
    }

    @Test
    fun `a retry after the backoff window succeeds and resets the attempt counter`() = runTest {
        val clock = FakeClock()
        var fail = true
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            if (fail) throw FakeNetworkException("flaky") else SduiPageResult(listOf("recovered"), hasMore = true)
        }

        assertTrue(state.loadNext() is SduiPaginationOutcome.Failure)
        clock.advance(500)
        assertTrue(state.canRetryNow())
        fail = false
        assertEquals(SduiPaginationOutcome.Loaded(listOf("recovered"), 1), state.loadNext())
        assertEquals(SduiPaginationStatus.Idle, state.status)

        // the successful retry cleared the failure bookkeeping: the next failure is attempt 1 again
        fail = true
        assertTrue(state.loadNext() is SduiPaginationOutcome.Failure)
        assertEquals(1, (state.status as SduiPaginationStatus.Failed).attempt, "a fresh failure restarts at attempt 1")
    }

    @Test
    fun `backoff doubles per consecutive failure up to the 8000ms cap`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(), clock) { _, _ ->
            throw FakeNetworkException("persistently down")
        }
        val delays = mutableListOf<Long>()
        val attempts = mutableListOf<Int>()
        repeat(6) {
            assertTrue(state.loadNext() is SduiPaginationOutcome.Failure)
            val failed = state.status as SduiPaginationStatus.Failed
            delays.add(failed.nextRetryAtMs - clock.now)
            attempts.add(failed.attempt)
            clock.advance(failed.nextRetryAtMs - clock.now) // move exactly onto the retry boundary
        }
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 8_000L), delays, "min(500 * 2^(attempt-1), 8000)")
        assertEquals(listOf(1, 2, 3, 4, 5, 6), attempts)
    }

    // ------------------------------------------------------------- prefetch math

    @Test
    fun `shouldPrefetch fires exactly at the prefetch distance`() = runTest {
        val clock = FakeClock()
        val state = SectionPaginationState<String>("tracks", spec(prefetchDistance = 4), clock) { _, _ ->
            SduiPageResult(emptyList(), hasMore = true)
        }
        assertTrue(state.shouldPrefetch(lastVisibleIndex = 96, totalItems = 100), "remaining == distance -> prefetch")
        assertFalse(state.shouldPrefetch(lastVisibleIndex = 95, totalItems = 100), "remaining > distance -> wait")
        assertTrue(state.shouldPrefetch(lastVisibleIndex = 100, totalItems = 100), "scrolled to the end -> prefetch")
        assertFalse(state.shouldPrefetch(lastVisibleIndex = -1, totalItems = 0), "empty list must not prefetch")
    }
}
