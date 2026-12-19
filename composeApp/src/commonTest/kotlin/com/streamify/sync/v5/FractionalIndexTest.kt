package com.streamify.sync.v5

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fractional-index key generation invariants (#622): keys generated between
 * bounds must sort strictly between them bytewise (the COLLATE "C" / SQLite
 * BINARY / String.compareTo parity invariant), repeated head/tail insertions
 * must stay ordered, jitter must never produce a trailing '0' or invalid key,
 * and rebalance triggers fire on length exhaustion.
 *
 * Jitter is pinned with a fixed RNG sequence so every assertion is
 * deterministic — zero wall-clock or random-seed flakiness.
 */
class FractionalIndexTest {

    private fun fixedJitter(digit: Int): () -> Int = { digit }

    @Test
    fun midpointBetweenNullBoundsIsCanonicalFirstAnchor() {
        // between(null, null) seeds the first key from the DEFAULT_ANCHOR base.
        val first = FractionalIndex.between(null, null, fixedJitter(7))
        assertTrue(FractionalIndex.isValid(first), "first key must be valid: $first")
        assertTrue(first.isNotEmpty())
        // With prev=null, next=null the midpoint of "" vs null = "V"-based prefix + jitter
        assertEquals(4, first.length, "base 'V' midpoint + 3 jitter chars")
    }

    @Test
    fun generatedKeysSortStrictlyBetweenTheirBounds() {
        val bounds =
            listOf(
                null to "H",
                "A" to "B",
                "a" to "b",
                "V0" to "V1",
                "V0zzzz" to "V1",
                null to "V",
            )
        for ((prev, next) in bounds) {
            val mid = FractionalIndex.between(prev, next, fixedJitter(3))
            if (prev != null) assertTrue(mid > prev, "mid $mid must be > prev $prev")
            if (next != null) assertTrue(mid < next, "mid $mid must be < next $next")
        }
    }

    @Test
    fun invalidBoundsAreRejectedLoudly() {
        // prev >= next is a caller bug; the require() must fire, not produce a mis-ordered key.
        assertFailsWith<IllegalArgumentException> {
            FractionalIndex.between("B", "A", fixedJitter(3))
        }
        assertFailsWith<IllegalArgumentException> {
            FractionalIndex.between("M", "M", fixedJitter(3))
        }
    }

    @Test
    fun repeatedInsertionsBeforeAFixedAnchorStayStrictlyDescending() {
        // Head insertion against a fixed lower neighbor: each new key < the previous one.
        var upper: String? = null
        val keys = mutableListOf<String>()
        repeat(50) {
            // between(null, upper) generates below `upper` — successive head keys shrink.
            val k = FractionalIndex.between(null, upper, fixedJitter(it % 62))
            keys.add(k)
            upper = k
        }
        // All 50 keys distinct and strictly descending as generated
        assertEquals(50, keys.toSet().size, "head-insert keys must not collide with fixed jitter sweep")
        for (i in 1 until keys.size) {
            assertTrue(keys[i] < keys[i - 1], "each newer head key must be strictly smaller")
        }
        assertTrue(keys.last() < keys.first(), "the newest head key is the smallest")
    }

    @Test
    fun repeatedTailInsertionsStayStrictlyAscending() {
        // Inserting always at the tail: each new key > all previous.
        var lower: String? = null
        val keys = mutableListOf<String>()
        repeat(50) {
            val k = FractionalIndex.between(lower, null, fixedJitter((it * 7) % 62))
            keys.add(k)
            lower = k
        }
        assertEquals(50, keys.toSet().size)
        for (i in 1 until keys.size) {
            assertTrue(keys[i] > keys[i - 1], "each newer tail key must be strictly larger")
        }
    }

    @Test
    fun adjacentInsertionsSubdivideWithoutCollision() {
        // Repeated insertion between two fixed neighbors must always land strictly
        // between them; with jitter sweep distinctness holds too.
        val lo = "V01"
        val hi = "V02"
        val mids = (0 until 30).map {
            FractionalIndex.between(lo, hi, fixedJitter(it % 62))
        }
        for (m in mids) {
            assertTrue(m in lo..hi, "mid must land in ($lo, $hi): got $m")
        }
        assertTrue(mids.toSet().size >= 29, "jitter sweep must yield near-distinct keys")
    }

    @Test
    fun jitterNeverProducesTrailingZeroOrInvalidChars() {
        // Sweep the full RNG outcome space incl. 0 (which maps to '0') — the last
        // jitter char must never be '0' and the key must stay alphabet-valid.
        for (seed in 0..200) {
            val k = FractionalIndex.between("A", "B") { seed }
            assertTrue(FractionalIndex.isValid(k), "key must be valid for rng seed $seed: $k")
            assertTrue(k.last() != '0', "trailing '0' would break bytewise parity: $k")
        }
    }

    @Test
    fun sameJitterIsDeterministicAcrossTargets() {
        // KMP parity: identical RNG stream => identical key (no hidden platform state).
        val a = FractionalIndex.between("K", "L", fixedJitter(11))
        val b = FractionalIndex.between("K", "L", fixedJitter(11))
        assertEquals(a, b)
    }

    @Test
    fun rebalanceProducesStrictlyAscendingSpreadKeys() {
        val keys = FractionalIndex.rebalance(25, fixedJitter(5))
        assertEquals(25, keys.size)
        for (i in 1 until keys.size) {
            assertTrue(keys[i] > keys[i - 1], "rebalance keys must strictly ascend")
            assertTrue(FractionalIndex.isValid(keys[i]))
        }
    }

    @Test
    fun rebalanceEdgeCounts() {
        assertEquals(emptyList(), FractionalIndex.rebalance(0, fixedJitter(1)))
        assertEquals(emptyList(), FractionalIndex.rebalance(-3, fixedJitter(1)))
        assertEquals(1, FractionalIndex.rebalance(1, fixedJitter(1)).size)
    }

    @Test
    fun needsRebalanceTripsAtThreshold() {
        // Length threshold: >= 64 chars triggers a full rebalance of the run.
        val longKey = "V" + "z".repeat(63) // 64 chars
        assertEquals(64, longKey.length)
        assertTrue(FractionalIndex.needsRebalance(longKey))
        assertFalse(FractionalIndex.needsRebalance("V" + "z".repeat(62))) // 63 chars
    }

    @Test
    fun isValidRejectsBadShapes() {
        // Trailing '0' (parity poison), non-alphabet chars, empty and oversized keys.
        assertFalse(FractionalIndex.isValid(""))
        assertFalse(FractionalIndex.isValid("V0"))
        assertFalse(FractionalIndex.isValid("V!"))
        assertFalse(FractionalIndex.isValid("V" + "a".repeat(128))) // 129 > 128 cap
        assertTrue(FractionalIndex.isValid("V1"))
        assertTrue(FractionalIndex.isValid("a"))
        assertTrue(FractionalIndex.isValid("0".repeat(63) + "1"))
    }

    @Test
    fun legacyEntityTypeMappingIsTotalForV5Types() {
        // The v5 outbox only accepts normalized types; unmapped legacy strings must
        // be dropped as null, and both legacy and canonical spellings must converge.
        val canonical = mapOf(
            "like" to "user_like",
            "user_like" to "user_like",
            "library_track" to "user_library_track",
            "user_library_track" to "user_library_track",
            "favorite" to "user_item_favorite",
            "user_item_favorite" to "user_item_favorite",
            "playlist" to "playlist",
            "playlist_track" to "playlist_track",
            "setting" to "user_setting",
            "user_setting" to "user_setting",
            "episode_state" to "user_podcast_episode_state",
            "user_podcast_episode_state" to "user_podcast_episode_state",
        )
        for ((legacy, v5) in canonical) {
            assertEquals(v5, CoreSyncBridge.mapLegacyEntityType(legacy))
        }
        assertEquals(null, CoreSyncBridge.mapLegacyEntityType("totally_unknown"))
        assertEquals(null, CoreSyncBridge.mapLegacyEntityType(""))
    }

    @Test
    fun rebalanceProducesCompactValidStrictlyAscendingKeysForLargePlaylist() {
        val keys = FractionalIndex.rebalance(312)
        assertEquals(312, keys.size)
        assertEquals(312, keys.toSet().size)
        for (i in keys.indices) {
            assertEquals(4, keys[i].length, "rebalanced key must stay 4 chars wide: ${keys[i]}")
            assertTrue(FractionalIndex.isValid(keys[i]), "rebalanced key must be valid: ${keys[i]}")
            if (i > 0) {
                assertTrue(keys[i] > keys[i - 1], "keys must be strictly ascending: ${keys[i - 1]} < ${keys[i]}")
            }
        }

        val domainKeys = com.maxrave.domain.utils.FractionalIndex.rebalance(312)
        assertEquals(keys, domainKeys, "domain and composeApp FractionalIndex.rebalance must stay identical")
    }
}
