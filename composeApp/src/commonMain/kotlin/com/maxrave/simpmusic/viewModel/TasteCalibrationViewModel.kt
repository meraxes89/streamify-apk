package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.LibraryPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CalibrationStep {
    ARTISTS,
    GENRES,
}

data class CalibrationArtistOption(
    val artistId: ArtistId,
    val name: String,
    val thumbnailUrl: String? = null,
    val genres: List<GenreId> = emptyList(),
    val relatedArtistIds: List<ArtistId> = emptyList(),
    val chainedFromArtist: String? = null,
)

data class CalibrationGenreOption(
    val id: GenreId,
    val label: String,
    val category: String? = null,
    val isSuggested: Boolean = false,
)

data class CalibrationGenreLane(
    val id: String,
    val title: String,
    val isSuggestedLane: Boolean,
    val genres: List<CalibrationGenreOption>,
)

data class TasteCalibrationUiState(
    val step: CalibrationStep = CalibrationStep.ARTISTS,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val artistPool: List<CalibrationArtistOption> = CalibrationStarterCatalog.artists,
    val searchResults: List<CalibrationArtistOption> = emptyList(),
    val selectedArtists: List<CalibrationArtistOption> = emptyList(),
    val genrePool: List<CalibrationGenreOption> = CalibrationStarterCatalog.genres,
    val selectedGenres: List<GenreId> = emptyList(),
    val activeGenreCategory: String? = null,
    val lastAddedAnchorId: ArtistId? = null,
    val minArtists: Int = 5,
    val minGenres: Int = 5,
    val isSaving: Boolean = false,
    val isEditMode: Boolean = false,
    val errorMessage: String? = null,
    val hasGenericSaveError: Boolean = false,
) {
    val selectedArtistIds: Set<ArtistId>
        get() = selectedArtists.mapTo(HashSet()) { it.artistId }

    val selectedGenreIds: Set<GenreId>
        get() = selectedGenres.mapTo(HashSet()) { GenreId(it.value.trim().lowercase()) }

    val displayedArtists: List<CalibrationArtistOption>
        get() = CalibrationSelectionEngine.filterDisplayedArtists(
            artistPool = artistPool,
            searchResults = searchResults,
            query = searchQuery,
            selectedArtistIds = selectedArtistIds,
        )

    val canContinueToGenres: Boolean
        get() = selectedArtists.size >= minArtists

    val canFinish: Boolean
        get() = CalibrationSelectionEngine.validateSelection(
            artistCount = selectedArtists.size,
            genreCount = selectedGenres.size,
            minArtists = minArtists,
            minGenres = minGenres,
        ) && !isSaving
}

sealed interface TasteCalibrationIntent {
    data class SelectStep(val step: CalibrationStep) : TasteCalibrationIntent
    data class UpdateSearchQuery(val query: String) : TasteCalibrationIntent
    data class ToggleArtist(val artist: CalibrationArtistOption) : TasteCalibrationIntent
    data class ToggleGenre(val genreId: GenreId) : TasteCalibrationIntent
    data class SelectGenreCategory(val category: String?) : TasteCalibrationIntent
    data object NextStep : TasteCalibrationIntent
    data object PreviousStep : TasteCalibrationIntent
    data object Submit : TasteCalibrationIntent
    data object ClearError : TasteCalibrationIntent
}

sealed interface TasteCalibrationEffect {
    data object CalibrationSaved : TasteCalibrationEffect
}

/**
 * Pure selection, chaining, suggestion, swimlane, and validation rules for Taste Calibration.
 * Kept framework-free so `commonTest` can verify all onboarding behaviors deterministically.
 */
object CalibrationSelectionEngine {
    const val SUGGESTED_CATEGORY_KEY = "__suggested__"
    const val DEFAULT_ARTIST_STAGGER_DP = 18

    fun artistStaggerOffsetDp(
        index: Int,
        columnCount: Int,
        staggerDp: Int = DEFAULT_ARTIST_STAGGER_DP,
    ): Int {
        if (columnCount <= 1 || staggerDp <= 0 || index < 0) return 0
        val col = index % columnCount
        return if (col % 2 == 1) staggerDp else 0
    }

    fun extractGenreFilterCategories(
        genres: List<CalibrationGenreOption>,
        fallbackCategory: String,
    ): List<String> {
        val seen = LinkedHashSet<String>()
        for (g in genres) {
            val cat = g.category?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackCategory
            seen.add(cat)
        }
        return seen.toList()
    }

    fun filterGenresByCategory(
        genres: List<CalibrationGenreOption>,
        activeCategory: String?,
        fallbackCategory: String,
    ): List<CalibrationGenreOption> {
        val filter = activeCategory?.trim()?.takeIf { it.isNotEmpty() } ?: return genres
        if (filter == SUGGESTED_CATEGORY_KEY) {
            return genres.filter { it.isSuggested }
        }
        return genres.filter { g ->
            val cat = g.category?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackCategory
            cat.equals(filter, ignoreCase = true)
        }
    }

