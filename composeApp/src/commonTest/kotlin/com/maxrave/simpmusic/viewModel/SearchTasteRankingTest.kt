package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.mood.Mood
import com.maxrave.domain.data.model.mood.MoodItem
import com.maxrave.domain.data.model.mood.MoodSection
import com.streamify.brain.api.GenreId
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTasteRankingTest {
    @Test
    fun rankMoodSectionsByTastePromotesPreferredGenresAndPreservesTieOrder() {
        val mood = Mood(
            sections = listOf(
                MoodSection(
                    title = "Genres",
                    items = listOf(
                        MoodItem(title = "Pop", params = "p_pop", stripeColor = 0L),
                        MoodItem(title = "  Indie Rock ", params = "p_indie", stripeColor = 1L),
                        MoodItem(title = "Jazz", params = "p_jazz", stripeColor = 2L),
                        MoodItem(title = "Ambient", params = "p_ambient", stripeColor = 3L),
                    ),
                ),
            ),
        )

        val scores = mapOf(
            GenreId("jazz") to 0.4,
            GenreId("indie rock") to 0.9,
        )

        val ranked = rankMoodSectionsByTaste(mood) { genreId -> scores[genreId] ?: 0.0 }

        assertEquals(
            listOf("  Indie Rock ", "Jazz", "Pop", "Ambient"),
            ranked.sections.single().items.map { it.title },
        )
    }
}
