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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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

data class TasteCalibrationUiState(
    val step: CalibrationStep = CalibrationStep.ARTISTS,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val artistPool: List<CalibrationArtistOption> = CalibrationStarterCatalog.artists,
    val searchResults: List<CalibrationArtistOption> = emptyList(),
    val selectedArtists: List<CalibrationArtistOption> = emptyList(),
    val genrePool: List<CalibrationGenreOption> = CalibrationStarterCatalog.genres,
    val selectedGenres: List<GenreId> = emptyList(),
    val minArtists: Int = 5,
    val minGenres: Int = 5,
    val isSaving: Boolean = false,
    val isEditMode: Boolean = false,
    val errorMessage: String? = null,
) {
    val selectedArtistIds: Set<ArtistId>
        get() = selectedArtists.mapTo(HashSet()) { it.artistId }

    val selectedGenreIds: Set<GenreId>
        get() = selectedGenres.mapTo(HashSet()) { GenreId(it.value.trim().lowercase()) }

    val displayedArtists: List<CalibrationArtistOption>
        get() {
            val q = searchQuery.trim()
            if (q.isEmpty()) return artistPool
            val localMatches = artistPool.filter { it.name.contains(q, ignoreCase = true) }
            val merged = LinkedHashMap<ArtistId, CalibrationArtistOption>()
            for (item in searchResults) merged[item.artistId] = item
            for (item in localMatches) {
                if (item.artistId !in merged) merged[item.artistId] = item
            }
            return merged.values.toList()
        }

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
    data object NextStep : TasteCalibrationIntent
    data object PreviousStep : TasteCalibrationIntent
    data object Submit : TasteCalibrationIntent
    data object ClearError : TasteCalibrationIntent
}

sealed interface TasteCalibrationEffect {
    data object CalibrationSaved : TasteCalibrationEffect
}

/**
 * Pure selection, chaining, suggestion, and validation rules for Taste Calibration.
 * Kept framework-free so `commonTest` can verify all onboarding behaviors deterministically.
 */
object CalibrationSelectionEngine {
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

    private fun normalizeGenre(genreId: GenreId): GenreId =
        GenreId(genreId.value.trim().lowercase())
}

