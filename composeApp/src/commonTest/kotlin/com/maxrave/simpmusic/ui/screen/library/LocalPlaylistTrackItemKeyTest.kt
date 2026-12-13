package com.maxrave.simpmusic.ui.screen.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class LocalPlaylistTrackItemKeyTest {
    @Test
    fun duplicateMapIdAtDifferentIndicesProducesUniqueKeys() {
        val first = localPlaylistTrackItemKey(index = 0, mapId = 481, videoId = "abc")
        val second = localPlaylistTrackItemKey(index = 1, mapId = 481, videoId = "abc")
        assertNotEquals(first, second)
        assertEquals("track_item_481_0", first)
        assertEquals("track_item_481_1", second)
    }

    @Test
    fun duplicateVideoIdWithoutMapIdProducesUniqueKeys() {
        val first = localPlaylistTrackItemKey(index = 2, mapId = 0, videoId = "xyz")
        val second = localPlaylistTrackItemKey(index = 3, mapId = null, videoId = "xyz")
        assertNotEquals(first, second)
        assertEquals("video_xyz_2", first)
        assertEquals("video_xyz_3", second)
    }

    @Test
    fun missingIdsFallBackToIndexKey() {
        assertEquals("index_7", localPlaylistTrackItemKey(index = 7, mapId = null, videoId = null))
        assertEquals("index_8", localPlaylistTrackItemKey(index = 8, mapId = 0, videoId = ""))
    }
}
