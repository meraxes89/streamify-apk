package com.streamify.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Ephemeral visual handoff metadata captured synchronously on tap so the destination
 * screen can render its header, artwork, and dominant tint on Frame 0 before network
 * or database loading finishes.
 */
@Immutable
data class DestinationSeed(
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val artworkCacheKey: String? = null,
    val dominantColorArgb: Int? = null,
    val heroKey: HeroKey? = null,
    val isCircularArtwork: Boolean = false,
)

/**
 * Bounded LRU cache (capacity [DEFAULT_CAPACITY]) storing [DestinationSeed] instances
 * keyed by route key (`route.toString()`).
 */
class NavigationSeedStore(
    private val maxEntries: Int = DEFAULT_CAPACITY,
) {
    private val entries = LinkedHashMap<String, DestinationSeed>()
    private val order = ArrayDeque<String>()
    private var pendingHeroKey by mutableStateOf<HeroKey?>(null)
    private var pendingHeroEntryId by mutableStateOf<String?>(null)

    fun setPendingHero(
        heroKey: HeroKey?,
        entryId: String? = null,
    ) {
        pendingHeroKey = heroKey
        pendingHeroEntryId = if (heroKey != null) entryId else null
    }

    fun bindPendingHeroEntryId(entryId: String) {
        if (pendingHeroKey != null && pendingHeroEntryId == null) {
            pendingHeroEntryId = entryId
        }
    }

    fun pendingHeroEntryId(): String? = pendingHeroEntryId

    fun hasPendingHero(): Boolean = pendingHeroKey != null

    fun clearPendingHero() {
        pendingHeroKey = null
        pendingHeroEntryId = null
    }

    fun put(
        routeKey: String,
        seed: DestinationSeed,
    ) {
        val key = routeKey.trim()
        if (key.isEmpty()) return
        if (entries.containsKey(key)) {
            entries[key] = seed
            order.remove(key)
            order.addLast(key)
            return
        }
        if (order.size >= maxEntries) {
            val oldest = order.removeFirstOrNull()
            if (oldest != null) {
                entries.remove(oldest)
            }
        }
        order.addLast(key)
        entries[key] = seed
    }

    /**
     * Pure read of the cached [DestinationSeed] for [routeKey] without mutating LRU order,
     * safe to call during composition.
     */
    fun peek(routeKey: String?): DestinationSeed? {
        val key = routeKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return entries[key]
    }

    /**
     * Reads the cached [DestinationSeed] for [routeKey] and refreshes its LRU recency.
     */
    fun touch(routeKey: String?): DestinationSeed? {
        val key = routeKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val existing = entries[key] ?: return null
        order.remove(key)
        order.addLast(key)
        return existing
    }

    fun size(): Int = entries.size

    fun clear() {
        entries.clear()
        order.clear()
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 16

        val shared: NavigationSeedStore = NavigationSeedStore()
    }
}

val LocalNavigationSeedStore: ProvidableCompositionLocal<NavigationSeedStore> =
    staticCompositionLocalOf { NavigationSeedStore.shared }
