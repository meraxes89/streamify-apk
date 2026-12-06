package com.maxrave.simpmusic.ui.screen.other

import com.maxrave.simpmusic.viewModel.SearchType
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchScrollResetTest {
    @Test
    fun typingWhileFocusedResetsBothSuggestionsAndResults() {
        val decision =
            computeSearchScrollReset(
                previousQuery = "rock",
                currentQuery = "rock ",
                isFocused = true,
                previousSearchType = SearchType.ALL,
                currentSearchType = SearchType.ALL,
                previousSubmitted = false,
                currentSubmitted = false,
            )

        assertEquals(
            SearchScrollResetDecision(resetSuggestions = true, resetResults = true),
            decision,
        )
    }

    @Test
    fun backNavigationWithUnchangedStatePreservesScroll() {
        val decision =
            computeSearchScrollReset(
                previousQuery = "rock",
                currentQuery = "rock",
                isFocused = false,
                previousSearchType = SearchType.ALL,
                currentSearchType = SearchType.ALL,
                previousSubmitted = true,
                currentSubmitted = true,
            )

        assertEquals(
            SearchScrollResetDecision(resetSuggestions = false, resetResults = false),
            decision,
        )
    }

    @Test
    fun focusingBarWithoutTypingPreservesResultsScroll() {
        val decision =
            computeSearchScrollReset(
                previousQuery = "rock",
                currentQuery = "rock",
                isFocused = true,
                previousSearchType = SearchType.ALL,
                currentSearchType = SearchType.ALL,
                previousSubmitted = false,
                currentSubmitted = false,
            )

        assertEquals(
            SearchScrollResetDecision(resetSuggestions = false, resetResults = false),
            decision,
        )
    }

    @Test
    fun submittingSearchResetsResultsScroll() {
        val decision =
            computeSearchScrollReset(
                previousQuery = "rock",
                currentQuery = "rock",
                isFocused = true,
                previousSearchType = SearchType.ALL,
                currentSearchType = SearchType.ALL,
                previousSubmitted = false,
                currentSubmitted = true,
            )

        assertEquals(
            SearchScrollResetDecision(resetSuggestions = false, resetResults = true),
            decision,
        )
    }

    @Test
    fun switchingSearchTypeChipResetsResultsScroll() {
        val decision =
            computeSearchScrollReset(
                previousQuery = "rock",
                currentQuery = "rock",
                isFocused = false,
                previousSearchType = SearchType.ALL,
                currentSearchType = SearchType.SONGS,
                previousSubmitted = true,
                currentSubmitted = true,
            )

        assertEquals(
            SearchScrollResetDecision(resetSuggestions = false, resetResults = true),
            decision,
        )
    }
}