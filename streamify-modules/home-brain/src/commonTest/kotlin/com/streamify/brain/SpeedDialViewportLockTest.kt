package com.streamify.brain

import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.SpeedDialItem
import com.streamify.brain.api.SpeedDialKind
import com.streamify.brain.composer.ViewportLockMerger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SpeedDialViewportLockTest {
    private fun snapshot(itemIds: List<String>): HomeFeedSnapshot =
        HomeFeedSnapshot(
            sessionId = "s1",
            revision = 1,
            phase = FeedPhase.HYDRATED,
            needsCalibration = false,
            shelves =
                listOf(
                    HomeShelf.SpeedDialShelf(
                        id = "home_speed_dial",
                        title = "Speed dial",
                        items = itemIds.map { SpeedDialItem(kind = SpeedDialKind.ALBUM, id = it, title = "Album $it") },
                    ),
                ),
        )

    @Test
    fun speedDialVisiblePrefixStaysFrozenAfterLock() {
        val merger = ViewportLockMerger()
        merger.setLockedSlotKeys("home_speed_dial", listOf("album:a", "album:b", "album:c"))

        val merged =
            merger.merge(
                current = snapshot(listOf("a", "b", "c", "d")),
                incoming = snapshot(listOf("x", "y", "a", "b")),
                quickPicksShelfId = "quick_picks",
                speedDialShelfId = "home_speed_dial",
            )

        val shelf = merged.shelves.filterIsInstance<HomeShelf.SpeedDialShelf>().first()
        assertEquals(listOf("a", "b", "c"), shelf.items.take(3).map { it.id })
        assertTrue(merged.hasStagedRefresh)
        assertNotNull(merger.consumeStagedRefresh())
    }

    @Test
    fun noLockLeavesIncomingOrderUntouched() {
        val merger = ViewportLockMerger()
        val incoming = snapshot(listOf("x", "y", "z"))
        val merged =
            merger.merge(
                current = snapshot(listOf("a", "b", "c")),
                incoming = incoming,
                quickPicksShelfId = "quick_picks",
                speedDialShelfId = "home_speed_dial",
            )

        assertEquals(
            listOf("x", "y", "z"),
            merged.shelves
                .filterIsInstance<HomeShelf.SpeedDialShelf>()
                .first()
                .items
                .map { it.id },
        )
    }

    @Test
    fun vetoStripsMatchingTrackAndArtistTiles() {
        val merger = ViewportLockMerger()
        val snap =
            HomeFeedSnapshot(
                sessionId = "s1",
                revision = 1,
                phase = FeedPhase.HYDRATED,
                needsCalibration = false,
                shelves =
                    listOf(
                        HomeShelf.SpeedDialShelf(
                            id = "home_speed_dial",
                            title = "Speed dial",
                            items =
                                listOf(
                                    SpeedDialItem(kind = SpeedDialKind.TRACK, id = "vid1", title = "Song"),
                                    SpeedDialItem(kind = SpeedDialKind.ARTIST, id = "uc1", title = "Artist"),
                                    SpeedDialItem(kind = SpeedDialKind.PLAYLIST, id = "p1", title = "Playlist"),
                                ),
                        ),
                    ),
            )

        val afterTrack =
            merger.stripTrackFromSnapshot(
                snap,
                com.streamify.brain.api
                    .TrackKey("vid1"),
            )
        val afterArtist =
            merger.stripArtistFromSnapshot(
                afterTrack,
                com.streamify.brain.api
                    .ArtistId("uc1"),
            )

        val items =
            afterArtist.shelves
                .filterIsInstance<HomeShelf.SpeedDialShelf>()
                .first()
                .items
        assertEquals(listOf("p1"), items.map { it.id })
    }
}