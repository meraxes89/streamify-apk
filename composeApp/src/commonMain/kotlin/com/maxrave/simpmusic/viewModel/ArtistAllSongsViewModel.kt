package com.maxrave.simpmusic.viewModel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADED
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.data.discography.ArtistDiscographyCache
import com.maxrave.simpmusic.data.discography.ArtistDiscographyEngine
import com.maxrave.simpmusic.data.discography.DiscographySort
import com.maxrave.simpmusic.data.discography.DiscographyTrackMerger
import com.maxrave.simpmusic.data.discography.IndexingProgress
import com.maxrave.simpmusic.data.discography.MergedDiscographyTrack
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class ArtistAllSongsUiState(
    val artistName: String = "",
    val artworkUrl: String? = null,
    val tracks: List<Track> = emptyList(),
    val isLoading: Boolean = true,
    val isIndexing: Boolean = false,
    val indexingProgress: IndexingProgress? = null,
    val remainingPausedCount: Int = 0,
    val yearRangeLabel: String? = null,
    val isFollowed: Boolean = false,
    val isDownloadingAll: Boolean = false,
    val sortOption: DiscographySort = DiscographySort.POPULAR,
    val includeCompilations: Boolean = false,
    val searchQuery: String = "",
    val isSearchExpanded: Boolean = false,
    val error: String? = null,
)

