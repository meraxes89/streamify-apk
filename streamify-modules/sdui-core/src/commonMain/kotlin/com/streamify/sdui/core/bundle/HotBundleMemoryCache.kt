/**
 * Bounded LRU of verified decoded documents (hot cache), plus the cache entry type shared by
 * the bundle store, preloader and diagnostics.
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SduiScreenDocument
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One hot-cache entry: the decoded document, its revision, when it was fetched and the ETag to
 * revalidate with.
 */
data class SduiCacheEntry(
    val document: SduiScreenDocument,
    val revision: Int,
    val fetchedAtMs: Long,
    val etag: String?,
)

/**
 * Mutex-guarded LRU of verified screen documents. Access order is maintained by remove +
 * re-insert on [get] (common stdlib has no access-ordered [LinkedHashMap] constructor), so the
 * first iteration entry is always the least recently used and the first eviction candidate.
 * [size] is a best-effort racy read; [get]/[put]/[evict] are serialized.
 */
class HotBundleMemoryCache(private val maxEntries: Int = 8) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive (was $maxEntries)" }
    }

    private val mutex = Mutex()
    private val entriesById = LinkedHashMap<String, SduiCacheEntry>()

    /** Returns the cached entry for [screenId], refreshing its recency; null when absent. */
    suspend fun get(screenId: String): SduiCacheEntry? = mutex.withLock {
        val entry = entriesById.remove(screenId) ?: return@withLock null
        entriesById[screenId] = entry
        entry
    }

    /** Inserts/refreshes [entry] for [screenId], evicting LRU entries beyond [maxEntries]. */
    suspend fun put(screenId: String, entry: SduiCacheEntry) {
        mutex.withLock {
            entriesById.remove(screenId)
            entriesById[screenId] = entry
            while (entriesById.size > maxEntries) {
                val eldest = entriesById.keys.iterator().next()
                entriesById.remove(eldest)
            }
        }
    }

    /** Removes the entry for [screenId]; no-op when absent. */
    suspend fun evict(screenId: String) {
        mutex.withLock { entriesById.remove(screenId) }
    }

    /** Number of cached entries (best-effort racy read). */
    fun size(): Int = entriesById.size

    /**
     * Snapshot of `(screenId, entry)` pairs in LRU order (least recently used first); the
     * enumerable surface consumed by the diagnostics collector.
     */
    suspend fun entries(): List<Pair<String, SduiCacheEntry>> = mutex.withLock {
        entriesById.entries.map { it.key to it.value }
    }
}
