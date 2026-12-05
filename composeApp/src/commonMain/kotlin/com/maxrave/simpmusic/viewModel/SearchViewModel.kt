package com.maxrave.simpmusic.viewModel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.maxrave.common.SELECTED_LANGUAGE
import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.mood.Mood
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.type.SearchResultType
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toQueryList
import com.maxrave.logger.LogLevel
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.data.search.ElasticSearchRepository
import com.maxrave.simpmusic.data.search.SearchCorpusHarvester
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.RankedArtistItem
import com.streamify.brain.api.TrackKey
import com.streamify.search.LocalSearchEngine
import com.streamify.search.LocalSearchHit
import com.streamify.search.SearchEntityType
import com.streamify.search.SearchIndexStats
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource
import org.jetbrains.compose.resources.StringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.albums
import simpmusic.composeapp.generated.resources.all
import simpmusic.composeapp.generated.resources.artists
import simpmusic.composeapp.generated.resources.featured_playlists
import simpmusic.composeapp.generated.resources.playlists
import simpmusic.composeapp.generated.resources.podcasts
import simpmusic.composeapp.generated.resources.songs
import simpmusic.composeapp.generated.resources.videos

// State cho tìm kiếm
@Immutable
data class SearchScreenState(
    val searchType: SearchType = SearchType.ALL,
    val searchAllResult: List<SearchResultType> = emptyList(),
    val searchSongsResult: List<SongsResult> = emptyList(),
    val searchVideosResult: List<VideosResult> = emptyList(),
    val searchAlbumsResult: List<AlbumsResult> = emptyList(),
    val searchArtistsResult: List<ArtistsResult> = emptyList(),
    val searchPlaylistsResult: List<PlaylistsResult> = emptyList(),
    val searchFeaturedPlaylistsResult: List<PlaylistsResult> = emptyList(),
    val searchPodcastsResult: List<PlaylistsResult> = emptyList(),
    val suggestQueries: List<String> = emptyList(),
    val suggestYTItems: List<SearchResultType> = emptyList(),
)

// Loại tìm kiếm
enum class SearchType {
    ALL,
    SONGS,
    VIDEOS,
    ALBUMS,
    ARTISTS,
    PLAYLISTS,
    FEATURED_PLAYLISTS,
    PODCASTS,
}

fun SearchType.toStringRes(): StringResource =
    when (this) {
        SearchType.ALL -> Res.string.all
        SearchType.SONGS -> Res.string.songs
        SearchType.VIDEOS -> Res.string.videos
        SearchType.ALBUMS -> Res.string.albums
        SearchType.ARTISTS -> Res.string.artists
        SearchType.PLAYLISTS -> Res.string.playlists
        SearchType.FEATURED_PLAYLISTS -> Res.string.featured_playlists
        SearchType.PODCASTS -> Res.string.podcasts
    }

// UI state cho tìm kiếm
sealed class SearchScreenUIState {
    object Empty : SearchScreenUIState()

    object Loading : SearchScreenUIState()

    object Success : SearchScreenUIState()

    object Error : SearchScreenUIState()
}

