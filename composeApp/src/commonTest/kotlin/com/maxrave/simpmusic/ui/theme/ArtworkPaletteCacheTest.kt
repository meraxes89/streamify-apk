package com.maxrave.simpmusic.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ArtworkPaletteCacheTest {
    private fun palette(seed: Int) = ExtractedArtworkPalette(
        dominantColor = Color(seed),
        lightHeaderTint = Color(seed + 1),
        darkHeaderTint = Color(seed + 2),
        lightImmersiveBg = Color(seed + 3),
        darkImmersiveBg = Color(seed + 4),
    )

    @Test
    fun peekReturnsNullWhenMissingOrBlankAndReturnsCachedTint() {
        val cache = ArtworkPaletteCache(maxEntries = 4)
        assertNull(cache.peek(null))
        assertNull(cache.peek("   "))
        assertNull(cache.peek("https://example.com/1.jpg"))

        val entry = palette(0x112233)
        cache.put("https://example.com/1.jpg", entry)
        val hit = cache.peek("https://example.com/1.jpg")
        assertNotNull(hit)
        assertEquals(entry.lightHeaderTint, hit.headerTint(isLightTheme = true))
        assertEquals(entry.darkHeaderTint, hit.headerTint(isLightTheme = false))
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntry() {
        val cache = ArtworkPaletteCache(maxEntries = 2)
        cache.put("u1", palette(1))
        cache.put("u2", palette(2))

        // Touch u1 explicitly so u2 becomes the least recently used entry; pure peek() does not mutate LRU.
        assertNotNull(cache.peek("u2"))
        assertNotNull(cache.touch("u1"))
        cache.put("u3", palette(3))

        assertEquals(2, cache.size())
        assertNotNull(cache.peek("u1"))
        assertNull(cache.peek("u2"))
        assertNotNull(cache.peek("u3"))
    }

    @Test
    fun purePeekDoesNotMutateLruOrderAndClearEmptiesCache() {
        val cache = ArtworkPaletteCache(maxEntries = 2)
        cache.put("u1", palette(1))
        cache.put("u2", palette(2))

        // Pure peek on u1 must NOT refresh recency, so u1 is evicted when u3 is inserted.
        assertNotNull(cache.peek("u1"))
        cache.put("u3", palette(3))
        assertNull(cache.peek("u1"))
        assertNotNull(cache.peek("u2"))
        assertNotNull(cache.peek("u3"))

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.peek("u2"))
    }
}
