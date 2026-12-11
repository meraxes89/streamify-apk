package com.streamify.brain

import com.maxrave.domain.utils.toSongEntity
import com.streamify.brain.adapter.formatBrainScore
import com.streamify.brain.adapter.toDomainContent
import com.streamify.brain.adapter.toDomainHomeItem
import com.streamify.brain.adapter.toDomainTrack
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeBrainUiMappersTest {
    @Test
    fun rankedTrackMapsToDomainContentAndTrackCleanly() {
        val candidate = CandidateItem(
            trackKey = TrackKey("vid_123"),
            videoId = "vid_123",
            title = "Neon Horizon",
            artistIds = listOf(ArtistId("UC1"), ArtistId("UC2")),
            artistNames = listOf("Artist One", "Artist Two"),
            albumId = "MPRE1",
            albumName = "Nightscapes",
            thumbnailUrl = "https://img.example/1.jpg",
            durationSeconds = 215,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            isLive = false,
            isExplicit = true,
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.FAVORITES,
        )
        val ranked = RankedTrackItem(
            candidate = candidate,
            score = 2.456,
            breakdown = ScoreBreakdown(2.456, mapOf("affinity" to 1.5), 1.0, Reason.FromYourFavorites),
            reason = Reason.FromYourFavorites,
        )

        val content = ranked.toDomainContent()
        assertEquals("vid_123", content.videoId)
        assertEquals("Neon Horizon", content.title)
        assertEquals(2, content.artists?.size)
        assertEquals("UC1", content.artists?.first()?.id)
        assertEquals("Artist Two", content.artists?.last()?.name)
        assertEquals("MPRE1", content.album?.id)
        assertEquals("https://img.example/1.jpg", content.thumbnails.firstOrNull()?.url)

        val track = ranked.toDomainTrack()
        assertEquals("vid_123", track.videoId)
        assertEquals(215, track.durationSeconds)
    }

    @Test
    fun ytmPassthroughShelfMapsTrackAndBrowseItemsPreservingEndpoint() {
        val shelf = HomeShelf.YtmPassthroughShelf(
            id = "ytm_0",
            title = "Listen again",
            subtitle = "YouTube Music",
            browseId = "FEmusic_listen_again",
            params = "p1",
            items = listOf(
                YtmPassthroughItem(
                    itemType = YtmPassthroughItem.Kind.TRACK,
                    id = "trk_9",
                    title = "Song Nine",
                    artistIds = listOf(ArtistId("UC9")),
                    artistNames = listOf("Nine"),
                ),
                YtmPassthroughItem(
                    itemType = YtmPassthroughItem.Kind.PLAYLIST,
                    id = "VLPL9",
                    title = "Mix Nine",
                    playlistId = "VLPL9",
                    browseId = "VLPL9",
                ),
            ),
        )

        val homeItem = shelf.toDomainHomeItem()
        assertEquals("Listen again", homeItem.title)
        assertEquals("FEmusic_listen_again", homeItem.moreEndpoint?.browseId)
        assertEquals(2, homeItem.contents.size)
        assertEquals("trk_9", homeItem.contents[0]?.videoId)
        assertNull(homeItem.contents[1]?.videoId)
        assertEquals("VLPL9", homeItem.contents[1]?.playlistId)
    }

    @Test
    fun desyncedArtistListsNeverRenderChannelIdsAsNames() {
        // Identity-merge desync shape: one combined name, three ids. Entries past
        // the names list must be dropped, not rendered with their channel ID.
        val desynced = CandidateItem(
            trackKey = TrackKey("vid_desync"),
            videoId = "vid_desync",
            title = "Collab Song",
            artistIds = listOf(ArtistId("UCaaaaaaaaaaaaaaaaaaaaa1"), ArtistId("UCaaaaaaaaaaaaaaaaaaaaa2")),
            artistNames = listOf("Artist One, Artist Two"),
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.FAVORITES,
        )
        val content = desynced.toDomainContent()
        assertEquals(1, content.artists?.size)
        assertEquals("Artist One, Artist Two", content.artists?.first()?.name)

        // DB-poisoned shape: stored names already equal their ids.
        val poisoned = desynced.copy(
            artistNames = listOf("UCaaaaaaaaaaaaaaaaaaaaa1", "Real Name"),
        )
        val poisonedContent = poisoned.toDomainContent()
        assertEquals(1, poisonedContent.artists?.size)
        assertEquals("Real Name", poisonedContent.artists?.first()?.name)
    }

    @Test
    fun scoreFormattingIsConciseAndPreservesNegativeSign() {
        assertEquals("2.46", formatBrainScore(2.456))
        assertEquals("0.05", formatBrainScore(0.05))
        assertEquals("-0.01", formatBrainScore(-0.006))
        assertEquals("-1.25", formatBrainScore(-1.25))
        assertEquals("0.00", formatBrainScore(-0.001))
    }

    @Test
    fun missingThumbnailFallsBackToYtImgAndBlankVideoIdAvoidsEmptyListCrash() {
        val noThumb = RankedTrackItem(
            candidate = CandidateItem(
                trackKey = TrackKey("yt:abc123"),
                videoId = "abc123",
                title = "No Thumb Track",
                artistIds = listOf(ArtistId("a1")),
                artistNames = listOf("Artist"),
                thumbnailUrl = null,
                sourcePool = SlotPool.FAMILIAR,
                originTag = OriginTag.LISTENING_HISTORY,
            ),
            score = 1.0,
            breakdown = ScoreBreakdown(1.0, emptyMap(), 1.0, Reason.RecentlyPlayed),
            reason = Reason.RecentlyPlayed,
        )
        val songEntity = noThumb.toDomainTrack().toSongEntity()
        assertEquals("https://i.ytimg.com/vi/abc123/hqdefault.jpg", songEntity.thumbnails)

        val blankVideoAndThumb = noThumb.copy(
            candidate = noThumb.candidate.copy(videoId = "", thumbnailUrl = ""),
        )
        val safeTrack = blankVideoAndThumb.toDomainTrack()
        assertNull(safeTrack.thumbnails)
        assertNull(safeTrack.toSongEntity().thumbnails)
    }
}
