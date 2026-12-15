package com.streamify.playback.session.queue

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class QueueOrchestratorTest {
    private fun tracks(vararg ids: String) = ids.map { QueueEntry(it) }

    @Test
    fun setQueueInitializesOrderIndexAndEpoch() {
        val q = QueueOrchestrator()
        assertEquals(QueueOrchestrator.State(), q.state.value)
        q.setQueue(tracks("a", "b", "c"), startIndex = 1)
        val st = q.state.value
        assertEquals(listOf("a", "b", "c"), st.tracks.map { it.mediaId })
        assertEquals(1, st.currentIndex)
        assertEquals(1L, st.epoch.value) // INITIAL (0) bumped once by this first real mutation
    }

    @Test
    fun setQueueRejectsEmptyAndOutOfRange() {
        val q = QueueOrchestrator()
        assertFailsWithMessage("non-empty") { q.setQueue(emptyList()) }
        assertFailsWithMessage("out of bounds") { q.setQueue(tracks("a"), startIndex = 5) }
        // No mutation happened on failures.
        assertEquals(emptyList(), q.state.value.tracks)
    }

    @Test
    fun nextIndexAdvancesAndWrapsUnderRepeatAll() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c"))
        assertEquals(1, q.nextIndex(0))
        assertEquals(2, q.nextIndex(1))
        assertNull(q.nextIndex(2)) // Repeat OFF at the end → queue ends
        q.setRepeatMode(RepeatMode.ALL)
        assertEquals(0, q.nextIndex(2))
    }

    @Test
    fun repeatOnePinsNextAndPreviousToCurrent() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b"))
        q.setRepeatMode(RepeatMode.ONE)
        assertEquals(1, q.nextIndex(1))
        assertEquals(1, q.previousIndex(1))
    }

    @Test
    fun previousIndexRestartsHeadTrackUnderRepeatOff() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b"))
        assertEquals(0, q.previousIndex(0)) // Media3 restart semantics: stays on the head
        assertEquals(0, q.previousIndex(1))
    }

    @Test
    fun shuffleKeepsAnchorFirstAndCoversAllIndices() {
        val q = QueueOrchestrator(random = Random(42))
        q.setQueue(tracks("a", "b", "c", "d", "e"), startIndex = 3)
        q.setShuffle(true, anchorIndex = 3)
        val st = q.state.value
        assertTrue(st.shuffleEnabled)
        assertEquals(5, st.shuffleOrder.size)
        assertEquals(3, st.shuffleOrder.first()) // anchor (current track) leads the view
        assertEquals((0..4).toSet(), st.shuffleOrder.toSet()) // a permutation, not a subset
    }

    @Test
    fun shuffleViewTranslatesBothDirections() {
        val q = QueueOrchestrator(random = Random(7))
        q.setQueue(tracks("a", "b", "c", "d"))
        q.setShuffle(true)
        val order = q.state.value.shuffleOrder
        assertEquals(order, (0..3).map { q.logicalIndexOfShuffled(it) })
        (0..3).forEach { logical ->
            assertEquals(logical, q.logicalIndexOfShuffled(q.shuffledIndexOfLogical(logical)))
        }
    }

    @Test
    fun nextFollowsShuffleOrderAndWrapsUnderRepeatAll() {
        val q = QueueOrchestrator(random = Random(3))
        q.setQueue(tracks("a", "b", "c", "d"))
        q.setShuffle(true)
        val order = q.state.value.shuffleOrder
        q.setRepeatMode(RepeatMode.ALL)
        var cur = order[0]
        repeat(order.size) { cur = q.nextIndex(cur)!! }
        // Walking `size` steps from view[0] lands back on view[0] having visited each once.
        assertEquals(order[0], cur)
    }

    @Test
    fun nextUnderShuffleReachesEveryTrackOnce() {
        val q = QueueOrchestrator(random = Random(31))
        q.setQueue(tracks("a", "b", "c", "d", "e"))
        q.setShuffle(true)
        val order = q.state.value.shuffleOrder
        var cur = order[0]
        val seen = mutableListOf(cur)
        repeat(order.size - 1) {
            cur = q.nextIndex(cur)!!
            seen += cur
        }
        assertEquals(order, seen) // next() walks the shuffled view in order
        assertNull(q.nextIndex(cur)) // Repeat OFF: ends after the last view entry
    }

    @Test
    fun skipToTakesShuffledViewIndex() {
        val q = QueueOrchestrator(random = Random(9))
        q.setQueue(tracks("a", "b", "c", "d"))
        q.setShuffle(true)
        val order = q.state.value.shuffleOrder
        q.skipTo(2) // queue row 2 in the shuffled view
        assertEquals(order[2], q.state.value.currentIndex)
    }

    @Test
    fun skipToIgnoresOutOfRangeIndices() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b"), startIndex = 1)
        val before = q.state.value
        q.skipTo(9)
        assertEquals(before, q.state.value) // epoch untouched → no mutation happened
    }

    @Test
    fun moveInViewReordersPlainQueueAndFixesCurrentIndex() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c", "d"), startIndex = 2) // playing "c"
        assertTrue(q.moveInView(0, 3)) // move "a" after "d"
        assertEquals(listOf("b", "c", "d", "a"), q.state.value.tracks.map { it.mediaId })
        assertEquals(1, q.state.value.currentIndex) // "c" shifted up one slot
    }

    @Test
    fun moveInViewReordersShuffleOrderOnly() {
        val q = QueueOrchestrator(random = Random(11))
        q.setQueue(tracks("a", "b", "c", "d"))
        q.setShuffle(true)
        val before = q.state.value.tracks
        val orderBefore = q.state.value.shuffleOrder
        assertTrue(q.moveInView(0, 3))
        assertEquals(before, q.state.value.tracks) // underlying list untouched under shuffle
        assertEquals(
            orderBefore.toMutableList().apply { add(3, removeAt(0)) },
            q.state.value.shuffleOrder,
        )
    }

    @Test
    fun moveInViewRejectsOutOfRange() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b"))
        assertFalse(q.moveInView(-1, 0))
        assertFalse(q.moveInView(0, 5))
        assertFalse(q.moveInView(1, 1))
    }

    @Test
    fun removeAtViewUnderShuffleAdjustsOrderAndIndex() {
        val q = QueueOrchestrator(random = Random(5))
        q.setQueue(tracks("a", "b", "c", "d", "e"))
        q.setShuffle(true)
        val st0 = q.state.value
        // Remove the first shuffled row; its logical track must disappear from everywhere.
        val removedLogical = st0.shuffleOrder[0]
        val removed = q.removeAtView(0)
        assertEquals(st0.tracks[removedLogical].mediaId, removed?.mediaId)
        val st = q.state.value
        assertEquals(4, st.tracks.size)
        assertEquals(4, st.shuffleOrder.size)
        assertEquals((0..3).toSet(), st.shuffleOrder.toSet()) // indices re-based after removal
    }

    @Test
    fun removeAtViewBeforeCurrentShiftsIndexDown() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c"), startIndex = 2) // playing "c"
        val removed = q.removeAtView(0) // remove "a"
        assertEquals("a", removed?.mediaId)
        assertEquals(listOf("b", "c"), q.state.value.tracks.map { it.mediaId })
        assertEquals(1, q.state.value.currentIndex)
    }

    @Test
    fun removeAtViewReturnsNullOutOfRange() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a"))
        assertNull(q.removeAtView(5))
    }

    @Test
    fun onTracksAddedExtendsQueueAndShuffleOrder() {
        val q = QueueOrchestrator(random = Random(1))
        q.setQueue(tracks("a", "b"))
        q.setShuffle(true)
        q.onTracksAdded(tracks("c", "d"))
        val st = q.state.value
        assertEquals(listOf("a", "b", "c", "d"), st.tracks.map { it.mediaId })
        assertEquals(4, st.shuffleOrder.size)
        assertTrue(st.shuffleOrder.containsAll(listOf(2, 3)))
        // The two original view entries keep their positions; appended ones trail.
        assertEquals(st.shuffleOrder.subList(0, 2), q.state.value.shuffleOrder.subList(0, 2))
    }

    @Test
    fun onTracksAddedWithShuffleOffKeepsOrderEmpty() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b"))
        q.onTracksAdded(tracks("c"))
        val st = q.state.value
        assertEquals(listOf("a", "b", "c"), st.tracks.map { it.mediaId })
        assertTrue(st.shuffleOrder.isEmpty())
    }

    @Test
    fun onTimelineShuffledRebuildsPositionalPermutation() {
        val q = QueueOrchestrator(random = Random(23))
        q.setQueue(tracks("a", "b", "c", "d"))
        q.onTimelineShuffled(listOf("d", "a", "c", "b"))
        val st = q.state.value
        assertTrue(st.shuffleEnabled)
        assertEquals(listOf(3, 0, 2, 1), st.shuffleOrder)
    }

    @Test
    fun onTimelineShuffledHandlesDuplicateIdsPositionally() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "a", "b"))
        q.onTimelineShuffled(listOf("a", "b", "a"))
        // Positional matching per id: the first "a" row consumes the first logical "a".
        assertEquals(listOf(0, 2, 1), q.state.value.shuffleOrder)
    }

    @Test
    fun onTimelineShuffledNoOpsOnSizeMismatch() {
        val q = QueueOrchestrator(random = Random(6))
        q.setQueue(tracks("a", "b", "c"))
        q.setShuffle(true)
        val before = q.state.value
        q.onTimelineShuffled(listOf("a", "b")) // stale event from a mid-mutation queue
        assertEquals(before, q.state.value)
    }

    @Test
    fun continuationTriggersOnlyNearQueueEnd() {
        // Shipped gate: load more when list.size - currentIndex <= 3, i.e. remaining <= 2.
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c", "d", "e", "f")) // 5 remain after "a"
        assertFalse(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 0))
        assertFalse(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 2)) // 3 remain
        assertTrue(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 3)) // 2 remain
        assertTrue(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 5)) // 0 remain
        assertFalse(q.shouldTriggerContinuation(queueSize = 6, currentIndex = -1))
        assertFalse(q.shouldTriggerContinuation(queueSize = 0, currentIndex = 0))
    }

    @Test
    fun continuationThresholdIsConfigurable() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c", "d", "e", "f"))
        assertFalse(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 3, threshold = 1))
        assertTrue(q.shouldTriggerContinuation(queueSize = 6, currentIndex = 5, threshold = 1))
    }

    @Test
    fun currentAndNextPublishesTargets() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c"), startIndex = 1)
        val sel = q.currentAndNext()
        assertEquals("b", sel.current?.mediaId)
        assertEquals("c", sel.next?.mediaId)
        q.setRepeatMode(RepeatMode.ALL)
        q.skipTo(2)
        assertEquals("a", q.currentAndNext().next?.mediaId) // wraps on ALL
    }

    @Test
    fun epochBumpsOnEveryRealMutation() {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a", "b", "c"))
        val e1 = q.state.value.epoch
        q.setRepeatMode(RepeatMode.ALL)
        assertEquals(e1.next(), q.state.value.epoch)
        q.onTracksAdded(tracks("d"))
        assertEquals(e1.next().next(), q.state.value.epoch)
    }

    @Test
    fun runTestIsAvailableForFutureSuspendingCases() = runTest {
        val q = QueueOrchestrator()
        q.setQueue(tracks("a"))
        assertEquals("a", q.currentAndNext().current?.mediaId)
    }
}

/** assertFailsWith needs the exact message; this helper keeps the assertion readable. */
private fun assertFailsWithMessage(needle: String, block: () -> Unit) {
    val e = runCatching(block).exceptionOrNull()
    assertTrue(e is IllegalArgumentException, "expected IllegalArgumentException, got $e")
    assertTrue(e?.message?.contains(needle) == true, "message '$e' should contain '$needle'")
}
