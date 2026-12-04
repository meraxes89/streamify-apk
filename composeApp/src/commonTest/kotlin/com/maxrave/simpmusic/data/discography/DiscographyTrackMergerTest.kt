package com.maxrave.simpmusic.data.discography

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiscographyTrackMergerTest {
    @Test
    fun collapsesFourStudioEditionsIntoOneAndPreservesLiveAndAcousticVariants() {
        val single =
            MergedDiscographyTrack(
                track = testTrack("vid_single", "Midnight Rain (Single Version)", durationSec = 200),
                sourceKind = TrackSourceKind.SINGLE,
                releaseYear = 2019,
                discoveryOrder = 0,
            )
        val album =
            MergedDiscographyTrack(
                track = testTrack("vid_album", "Midnight Rain", durationSec = 201, albumId = "ALB_STUDIO"),
                sourceKind = TrackSourceKind.STUDIO_ALBUM,
                releaseYear = 2019,
                discoveryOrder = 1,
            )
        val deluxe =
            MergedDiscographyTrack(
                track = testTrack("vid_deluxe", "Midnight Rain (Remastered 2023)", durationSec = 200, albumId = "ALB_DLX"),
                sourceKind = TrackSourceKind.STUDIO_ALBUM,
                releaseYear = 2023,
                discoveryOrder = 2,
            )
        val playlist =
            MergedDiscographyTrack(
                track = testTrack("vid_pl", "Midnight Rain (feat. Guest)", durationSec = 202),
                sourceKind = TrackSourceKind.SONGS_SHELF_FALLBACK,
                releaseYear = null,
                popularRank = 2,
                discoveryOrder = 3,
            )
        val live =
            MergedDiscographyTrack(
                track = testTrack("vid_live", "Midnight Rain (Live)", durationSec = 215),
                sourceKind = TrackSourceKind.SINGLE,
                releaseYear = 2020,
                discoveryOrder = 4,
            )
        val acoustic =
            MergedDiscographyTrack(
                track = testTrack("vid_acoustic", "Midnight Rain (Acoustic)", durationSec = 195),
                sourceKind = TrackSourceKind.SINGLE,
                releaseYear = 2020,
                discoveryOrder = 5,
            )

        val merged = DiscographyTrackMerger.merge(emptyList(), listOf(single, album, deluxe, playlist, live, acoustic))

        assertEquals(3, merged.size)
        val master = merged.first { it.track.videoId == "vid_album" }
        assertEquals(2019, master.releaseYear)
        assertEquals(2, master.popularRank)
        assertTrue(master.alternateVideoIds.containsAll(listOf("vid_single", "vid_deluxe", "vid_pl")))
        assertEquals(1, merged.count { it.track.videoId == "vid_live" })
        assertEquals(1, merged.count { it.track.videoId == "vid_acoustic" })
    }

    @Test
    fun sortOrdersTracksAndFiltersCompilationsByDefault() {
        val older =
            MergedDiscographyTrack(
                track = testTrack("v_old", "Alpha"),
                sourceKind = TrackSourceKind.STUDIO_ALBUM,
                releaseYear = 2008,
                popularRank = 5,
                discoveryOrder = 0,
            )
        val newer =
            MergedDiscographyTrack(
                track = testTrack("v_new", "Zeta"),
                sourceKind = TrackSourceKind.SINGLE,
                releaseYear = 2025,
                popularRank = 1,
                discoveryOrder = 1,
            )
        val comp =
            MergedDiscographyTrack(
                track = testTrack("v_comp", "Greatest"),
                sourceKind = TrackSourceKind.COMPILATION,
                releaseYear = 2022,
                popularRank = null,
                discoveryOrder = 2,
            )

        val defaultPopular = DiscographyTrackMerger.sort(listOf(older, newer, comp), DiscographySort.POPULAR, includeCompilations = false)
        assertEquals(listOf("v_new", "v_old"), defaultPopular.map { it.track.videoId })

        val oldest = DiscographyTrackMerger.sort(listOf(older, newer, comp), DiscographySort.OLDEST, includeCompilations = true)
        assertEquals(listOf("v_old", "v_comp", "v_new"), oldest.map { it.track.videoId })

        val byTitle = DiscographyTrackMerger.sort(listOf(older, newer, comp), DiscographySort.TITLE, includeCompilations = true)
        assertEquals(listOf("v_old", "v_comp", "v_new"), byTitle.map { it.track.videoId })
    }

    private fun testTrack(
        videoId: String,
        title: String,
        durationSec: Int = 200,
        albumId: String = "",
    ): Track =
        Track(
            album = if (albumId.isNotEmpty()) Album(id = albumId, name = "Album") else null,
            artists = listOf(Artist(id = "UC1", name = "Artist")),
            duration = "3:20",
            durationSeconds = durationSec,
            isAvailable = true,
            isExplicit = false,
            likeStatus = null,
            thumbnails = emptyList(),
            title = title,
            videoId = videoId,
            videoType = null,
            category = null,
            feedbackTokens = null,
            resultType = null,
        )
}