    /**
     * Organizes genres into balanced horizontal floating swimlanes:
     * suggested artist/history matches lead in Lane 0, followed by contiguous category groups
     * packed across [maxStandardLanes] so no lane collapses to a single orphan pill.
     */
    fun buildGenreSwimlanes(
        genres: List<CalibrationGenreOption>,
        suggestedTitle: String,
        fallbackCategory: String,
        activeCategory: String? = null,
        maxStandardLanes: Int = 3,
    ): List<CalibrationGenreLane> {
        val filtered = filterGenresByCategory(genres, activeCategory, fallbackCategory)
        if (filtered.isEmpty()) return emptyList()

        if (activeCategory != null) {
            val laneTitle = if (activeCategory == SUGGESTED_CATEGORY_KEY) suggestedTitle else activeCategory
            return listOf(
                CalibrationGenreLane(
                    id = "filtered_${laneTitle.lowercase()}",
                    title = laneTitle,
                    isSuggestedLane = activeCategory == SUGGESTED_CATEGORY_KEY,
                    genres = filtered,
                ),
            )
        }

        val lanes = ArrayList<CalibrationGenreLane>()
        val suggested = filtered.filter { it.isSuggested }
        if (suggested.isNotEmpty()) {
            lanes.add(
                CalibrationGenreLane(
                    id = "suggested",
                    title = suggestedTitle,
                    isSuggestedLane = true,
                    genres = suggested,
                ),
            )
        }

        val remaining = filtered.filterNot { it.isSuggested }
        if (remaining.isEmpty()) return lanes

        val byCategory = LinkedHashMap<String, MutableList<CalibrationGenreOption>>()
        for (option in remaining) {
            val key = option.category?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackCategory
            byCategory.getOrPut(key) { ArrayList() }.add(option)
        }

        val laneCap = maxStandardLanes.coerceIn(1, byCategory.size)
        val buckets = Array(laneCap) { ArrayList<CalibrationGenreOption>() }
        val bucketCategories = Array(laneCap) { LinkedHashSet<String>() }

        // Assign larger categories first to the currently lightest lane to keep horizontal lengths balanced.
        val sortedCategories = byCategory.entries.sortedByDescending { it.value.size }
        for ((cat, items) in sortedCategories) {
            val lightestIdx = buckets.indices.minByOrNull { buckets[it].size } ?: 0
            buckets[lightestIdx].addAll(items)
            bucketCategories[lightestIdx].add(cat)
        }

        for (i in buckets.indices) {
            val items = buckets[i]
            if (items.isEmpty()) continue
            val title = bucketCategories[i].take(3).joinToString(" · ")
            lanes.add(
                CalibrationGenreLane(
                    id = "lane_$i",
                    title = title,
                    isSuggestedLane = false,
                    genres = items,
                ),
            )
        }
        return lanes
    }

    fun validateSelection(
        artistCount: Int,
        genreCount: Int,
        minArtists: Int = 5,
        minGenres: Int = 5,
    ): Boolean = artistCount >= minArtists && genreCount >= minGenres

    fun toggleArtist(
        current: List<CalibrationArtistOption>,
        artist: CalibrationArtistOption,
    ): Pair<List<CalibrationArtistOption>, Boolean> {
        val exists = current.any { it.artistId == artist.artistId }
        return if (exists) {
            current.filterNot { it.artistId == artist.artistId } to false
        } else {
            (current + artist) to true
        }
    }

    fun toggleGenre(
        current: List<GenreId>,
        genreId: GenreId,
    ): List<GenreId> {
        val normalized = normalizeGenre(genreId)
        val exists = current.any { normalizeGenre(it) == normalized }
        return if (exists) {
            current.filterNot { normalizeGenre(it) == normalized }
        } else {
            current + normalized
        }
    }

    /**
     * Inserts related artists right next to [anchorArtistId] in the grid (Spotify Taste
     * Onboarding pattern) without dislodging previously placed items.
     */
    fun mergeRelatedArtists(
        currentPool: List<CalibrationArtistOption>,
        anchorArtistId: ArtistId,
        anchorArtistName: String,
        related: List<CalibrationArtistOption>,
        maxInsert: Int = 4,
    ): List<CalibrationArtistOption> {
        if (related.isEmpty()) return currentPool
        val existingIds = currentPool.mapTo(HashSet()) { it.artistId }
        val toInsert = related
            .filter { it.artistId != anchorArtistId && it.artistId !in existingIds }
            .distinctBy { it.artistId }
            .take(maxInsert)
            .map { it.copy(chainedFromArtist = anchorArtistName) }

        val updatedPool = currentPool.map { item ->
            if (item.artistId == anchorArtistId) {
                val relIds = (item.relatedArtistIds + related.map { it.artistId }).distinct()
                item.copy(relatedArtistIds = relIds)
            } else {
                item
            }
        }

        if (toInsert.isEmpty()) return updatedPool

        val anchorIdx = updatedPool.indexOfFirst { it.artistId == anchorArtistId }
        val insertAt = if (anchorIdx >= 0) anchorIdx + 1 else updatedPool.size
        return buildList(updatedPool.size + toInsert.size) {
            addAll(updatedPool.subList(0, insertAt))
            addAll(toInsert)
            addAll(updatedPool.subList(insertAt, updatedPool.size))
        }
    }