class ArtistAllSongsViewModel(
    private val artistRepository: ArtistRepository,
    private val albumRepository: AlbumRepository,
    private val songRepository: SongRepository? = null,
    private val downloadHandler: DownloadHandler? = null,
    discographyEngine: ArtistDiscographyEngine? = null,
) : BaseViewModel() {
    private val engine: ArtistDiscographyEngine =
        discographyEngine
            ?: ArtistDiscographyEngine(
                artistRepository = artistRepository,
                albumRepository = albumRepository,
                cache = ArtistDiscographyCache(createPlatformBrainSegmentWriter()),
            )

    private val _uiState = MutableStateFlow(ArtistAllSongsUiState())
    val uiState: StateFlow<ArtistAllSongsUiState> = _uiState.asStateFlow()

    private var loadedChannelId: String? = null
    private var rawMergedTracks: List<MergedDiscographyTrack> = emptyList()

    init {
        viewModelScope.launch {
            engine.state.collect { stream ->
                rawMergedTracks = stream.tracks
                val visible = computeVisibleTracks()
                _uiState.update { cur ->
                    cur.copy(
                        artistName = stream.artistName.ifBlank { cur.artistName },
                        artworkUrl = stream.artworkUrl ?: cur.artworkUrl,
                        tracks = visible,
                        isLoading = stream.isLoading,
                        isIndexing = stream.isIndexing,
                        indexingProgress = stream.indexingProgress,
                        remainingPausedCount = stream.remainingPausedCount,
                        yearRangeLabel = stream.yearRangeLabel,
                        error = stream.error,
                    )
                }
            }
        }
    }

    fun load(
        channelId: String,
        artistName: String = "",
    ) {
        if (channelId.isBlank() || loadedChannelId == channelId) return
        loadedChannelId = channelId
        _uiState.update {
            it.copy(
                artistName = artistName,
                isLoading = true,
                error = null,
            )
        }

        viewModelScope.launch {
            artistRepository.getArtistById(channelId).collect { entity ->
                _uiState.update { it.copy(isFollowed = entity?.followed ?: false) }
            }
        }

        viewModelScope.launch {
            artistRepository.getArtistData(channelId).collect { res ->
                if (res is Resource.Success && res.data != null) {
                    val artist = res.data!!
                    val id = artist.channelId?.takeIf { it.isNotBlank() } ?: channelId
                    val resolvedName = artist.name.ifBlank { artistName }
                    artistRepository.insertArtist(
                        ArtistEntity(
                            channelId = id,
                            name = resolvedName,
                            thumbnails = artist.thumbnails?.lastOrNull()?.url,
                        ),
                    )
                }
            }
        }

        engine.start(
            scope = viewModelScope,
            channelId = channelId,
            artistName = artistName,
            sortMode = _uiState.value.sortOption,
        )
    }

    fun refreshDiscography() {
        val channelId = loadedChannelId?.takeIf { it.isNotBlank() } ?: return
        engine.start(
            scope = viewModelScope,
            channelId = channelId,
            artistName = _uiState.value.artistName,
            sortMode = _uiState.value.sortOption,
            forceRefresh = true,
        )
    }

    fun loadRemainingReleases() {
        engine.loadRemainingReleases(
            scope = viewModelScope,
            sortMode = _uiState.value.sortOption,
        )
    }

    fun setSortOption(sort: DiscographySort) {
        if (_uiState.value.sortOption == sort) return
        _uiState.update { state ->
            val next = state.copy(sortOption = sort)
            next.copy(
                tracks =
                    filterAndSort(
                        raw = rawMergedTracks,
                        sort = sort,
                        includeCompilations = next.includeCompilations,
                        query = next.searchQuery,
                    ),
            )
        }
    }

    fun toggleIncludeCompilations() {
        _uiState.update { state ->
            val nextInc = !state.includeCompilations
            state.copy(
                includeCompilations = nextInc,
                tracks =
                    filterAndSort(
                        raw = rawMergedTracks,
                        sort = state.sortOption,
                        includeCompilations = nextInc,
                        query = state.searchQuery,
                    ),
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                tracks =
                    filterAndSort(
                        raw = rawMergedTracks,
                        sort = state.sortOption,
                        includeCompilations = state.includeCompilations,
                        query = query,
                    ),
            )
        }
    }

    fun toggleSearchExpanded() {
        _uiState.update { state ->
            val nextExpanded = !state.isSearchExpanded
            val nextQuery = if (nextExpanded) state.searchQuery else ""
            state.copy(
                isSearchExpanded = nextExpanded,
                searchQuery = nextQuery,
                tracks =
                    filterAndSort(
                        raw = rawMergedTracks,
                        sort = state.sortOption,
                        includeCompilations = state.includeCompilations,
                        query = nextQuery,
                    ),
            )
        }
    }

    fun toggleFollowed() {
        val channelId = loadedChannelId?.takeIf { it.isNotBlank() } ?: return
        val nextFollowed = !_uiState.value.isFollowed
        _uiState.update { it.copy(isFollowed = nextFollowed) }
        viewModelScope.launch {
            artistRepository.updateFollowedStatus(channelId, if (nextFollowed) 1 else 0)
        }
    }

    fun downloadAllTracks() {
        val tracks = _uiState.value.tracks
        val handler = downloadHandler ?: return
        if (tracks.isEmpty() || _uiState.value.isDownloadingAll) return
        _uiState.update { it.copy(isDownloadingAll = true) }
        viewModelScope.launch {
            try {
                for (track in tracks) {
                    if (track.videoId.isBlank()) continue
                    val existing = songRepository?.getSongById(track.videoId)?.firstOrNull()
                    if (existing == null) {
                        songRepository?.insertSong(track.toSongEntity())?.firstOrNull()
                    }
                    if (existing?.downloadState != STATE_DOWNLOADED) {
                        handler.downloadTrack(
                            track.videoId,
                            track.title,
                            track.thumbnails
                                ?.lastOrNull()
                                ?.url
                                .orEmpty(),
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(isDownloadingAll = false) }
            }
        }
    }

    private fun computeVisibleTracks(): List<Track> =
        filterAndSort(
            raw = rawMergedTracks,
            sort = _uiState.value.sortOption,
            includeCompilations = _uiState.value.includeCompilations,
            query = _uiState.value.searchQuery,
        )

    private fun filterAndSort(
        raw: List<MergedDiscographyTrack>,
        sort: DiscographySort,
        includeCompilations: Boolean,
        query: String,
    ): List<Track> {
        val sorted =
            DiscographyTrackMerger.sort(
                tracks = raw,
                mode = sort,
                includeCompilations = includeCompilations,
            )
        val trimmed = query.trim()
        val filtered =
            if (trimmed.isEmpty()) {
                sorted
            } else {
                sorted.filter { entry ->
                    entry.track.title.contains(trimmed, ignoreCase = true) ||
                        entry.track.artists?.any { it.name.contains(trimmed, ignoreCase = true) } == true ||
                        entry.track.album
                            ?.name
                            ?.contains(trimmed, ignoreCase = true) == true
                }
            }
        return filtered.map { it.track }
    }
}