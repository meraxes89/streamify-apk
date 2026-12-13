package com.maxrave.simpmusic.ui.screen

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MiniPlayerSwipeTest {
    private fun songEntity(id: String): SongEntity =
        SongEntity(
            videoId = id,
            artistName = listOf("Artist $id"),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = id == "t2",
            likeStatus = "INDIFFERENT",
            thumbnails = "https://img/$id.jpg",
            title = "Song $id",
            videoType = "SONG",
            category = null,
            resultType = null,
        )

    private fun track(id: String): Track =
        Track(
            album = null,
            artists = listOf(Artist(id = "art_$id", name = "Artist $id")),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = id == "t2",
            likeStatus = null,
            thumbnails = listOf(Thumbnail(height = 120, url = "https://img/$id.jpg", width = 120)),
            title = "Song $id",
            videoId = id,
            videoType = "SONG",
            category = null,
            feedbackTokens = null,
            resultType = null,
        )

    @Test
    fun buildSwipeModelProjectsMiddleNeighborsAndRepeatWraparound() {
        val queue = listOf(track("t1"), track("t2"), track("t3"))

        val mid = buildMiniPlayerSwipeModel(
            currentSong = songEntity("t2"),
            queueTracks = queue,
            canSkipPrev = true,
            canSkipNext = true,
            trackEpoch = 7L,
        )
        assertEquals("t1", mid.prev?.videoId)
        assertEquals("t2", mid.current?.videoId)
        assertEquals(true, mid.current?.isExplicit)
        assertEquals("t3", mid.next?.videoId)
        assertEquals(7L, mid.trackEpoch)

        // End of queue with repeat-all (canSkipNext = true) wraps next to first track
        val endRepeat = buildMiniPlayerSwipeModel(
            currentSong = songEntity("t3"),
            queueTracks = queue,
            canSkipPrev = true,
            canSkipNext = true,
        )
        assertEquals("t2", endRepeat.prev?.videoId)
        assertEquals("t1", endRepeat.next?.videoId)

        // End of queue without repeat (canSkipNext = false) leaves next null
        val endNoRepeat = buildMiniPlayerSwipeModel(
            currentSong = songEntity("t3"),
            queueTracks = queue,
            canSkipPrev = true,
            canSkipNext = false,
        )
        assertEquals("t2", endNoRepeat.prev?.videoId)
        assertNull(endNoRepeat.next)
    }

    @Test
    fun dragClampAppliesRubberBandWhenSkipDisabled() {
        val blockedNext = clampMiniPlayerDragOffset(
            currentOffset = 0f,
            dragAmount = -200f,
            viewportWidthPx = 400f,
            canSkipPrev = true,
            canSkipNext = false,
        )
        // 200 * 0.28 = 56, within 400 * 0.22 = 88
        assertEquals(-56f, blockedNext, 1e-3f)

        val cappedBlockedNext = clampMiniPlayerDragOffset(
            currentOffset = 0f,
            dragAmount = -500f,
            viewportWidthPx = 400f,
            canSkipPrev = true,
            canSkipNext = false,
        )
        assertEquals(-88f, cappedBlockedNext, 1e-3f)

        val freeNext = clampMiniPlayerDragOffset(
            currentOffset = 0f,
            dragAmount = -200f,
            viewportWidthPx = 400f,
            canSkipPrev = true,
            canSkipNext = true,
        )
        assertEquals(-200f, freeNext, 1e-3f)
    }

    @Test
    fun swipeOutcomeRespectsDistanceVelocityAndSkipAvailability() {
        val width = 400f
        val fling = 900f

        assertEquals(
            MiniPlayerSwipeOutcome.NEXT,
            resolveMiniPlayerSwipeOutcome(
                offsetX = -150f,
                velocityX = 0f,
                viewportWidthPx = width,
                flingThresholdPx = fling,
                canSkipPrev = true,
                canSkipNext = true,
            ),
        )
        assertEquals(
            MiniPlayerSwipeOutcome.PREV,
            resolveMiniPlayerSwipeOutcome(
                offsetX = 20f,
                velocityX = 1000f,
                viewportWidthPx = width,
                flingThresholdPx = fling,
                canSkipPrev = true,
                canSkipNext = true,
            ),
        )
        assertEquals(
            MiniPlayerSwipeOutcome.SNAP_BACK,
            resolveMiniPlayerSwipeOutcome(
                offsetX = -50f,
                velocityX = -200f,
                viewportWidthPx = width,
                flingThresholdPx = fling,
                canSkipPrev = true,
                canSkipNext = true,
            ),
        )
        assertTrue(
            resolveMiniPlayerSwipeOutcome(
                offsetX = -200f,
                velocityX = -1500f,
                viewportWidthPx = width,
                flingThresholdPx = fling,
                canSkipPrev = true,
                canSkipNext = false,
            ) == MiniPlayerSwipeOutcome.SNAP_BACK,
        )
    }

    @Test
    fun nowPlayingPrewarmSizeUsesWindowShortSideMinusArtworkPadding() {
        // Portrait tablet sheet: artwork is the full window width minus 20dp padding per side.
        assertEquals(1510, nowPlayingArtworkPrewarmSizePx(1600, 2560, artworkHorizontalPaddingPx = 45))
        // Landscape tablet: same square bound, still >= the side-panel artwork (~743px).
        assertEquals(1510, nowPlayingArtworkPrewarmSizePx(2560, 1600, artworkHorizontalPaddingPx = 45))
        // Phone portrait.
        assertEquals(960, nowPlayingArtworkPrewarmSizePx(1080, 2400, artworkHorizontalPaddingPx = 60))
        // Degenerate windows clamp to a positive size instead of a non-positive Coil size.
        assertEquals(1, nowPlayingArtworkPrewarmSizePx(100, 100, artworkHorizontalPaddingPx = 60))
    }

    @Test
    fun slotKeyChangesWhenVideoIdOrArtworkChanges() {
        val base = MiniPlayerTrackSlot("v1", "Song 1", "Artist", "https://img/1.jpg", isExplicit = false)
        val sameKey = MiniPlayerTrackSlot("v1", "Song 1 (edit)", "Artist", "https://img/1.jpg", isExplicit = true)
        val differentTrack = MiniPlayerTrackSlot("v2", "Song 2", "Artist", "https://img/2.jpg", isExplicit = false)
        val updatedArtwork = MiniPlayerTrackSlot("v1", "Song 1", "Artist", "https://img/1_hd.jpg", isExplicit = false)
        val nullArtwork = MiniPlayerTrackSlot("v1", "Song 1", "Artist", null, isExplicit = false)

        assertEquals(miniPlayerSlotKey(base), miniPlayerSlotKey(sameKey))
        assertTrue(miniPlayerSlotKey(base) != miniPlayerSlotKey(differentTrack))
        assertTrue(miniPlayerSlotKey(base) != miniPlayerSlotKey(updatedArtwork))
        assertEquals("v1|", miniPlayerSlotKey(nullArtwork))
    }
}
