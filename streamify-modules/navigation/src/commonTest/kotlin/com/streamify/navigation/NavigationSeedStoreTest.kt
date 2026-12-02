package com.streamify.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NavigationSeedStoreTest {
    private fun seed(id: String) = DestinationSeed(
        entityId = id,
        title = "Title $id",
        subtitle = "Subtitle $id",
        artworkUrl = "https://example.com/$id.jpg",
        artworkCacheKey = "https://example.com/$id.jpg",
        dominantColorArgb = 0xFF112233.toInt(),
        heroKey = HeroKeys.of(origin = "album", id = id, mount = "home"),
    )

    @Test
    fun putAndPeekReturnSeedAndIgnoreBlankKeys() {
        val store = NavigationSeedStore(maxEntries = 4)
        assertNull(store.peek(null))
        assertNull(store.peek("   "))
        assertNull(store.peek("missing"))

        val s = seed("A1")
        store.put("AlbumDestination(browseId=A1)", s)
        assertEquals(s, store.peek("AlbumDestination(browseId=A1)"))
    }

    @Test
    fun lruEvictsLeastRecentlyUsedSeed() {
        val store = NavigationSeedStore(maxEntries = 2)
        store.put("k1", seed("1"))
        store.put("k2", seed("2"))

        // Touch k1 explicitly so k2 is evicted on the next insertion; pure peek() does not mutate LRU.
        assertNotNull(store.peek("k2"))
        assertNotNull(store.touch("k1"))
        store.put("k3", seed("3"))

        assertEquals(2, store.size())
        assertNotNull(store.peek("k1"))
        assertNull(store.peek("k2"))
        assertNotNull(store.peek("k3"))
    }

    @Test
    fun pendingHeroTracksAndClearsExplicitly() {
        val store = NavigationSeedStore()
        kotlin.test.assertFalse(store.hasPendingHero())

        store.setPendingHero(HeroKeys.of(origin = "album", id = "A1", mount = "home"))
        kotlin.test.assertTrue(store.hasPendingHero())
        assertNull(store.pendingHeroEntryId())

        store.bindPendingHeroEntryId("entry-1")
        assertEquals("entry-1", store.pendingHeroEntryId())

        // Subsequent bind calls do not overwrite an already-bound hero entry ID.
        store.bindPendingHeroEntryId("entry-2")
        assertEquals("entry-1", store.pendingHeroEntryId())

        store.clearPendingHero()
        kotlin.test.assertFalse(store.hasPendingHero())
        assertNull(store.pendingHeroEntryId())
    }

    @Test
    fun purePeekDoesNotMutateLruOrderAndClearEmptiesStore() {
        val store = NavigationSeedStore(maxEntries = 2)
        store.put("k1", seed("1"))
        store.put("k2", seed("2"))

        // Pure peek on k1 must NOT refresh recency, so k1 is evicted when k3 is inserted.
        assertNotNull(store.peek("k1"))
        store.put("k3", seed("3"))
        assertNull(store.peek("k1"))
        assertNotNull(store.peek("k2"))
        assertNotNull(store.peek("k3"))

        store.clear()
        assertEquals(0, store.size())
        assertNull(store.peek("k2"))
    }
}
