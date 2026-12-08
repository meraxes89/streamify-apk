package com.maxrave.simpmusic.data.scraper

import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaylistImportManagerTest {
    @Test
    fun pickBestSongCandidatePrefersDurationMatchWithinFiveSeconds() {
        val track = ScrapedTrack(title = "Blinding Lights", artist = "The Weeknd", durationSec = 200)
        val wrongDuration = song("vid_live", durationSeconds = 260)
        val closeDuration = song("vid_studio", durationSeconds = 203)

        val picked = PlaylistImportManager.pickBestSongCandidate(track, listOf(wrongDuration, closeDuration))

        assertEquals("vid_studio", picked?.videoId)
    }

    @Test
    fun pickBestSongCandidateFallsBackToFirstWhenNoDurationMatches() {
        val track = ScrapedTrack(title = "Song", artist = "Artist", durationSec = 200)
        val first = song("vid_1", durationSeconds = 150)
        val second = song("vid_2", durationSeconds = 250)

        val picked = PlaylistImportManager.pickBestSongCandidate(track, listOf(first, second))

        assertEquals("vid_1", picked?.videoId)
    }

    @Test
    fun pickBestSongCandidateReturnsNullForEmptyCandidates() {
        val track = ScrapedTrack(title = "Song", artist = "Artist", durationSec = 200)

        assertNull(PlaylistImportManager.pickBestSongCandidate(track, emptyList()))
    }

    private fun song(
        videoId: String,
        durationSeconds: Int?,
    ) = SongsResult(
        album = null,
        artists = null,
        category = null,
        duration = null,
        durationSeconds = durationSeconds,
        feedbackTokens = null,
        isExplicit = null,
        resultType = null,
        thumbnails = null,
        title = "Song",
        videoId = videoId,
        videoType = null,
        year = 2024,
    )
}
