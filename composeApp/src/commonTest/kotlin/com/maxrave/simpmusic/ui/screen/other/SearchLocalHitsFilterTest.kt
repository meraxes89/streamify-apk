package com.maxrave.simpmusic.ui.screen.other

import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.streamify.search.CorpusSource
import com.streamify.search.LocalSearchHit
import com.streamify.search.MatchField
import com.streamify.search.SearchDocument
import com.streamify.search.SearchEntityType
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchLocalHitsFilterTest {
    private fun hit(
        id: String,
        type: SearchEntityType = SearchEntityType.SONG,
        source: CorpusSource = CorpusSource.LIBRARY,
    ): LocalSearchHit =
        LocalSearchHit(
            doc =
                SearchDocument(
                    canonicalId = id,
                    type = type,
                    title = "Title $id",
                    subtitle = "Artist",
                    source = source,
                ),
            score = 1f,
            matchField = MatchField.TITLE,
            isFuzzyMatch = false,
        )

    private fun ytSong(videoId: String): SongsResult =
        SongsResult(
            album = null,
            artists = null,
            category = null,
            duration = null,
            durationSeconds = null,
            feedbackTokens = null,
            isExplicit = null,
            resultType = null,
            thumbnails = null,
            title = "Song $videoId",
            videoId = videoId,
            videoType = null,
            year = "",
        )

    @Test
    fun excludesQueryHistoryAndCapsToThreeWhenOffline() {
        val hits =
            listOf(
                hit("q1", type = SearchEntityType.QUERY_HISTORY, source = CorpusSource.HISTORY),
                hit("s1", source = CorpusSource.LIBRARY),
                hit("s2", source = CorpusSource.HARVESTED_CATALOG),
                hit("s3", source = CorpusSource.HISTORY),
                hit("s4", source = CorpusSource.LIBRARY),
            )

        val filtered = filterVisibleLocalSearchHits(hits, suggestYTItems = emptyList())
        assertEquals(listOf("s1", "s2", "s3"), filtered.map { it.doc.canonicalId })
    }

    @Test
    fun filtersHarvestedAndDeduplicatesWhenLiveSuggestionsExist() {
        val hits =
            listOf(
                hit("yt1", source = CorpusSource.LIBRARY),
                hit("harv1", source = CorpusSource.HARVESTED_CATALOG),
                hit("taste1", source = CorpusSource.TASTE_CORE),
                hit("lib1", source = CorpusSource.LIBRARY),
                hit("hist1", source = CorpusSource.HISTORY),
            )

        val filtered = filterVisibleLocalSearchHits(hits, suggestYTItems = listOf(ytSong("yt1")))
        assertEquals(listOf("lib1", "hist1"), filtered.map { it.doc.canonicalId })
    }
}