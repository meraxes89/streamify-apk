/**
 * Tests for the hero-transition keying in [SduiHero.kt]:
 *
 * - [heroTestTag] — the `sdui_hero_<key>` shared-element transition tag (null without a key).
 * - [heroArtworkRequestKey] — the artwork pipeline's hero cache key
 *   `hero|<heroKey or ->|<artworkUri>|<w>x<h>`: same key must decode to the same bitmap, so the
 *   format is pinned exactly and every input dimension must be able to change the key.
 */
package com.streamify.sdui.compose.hero

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class SduiHeroKeyTest {

    // ------------------------------------------------------------- heroTestTag

    @Test
    fun `a node without a hero key gets no test tag`() {
        assertNull(heroTestTag(null))
    }

    @Test
    fun `an empty hero key degrades to no test tag`() {
        assertNull(heroTestTag(""))
    }

    @Test
    fun `a simple hero key is prefixed with sdui_hero_`() {
        assertEquals("sdui_hero_k", heroTestTag("k"))
    }

    @Test
    fun `a composite hero key is kept verbatim after the prefix`() {
        assertEquals("sdui_hero_home_hero", heroTestTag("home_hero"))
        assertEquals("sdui_hero_track:42:cover", heroTestTag("track:42:cover"))
    }

    // ------------------------------------------------------------- heroArtworkRequestKey

    @Test
    fun `the request key pins the exact hero-pipeline format`() {
        assertEquals(
            "hero|hero_track_7|https://art.streamify.com/track7.jpg|320x180",
            heroArtworkRequestKey(
                artworkUri = "https://art.streamify.com/track7.jpg",
                heroKey = "hero_track_7",
                widthDp = 320,
                heightDp = 180,
            ),
        )
    }

    @Test
    fun `a null hero key degrades to a dash but keeps a stable size-qualified key`() {
        assertEquals(
            "hero|-|https://art.streamify.com/track7.jpg|320x180",
            heroArtworkRequestKey(
                artworkUri = "https://art.streamify.com/track7.jpg",
                heroKey = null,
                widthDp = 320,
                heightDp = 180,
            ),
        )
    }

    @Test
    fun `the request key is stable across calls with identical inputs`() {
        assertEquals(
            heroArtworkRequestKey("uri", "k", 120, 120),
            heroArtworkRequestKey("uri", "k", 120, 120),
        )
        assertEquals(
            heroArtworkRequestKey("uri", null, 1, 2),
            heroArtworkRequestKey("uri", null, 1, 2),
        )
    }

    @Test
    fun `the request key changes with the artwork uri`() {
        val base = heroArtworkRequestKey("uri_a", "k", 120, 120)
        assertNotEquals(base, heroArtworkRequestKey("uri_b", "k", 120, 120))
    }

    @Test
    fun `the request key changes with the hero key`() {
        val keyed = heroArtworkRequestKey("uri", "k1", 120, 120)
        assertNotEquals(keyed, heroArtworkRequestKey("uri", "k2", 120, 120))
        assertNotEquals(keyed, heroArtworkRequestKey("uri", null, 120, 120))
        assertNotEquals(keyed, heroArtworkRequestKey("uri", "", 120, 120))
    }

    @Test
    fun `the request key changes with the requested size`() {
        val base = heroArtworkRequestKey("uri", "k", 120, 90)

        assertNotEquals(base, heroArtworkRequestKey("uri", "k", 240, 90), "width must change the key")
        assertNotEquals(base, heroArtworkRequestKey("uri", "k", 120, 180), "height must change the key")
        assertNotEquals(
            heroArtworkRequestKey("uri", "k", 2, 1),
            heroArtworkRequestKey("uri", "k", 1, 2),
            "width and height occupy distinct positions",
        )
    }
}