object CalibrationStarterCatalog {
    val artists: List<CalibrationArtistOption> = listOf(
        CalibrationArtistOption(ArtistId("UC0C-w0YjGpqDXGB8IHb662A"), "Ed Sheeran", genres = listOf(GenreId("pop"), GenreId("acoustic"))),
        CalibrationArtistOption(ArtistId("UC0WP5P-ufpRfjbNrmOWwLBQ"), "The Weeknd", genres = listOf(GenreId("r&b"), GenreId("synthwave"), GenreId("pop"))),
        CalibrationArtistOption(ArtistId("UCZFWPqqPkFlNwIxcpsLOwew"), "Arijit Singh", genres = listOf(GenreId("bollywood"), GenreId("acoustic"))),
        CalibrationArtistOption(ArtistId("UC9CoOnJkIBMdeijd9qYoT_g"), "Ariana Grande", genres = listOf(GenreId("pop"), GenreId("r&b"))),
        CalibrationArtistOption(ArtistId("UCqECaJ8Gagnn7YCbPEzWH6g"), "Taylor Swift", genres = listOf(GenreId("pop"), GenreId("indie"))),
        CalibrationArtistOption(ArtistId("UCByOQJjav0CUDwxCk-jVNRQ"), "Drake", genres = listOf(GenreId("hip-hop"), GenreId("r&b"), GenreId("trap"))),
        CalibrationArtistOption(ArtistId("UCLkAepWjdylmXSltofFvsYQ"), "BTS", genres = listOf(GenreId("k-pop"), GenreId("pop"))),
        CalibrationArtistOption(ArtistId("UCDPM_n1atn2ijUwHd0NNRQw"), "Coldplay", genres = listOf(GenreId("alt rock"), GenreId("rock"), GenreId("pop"))),
        CalibrationArtistOption(ArtistId("UCm3h28X17a4d66541f5785"), "A.R. Rahman", genres = listOf(GenreId("bollywood"), GenreId("classical"), GenreId("ambient"))),
        CalibrationArtistOption(ArtistId("UC-J-KxtH8Lc2l5c0a8t3gQ"), "Tame Impala", genres = listOf(GenreId("indie"), GenreId("synthwave"), GenreId("alt rock"))),
        CalibrationArtistOption(ArtistId("UCiGm_E4ZY2fCg6L71l294w"), "Billie Eilish", genres = listOf(GenreId("pop"), GenreId("indie"), GenreId("electronic"))),
        CalibrationArtistOption(ArtistId("UC3S0p0b2m49a80c6t8e6wQ"), "Kendrick Lamar", genres = listOf(GenreId("hip-hop"), GenreId("neo-soul"))),
        CalibrationArtistOption(ArtistId("UCmBA_wu8xGg1OfOkfW13Q0Q"), "Bad Bunny", genres = listOf(GenreId("latin"), GenreId("reggaeton"))),
        CalibrationArtistOption(ArtistId("UCZ5jE9Z9Z9Z9Z9Z9Z9Z9Z9Q"), "Diljit Dosanjh", genres = listOf(GenreId("punjabi"), GenreId("pop"))),
        CalibrationArtistOption(ArtistId("UCprAFusZz777777777777Q"), "Daft Punk", genres = listOf(GenreId("electronic"), GenreId("house"), GenreId("synthwave"))),
        CalibrationArtistOption(ArtistId("UC1v777777777777777777A"), "Arctic Monkeys", genres = listOf(GenreId("indie"), GenreId("rock"), GenreId("alt rock"))),
        CalibrationArtistOption(ArtistId("UC2v777777777777777777B"), "SZA", genres = listOf(GenreId("r&b"), GenreId("neo-soul"))),
        CalibrationArtistOption(ArtistId("UC3v777777777777777777C"), "Fred again..", genres = listOf(GenreId("electronic"), GenreId("house"), GenreId("ambient"))),
        CalibrationArtistOption(ArtistId("UC4v777777777777777777D"), "Linkin Park", genres = listOf(GenreId("rock"), GenreId("metal"), GenreId("alt rock"))),
        CalibrationArtistOption(ArtistId("UC5v777777777777777777E"), "KR\$NA", genres = listOf(GenreId("desi hip-hop"), GenreId("hip-hop"))),
        CalibrationArtistOption(ArtistId("UC6v777777777777777777F"), "Burna Boy", genres = listOf(GenreId("afrobeats"), GenreId("r&b"))),
        CalibrationArtistOption(ArtistId("UC7v777777777777777777G"), "Norah Jones", genres = listOf(GenreId("jazz"), GenreId("folk"), GenreId("soul"))),
        CalibrationArtistOption(ArtistId("UC8v777777777777777777H"), "Nujabes", genres = listOf(GenreId("lo-fi"), GenreId("hip-hop"), GenreId("jazz"))),
        CalibrationArtistOption(ArtistId("UC9v777777777777777777J"), "YOASOBI", genres = listOf(GenreId("j-pop"), GenreId("electronic"))),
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

class TasteCalibrationViewModel(
    private val homeBrain: HomeBrain,
    private val catalogPort: CatalogPort,
    private val libraryPort: LibraryPort,
    private val configSource: DataStoreBrainConfigSource,
) : ViewModel() {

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
        val snapshot = homeBrain.tasteCore.snapshot.value
        val existingArtists = if (isEditMode) {
            snapshot.anchorArtists.map { a ->
                CalibrationArtistOption(
                    artistId = a.artistId,
                    name = a.name,
                    thumbnailUrl = a.thumbnailUrl,
                    genres = a.genres,
                    relatedArtistIds = a.relatedArtistIds,
                )
            }
        } else {
            emptyList()
        }
        val existingGenres = if (isEditMode) snapshot.anchorGenres else emptyList()

        _uiState.update { current ->
            val mergedPool = buildList {
                existingArtists.forEach { add(it) }
                current.artistPool.forEach { item ->
                    if (existingArtists.none { it.artistId == item.artistId }) add(item)
                }
            }
            current.copy(
                isEditMode = isEditMode,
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
                    )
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
                _uiState.update { it.copy(errorMessage = null) }
            }
        }
    }

    private fun preloadCatalogAndLibrary() {
        viewModelScope.launch {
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
            historyGenres = topHistory.flatMap { it.genres }.toSet()

            val remoteGenres = when (val outcome = runCatching { catalogPort.searchGenres() }.getOrNull()) {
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
        searchJob = viewModelScope.launch {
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
                genrePool = CalibrationSelectionEngine.suggestGenresFor(
                    selectedArtists = nextSelected,
                    baseGenres = state.genrePool,
                    historyGenres = historyGenres,
                ),
                errorMessage = null,
            )
        }

        if (wasSelected) {
            viewModelScope.launch {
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
        }
    }

    private fun submitCalibration() {
        val current = _uiState.value
        if (!current.canFinish) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            try {
                val anchors = current.selectedArtists.map { a ->
                    AnchorArtist(
                        artistId = a.artistId,
                        name = a.name,
                        thumbnailUrl = a.thumbnailUrl,
                        relatedArtistIds = a.relatedArtistIds,
                        genres = a.genres,
                    )
                }
                homeBrain.saveCalibration(anchors, current.selectedGenres)
                configSource.setCalibrationCompleted(true)
                // Run full remote hydration on a detached scope so closing the onboarding
                // screen immediately does not cancel the in-flight feed refresh.
                CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                    runCatching { homeBrain.refresh(forceRemote = true) }
                }
                _uiState.update { it.copy(isSaving = false) }
                _effects.emit(TasteCalibrationEffect.CalibrationSaved)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = t.message ?: "Could not save your taste preferences.",
                    )
                }
            }
        }
    }
}
