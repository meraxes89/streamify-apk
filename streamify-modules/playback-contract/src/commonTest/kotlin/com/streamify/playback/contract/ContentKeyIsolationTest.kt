package com.streamify.playback.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S12 Phase 1A provider-scoped cache isolation pins (issue #648): every
 * `SimpleCache`/range read is keyed strictly by [ContentKey.cacheKey] —
 * `yt:<id>:<itag>`, `saavn:<id>:<bitrate>`, `local:<id>:<variant>` — so
 * incompatible containers/codecs (YouTube Opus vs JioSaavn AAC vs local
 * files) can never mix under one key.
 */
class ContentKeyIsolationTest {
    private companion object {
        const val TRACK = "dQw4w9WgXcQ"
    }

    @Test
    fun canonicalProviderKeyShapesNeverCollide() {
        val youTube = ContentKeys.youTube(TRACK, itag = 251)
        val saavn = ContentKeys.saavn(TRACK, bitrateBps = 320_000)
        val local = ContentKeys.localDownload(TRACK)

        assertEquals("yt:$TRACK:251", youTube.cacheKey)
        assertEquals("saavn:$TRACK:320000", saavn.cacheKey)
        assertEquals("local:$TRACK:download", local.cacheKey)

        // Three distinct providers, one logical track: three disjoint cache slots.
        assertEquals(3, setOf(youTube.cacheKey, saavn.cacheKey, local.cacheKey).size)
        // And every canonical key parses back to its ContentKey.
        assertEquals(youTube, ContentKey.parse(youTube.cacheKey))
        assertEquals(saavn, ContentKey.parse(saavn.cacheKey))
        assertEquals(local, ContentKey.parse(local.cacheKey))
    }

    @Test
    fun variantDistinguishesRenditionsWithinAProvider() {
        val opus160 = ContentKeys.youTube(TRACK, itag = 251)
        val aac128 = ContentKeys.youTube(TRACK, itag = 140)
        val saavn320 = ContentKeys.saavn(TRACK, bitrateBps = 320_000)
        val saavn160 = ContentKeys.saavn(TRACK, bitrateBps = 160_000)

        assertNotEquals(opus160.cacheKey, aac128.cacheKey)
        assertNotEquals(saavn320.cacheKey, saavn160.cacheKey)
        // A rendition change re-scopes the bytes: the old slot is never reused.
        assertNotEquals(opus160, ContentKey.parse(aac128.cacheKey))
    }

    @Test
    fun unknownBitrateVariantIsItsOwnSlot() {
        val unknown = ContentKeys.saavn(TRACK, bitrateBps = null)
        val known = ContentKeys.saavn(TRACK, bitrateBps = 320_000)

        assertEquals(ContentKeys.UNKNOWN_VARIANT, unknown.variant)
        assertEquals("saavn:$TRACK:unknown", unknown.cacheKey)
        // Never guessed as 320 kbps (#551): unknown bytes stay out of the 320 slot.
        assertNotEquals(unknown.cacheKey, known.cacheKey)
        assertEquals(unknown, ContentKeys.saavn(TRACK, bitrateBps = null))
    }

    @Test
    fun legacyCacheKeysAreNotContentKeys() {
        // Legacy player-cache keys (pre-Phase-1A): bare videoId for YouTube
        // bytes and the two-part `saavn:<videoId>` (#557). Neither parses, so
        // both are inert for ownership lookups — Phase 1A serves strictly
        // under ContentKeys and leaves legacy entries to LRU eviction.
        assertTrue(!ContentKeys.isContentCacheKey(TRACK))
        assertTrue(!ContentKeys.isContentCacheKey("saavn:$TRACK"))
        assertTrue(!ContentKeys.isContentCacheKey("Video$TRACK"))
        assertNull(ContentKey.parse(TRACK))
        assertNull(ContentKey.parse("saavn:$TRACK"))

        assertTrue(ContentKeys.isContentCacheKey("yt:$TRACK:251"))
        assertTrue(ContentKeys.isContentCacheKey("saavn:$TRACK:320000"))
        assertTrue(ContentKeys.isContentCacheKey("local:$TRACK:download"))
    }

    @Test
    fun trackScopedLookupFiltersOtherTracks() {
        val own = ContentKeys.youTube(TRACK, itag = 251)
        val otherTrack = ContentKeys.youTube("other-video", itag = 251)
        val ownSaavn = ContentKeys.saavn(TRACK, bitrateBps = 320_000)

        assertEquals(own, ContentKeys.forTrack(own.cacheKey, TRACK))
        assertEquals(ownSaavn, ContentKeys.forTrack(ownSaavn.cacheKey, TRACK))
        assertNull(ContentKeys.forTrack(otherTrack.cacheKey, TRACK))
        assertNull(ContentKeys.forTrack("saavn:$TRACK", TRACK))
        assertNull(ContentKeys.forTrack(TRACK, TRACK))
    }

    @Test
    fun videoStreamKeysKeepTheirOwnNamespace() {
        // Merging media sources open the video stream under the `Video<id>`
        // mediaId: its ContentKey namespace must stay disjoint from the audio
        // stream's, exactly like the legacy plain keys were.
        val audio = ContentKeys.youTube(TRACK, itag = 251)
        val video = ContentKeys.youTube("Video$TRACK", itag = 18)

        assertNotEquals(audio.cacheKey, video.cacheKey)
        assertEquals(video, ContentKeys.forTrack(video.cacheKey, "Video$TRACK"))
        assertNull(ContentKeys.forTrack(video.cacheKey, TRACK))
    }

    @Test
    fun malformedVariantsAndIdsAreRejected() {
        // Cache file-key safety: separators, whitespace and control characters
        // can never fragment or collide a ContentKey slot.
        assertTrue(runCatching { ContentKey(StreamProvider.YOUTUBE, "a/b", "251") }.isFailure)
        assertTrue(runCatching { ContentKey(StreamProvider.YOUTUBE, "a b", "251") }.isFailure)
        assertTrue(runCatching { ContentKey(StreamProvider.SAAVN, TRACK, "32/0000") }.isFailure)
        // Per-provider variant shapes: itag 0 / signed bitrates / leading-zero
        // lookalikes must never alias a real rendition slot.
        assertTrue(runCatching { ContentKeys.youTube(TRACK, itag = 0) }.isFailure)
        assertTrue(runCatching { ContentKey(StreamProvider.SAAVN, TRACK, "0320000") }.isFailure)
        assertTrue(runCatching { ContentKey(StreamProvider.YOUTUBE, TRACK, "320000 ") }.isFailure)
        // Parse stays total: malformed keys read as null, never throw.
        assertNull(ContentKey.parse("yt:$TRACK:0320000"))
        assertNull(ContentKey.parse("saavn:$TRACK:0"))
        assertNull(ContentKey.parse("yt:a/b:251"))
        // The legitimate slots keep working.
        assertEquals("video", ContentKey(StreamProvider.YOUTUBE, TRACK, "video").variant)
        assertEquals(ContentKeys.UNKNOWN_VARIANT, ContentKeys.saavn(TRACK, bitrateBps = null).variant)
        assertEquals(TRACK, ContentKey.parse("yt:$TRACK:251")?.trackId)
    }
}
