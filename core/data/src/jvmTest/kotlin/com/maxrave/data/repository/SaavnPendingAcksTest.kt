package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnUpgradeBudgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SaavnPendingAcksTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun newJob(): Job = scope.launch { awaitCancellation() }

    @Test
    fun registerTakeContainsRoundTrip() {
        val acks = SaavnPendingAcks()
        assertFalse(acks.contains("video-a"))

        val jobA = newJob()
        val jobB = newJob()
        try {
            acks.register("video-a", jobA)
            acks.register("video-b", jobB)
            assertTrue(acks.contains("video-a"))
            assertTrue(acks.contains("video-b"))

            // Exactly one taker wins: the timeout job and settleSaavnUpgrade race
            // for the same entry, and the loser must see nothing to cancel.
            assertSame(jobA, acks.take("video-a"))
            assertNull(acks.take("video-a"))
            assertFalse(acks.contains("video-a"))
            assertTrue(acks.contains("video-b"))
        } finally {
            jobA.cancel()
            jobB.cancel()
        }
    }

    @Test
    fun takeOfUnknownIdIsNoOp() {
        val acks = SaavnPendingAcks()
        assertNull(acks.take("never-registered"))
        assertFalse(acks.contains("never-registered"))
    }

    @Test
    fun graceWindowIsShorterThanDetachedCap() {
        // #575 first-past-the-post: the caller-visible grace (#575) must stay well
        // inside the detached settlement cap, or playback would block again.
        assertTrue(SaavnUpgradeBudgets.GRACE_MS in 1 until SaavnUpgradeBudgets.FULL_MS)
    }
}