package com.maxrave.simpmusic.viewModel

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TasteCalibrationSelectionTest {
    @Test
    fun enforcesMinimumFiveArtistsAndFiveGenresWithNoUpperCap() {
        assertFalse(CalibrationSelectionEngine.validateSelection(artistCount = 4, genreCount = 5))
        assertFalse(CalibrationSelectionEngine.validateSelection(artistCount = 5, genreCount = 4))
        assertTrue(CalibrationSelectionEngine.validateSelection(artistCount = 5, genreCount = 5))
        assertTrue(CalibrationSelectionEngine.validateSelection(artistCount = 18, genreCount = 14))
    }

    @Test
    fun relatedArtistChainingInsertsImmediatelyAfterAnchorWithoutDuplicates() {
        val a1 = CalibrationArtistOption(ArtistId("a1"), "Anchor One")
        val a2 = CalibrationArtistOption(ArtistId("a2"), "Anchor Two")
        val r1 = CalibrationArtistOption(ArtistId("r1"), "Related Alpha")
        val r2 = CalibrationArtistOption(ArtistId("r2"), "Related Beta")

        val pool = listOf(a1, a2)
        val merged = CalibrationSelectionEngine.mergeRelatedArtists(
            currentPool = pool,
            anchorArtistId = ArtistId("a1"),
            anchorArtistName = "Anchor One",
            related = listOf(r1, r2, a2), // a2 already in pool -> not duplicated
        )

        assertEquals(listOf(ArtistId("a1"), ArtistId("r1"), ArtistId("r2"), ArtistId("a2")), merged.map { it.artistId })
        assertEquals("Anchor One", merged[1].chainedFromArtist)
        assertEquals(listOf(ArtistId("r1"), ArtistId("r2"), ArtistId("a2")), merged[0].relatedArtistIds)
    }

    @Test
    fun suggestGenresPrioritizesGenresFromSelectedArtistsAndHistory() {
        val selected = listOf(
            CalibrationArtistOption(
                artistId = ArtistId("a1"),
                name = "Artist 1",
                genres = listOf(GenreId("Synthwave"), GenreId("Indie")),
            ),
        )
        val suggested = CalibrationSelectionEngine.suggestGenresFor(
            selectedArtists = selected,
            baseGenres = CalibrationStarterCatalog.genres,
            historyGenres = setOf(GenreId("jazz")),
        )

        val topSuggested = suggested.filter { it.isSuggested }.map { it.id.value }
        assertTrue("synthwave" in topSuggested)
        assertTrue("indie" in topSuggested)
        assertTrue("jazz" in topSuggested)
        // Suggested items are sorted to the front
        val firstNonSuggestedIdx = suggested.indexOfFirst { !it.isSuggested }
        assertTrue(firstNonSuggestedIdx >= 3)
    }

    @Test
    fun toggleGenreNormalizesCaseAndStarterCatalogIsUniqueAndPopulated() {
        val once = CalibrationSelectionEngine.toggleGenre(emptyList(), GenreId("Indie"))
        assertEquals(listOf(GenreId("indie")), once)
        val twice = CalibrationSelectionEngine.toggleGenre(once, GenreId("INDIE"))
        assertTrue(twice.isEmpty())

        assertTrue(CalibrationStarterCatalog.artists.size >= 15)
        assertTrue(CalibrationStarterCatalog.genres.size >= 20)
        assertEquals(
            CalibrationStarterCatalog.artists.size,
            CalibrationStarterCatalog.artists.distinctBy { it.artistId }.size,
        )
        assertEquals(
            CalibrationStarterCatalog.genres.size,
            CalibrationStarterCatalog.genres.distinctBy { it.id.value.lowercase() }.size,
        )
    }
}