    fun suggestGenresFor(
        selectedArtists: List<CalibrationArtistOption>,
        baseGenres: List<CalibrationGenreOption>,
        historyGenres: Set<GenreId> = emptySet(),
    ): List<CalibrationGenreOption> {
        val inferred = LinkedHashSet<String>()
        selectedArtists.forEach { artist ->
            artist.genres.forEach { g ->
                val clean = g.value.trim().lowercase()
                if (clean.isNotEmpty()) inferred.add(clean)
            }
        }
        historyGenres.forEach { g ->
            val clean = g.value.trim().lowercase()
            if (clean.isNotEmpty()) inferred.add(clean)
        }

        return baseGenres
            .map { option ->
                val norm = option.id.value.trim().lowercase()
                val labelNorm = option.label.trim().lowercase()
                val isSuggested = inferred.any { key ->
                    norm == key || labelNorm == key || norm.contains(key) || key.contains(norm)
                }
                option.copy(isSuggested = isSuggested)
            }
            .sortedByDescending { it.isSuggested }
    }

    fun filterDisplayedArtists(
        artistPool: List<CalibrationArtistOption>,
        searchResults: List<CalibrationArtistOption>,
        query: String,
        selectedArtistIds: Set<ArtistId>,
    ): List<CalibrationArtistOption> {
        val q = query.trim()
        if (q.isEmpty()) return artistPool

        val poolById = artistPool.associateBy { it.artistId }
        val localMatches = artistPool.filter { it.name.contains(q, ignoreCase = true) }
        val merged = LinkedHashMap<ArtistId, CalibrationArtistOption>()

        fun addWithChained(candidate: CalibrationArtistOption) {
            val resolved = poolById[candidate.artistId] ?: candidate
            if (resolved.artistId !in merged) {
                merged[resolved.artistId] = resolved
            }
            if (resolved.artistId in selectedArtistIds) {
                artistPool
                    .filter { it.chainedFromArtist == resolved.name && it.artistId !in merged }
                    .forEach { chained -> merged[chained.artistId] = chained }
            }
        }

        searchResults.forEach(::addWithChained)
        localMatches.forEach(::addWithChained)
        return merged.values.toList()
    }

    private fun normalizeGenre(genreId: GenreId): GenreId =
        GenreId(genreId.value.trim().lowercase())
}

