package com.streamify.brain

import com.maxrave.domain.utils.toSongEntity
import com.streamify.brain.adapter.toDomainTrack
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeBrainUiMappersTest {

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
