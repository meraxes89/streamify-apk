package com.streamify.search

import kotlinx.coroutines.flow.StateFlow

enum class SearchEntityType {
    SONG,
    ARTIST,
    ALBUM,
    PLAYLIST,
    VIDEO,
    PODCAST,
    QUERY_HISTORY,
}

enum class CorpusSource(
    val trustWeight: Float,
) {
    LIBRARY(1.0f),
    TASTE_CORE(0.75f),
    HISTORY(0.60f),
    HARVESTED_CATALOG(0.40f),
}

enum class MatchField {
    TITLE,
    SUBTITLE,
    SECONDARY,
    ACRONYM,
}

data class SearchDocument(
    val canonicalId: String,
    val type: SearchEntityType,
    val title: String,
    val subtitle: String,
    val secondaryText: String = "",
    val source: CorpusSource,
    val affinityScore: Float = 0f,
    val lastInteractedEpochMs: Long = 0L,
    val thumbnailUrl: String? = null,
)

data class LocalSearchHit(
    val doc: SearchDocument,
    val score: Float,
    val matchField: MatchField,
    val isFuzzyMatch: Boolean,
)

data class SearchIndexStats(
    val documentCount: Int = 0,
    val ngramBucketCount: Int = 0,
    val lastBuildDurationMs: Long = 0L,
    val evictedHarvestedCount: Int = 0,
)

interface LocalSearchEngine {
    val stats: StateFlow<SearchIndexStats>

    fun search(
        query: String,
        limit: Int = 20,
        filter: SearchEntityType? = null,
    ): List<LocalSearchHit>

    suspend fun upsertBatch(docs: List<SearchDocument>)

    suspend fun removeIds(canonicalIds: Set<String>)

    suspend fun clearSource(source: CorpusSource)
}
