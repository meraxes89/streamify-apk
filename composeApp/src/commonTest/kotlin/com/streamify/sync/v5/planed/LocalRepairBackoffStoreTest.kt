package com.streamify.sync.v5.planed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * YouTube-metadata repair backoff suite (#622): per-track cooldowns climb
 * 1h -> 24h -> 7d; the global 429 circuit breaker overrides eligibility for
 * every track and decays after its cooldown; success clears a track's entry;
 * and the store bounds itself with LRU eviction at [LocalRepairBackoffStore.MAX_ENTRIES].
 * All times are injected `nowMs` values — zero wall clock.
 */
class LocalRepairBackoffStoreTest {

    @Test
    fun failureTiersEscalateOneHourOneDaySevenDays() {
        val store = LocalRepairBackoffStore()
        val t0 = 100_000L

        store.recordFailure("track-1", t0)
        assertEquals(t0 + LocalRepairBackoffStore.ONE_HOUR_MS, store.getEntry("track-1")?.nextEligibleEpochMs)
        assertEquals(1, store.getEntry("track-1")?.attempts)

        store.recordFailure("track-1", t0)
        assertEquals(t0 + LocalRepairBackoffStore.ONE_DAY_MS, store.getEntry("track-1")?.nextEligibleEpochMs)
        assertEquals(2, store.getEntry("track-1")?.attempts)

        store.recordFailure("track-1", t0)
        store.recordFailure("track-1", t0)
        assertEquals(t0 + LocalRepairBackoffStore.SEVEN_DAYS_MS, store.getEntry("track-1")?.nextEligibleEpochMs)
        assertEquals(4, store.getEntry("track-1")?.attempts)
    }

    @Test
    fun eligibilityFollowsTheCooldownThenReopens() {
        val store = LocalRepairBackoffStore()
        val t0 = 1_000_000L

        store.recordFailure("track-1", t0)
        assertFalse(store.isEligible("track-1", t0 + LocalRepairBackoffStore.ONE_HOUR_MS - 1))
        assertTrue(store.isEligible("track-1", t0 + LocalRepairBackoffStore.ONE_HOUR_MS))

        // Untouched tracks are always eligible while the circuit is closed.
        assertTrue(store.isEligible("never-failed", t0))
    }

    @Test
    fun recordSuccessResetsTheTrack() {
        val store = LocalRepairBackoffStore()
        store.recordFailure("track-1", 0L)
        store.recordSuccess("track-1")
        assertNull(store.getEntry("track-1"))
        assertTrue(store.isEligible("track-1", 0L))
    }

    @Test
    fun circuitBreakerBlocksAllTracksThenDecays() {
        val store = LocalRepairBackoffStore()
        val now = 5_000_000L

        assertFalse(store.isCircuitOpen(now))
        store.recordFailure("a", now)

        store.tripCircuitBreaker(now)
        assertTrue(store.isCircuitOpen(now + 1))
        assertFalse(store.isEligible("a", now + 1), "circuit blocks even cooled-down tracks")
        assertFalse(store.isEligible("fresh-track", now + 1), "circuit blocks tracks with no entry at all")

        // After the 30-minute breaker cooldown eligibility is restored.
        val after = now + LocalRepairBackoffStore.CIRCUIT_BREAKER_COOLDOWN_MS
        assertFalse(store.isCircuitOpen(after))
        assertTrue(store.isEligible("fresh-track", after))
    }

    @Test
    fun circuitBreakerCooldownNeverShrinksOnRepeatedTrips() {
        val store = LocalRepairBackoffStore()
        val now = 10_000_000L

        store.tripCircuitBreaker(now, cooldownMs = 1_000L)
        store.tripCircuitBreaker(now + 500L, cooldownMs = 100L) // weaker later trip must not shrink
        assertTrue(store.isCircuitOpen(now + 900L), "breaker end = max(end, new), not last-write-wins")
        assertFalse(store.isCircuitOpen(now + 1_500L))
    }

    @Test
    fun entryCountIsBoundedWithLruEvictionOfTheOldestKey() {
        // Shrink the bound so eviction is observable without 1000 real entries.
        val store = LocalRepairBackoffStore(maxEntries = 3)
        val t0 = 0L

        store.recordFailure("k1", t0)
        store.recordFailure("k2", t0 + 1)
        store.recordFailure("k3", t0 + 2)
        store.recordFailure("k4", t0 + 3) // evicts k1 (first inserted)

        assertNull(store.getEntry("k1"), "oldest key evicted at capacity")
        assertEquals(3, listOf("k2", "k3", "k4").count { store.getEntry(it) != null })

        // Re-recording an existing key must NOT evict (it is already in entries).
        store.recordFailure("k3", t0 + 4)
        assertNull(store.getEntry("k1"))
        assertTrue(store.getEntry("k4") != null, "existing-key update keeps capacity intact")
    }
}
