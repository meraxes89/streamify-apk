package com.maxrave.simpmusic.data.search

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Deterministic TTL/LRU/coalescing contracts for [SearchQueryCache] (#625,
 * S13) on a fake [TimeSource]: Fresh → Stale → Miss expiry semantics, SWR
 * freshness windows, suggestion normalization + eviction, in-flight cleanup
 * after a failed block, and typed-cast misses — no wall-clock reads.
 */
class SearchQueryCacheTest {
    /** Deterministic monotonic source: `nowMs` moves only when the test says so. */
    private class FakeTimeSource(
        var nowMs: Long = 0L,
    ) : TimeSource {
        override fun markNow(): TimeMark =
            object : TimeMark {
                private val captured = nowMs

                override fun elapsedNow(): Duration = (nowMs - captured).milliseconds
            }
    }

    private fun cache(clock: FakeTimeSource): SearchQueryCache =
        SearchQueryCache(
            freshTtlMs = 10_000L,
            swrTtlMs = 60_000L,
            suggestTtlMs = 15_000L,
            timeSource = clock,
        )

    @Test
    fun queryEntriesGoFreshThenStaleThenMiss() =
        runTest {
            val clock = FakeTimeSource()
            val cache = cache(clock)
            cache.putQuery("SONG:daft punk", listOf("one"))

            clock.nowMs = 10_000L
            assertIs<CacheLookup.Fresh<List<String>>>(cache.getQuery<List<String>>("SONG:daft punk"))

            clock.nowMs = 10_001L
            val stale = assertIs<CacheLookup.Stale<List<String>>>(cache.getQuery<List<String>>("SONG:daft punk"))
            assertEquals(listOf("one"), stale.value)

            // Stale entries survive up to the SWR horizon, then drop to Miss.
            clock.nowMs = 60_000L
            assertIs<CacheLookup.Stale<List<String>>>(cache.getQuery<List<String>>("SONG:daft punk"))
            clock.nowMs = 60_001L
            assertIs<CacheLookup.Miss>(cache.getQuery<List<String>>("SONG:daft punk"))

            // A Miss never refreshes LRU state.
            assertIs<CacheLookup.Miss>(cache.getQuery<List<String>>("SONG:never seen"))
        }

    @Test
    fun lruRefreshKeepsRecentlyTouchedEntriesAlive() =
        runTest {
            val clock = FakeTimeSource()
            val cache = SearchQueryCache(maxQueryEntries = 2, timeSource = clock)

            cache.putQuery("A", 1)
            cache.putQuery("B", 2)
            // Touch A so B becomes the eldest insertion.
            assertIs<CacheLookup.Fresh<Int>>(cache.getQuery<Int>("A"))
            cache.putQuery("C", 3)

            assertIs<CacheLookup.Fresh<Int>>(cache.getQuery<Int>("A"))
            assertIs<CacheLookup.Fresh<Int>>(cache.getQuery<Int>("C"))
            assertIs<CacheLookup.Miss>(cache.getQuery<Int>("B"))
        }

    @Test
    fun suggestionsNormalizeKeysExpireAndEvictIndependently() =
        runTest {
            val clock = FakeTimeSource()
            // Deliberately small suggestion TTL and LRU so both are observable.
            val cache =
                SearchQueryCache(
                    maxSuggestEntries = 2,
                    suggestTtlMs = 15_000L,
                    timeSource = clock,
                )

            cache.putSuggestions("  Daft  PUNK ", suggestions("daft punk"))
            assertIs<CacheLookup.Miss>(cache.getSuggestions(""))

            // Whitespace/case variants share one entry.
            val hit =
                assertIs<CacheLookup.Fresh<com.maxrave.domain.data.model.searchResult.SearchSuggestions>>(
                    cache.getSuggestions("daft punk"),
                )
            assertEquals(listOf("daft punk"), hit.value.queries)

            // Suggestion TTL is shorter than the query SWR horizon.
            clock.nowMs = 15_001L
            assertIs<CacheLookup.Miss>(cache.getSuggestions("daft punk"))

            // The suggestion LRU cap is independent of the query cache.
            cache.putSuggestions("q1", suggestions("q1"))
            cache.putSuggestions("q2", suggestions("q2"))
            cache.putSuggestions("q3", suggestions("q3"))
            assertIs<CacheLookup.Miss>(cache.getSuggestions("q1"))
            assertIs<CacheLookup.Fresh<com.maxrave.domain.data.model.searchResult.SearchSuggestions>>(cache.getSuggestions("q3"))
        }

    @Test
    fun aStrictExplicitCastYieldsAMissInsteadOfACrash() =
        runTest {
            val cache = SearchQueryCache()
            cache.putQuery("SONG:typed", listOf("a list"))

            // The caller-supplied strict cast is a real checked cast at runtime:
            // a List stored under a key meant for ArrayLists is a Miss, not a crash.
            assertIs<CacheLookup.Miss>(
                cache.getQuery("SONG:typed") { it as? ArrayList<*> },
            )
        }

    @Test
    fun failedCoalescePropagatesAndClearsTheFlight() =
        runTest {
            val cache = SearchQueryCache()
            var executions = 0

            assertFailsWith<IllegalStateException> {
                cache.coalesce("ALL:boom") {
                    executions++
                    throw IllegalStateException("upstream broke")
                }
            }
            assertEquals(1, executions)

            // The in-flight entry was cleaned up: a retry runs the block again.
            val retried =
                cache.coalesce("ALL:boom") {
                    executions++
                    "recovered"
                }
            assertEquals("recovered", retried)
            assertEquals(2, executions)
        }

    private fun suggestions(vararg items: String): com.maxrave.domain.data.model.searchResult.SearchSuggestions =
        com.maxrave.domain.data.model.searchResult.SearchSuggestions(items.toList(), emptyList())
}