class SearchViewModel(
    private val dataStoreManager: DataStoreManager,
    private val searchRepository: SearchRepository,
    private val homeRepository: HomeRepository,
    private val homeBrain: HomeBrain? = null,
    private val localSearchEngine: LocalSearchEngine? = null,
    private val corpusHarvester: SearchCorpusHarvester? = null,
    private val elasticSearchRepository: ElasticSearchRepository? = null,
) : BaseViewModel() {
    private val activeSearchRepo: SearchRepository
        get() = elasticSearchRepository ?: searchRepository
    private val _searchScreenUIState = MutableStateFlow<SearchScreenUIState>(SearchScreenUIState.Empty)
    val searchScreenUIState: StateFlow<SearchScreenUIState> get() = _searchScreenUIState.asStateFlow()

    private val _searchScreenState = MutableStateFlow(SearchScreenState())
    val searchScreenState: StateFlow<SearchScreenState> get() = _searchScreenState.asStateFlow()

    private val _localSearchHits = MutableStateFlow<List<LocalSearchHit>>(emptyList())
    val localSearchHits: StateFlow<List<LocalSearchHit>> get() = _localSearchHits.asStateFlow()

    private val _localSearchLatencyMs = MutableStateFlow(0L)
    val localSearchLatencyMs: StateFlow<Long> get() = _localSearchLatencyMs.asStateFlow()

    private val _localSearchEnabled = MutableStateFlow(true)
    val localSearchEnabled: StateFlow<Boolean> get() = _localSearchEnabled.asStateFlow()

    val localIndexStats: StateFlow<SearchIndexStats> =
        localSearchEngine?.stats ?: MutableStateFlow(SearchIndexStats())

    private var suggestJob: Job? = null

    private val _searchHistory: MutableStateFlow<List<String>> = MutableStateFlow(emptyList())
    val searchHistory: StateFlow<List<String>> get() = _searchHistory.asStateFlow()

    private val _lastPlayedSearchTracks = MutableStateFlow<List<Track>>(emptyList())
    val lastPlayedSearchTracks: StateFlow<List<Track>> get() = _lastPlayedSearchTracks.asStateFlow()

    private val _lastPlayedSearchTrack = MutableStateFlow<Track?>(null)
    val lastPlayedSearchTrack: StateFlow<Track?> get() = _lastPlayedSearchTrack.asStateFlow()

    /** Browse categories shown on the empty search screen, ordered by [TasteCore] genre affinity. */
    private val _rawMoodAndGenres: MutableStateFlow<Mood?> = MutableStateFlow(null)
    val moodAndGenres: StateFlow<Mood?> =
        if (homeBrain != null) {
            combine(_rawMoodAndGenres, homeBrain.tasteCore.snapshot) { mood, _ ->
                mood?.let { rankMoodSectionsByTaste(it, homeBrain.tasteCore::scoreGenre) }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
        } else {
            _rawMoodAndGenres.asStateFlow()
        }

    /** Personalized artist suggestions from [HomeBrain] for zero-query search discovery. */
    val suggestedArtists: StateFlow<List<RankedArtistItem>> =
        if (homeBrain != null) {
            combine(homeBrain.feed, homeBrain.tasteCore.snapshot) { feed, taste ->
                feed.shelves
                    .filterIsInstance<HomeShelf.ArtistCarouselShelf>()
                    .firstOrNull()
                    ?.artists
                    ?.filter { it.artist.artistId !in taste.vetoedArtists }
                    ?.take(8)
                    .orEmpty()
            }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
        } else {
            MutableStateFlow(emptyList())
        }

    /** Cover art per category params, filled in as tiles scroll into view. */
    private val _moodArtwork: MutableStateFlow<Map<String, String>> = MutableStateFlow(emptyMap())
    val moodArtwork: StateFlow<Map<String, String>> get() = _moodArtwork.asStateFlow()

    private val requestedArtwork = mutableSetOf<String>()

    init {
        getSearchHistory()
        getMoodAndGenres()
        loadLastPlayedSearchTrack()
        loadLocalSearchKillSwitch()
        corpusHarvester?.hydrateIfNeeded()
    }

    private fun loadLocalSearchKillSwitch() {
        viewModelScope.launch {
            dataStoreManager.getString(LOCAL_SEARCH_ENABLED_KEY).collectLatest { raw ->
                _localSearchEnabled.value = raw?.toBooleanStrictOrNull() ?: true
            }
        }
    }

    fun setLocalSearchEnabled(enabled: Boolean) {
        _localSearchEnabled.value = enabled
        if (!enabled) {
            _localSearchHits.value = emptyList()
        }
        viewModelScope.launch {
            dataStoreManager.putString(LOCAL_SEARCH_ENABLED_KEY, enabled.toString())
        }
    }

    fun rebuildLocalSearchIndex() {
        viewModelScope.launch {
            corpusHarvester?.rebuildFromLocalSources()
        }
    }

    /**
     * 0 ms-debounce on-device search across Library, TasteCore, History, and harvested catalog.
     */
    fun searchLocal(
        query: String,
        searchType: SearchType = _searchScreenState.value.searchType,
    ) {
        if (!_localSearchEnabled.value || localSearchEngine == null || query.isBlank()) {
            _localSearchHits.value = emptyList()
            _localSearchLatencyMs.value = 0L
            return
        }
        val mark = TimeSource.Monotonic.markNow()
        val hits = localSearchEngine.search(query, limit = 15, filter = searchType.toEntityFilter())
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds
        _localSearchHits.value = hits
        _localSearchLatencyMs.value = elapsedMs
        log(
            "search_telemetry queryLength=${query.length} localLatencyMs=$elapsedMs " +
                "localHitCount=${hits.size} indexDocCount=${localIndexStats.value.documentCount}",
        )
    }

    /**
     * Fetched once for the app's lifetime — this ViewModel is a Koin `single`, and the category
     * list changes about as often as YouTube ships a new mood, so re-fetching on every visit to
     * the search tab would be pure waste.
     */
    private fun getMoodAndGenres() {
        if (_rawMoodAndGenres.value != null) return
        viewModelScope.launch {
            homeRepository.getMoodAndMomentsData().collect { resource ->
                if (resource is Resource.Success) {
                    _rawMoodAndGenres.value = resource.data
                }
            }
        }
    }

    /**
     * Resolve the cover for one category. Called from the tile itself, so only categories the user
     * actually scrolls to cost a request — [requestedArtwork] keeps a tile scrolling in and out of
     * view from firing it again.
     */
    fun loadMoodArtwork(params: String) {
        if (!requestedArtwork.add(params)) return
        viewModelScope.launch {
            homeRepository.getMoodCategoryArtwork(params).collect { url ->
                if (url != null) {
                    _moodArtwork.update { it + (params to url) }
                }
            }
        }
    }

    private fun getSearchHistory() {
        viewModelScope.launch {
            searchRepository.getSearchHistory().collect { values ->
                if (values.isNotEmpty()) {
                    values.toQueryList().reversed().let { list ->
                        _searchHistory.value = list
                        log("Search history updated: $list")
                    }
                } else {
                    _searchHistory.value = emptyList()
                    log("Search history is empty")
                }
            }
        }
    }

    fun insertSearchHistory(query: String) {
        viewModelScope.launch {
            searchRepository.insertSearchHistory(SearchHistory(query = query)).collectLatest {
                Logger.d(tag, "Inserted search history: $query, $it")
                getSearchHistory()
            }
        }
    }

    fun deleteSearchHistory() {
        viewModelScope.launch {
            searchRepository.deleteSearchHistory()
            delay(1000)
            getSearchHistory()
        }
    }

    private fun loadLastPlayedSearchTrack() {
        viewModelScope.launch {
            dataStoreManager.getString(LAST_PLAYED_SEARCH_TRACK_KEY).collectLatest { json ->
                if (!json.isNullOrBlank()) {
                    val tracks =
                        runCatching {
                            searchJson.decodeFromString<List<Track>>(json)
                        }.getOrElse {
                            // Backward compatibility: migration from single Track object
                            runCatching {
                                listOf(searchJson.decodeFromString<Track>(json))
                            }.getOrDefault(emptyList())
                        }
                    _lastPlayedSearchTracks.value = tracks
                    _lastPlayedSearchTrack.value = tracks.firstOrNull()
                } else {
                    _lastPlayedSearchTracks.value = emptyList()
                    _lastPlayedSearchTrack.value = null
                }
            }
        }
    }

    fun setLastPlayedSearchTrack(track: Track) {
        val current = _lastPlayedSearchTracks.value.filterNot { it.videoId == track.videoId }
        val updated = listOf(track) + current.take(9)
        _lastPlayedSearchTracks.value = updated
        _lastPlayedSearchTrack.value = track
        if (track.videoId.isNotBlank()) {
            homeBrain?.onEvent(
                HomeEvent.SearchResultSelected(
                    trackKey = TrackKey(track.videoId),
                    artistIds = track.artists
                        ?.mapNotNull { artist -> artist.id?.takeIf { it.isNotBlank() }?.let(::ArtistId) }
                        .orEmpty(),
                ),
            )
        }
        viewModelScope.launch {
            runCatching {
                val json = searchJson.encodeToString(updated)
                dataStoreManager.putString(LAST_PLAYED_SEARCH_TRACK_KEY, json)
            }.onFailure {
                Logger.e(tag, "Failed to encode last played search tracks: $it")
            }
        }
    }

    /** Emit a lightweight search-intent signal when the user opens an artist from Search. */
    fun recordSearchArtistSelected(artistId: String) {
        if (artistId.isBlank()) return
        homeBrain?.onEvent(
            HomeEvent.SearchResultSelected(
                artistIds = listOf(ArtistId(artistId)),
            ),
        )
    }

    /** Emit a lightweight search-intent signal when the user opens a mood/genre tile from Search. */
    fun recordSearchGenreSelected(genreLabel: String) {
        val normalized = genreLabel.trim().lowercase()
        if (normalized.isEmpty()) return
        homeBrain?.onEvent(
            HomeEvent.SearchResultSelected(
                genres = listOf(GenreId(normalized)),
            ),
        )
    }

    fun addLastPlayedSearchTrack(track: Track) = setLastPlayedSearchTrack(track)

    fun clearLastPlayedSearchTracks() {
        _lastPlayedSearchTracks.value = emptyList()
        _lastPlayedSearchTrack.value = null
        viewModelScope.launch {
            runCatching {
                dataStoreManager.putString(LAST_PLAYED_SEARCH_TRACK_KEY, "")
            }.onFailure {
                Logger.e(tag, "Failed to clear last played search tracks: $it")
            }
        }
    }

    fun searchSongs(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataSong(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { songsList ->
                            corpusHarvester?.harvestRemoteResultsAsync(songsList)
                            _searchScreenState.update { state ->
                                state.copy(searchSongsResult = songsList)
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchAll(query: String) {
        val elasticRepo = elasticSearchRepository
        if (elasticRepo != null) {
            _searchScreenUIState.value = SearchScreenUIState.Loading
            viewModelScope.launch {
                elasticRepo.searchAllUnfiltered(query).collect { values ->
                    when (values) {
                        is Resource.Success -> {
                            val bundle = values.data
                            if (bundle != null) {
                                val orderedAll = ArrayList<SearchResultType>(bundle.allItems.size)
                                if (bundle.artists.size >= 3) {
                                    orderedAll.addAll(bundle.artists.take(3))
                                    orderedAll.addAll(bundle.songs)
                                    orderedAll.addAll(bundle.videos)
                                    orderedAll.addAll(bundle.albums)
                                    orderedAll.addAll(bundle.playlists)
                                    orderedAll.addAll(bundle.podcasts)
                                } else {
                                    orderedAll.addAll(bundle.allItems)
                                }
                                _searchScreenState.update { state ->
                                    state.copy(
                                        searchType = SearchType.ALL,
                                        searchAllResult = orderedAll,
                                        searchSongsResult = bundle.songs,
                                        searchArtistsResult = bundle.artists,
                                        searchAlbumsResult = bundle.albums,
                                        searchPlaylistsResult = bundle.playlists,
                                        searchVideosResult = bundle.videos,
                                        searchFeaturedPlaylistsResult = arrayListOf(),
                                        searchPodcastsResult = bundle.podcasts,
                                    )
                                }
                                corpusHarvester?.harvestRemoteResultsAsync(orderedAll)
                            }
                            _searchScreenUIState.value = SearchScreenUIState.Success
                        }

                        is Resource.Error -> {
                            _searchScreenUIState.value = SearchScreenUIState.Error
                        }
                    }
                }
            }
            return
        }

        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            var song = ArrayList<SongsResult>()
            val video = ArrayList<VideosResult>()
            var album = ArrayList<AlbumsResult>()
            var artist = ArrayList<ArtistsResult>()
            var playlist = ArrayList<PlaylistsResult>()
            var featuredPlaylist = ArrayList<PlaylistsResult>()
            var podcast = ArrayList<PlaylistsResult>()
            val temp: ArrayList<SearchResultType> = ArrayList()

            val job1 =
                launch {
                    searchRepository.getSearchDataSong(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { song = it }
                            is Resource.Error -> {}
                        }
                    }
                }
            val job2 =
                launch {
                    searchRepository.getSearchDataArtist(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { artist = it }
                            is Resource.Error -> {}
                        }
                    }
                }
            val job3 =
                launch {
                    searchRepository
                        .getSearchDataAlbum(query)
                        .collect { values ->
                            when (values) {
                                is Resource.Success -> values.data?.let { album = it }
                                is Resource.Error -> {}
                            }
                        }
                }
            val job4 =
                launch {
                    searchRepository.getSearchDataPlaylist(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { playlist = it }
                            is Resource.Error -> {}
                        }
                    }
                }
            val job5 =
                launch {
                    searchRepository.getSearchDataVideo(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { video.addAll(it) }
                            is Resource.Error -> {}
                        }
                    }
                }
            val job6 =
                launch {
                    searchRepository.getSearchDataFeaturedPlaylist(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { featuredPlaylist = it }
                            is Resource.Error -> {}
                        }
                    }
                }
            val job7 =
                launch {
                    searchRepository.getSearchDataPodcast(query).collect { values ->
                        when (values) {
                            is Resource.Success -> values.data?.let { podcast = it }
                            is Resource.Error -> {}
                        }
                    }
                }
            job1.join()
            job2.join()
            job3.join()
            job4.join()
            job5.join()
            job6.join()
            job7.join()

            try {
                if (artist.size >= 3) {
                    for (i in 0..2) {
                        temp += artist[i]
                    }
                    temp.addAll(song)
                    temp.addAll(video)
                    temp.addAll(album)
                    temp.addAll(playlist)
                    temp.addAll(featuredPlaylist)
                    temp.addAll(podcast)
                } else {
                    temp.addAll(artist)
                    temp.addAll(song)
                    temp.addAll(video)
                    temp.addAll(album)
                    temp.addAll(playlist)
                    temp.addAll(featuredPlaylist)
                    temp.addAll(podcast)
                }

                _searchScreenState.update { state ->
                    state.copy(
                        searchType = SearchType.ALL,
                        searchAllResult = temp,
                        searchSongsResult = song,
                        searchArtistsResult = artist,
                        searchAlbumsResult = album,
                        searchPlaylistsResult = playlist,
                        searchVideosResult = video,
                        searchFeaturedPlaylistsResult = featuredPlaylist,
                        searchPodcastsResult = podcast,
                    )
                }
                corpusHarvester?.harvestRemoteResultsAsync(temp)
                _searchScreenUIState.value = SearchScreenUIState.Success
            } catch (e: Exception) {
                e.printStackTrace()
                _searchScreenUIState.value = SearchScreenUIState.Error
            }
        }
    }

    fun suggestQuery(query: String) {
        suggestJob?.cancel()
        suggestJob =
            viewModelScope.launch {
                activeSearchRepo.getSuggestQuery(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { suggestData ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    suggestQueries = suggestData.queries,
                                    suggestYTItems = suggestData.recommendedItems,
                                )
                            }
                        }
                    }

                    is Resource.Error -> {
                        // Không cần xử lý lỗi đặc biệt cho gợi ý
                        log("Error fetching suggest queries: ${values.message}", LogLevel.ERROR)
                    }
                }
            }
        }
    }

    fun searchAlbums(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataAlbum(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { albumsList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.ALBUMS,
                                    searchAlbumsResult = albumsList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchFeaturedPlaylist(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataFeaturedPlaylist(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { featuredPlaylistList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.FEATURED_PLAYLISTS,
                                    searchFeaturedPlaylistsResult = featuredPlaylistList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchPodcast(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataPodcast(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { podcastList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.PODCASTS,
                                    searchPodcastsResult = podcastList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchArtists(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataArtist(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { artistsList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.ARTISTS,
                                    searchArtistsResult = artistsList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchPlaylists(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataPlaylist(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { playlistsList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.PLAYLISTS,
                                    searchPlaylistsResult = playlistsList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun searchVideos(query: String) {
        _searchScreenUIState.value = SearchScreenUIState.Loading
        viewModelScope.launch {
            activeSearchRepo.getSearchDataVideo(query).collect { values ->
                when (values) {
                    is Resource.Success -> {
                        values.data?.let { videosList ->
                            _searchScreenState.update { state ->
                                state.copy(
                                    searchType = SearchType.VIDEOS,
                                    searchVideosResult = videosList,
                                )
                            }
                        }
                        _searchScreenUIState.value = SearchScreenUIState.Success
                    }

                    is Resource.Error -> {
                        _searchScreenUIState.value = SearchScreenUIState.Error
                    }
                }
            }
        }
    }

    fun setSearchType(searchType: SearchType) {
        _searchScreenState.update { state ->
            state.copy(searchType = searchType)
        }
    }
}

/**
 * Reorders each [MoodSection]'s tiles by the user's [TasteCore] genre affinity while keeping
 * Kotlin's stable sort order for ties so un-scored categories retain YouTube's natural sequence.
 */
internal fun rankMoodSectionsByTaste(
    mood: Mood,
    scoreGenre: (GenreId) -> Double,
): Mood =
    mood.copy(
        sections = mood.sections.map { section ->
            section.copy(
                items = section.items.sortedByDescending { item ->
                    val normalized = item.title.trim().lowercase()
                    if (normalized.isEmpty()) 0.0 else scoreGenre(GenreId(normalized))
                },
            )
        },
    )

private const val LAST_PLAYED_SEARCH_TRACK_KEY = "last_played_search_track"
private const val LOCAL_SEARCH_ENABLED_KEY = "local_search_enabled"
private val searchJson = Json { ignoreUnknownKeys = true }

private fun SearchType.toEntityFilter(): SearchEntityType? =
    when (this) {
        SearchType.ALL -> null
        SearchType.SONGS -> SearchEntityType.SONG
        SearchType.VIDEOS -> SearchEntityType.VIDEO
        SearchType.ALBUMS -> SearchEntityType.ALBUM
        SearchType.ARTISTS -> SearchEntityType.ARTIST
        SearchType.PLAYLISTS, SearchType.FEATURED_PLAYLISTS -> SearchEntityType.PLAYLIST
        SearchType.PODCASTS -> SearchEntityType.PODCAST
    }
