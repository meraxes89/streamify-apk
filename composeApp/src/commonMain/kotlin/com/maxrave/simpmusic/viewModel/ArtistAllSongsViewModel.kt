package com.maxrave.simpmusic.viewModel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADED
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class ArtistAllSongsUiState(
    val artistName: String = "",
    val tracks: List<Track> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val isFollowed: Boolean = false,
    val isDownloadingAll: Boolean = false,
    val error: String? = null,
)

class ArtistAllSongsViewModel(
    private val artistRepository: ArtistRepository,
    private val albumRepository: AlbumRepository,
    private val songRepository: SongRepository? = null,
    private val downloadHandler: DownloadHandler? = null,
) : BaseViewModel() {
    private val _uiState = MutableStateFlow(ArtistAllSongsUiState())
    val uiState: StateFlow<ArtistAllSongsUiState> = _uiState.asStateFlow()

    private var loadedChannelId: String? = null
    private var nextContinuation: String? = null
    private var pendingReleaseIds: List<String> = emptyList()

    fun load(
        channelId: String,
        artistName: String = "",
    ) {
        if (channelId.isBlank() || loadedChannelId == channelId) return
        loadedChannelId = channelId
        nextContinuation = null
        pendingReleaseIds = emptyList()
        _uiState.value = ArtistAllSongsUiState(
            artistName = artistName,
            isLoading = true,
        )

        viewModelScope.launch {
            artistRepository.getArtistById(channelId).collect { entity ->
                _uiState.update { it.copy(isFollowed = entity?.followed ?: false) }
            }
        }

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
        val releaseIds =
            (artist.albums?.results.orEmpty().map { it.browseId } +
                artist.singles?.results.orEmpty().map { it.browseId })
                .filter { it.isNotBlank() }
                .distinct()

        artist.channelId?.takeIf { it.isNotBlank() }?.let { id ->
            artistRepository.insertArtist(
                ArtistEntity(
                    channelId = id,
                    name = resolvedName,
                    thumbnails = artist.thumbnails?.lastOrNull()?.url,
                ),
            )
        }

        if (continuation != null) {
            nextContinuation = continuation
            pendingReleaseIds = releaseIds
            _uiState.value =
                ArtistAllSongsUiState(
                    artistName = resolvedName,
                    tracks = initialTracks,
                    isLoading = false,
                    hasMore = true,
                    isFollowed = _uiState.value.isFollowed,
                )
            return
        }

        if (releaseIds.isEmpty()) {
            _uiState.value =
                ArtistAllSongsUiState(
                    artistName = resolvedName,
                    tracks = initialTracks,
                    isLoading = false,
                    hasMore = false,
                    isFollowed = _uiState.value.isFollowed,
                )
            return
        }

        aggregateReleases(resolvedName = resolvedName, initialTracks = initialTracks, releaseIds = releaseIds)
    }

    private suspend fun aggregateReleases(
        resolvedName: String = _uiState.value.artistName,
        initialTracks: List<Track> = _uiState.value.tracks,
        releaseIds: List<String>,
    ) {
        val merged = LinkedHashMap<String, Track>()
        for (t in initialTracks) {
            if (t.videoId.isNotBlank()) merged[t.videoId] = t
        }
        _uiState.update {
            it.copy(
                artistName = resolvedName,
                tracks = merged.values.toList(),
                isLoading = false,
                isLoadingMore = true,
                hasMore = false,
            )
        }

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
        pendingReleaseIds = emptyList()
        _uiState.update { it.copy(isLoadingMore = false, hasMore = false) }
    }

    fun loadMore() {
        val token = nextContinuation?.takeIf { it.isNotBlank() }
        if (token == null) {
            if (pendingReleaseIds.isNotEmpty() && !_uiState.value.isLoading && !_uiState.value.isLoadingMore) {
                val releases = pendingReleaseIds
                pendingReleaseIds = emptyList()
                viewModelScope.launch {
                    aggregateReleases(releaseIds = releases)
                }
            }
            return
        }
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
                            hasMore = nextContinuation != null || pendingReleaseIds.isNotEmpty(),
                        )
                    }
                }
                is Resource.Error -> {
                    nextContinuation = null
                    if (pendingReleaseIds.isNotEmpty()) {
                        val releases = pendingReleaseIds
                        pendingReleaseIds = emptyList()
                        aggregateReleases(releaseIds = releases)
                    } else {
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
                            track.thumbnails?.lastOrNull()?.url.orEmpty(),
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(isDownloadingAll = false) }
            }
        }
    }
}
