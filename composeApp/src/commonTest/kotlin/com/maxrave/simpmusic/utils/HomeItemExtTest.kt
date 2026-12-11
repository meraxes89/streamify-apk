package com.maxrave.simpmusic.utils

import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.simpmusic.extension.resolveShimmerActive
import com.streamify.brain.api.HomeShelf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeItemExtTest {

    private fun shelf(title: String, itemsPerColumn: Int? = null): HomeItem = HomeItem(
        contents = emptyList(),
        title = title,
        itemsPerColumn = itemsPerColumn,
    )

    @Test
    fun withQuickPicksArtistsTrimmedDropsLastCreditAndNulls() {
        fun content(title: String, artists: List<Artist>?): Content = Content(
            album = null,
            artists = artists,
            description = null,
            isExplicit = null,
            playlistId = null,
            browseId = null,
            thumbnails = emptyList(),
            title = title,
            videoId = "v_$title",
            views = null,
        )
        val shelf = HomeItem(
            contents =
                listOf(
                    content("trio", listOf(Artist("1", "A"), Artist("2", "B"), Artist("3", "C"))),
                    content("solo", listOf(Artist("1", "A"))),
                    content("none", null),
                    null,
                ),
            title = "Quick picks",
            itemsPerColumn = 4,
        )

        val trimmed = shelf.withQuickPicksArtistsTrimmed()

        assertEquals(3, trimmed.contents.size)
        assertEquals(listOf("A", "B"), trimmed.contents[0]?.artists?.map { it.name })
        assertEquals(listOf("A"), trimmed.contents[1]?.artists?.map { it.name })
        assertEquals(null, trimmed.contents[2]?.artists)
        // Original shelf is untouched (pure transform).
        assertEquals(3, shelf.contents[0]?.artists?.size)
    }

    @Test
    fun pinQuickPicksToTopIgnoresOtherFourRowSongShelves() {
        val listenAgain = shelf("Listen again")
        val trendingSongs = shelf("Trending songs", itemsPerColumn = 4)
        val quickPicks = shelf("Quick picks", itemsPerColumn = 4)

        val pinned = listOf(listenAgain, trendingSongs, quickPicks).pinQuickPicksToTop("Quick picks")

        assertEquals(listOf("Quick picks", "Listen again", "Trending songs"), pinned.map { it.title })
        assertTrue(trendingSongs.isQuickPicksShelf("Quick picks"))
        assertFalse(trendingSongs.isExactQuickPicksShelf("Quick picks"))
    }

    @Test
    fun pinQuickPicksToTopMatchesLocalizedTitle() {
        val listenAgain = shelf("Listen again")
        val localized = shelf("Sélection Rapide", itemsPerColumn = 4)

        val pinned = listOf(listenAgain, localized).pinQuickPicksToTop("Sélection Rapide")

        assertEquals(listOf("Sélection Rapide", "Listen again"), pinned.map { it.title })
    }

    @Test
    fun pinQuickPicksToTopLeavesOrderUnchangedWhenQuickPicksMissing() {
        val listenAgain = shelf("Listen again")
        val heardInShorts = shelf("Heard in Shorts", itemsPerColumn = 4)

        val pinned = listOf(listenAgain, heardInShorts).pinQuickPicksToTop("Quick picks")

        assertEquals(listOf("Listen again", "Heard in Shorts"), pinned.map { it.title })
    }

    @Test
    fun filterForHybridBelowBrainDropsQuickPicksAndMatchingTitles() {
        val brainShelves = listOf(
            HomeShelf.QuickPicksShelf(id = "qp", title = "Brain Picks", items = emptyList()),
            HomeShelf.NewReleasesShelf(id = "nr", title = "New releases", items = emptyList()),
        )
        val homeItems = listOf(
            shelf("Quick picks", itemsPerColumn = 4),
            shelf("Trending songs", itemsPerColumn = 4),
            shelf("new releases "),
            shelf("Listen again"),
        )

        val filtered = homeItems.filterForHybridBelowBrain(brainShelves, quickPicksTitle = "Quick picks")

        assertEquals(listOf("Trending songs", "Listen again"), filtered.map { it.title })
    }

    @Test
    fun filterForHybridBelowBrainKeepsAllWhenBrainShelvesEmpty() {
        val homeItems = listOf(
            shelf("Quick picks", itemsPerColumn = 4),
            shelf("Listen again"),
        )

        val filtered = homeItems.filterForHybridBelowBrain(emptyList(), quickPicksTitle = "Quick picks")

        assertEquals(homeItems, filtered)
    }

    @Test
    fun appendDeduplicatedDropsDuplicatesAndKeepsQuickPicksPinned() {
        val initial = listOf(
            shelf("Quick picks", itemsPerColumn = 4),
            shelf("Listen again"),
        )
        val page1 = listOf(
            shelf("Listen again "),
            shelf("Forgotten favorites"),
            shelf("Quick picks", itemsPerColumn = 4),
        )

        val merged = initial.appendDeduplicated(page1, quickPicksTitle = "Quick picks")

        assertEquals(listOf("Quick picks", "Listen again", "Forgotten favorites"), merged.map { it.title })
    }

    @Test
    fun shouldResetHomeScrollToTopResetsOnlyWhenBrainArrivesBeforeUserScroll() {
        assertTrue(
            shouldResetHomeScrollToTop(
                hasBrainShelves = true,
                userHasScrolled = false,
                firstVisibleItemIndex = 4,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertTrue(
            shouldResetHomeScrollToTop(
                hasBrainShelves = true,
                userHasScrolled = false,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 24,
            ),
        )
        assertFalse(
            shouldResetHomeScrollToTop(
                hasBrainShelves = false,
                userHasScrolled = false,
                firstVisibleItemIndex = 4,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertFalse(
            shouldResetHomeScrollToTop(
                hasBrainShelves = true,
                userHasScrolled = true,
                firstVisibleItemIndex = 4,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertFalse(
            shouldResetHomeScrollToTop(
                hasBrainShelves = true,
                userHasScrolled = false,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
            ),
        )
    }

    @Test
    fun resolveHomeBarExpandedFollowsScrollDirectionPastTop() {
        assertTrue(resolveHomeBarExpanded(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0, isScrollingUp = false))
        assertFalse(resolveHomeBarExpanded(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 40, isScrollingUp = false))
        assertFalse(resolveHomeBarExpanded(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0, isScrollingUp = false))
        assertTrue(resolveHomeBarExpanded(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 120, isScrollingUp = true))
    }

    @Test
    fun shouldCaptureHomeChipBackdropSkipsDuringLoadingAndTransitions() {
        assertTrue(
            shouldCaptureHomeChipBackdrop(
                windowBackdropPresent = false,
                liquidGlassEnabled = true,
                interactiveReady = true,
                transitionRunning = false,
                isLoading = false,
            ),
        )
        assertFalse(
            shouldCaptureHomeChipBackdrop(
                windowBackdropPresent = false,
                liquidGlassEnabled = true,
                interactiveReady = true,
                transitionRunning = false,
                isLoading = true,
            ),
        )
        assertFalse(
            shouldCaptureHomeChipBackdrop(
                windowBackdropPresent = true,
                liquidGlassEnabled = true,
                interactiveReady = true,
                transitionRunning = false,
                isLoading = false,
            ),
        )
        assertFalse(
            shouldCaptureHomeChipBackdrop(
                windowBackdropPresent = false,
                liquidGlassEnabled = true,
                interactiveReady = false,
                transitionRunning = false,
                isLoading = false,
            ),
        )
        assertFalse(
            shouldCaptureHomeChipBackdrop(
                windowBackdropPresent = false,
                liquidGlassEnabled = true,
                interactiveReady = true,
                transitionRunning = true,
                isLoading = false,
            ),
        )
    }

    @Test
    fun resolveShimmerActiveRequiresInteractiveReadyResumedAndMotionEnabled() {
        assertTrue(resolveShimmerActive(interactiveReady = true, reduceMotion = false, isResumed = true))
        assertFalse(resolveShimmerActive(interactiveReady = false, reduceMotion = false, isResumed = true))
        assertFalse(resolveShimmerActive(interactiveReady = true, reduceMotion = true, isResumed = true))
        assertFalse(resolveShimmerActive(interactiveReady = true, reduceMotion = false, isResumed = false))
    }

    @Test
    fun resolveQuickPicksGridMetricsScalesThumbnailsWithWidthAndTightensRowHeight() {
        val narrowPhone = resolveQuickPicksGridMetrics(containerWidthDp = 330f, isCompactPlatform = true)
        val widePhone = resolveQuickPicksGridMetrics(containerWidthDp = 420f, isCompactPlatform = true)
        val desktop = resolveQuickPicksGridMetrics(containerWidthDp = 1000f, isCompactPlatform = false)
        val debug = resolveQuickPicksGridMetrics(containerWidthDp = 380f, isCompactPlatform = true, showDebugScores = true)

        assertEquals(50f, narrowPhone.thumbSizeDp)
        assertEquals(58f, widePhone.thumbSizeDp)
        assertEquals(60f, desktop.thumbSizeDp)
        assertTrue(widePhone.gridHeightDp > narrowPhone.gridHeightDp)
        assertTrue(debug.gridHeightDp > widePhone.gridHeightDp)
        // Exact 4 rows * (thumb + 8dp padding) + 3 * 2dp row spacing
        assertEquals(4f * (50f + 8f) + 6f, narrowPhone.gridHeightDp)
    }
}