object CalibrationStarterCatalog {
    val artists: List<CalibrationArtistOption> = listOf(
        CalibrationArtistOption(
            artistId = ArtistId("UClmXPfaYhXOYsNn_QUyheWQ"),
            name = "Ed Sheeran",
            thumbnailUrl = "https://lh3.googleusercontent.com/jQoBIAS6JjFGpcqQY1M_Mh3AasOvFENCdVRxkgax1a0K6qiq7AgE3MbJ6Jtt-Jndcarvoawmrg66KTny=w120-h120-p-l90-rj",
            genres = listOf(GenreId("pop"), GenreId("acoustic")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UClYV6hHlupm_S_ObS1W-DYw"),
            name = "The Weeknd",
            thumbnailUrl = "https://lh3.googleusercontent.com/U-SAmNOu4TynE818gLCfKsuHZ0U5YNEtO9mrjSI9WCCKERs98LzrCal5kajBBTQNwdcisoB2Bn-pHp4=w120-h120-p-l90-rj",
            genres = listOf(GenreId("r&b"), GenreId("synthwave"), GenreId("pop")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCDxKh1gFWeYsqePvgVzmPoQ"),
            name = "Arijit Singh",
            thumbnailUrl = "https://lh3.googleusercontent.com/W_yOqnKSDYyeVOY_AsXhuAtb6rW3vCL3GtJ9DA1GxWOrJfyeSOqzvTv_TkFHijdkVPXWutASBlRFPg=w120-h120-p-l90-rj",
            genres = listOf(GenreId("bollywood"), GenreId("acoustic")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UC0076UMUgEng8HORUw_MYHA"),
            name = "Ariana Grande",
            thumbnailUrl = "https://yt3.googleusercontent.com/DU6Kpr5TYKcW6QHvMnsJau5_8QSuix8LCLtf5UEaziZZdXw8SxvcxJ9YWmVIQuzhg2R-MVHYgjdGCQ=w120-h120-p-l90-rj",
            genres = listOf(GenreId("pop"), GenreId("r&b")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCPC0L1d253x-KuMNwa05TpA"),
            name = "Taylor Swift",
            thumbnailUrl = "https://yt3.googleusercontent.com/RCpTA6EXJQyjVFDosWOKa2SMmqkua_lA9mHPDWWciLwgqpZLz-k8rXWRF_367trrQ7up9BUwCbk6kRk=w120-h120-p-l90-rj",
            genres = listOf(GenreId("pop"), GenreId("indie")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCU6cE7pdJPc6DU2jSrKEsdQ"),
            name = "Drake",
            thumbnailUrl = "https://yt3.googleusercontent.com/MxNjcRJ-uK4Xvx7u90IhEFLQM8x9LIGTA9VCKHq5U4Wn2jOgiWaMtg-qz329SIzqnCyhdCCB3MpdAGs=w120-h120-p-l90-rj",
            genres = listOf(GenreId("hip-hop"), GenreId("r&b"), GenreId("trap")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UC9vrvNSL3xcWGSkV86REBSg"),
            name = "BTS",
            thumbnailUrl = "https://lh3.googleusercontent.com/8rsLpP6VJjt-yTN8ZG5rY-qt2aCC-IYMWmVkk7qa8c5vrjO6zetKSgwO2QknHI3FtWl6Zannp2VsQ5o=w120-h120-l90-rj",
            genres = listOf(GenreId("k-pop"), GenreId("pop")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCIaFw5VBEK8qaW6nRpx_qnw"),
            name = "Coldplay",
            thumbnailUrl = "https://lh3.googleusercontent.com/IOKuXtp8PCQ_Fc-vaRKm3sKIXBxFV51gZheLTH5br-YGnWHFQf_Jywcuk7wbprYRoEbQyS_XZY6-nMJX=w120-h120-p-l90-rj",
            genres = listOf(GenreId("alt rock"), GenreId("rock"), GenreId("pop")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCtJe0RYzgPddQXKtWduxz_w"),
            name = "A.R. Rahman",
            thumbnailUrl = "https://yt3.googleusercontent.com/vHMOuDn8gr3SW9Pm8yFgmtYzM5kj4ayng5HKRjW0OyjG9mPK923XMVtTZTt4NUG_1aemWNLSQ27zjtA=w120-h120-l90-rj",
            genres = listOf(GenreId("bollywood"), GenreId("classical"), GenreId("ambient")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCGz-eguN8tcic5kUG4s1ZgA"),
            name = "Tame Impala",
            thumbnailUrl = "https://lh3.googleusercontent.com/onR0ZnuFE6PwBeNwMiaTQHtz5vIbEIV8GJwDj8nEmOHuOvUj0efwFdAtXpfCOnpm-4GBl1IMgmtUNw=w120-h120-p-l90-rj",
            genres = listOf(GenreId("indie"), GenreId("synthwave"), GenreId("alt rock")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCERrDZ8oN0U_n9MphMKERcg"),
            name = "Billie Eilish",
            thumbnailUrl = "https://lh3.googleusercontent.com/tQC4rOL6xz6FhmFr0ggQExxyGbYSOsyveXVSnPBh2WjEyIzQ9pMHablLJ-0GlMBrLBlBrbWQGmzrV6KN=w120-h120-p-l90-rj",
            genres = listOf(GenreId("pop"), GenreId("indie"), GenreId("electronic")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCprAFmT0C6O4X0ToEXpeFTQ"),
            name = "Kendrick Lamar",
            thumbnailUrl = "https://yt3.googleusercontent.com/uB8Magh99SvDyT_mcDYeNYxlVZ_F9WN-cJtAFMHw_Q-_N_8y5-uZiay8-EZSKKloNoWxymBzVehSF4PN=w120-h120-p-l90-rj",
            genres = listOf(GenreId("hip-hop"), GenreId("neo-soul")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCiY3z8HAGD6BlSNKVn2kSvQ"),
            name = "Bad Bunny",
            thumbnailUrl = "https://yt3.googleusercontent.com/ploU_4iWpDoJlX3FOlwwd_yQcex0I8A0_665lePXAEBbNp1zn5g42eNwg5Q7lvYc2mG2--UNIYcIhww=w120-h120-p-l90-rj",
            genres = listOf(GenreId("latin"), GenreId("reggaeton")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCJ2m-WpROlZCiZZID9r7NSQ"),
            name = "Diljit Dosanjh",
            thumbnailUrl = "https://yt3.googleusercontent.com/7EYXXMXY594V8y4sZT2aawmdKgDAGTu5jNm9C-HpR3jY9cZJ0NMxS__nZKBdWZ1PUpJPjc2BAA=w120-h120-l90-rj",
            genres = listOf(GenreId("punjabi"), GenreId("pop")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCRr1xG_2WIDs18a6cIiCxeA"),
            name = "Daft Punk",
            thumbnailUrl = "https://lh3.googleusercontent.com/qLhu6Py_4_xoBsoubKQsXlhOQGqU9YU1ZRAbFusF0LlrPkXbbpu7bEh-k_ZtE4JwLgubvucAQqcK1hRk=w120-h120-p-l90-rj",
            genres = listOf(GenreId("electronic"), GenreId("house"), GenreId("synthwave")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UC8Yu1_yfN5qPh601Y4btsYw"),
            name = "Arctic Monkeys",
            thumbnailUrl = "https://yt3.googleusercontent.com/kbPRnnOmWPXIb35ygxKvXt2a_745AVUkAUeFMqOUxbKx8T_I0f1JUfK3G43-_xUldK16-KrU2cj43i0=w120-h120-p-l90-rj",
            genres = listOf(GenreId("indie"), GenreId("rock"), GenreId("alt rock")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCeKDV9JgivrXehVluw5bKFA"),
            name = "SZA",
            thumbnailUrl = "https://lh3.googleusercontent.com/c-ILO8kXxjY6HhqSkoClWPUtPfHYQW6iHr51EiQOaZiUZ7IZr_WwwkyqclAOFyZgLpC3R0dPXuZiRt0=w120-h120-p-l90-rj",
            genres = listOf(GenreId("r&b"), GenreId("neo-soul")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCvA7ExlBsBUb5XQEYzJC1ww"),
            name = "Fred again..",
            thumbnailUrl = "https://lh3.googleusercontent.com/A_RYzbdTf179VgAVX6dbbviS9Ff6ryikolaxwOtMFDctcvuo7JWPS_OZtS7N77eS7WNwaWYjOnhNX7g=w120-h120-p-l90-rj",
            genres = listOf(GenreId("electronic"), GenreId("house"), GenreId("ambient")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCxgN32UVVztKAQd2HkXzBtw"),
            name = "Linkin Park",
            thumbnailUrl = "https://lh3.googleusercontent.com/uE72emEZFH3TVtCZoIFYKmnf7vsb42RYQxb4X-lonyqPQuS_mLtKpLfBQ5JdHwUijfQo06BtSB7LoQ=w120-h120-p-l90-rj",
            genres = listOf(GenreId("rock"), GenreId("metal"), GenreId("alt rock")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCfp03WF5o4epbVJpSIr4Rag"),
            name = "KR\$NA",
            thumbnailUrl = "https://yt3.ggpht.com/ytc/AIdro_n00p_ZePoxDQQ9m1fOAv5f6CPy-GyG97eU5hKHI3wX5cM=w120-h120-l90-rj",
            genres = listOf(GenreId("desi hip-hop"), GenreId("hip-hop")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCr61sufuLt7_eB7ak1bXHIg"),
            name = "Burna Boy",
            thumbnailUrl = "https://lh3.googleusercontent.com/_QE_u2AbzzmENeNq9ixrSpB_dZHCgX1sX9_4NAzGIWTR8Gd6jHpGcUZlmG4ZjA97F7pHrErkFOdNfw=w120-h120-p-l90-rj",
            genres = listOf(GenreId("afrobeats"), GenreId("r&b")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCxRuL2yOu2ydTJNZuYdU0qg"),
            name = "Norah Jones",
            thumbnailUrl = "https://yt3.googleusercontent.com/DizkvLuVeCKfsX4122BqXErnTYdTKiAyzEGo2Z2l0EEHuTcHmckngGWMU2hvl_wxJFIFZL1CMwZZgRE=w120-h120-p-l90-rj",
            genres = listOf(GenreId("jazz"), GenreId("folk"), GenreId("soul")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCxQQET-tQsC4cwzLow9ZsuQ"),
            name = "Nujabes",
            thumbnailUrl = "https://lh3.googleusercontent.com/QXgAPLxZ7l1Iz_ANq6PnYytjed9UpcGGKFCAtgr_xtvhV1qslEa1EQHvxCSZySOGjtgEQuC9v-QP_AA_=w120-h120-p-l90-rj",
            genres = listOf(GenreId("lo-fi"), GenreId("hip-hop"), GenreId("jazz")),
        ),
        CalibrationArtistOption(
            artistId = ArtistId("UCI6B8NkZKqlFWoiC_xE-hzA"),
            name = "YOASOBI",
            thumbnailUrl = "https://yt3.googleusercontent.com/8BbiNyyI7TOxlf0x0R-4JZB8x7cw-ML-yOjF8QW8rHSrViZacf-AqD-eqg2ccvbYr5C9URAa_vTJI3k=w120-h120-p-l90-rj",
            genres = listOf(GenreId("j-pop"), GenreId("electronic")),
        ),
    )

    val genres: List<CalibrationGenreOption> = listOf(
        CalibrationGenreOption(GenreId("pop"), "Pop", "Mainstream"),
        CalibrationGenreOption(GenreId("indie"), "Indie", "Alternative"),
        CalibrationGenreOption(GenreId("hip-hop"), "Hip-Hop", "Hip-Hop"),
        CalibrationGenreOption(GenreId("r&b"), "R&B", "Soul & R&B"),
        CalibrationGenreOption(GenreId("electronic"), "Electronic", "Electronic"),
        CalibrationGenreOption(GenreId("lo-fi"), "Lo-Fi", "Chill"),
        CalibrationGenreOption(GenreId("synthwave"), "Synthwave", "Electronic"),
        CalibrationGenreOption(GenreId("bollywood"), "Bollywood", "Regional"),
        CalibrationGenreOption(GenreId("desi hip-hop"), "Desi Hip-Hop", "Regional"),
        CalibrationGenreOption(GenreId("punjabi"), "Punjabi", "Regional"),
        CalibrationGenreOption(GenreId("k-pop"), "K-Pop", "Global"),
        CalibrationGenreOption(GenreId("j-pop"), "J-Pop", "Global"),
        CalibrationGenreOption(GenreId("afrobeats"), "Afrobeats", "Global"),
        CalibrationGenreOption(GenreId("latin"), "Latin", "Global"),
        CalibrationGenreOption(GenreId("reggaeton"), "Reggaeton", "Global"),
        CalibrationGenreOption(GenreId("rock"), "Rock", "Rock"),
        CalibrationGenreOption(GenreId("alt rock"), "Alt Rock", "Alternative"),
        CalibrationGenreOption(GenreId("metal"), "Metal", "Rock"),
        CalibrationGenreOption(GenreId("jazz"), "Jazz", "Acoustic & Jazz"),
        CalibrationGenreOption(GenreId("neo-soul"), "Neo-Soul", "Soul & R&B"),
        CalibrationGenreOption(GenreId("ambient"), "Ambient", "Chill"),
        CalibrationGenreOption(GenreId("house"), "House", "Electronic"),
        CalibrationGenreOption(GenreId("techno"), "Techno", "Electronic"),
        CalibrationGenreOption(GenreId("acoustic"), "Acoustic", "Acoustic & Jazz"),
        CalibrationGenreOption(GenreId("classical"), "Classical", "Acoustic & Jazz"),
        CalibrationGenreOption(GenreId("folk"), "Folk", "Acoustic & Jazz"),
        CalibrationGenreOption(GenreId("soul"), "Soul", "Soul & R&B"),
        CalibrationGenreOption(GenreId("trap"), "Trap", "Hip-Hop"),
    )
}

class TasteCalibrationViewModel internal constructor(
    private val homeBrain: HomeBrain,
    private val catalogPort: CatalogPort,
    private val libraryPort: LibraryPort,
    private val configSource: DataStoreBrainConfigSource?,
    workScope: CoroutineScope? = null,
    private val completionSaver: (suspend (Boolean) -> Unit)? = null,
    private val refreshScope: CoroutineScope? = null,
) : ViewModel() {

    constructor(
        homeBrain: HomeBrain,
        catalogPort: CatalogPort,
        libraryPort: LibraryPort,
        configSource: DataStoreBrainConfigSource,
        refreshScope: CoroutineScope? = null,
    ) : this(
        homeBrain = homeBrain,
        catalogPort = catalogPort,
        libraryPort = libraryPort,
        configSource = configSource,
        workScope = null,
        completionSaver = null,
        refreshScope = refreshScope,
    )

    private val scope: CoroutineScope = workScope ?: viewModelScope

    private val _uiState = MutableStateFlow(
        TasteCalibrationUiState(
            minArtists = homeBrain.currentConfig().minCalibrationArtists,
            minGenres = homeBrain.currentConfig().minCalibrationGenres,
        ),
    )
    val uiState: StateFlow<TasteCalibrationUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<TasteCalibrationEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<TasteCalibrationEffect> = _effects.asSharedFlow()

    private var searchJob: Job? = null
    private var historyGenres: Set<GenreId> = emptySet()
    private var initializedMode = false

    init {
        preloadCatalogAndLibrary()
    }

    fun initialize(isEditMode: Boolean) {
        if (initializedMode) return
        initializedMode = true
        val initialSnapshot = homeBrain.tasteCore.snapshot.value
        if (isEditMode && initialSnapshot.hasCalibration) {
            applySavedCalibrationSnapshot(initialSnapshot)
        } else {
            _uiState.update { it.copy(isEditMode = isEditMode) }
            if (isEditMode) {
                scope.launch {
                    runCatching { homeBrain.tasteCore.syncFromLog() }
                        .onFailure { if (it is CancellationException) throw it }
                    val synced = homeBrain.tasteCore.snapshot.value
                    if (synced.hasCalibration) {
                        val current = _uiState.value
                        if (current.selectedArtists.isEmpty() && current.selectedGenres.isEmpty()) {
                            applySavedCalibrationSnapshot(synced)
                        }
                    }
                }
            }
        }
    }

    private fun applySavedCalibrationSnapshot(snapshot: com.streamify.brain.api.TasteSnapshot) {
        val existingArtists = snapshot.anchorArtists.map { a ->
            CalibrationArtistOption(
                artistId = a.artistId,
                name = a.name,
                thumbnailUrl = a.thumbnailUrl,
                genres = a.genres,
                relatedArtistIds = a.relatedArtistIds,
            )
        }
        val existingGenres = snapshot.anchorGenres
        _uiState.update { current ->
            val mergedPool = buildList {
                existingArtists.forEach { add(it) }
                current.artistPool.forEach { item ->
                    if (existingArtists.none { it.artistId == item.artistId }) add(item)
                }
            }
            current.copy(
                isEditMode = true,
                artistPool = mergedPool,
                selectedArtists = existingArtists,
                selectedGenres = existingGenres,
                genrePool = CalibrationSelectionEngine.suggestGenresFor(
                    selectedArtists = existingArtists,
                    baseGenres = current.genrePool,
                    historyGenres = historyGenres,
                ),
            )
        }
    }

    fun onIntent(intent: TasteCalibrationIntent) {
        when (intent) {
            is TasteCalibrationIntent.SelectStep -> {
                if (intent.step == CalibrationStep.GENRES && !_uiState.value.canContinueToGenres) return
                _uiState.update { state ->
                    state.copy(
                        step = intent.step,
                        genrePool = if (intent.step == CalibrationStep.GENRES) {
                            CalibrationSelectionEngine.suggestGenresFor(
                                selectedArtists = state.selectedArtists,
                                baseGenres = state.genrePool,
                                historyGenres = historyGenres,
                            )
                        } else {
                            state.genrePool
                        },
                    )
                }
            }

            is TasteCalibrationIntent.UpdateSearchQuery -> handleSearchQuery(intent.query)

            is TasteCalibrationIntent.ToggleArtist -> handleToggleArtist(intent.artist)

            is TasteCalibrationIntent.ToggleGenre -> {
                _uiState.update { state ->
                    state.copy(
                        selectedGenres = CalibrationSelectionEngine.toggleGenre(state.selectedGenres, intent.genreId),
                        errorMessage = null,
                        hasGenericSaveError = false,
                    )
                }
            }

            is TasteCalibrationIntent.SelectGenreCategory -> {
                _uiState.update { state ->
                    val next = if (state.activeGenreCategory == intent.category) null else intent.category
                    state.copy(activeGenreCategory = next)
                }
            }

            TasteCalibrationIntent.NextStep -> {
                if (_uiState.value.canContinueToGenres) {
                    onIntent(TasteCalibrationIntent.SelectStep(CalibrationStep.GENRES))
                }
            }

            TasteCalibrationIntent.PreviousStep -> {
                _uiState.update { it.copy(step = CalibrationStep.ARTISTS) }
            }

            TasteCalibrationIntent.Submit -> submitCalibration()

            TasteCalibrationIntent.ClearError -> {
                _uiState.update { it.copy(errorMessage = null, hasGenericSaveError = false) }
            }
        }
    }

    private fun preloadCatalogAndLibrary() {
        scope.launch {
            val followed = runCatching { libraryPort.followedArtists() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
                .map { node ->
                    CalibrationArtistOption(
                        artistId = node.artistId,
                        name = node.name,
                        thumbnailUrl = node.thumbnailUrl,
                        genres = node.genres,
                        relatedArtistIds = node.relatedArtistIds,
                    )
                }

            val topHistory = runCatching { libraryPort.history(30) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            val knownArtistGenres = homeBrain.tasteCore.snapshot.value.artistGenres
            val starterGenresByArtist = CalibrationStarterCatalog.artists.associate { it.artistId to it.genres }
            historyGenres = buildSet {
                topHistory.forEach { rec ->
                    addAll(rec.genres)
                    rec.artistIds.forEach { aid ->
                        addAll(knownArtistGenres[aid].orEmpty())
                        addAll(starterGenresByArtist[aid].orEmpty())
                    }
                }
            }

            val remoteGenres = when (
                val outcome = runCatching { catalogPort.searchGenres() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            ) {
                is ProviderOutcome.Ok -> outcome.data
                is ProviderOutcome.Partial -> outcome.data
                else -> emptyList()
            }.map { mix ->
                CalibrationGenreOption(
                    id = GenreId(mix.title.trim().lowercase()),
                    label = mix.title,
                    category = mix.subtitle,
                )
            }

            _uiState.update { state ->
                val mergedArtists = buildList {
                    val seen = HashSet<ArtistId>()
                    (followed + state.artistPool).forEach { item ->
                        if (seen.add(item.artistId)) add(item)
                    }
                }
                val mergedGenres = buildList {
                    val seen = HashSet<String>()
                    (state.genrePool + remoteGenres).forEach { g ->
                        val key = g.id.value.trim().lowercase()
                        if (key.isNotEmpty() && seen.add(key)) add(g)
                    }
                }
                state.copy(
                    artistPool = mergedArtists,
                    genrePool = CalibrationSelectionEngine.suggestGenresFor(
                        selectedArtists = state.selectedArtists,
                        baseGenres = mergedGenres,
                        historyGenres = historyGenres,
                    ),
                )
            }
        }
    }

    private fun handleSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _uiState.update { it.copy(isSearching = false, searchResults = emptyList()) }
            return
        }
        searchJob = scope.launch {
            _uiState.update { it.copy(isSearching = true) }
            delay(300L)
            val outcome = runCatching { catalogPort.searchArtists(trimmed) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            val mapped = when (outcome) {
                is ProviderOutcome.Ok -> outcome.data
                is ProviderOutcome.Partial -> outcome.data
                else -> emptyList()
            }.map { node ->
                CalibrationArtistOption(
                    artistId = node.artistId,
                    name = node.name,
                    thumbnailUrl = node.thumbnailUrl,
                    genres = node.genres,
                    relatedArtistIds = node.relatedArtistIds,
                )
            }
            _uiState.update { state ->
                state.copy(
                    isSearching = false,
                    searchResults = mapped,
                )
            }
        }
    }

    private fun handleToggleArtist(artist: CalibrationArtistOption) {
        var wasSelected = false
        _uiState.update { state ->
            val (nextSelected, added) = CalibrationSelectionEngine.toggleArtist(state.selectedArtists, artist)
            wasSelected = added
            val nextPool = if (added && state.artistPool.none { it.artistId == artist.artistId }) {
                listOf(artist) + state.artistPool
            } else {
                state.artistPool
            }
            state.copy(
                artistPool = nextPool,
                selectedArtists = nextSelected,
                lastAddedAnchorId = if (added) artist.artistId else null,
                genrePool = CalibrationSelectionEngine.suggestGenresFor(
                    selectedArtists = nextSelected,
                    baseGenres = state.genrePool,
                    historyGenres = historyGenres,
                ),
                errorMessage = null,
                hasGenericSaveError = false,
            )
        }

        relatedArtistJobs.remove(artist.artistId)?.cancel()
        if (wasSelected) {
            val job = scope.launch {
                val outcome = runCatching {
                    catalogPort.fetchRelatedArtists(artist.artistId, artist.name, limit = 6)
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()

                val related = when (outcome) {
                    is ProviderOutcome.Ok -> outcome.data
                    is ProviderOutcome.Partial -> outcome.data
                    else -> emptyList()
                }.map { node ->
                    CalibrationArtistOption(
                        artistId = node.artistId,
                        name = node.name,
                        thumbnailUrl = node.thumbnailUrl,
                        genres = node.genres,
                        relatedArtistIds = node.relatedArtistIds,
                    )
                }

                if (related.isNotEmpty()) {
                    _uiState.update { state ->
                        val updatedSelected = state.selectedArtists.map { sel ->
                            if (sel.artistId == artist.artistId) {
                                sel.copy(relatedArtistIds = (sel.relatedArtistIds + related.map { it.artistId }).distinct())
                            } else {
                                sel
                            }
                        }
                        state.copy(
                            selectedArtists = updatedSelected,
                            artistPool = CalibrationSelectionEngine.mergeRelatedArtists(
                                currentPool = state.artistPool,
                                anchorArtistId = artist.artistId,
                                anchorArtistName = artist.name,
                                related = related,
                            ),
                        )
                    }
                }
            }
            relatedArtistJobs[artist.artistId] = job
            job.invokeOnCompletion {
                if (relatedArtistJobs[artist.artistId] === job) {
                    relatedArtistJobs.remove(artist.artistId)
                }
            }
        }
    }

    private val relatedArtistJobs = HashMap<ArtistId, Job>()

    private fun submitCalibration() {
        val current = _uiState.value
        if (!current.canFinish) return

        scope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null, hasGenericSaveError = false) }
            try {
                val pendingRelated = relatedArtistJobs.values.toList()
                if (pendingRelated.isNotEmpty()) {
                    kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                        pendingRelated.joinAll()
                    }
                }
                val latest = _uiState.value
                val anchors = latest.selectedArtists.map { a ->
                    AnchorArtist(
                        artistId = a.artistId,
                        name = a.name,
                        thumbnailUrl = a.thumbnailUrl,
                        relatedArtistIds = a.relatedArtistIds,
                        genres = a.genres,
                    )
                }
                homeBrain.saveCalibration(anchors, latest.selectedGenres)
                if (completionSaver != null) {
                    completionSaver.invoke(true)
                } else {
                    configSource?.setCalibrationCompleted(true)
                }
                // Run full remote hydration on the injected app-level brain scope so closing
                // onboarding immediately does not cancel the in-flight feed refresh.
                (refreshScope ?: scope).launch {
                    runCatching { homeBrain.refresh(forceRemote = true) }
                        .onFailure { if (it is CancellationException) throw it }
                }
                _uiState.update { it.copy(isSaving = false) }
                _effects.emit(TasteCalibrationEffect.CalibrationSaved)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() }
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = msg,
                        hasGenericSaveError = msg == null,
                    )
                }
            }
        }
    }
}
