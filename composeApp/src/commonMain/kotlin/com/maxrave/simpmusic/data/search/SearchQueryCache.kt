package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.model.searchResult.SearchSuggestions
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

sealed interface CacheLookup<out T> {
    data class Fresh<T>(
        val value: T,
    ) : CacheLookup<T>

    data class Stale<T>(
        val value: T,
    ) : CacheLookup<T>

    data object Miss : CacheLookup<Nothing>
}

/**
 * Thread-safe in-memory LRU-TTL cache + in-flight request coalescer for remote search queries
 * and typing suggestions.
 */
class SearchQueryCache(
    private val maxQueryEntries: Int = DEFAULT_MAX_QUERY_ENTRIES,
    private val maxSuggestEntries: Int = DEFAULT_MAX_SUGGEST_ENTRIES,
    private val freshTtlMs: Long = 10.minutes.inWholeMilliseconds,
    private val swrTtlMs: Long = 60.minutes.inWholeMilliseconds,
    private val suggestTtlMs: Long = 15.minutes.inWholeMilliseconds,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private data class CacheEntry<T>(
        val value: T,
        val insertedAt: TimeMark,
    )

    private val mutex = Mutex()
    private val queryCache = LinkedHashMap<String, CacheEntry<Any>>()
    private val suggestCache = LinkedHashMap<String, CacheEntry<SearchSuggestions>>()
    private val inFlight = HashMap<String, Deferred<Any?>>()

    fun normalizeQuery(query: String): String =
        query.trim().lowercase().replace(MULTI_SPACE_REGEX, " ")

    suspend fun <T : Any> getQuery(
        key: String,
        @Suppress("UNCHECKED_CAST")
        cast: (Any) -> T? = { it as? T },
    ): CacheLookup<T> =
        mutex.withLock {
            val entry = queryCache.remove(key) ?: return@withLock CacheLookup.Miss
            val ageMs = entry.insertedAt.elapsedNow().inWholeMilliseconds
            if (ageMs > swrTtlMs) {
                return@withLock CacheLookup.Miss
            }
            // Refresh LRU position
            queryCache[key] = entry
            val typed = cast(entry.value) ?: return@withLock CacheLookup.Miss
            if (ageMs <= freshTtlMs) CacheLookup.Fresh(typed) else CacheLookup.Stale(typed)
        }

    suspend fun putQuery(
        key: String,
        value: Any,
    ) {
        mutex.withLock {
            queryCache.remove(key)
            queryCache[key] = CacheEntry(value, timeSource.markNow())
            while (queryCache.size > maxQueryEntries) {
                val eldest = queryCache.entries.iterator().next().key
                queryCache.remove(eldest)
            }
        }
    }

    suspend fun getSuggestions(query: String): CacheLookup<SearchSuggestions> {
        val norm = normalizeQuery(query)
        if (norm.isEmpty()) return CacheLookup.Miss
        return mutex.withLock {
            val entry = suggestCache.remove(norm) ?: return@withLock CacheLookup.Miss
            if (entry.insertedAt.elapsedNow().inWholeMilliseconds > suggestTtlMs) {
                return@withLock CacheLookup.Miss
            }
            suggestCache[norm] = entry
            CacheLookup.Fresh(entry.value)
        }
    }

    suspend fun putSuggestions(
        query: String,
        suggestions: SearchSuggestions,
    ) {
        val norm = normalizeQuery(query)
        if (norm.isEmpty()) return
        mutex.withLock {
            suggestCache.remove(norm)
            suggestCache[norm] = CacheEntry(suggestions, timeSource.markNow())
            while (suggestCache.size > maxSuggestEntries) {
                val eldest = suggestCache.entries.iterator().next().key
                suggestCache.remove(eldest)
            }
        }
    }

    suspend fun <T> coalesce(
        key: String,
        block: suspend () -> T,
    ): T =
        coroutineScope {
            val existing = mutex.withLock { inFlight[key] }
            if (existing != null && existing.isActive) {
                @Suppress("UNCHECKED_CAST")
                return@coroutineScope existing.await() as T
            }

            val deferred =
                async {
                    block()
                }
            mutex.withLock {
                inFlight[key] = deferred
            }
            try {
                deferred.await()
            } finally {
                mutex.withLock {
                    if (inFlight[key] === deferred) {
                        inFlight.remove(key)
                    }
                }
            }
        }

    companion object {
        const val DEFAULT_MAX_QUERY_ENTRIES = 100
        const val DEFAULT_MAX_SUGGEST_ENTRIES = 200
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}
