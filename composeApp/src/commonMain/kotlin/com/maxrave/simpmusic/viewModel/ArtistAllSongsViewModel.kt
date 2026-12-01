package com.maxrave.simpmusic.viewModel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class ArtistAllSongsUiState(
    val artistName: String = "",
    val tracks: List<Track> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
)

class ArtistAllSongsViewModel(
    private val artistRepository: ArtistRepository,
    private val albumRepository: AlbumRepository,
) : BaseViewModel() {
    private val _uiState = MutableStateFlow(ArtistAllSongsUiState())
    val uiState: StateFlow<ArtistAllSongsUiState> = _uiState.asStateFlow()

    private var loadedChannelId: String? = null
    private var nextContinuation: String? = null

    fun load(
        channelId: String,
        artistName: String = "",
    ) {
        if (channelId.isBlank() || loadedChannelId == channelId) return
        loadedChannelId = channelId
        nextContinuation = null
        _uiState.value = ArtistAllSongsUiState(
            artistName = artistName,
            isLoading = true,
        )

        viewModelScope.launch {
            artistRepository.getArtistData(channelId).collect { res ->
                when (res) {
                    is Resource.Success -> {
                        val artist = res.data
                        if (artist == null) {
                            _uiState.update { it.copy(isLoading = false, error = "Artist not found") }
                            return@collect
                        }
                        handleInitialArtist(artist, fallbackName = artistName)
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                error = res.message ?: "Failed to load artist songs",
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleInitialArtist(
        artist: ArtistBrowse,
        fallbackName: String,
    ) {
        val initialTracks =
            artist.songs?.results
                ?.map { it.toTrack() }
                ?.distinctBy { it.videoId }
                .orEmpty()
        val continuation = artist.songs?.continuation?.takeIf { it.isNotBlank() }
        val resolvedName = artist.name.ifBlank { fallbackName }

        if (continuation != null) {
            nextContinuation = continuation
            _uiState.value =
                ArtistAllSongsUiState(
                    artistName = resolvedName,
                    tracks = initialTracks,
                    isLoading = false,
                    hasMore = true,
                )
            return
        }

        // Fallback when the artist shelf provides no continuation: aggregate tracks from albums + singles.
        val releaseIds =
            (artist.albums?.results.orEmpty().map { it.browseId } +
                artist.singles?.results.orEmpty().map { it.browseId })
                .filter { it.isNotBlank() }
                .distinct()

        if (releaseIds.isEmpty()) {
            _uiState.value =
                ArtistAllSongsUiState(
                    artistName = resolvedName,
                    tracks = initialTracks,
                    isLoading = false,
                    hasMore = false,
                )
            return
        }

        val merged = LinkedHashMap<String, Track>()
        for (t in initialTracks) {
            if (t.videoId.isNotBlank()) merged[t.videoId] = t
        }
        _uiState.value =
            ArtistAllSongsUiState(
                artistName = resolvedName,
                tracks = merged.values.toList(),
                isLoading = false,
                isLoadingMore = true,
                hasMore = false,
            )

        for (browseId in releaseIds) {
            val albumRes =
                runCatching {
                    albumRepository.getAlbumData(browseId).first()
                }.getOrNull()
            val albumTracks = (albumRes as? Resource.Success)?.data?.tracks.orEmpty()
            var added = false
            for (t in albumTracks) {
                if (t.videoId.isNotBlank() && !merged.containsKey(t.videoId)) {
                    merged[t.videoId] = t
                    added = true
                }
            }
            if (added) {
                _uiState.update { it.copy(tracks = merged.values.toList()) }
            }
        }
        _uiState.update { it.copy(isLoadingMore = false, hasMore = false) }
    }

    fun loadMore() {
        val token = nextContinuation?.takeIf { it.isNotBlank() } ?: return
        if (_uiState.value.isLoading || _uiState.value.isLoadingMore) return

        _uiState.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            when (val res = artistRepository.getArtistSongsContinuation(token)) {
                is Resource.Success -> {
                    val page = res.data
                    val newTracks = page?.tracks.orEmpty()
                    val existing = _uiState.value.tracks
                    val seen = existing.mapTo(HashSet(existing.size + newTracks.size)) { it.videoId }
                    val combined = existing + newTracks.filter { it.videoId.isNotBlank() && seen.add(it.videoId) }
                    nextContinuation = page?.continuation?.takeIf { it.isNotBlank() }
                    _uiState.update {
                        it.copy(
                            tracks = combined,
                            isLoadingMore = false,
                            hasMore = nextContinuation != null,
                        )
                    }
                }
                is Resource.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            hasMore = false,
                        )
                    }
                }
            }
        }
    }
}
