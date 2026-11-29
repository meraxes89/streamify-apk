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
        CalibrationStarterCatalog.artists.forEach { artist ->
            assertEquals(24, artist.artistId.value.length, "Expected 24-char channel ID for ${artist.name}")
            assertTrue(artist.artistId.value.startsWith("UC"), "Expected UC prefix for ${artist.name}")
            assertFalse(artist.thumbnailUrl.isNullOrBlank(), "Expected verified artwork URL for ${artist.name}")
        }
    }

    @Test
    fun activeSearchRetainsChainedRelatedArtistsForSelectedResult() {
        val anchor = CalibrationArtistOption(ArtistId("UCRr1xG_2WIDs18a6cIiCxeA"), "Daft Punk")
        val related = listOf(
            CalibrationArtistOption(ArtistId("rel_justice"), "Justice"),
            CalibrationArtistOption(ArtistId("rel_kavinsky"), "Kavinsky"),
        )
        val pool = CalibrationSelectionEngine.mergeRelatedArtists(
            currentPool = listOf(anchor),
            anchorArtistId = anchor.artistId,
            anchorArtistName = anchor.name,
            related = related,
        )

        val displayed = CalibrationSelectionEngine.filterDisplayedArtists(
            artistPool = pool,
            searchResults = listOf(anchor),
            query = "Daft",
            selectedArtistIds = setOf(anchor.artistId),
        )
        assertEquals(
            listOf("Daft Punk", "Justice", "Kavinsky"),
            displayed.map { it.name },
        )
    }

    @Test
    fun artistStaggerOffsetAlternatesOddColumnsOnlyOnMultiColumnGrids() {
        assertEquals(listOf(0, 0, 0), (0..2).map { CalibrationSelectionEngine.artistStaggerOffsetDp(it, columnCount = 1) })
        assertEquals(listOf(0, 18, 0, 18), (0..3).map { CalibrationSelectionEngine.artistStaggerOffsetDp(it, columnCount = 2) })
        assertEquals(
            listOf(0, 18, 0, 0, 18, 0),
            (0..5).map { CalibrationSelectionEngine.artistStaggerOffsetDp(it, columnCount = 3) },
        )
        assertEquals(0, CalibrationSelectionEngine.artistStaggerOffsetDp(index = -1, columnCount = 3))
    }

    @Test
    fun genreCategoryExtractionAndFilteringPreserveOrderAndSupportSuggested() {
        val genres = listOf(
            CalibrationGenreOption(GenreId("pop"), "Pop", "Mainstream", isSuggested = true),
            CalibrationGenreOption(GenreId("synth"), "Synthwave", "Electronic", isSuggested = true),
            CalibrationGenreOption(GenreId("ambient"), "Ambient", null, isSuggested = false),
            CalibrationGenreOption(GenreId("techno"), "Techno", "Electronic", isSuggested = false),
        )

        val categories = CalibrationSelectionEngine.extractGenreFilterCategories(genres, fallbackCategory = "More")
        assertEquals(listOf("Mainstream", "Electronic", "More"), categories)

        val suggested = CalibrationSelectionEngine.filterGenresByCategory(
            genres = genres,
            activeCategory = CalibrationSelectionEngine.SUGGESTED_CATEGORY_KEY,
            fallbackCategory = "More",
        )
        assertEquals(listOf("pop", "synth"), suggested.map { it.id.value })

        val electronic = CalibrationSelectionEngine.filterGenresByCategory(
            genres = genres,
            activeCategory = "electronic",
            fallbackCategory = "More",
        )
        assertEquals(listOf("synth", "techno"), electronic.map { it.id.value })

        val fallbackMatched = CalibrationSelectionEngine.filterGenresByCategory(
            genres = genres,
            activeCategory = "More",
            fallbackCategory = "More",
        )
        assertEquals(listOf("ambient"), fallbackMatched.map { it.id.value })
    }

    @Test
    fun buildGenreSwimlanesPromotesSuggestedAndBalancesRemainingCategories() {
        val genres = CalibrationStarterCatalog.genres.mapIndexed { idx, g ->
            g.copy(isSuggested = idx < 4)
        }

        val lanes = CalibrationSelectionEngine.buildGenreSwimlanes(
            genres = genres,
            suggestedTitle = "Suggested from your artists",
            fallbackCategory = "More genres",
            activeCategory = null,
            maxStandardLanes = 3,
        )

        assertEquals(4, lanes.size)
        assertTrue(lanes.first().isSuggestedLane)
        assertEquals("Suggested from your artists", lanes.first().title)
        assertEquals(4, lanes.first().genres.size)

        val remainingLanes = lanes.drop(1)
        assertEquals(3, remainingLanes.size)
        assertTrue(remainingLanes.none { it.isSuggestedLane })
        assertTrue(remainingLanes.all { it.genres.isNotEmpty() })
        assertEquals(genres.size, lanes.sumOf { it.genres.size })

        val filteredLanes = CalibrationSelectionEngine.buildGenreSwimlanes(
            genres = genres,
            suggestedTitle = "Suggested from your artists",
            fallbackCategory = "More genres",
            activeCategory = "Electronic",
        )
        assertEquals(1, filteredLanes.size)
        assertEquals("Electronic", filteredLanes.first().title)
        assertTrue(filteredLanes.first().genres.all { it.category == "Electronic" })
    }
}
