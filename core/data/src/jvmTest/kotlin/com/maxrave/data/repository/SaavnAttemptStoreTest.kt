package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnAttemptOutcome
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SaavnAttemptStoreTest {

    @Test
    fun recordAndGetRoundTripLatestOutcome() =
        runBlocking {
            val store = InMemorySaavnAttemptStore()
            assertNull(store.get("video-a"))

            store.record(SaavnAttemptRecord("video-a", 100L, SaavnAttemptOutcome.NO_MATCH))
            assertEquals(
                SaavnAttemptRecord("video-a", 100L, SaavnAttemptOutcome.NO_MATCH),
                store.get("video-a"),
            )

            store.record(SaavnAttemptRecord("video-a", 200L, SaavnAttemptOutcome.SAAVN_WON))
            assertEquals(SaavnAttemptOutcome.SAAVN_WON, store.get("video-a")?.outcome)
            assertNull(store.get("video-b"))
        }

    @Test
    fun circuitOpensAfterThreeConsecutiveTransientFailures() =
        runBlocking {
            val store = InMemorySaavnAttemptStore()
            val t0 = 1_000L

            store.record(SaavnAttemptRecord("a", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))
            store.record(SaavnAttemptRecord("b", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))
            assertFalse(store.isCircuitOpen(t0))

            store.record(SaavnAttemptRecord("c", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))
            assertTrue(store.isCircuitOpen(t0))
            assertTrue(store.isCircuitOpen(t0 + JioSaavnUpgradePolicy.CIRCUIT_OPEN_MS - 1))
            assertFalse(store.isCircuitOpen(t0 + JioSaavnUpgradePolicy.CIRCUIT_OPEN_MS))
        }

    @Test
    fun settledNonTransientOutcomeResetsCircuitCount() =
        runBlocking {
            val store = InMemorySaavnAttemptStore()
            val t0 = 1_000L

            repeat(2) { index ->
                store.record(SaavnAttemptRecord("t$index", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))
            }
            store.record(SaavnAttemptRecord("ok", t0, SaavnAttemptOutcome.NO_MATCH))
            store.record(SaavnAttemptRecord("t3", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))
            store.record(SaavnAttemptRecord("t4", t0, SaavnAttemptOutcome.TRANSIENT_ERROR))

            // Only two consecutive transient failures since the reset: still closed.
            assertFalse(store.isCircuitOpen(t0))
        }
}
