package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.viewModelScope
import com.maxrave.common.Config
import com.maxrave.common.Config.REMOVED_SONG_DATE_TIME
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toArrayListTrack
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.ui.screen.home.analytics.monthFullNameResource
import com.maxrave.simpmusic.ui.screen.library.LibraryDynamicPlaylistType
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import org.koin.core.component.inject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.playlist
import simpmusic.composeapp.generated.resources.removed_download
import simpmusic.composeapp.generated.resources.wrapped_recap_month
import simpmusic.composeapp.generated.resources.wrapped_recap_month_year

class LibraryDynamicPlaylistViewModel(
    private val songRepository: SongRepository,
    private val artistRepository: ArtistRepository,
    private val analyticsRepository: AnalyticsRepository,
    private val cacheRepository: CacheRepository,
    private val albumRepository: AlbumRepository,
    private val sortDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : BaseViewModel() {
    private val downloadUtils: DownloadHandler by inject()

    private val _listFavoriteSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listFavoriteSong: StateFlow<List<SongEntity>> get() = _listFavoriteSong.asStateFlow()

    private val _listFavoriteAlbums: MutableStateFlow<List<AlbumEntity>> = MutableStateFlow(emptyList())
    val listFavoriteAlbums: StateFlow<List<AlbumEntity>> get() = _listFavoriteAlbums.asStateFlow()

    private val _listFollowedArtist: MutableStateFlow<List<ArtistEntity>> = MutableStateFlow(emptyList())
    val listFollowedArtist: StateFlow<List<ArtistEntity>> get() = _listFollowedArtist.asStateFlow()

    private val _listMostPlayedSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listMostPlayedSong: StateFlow<List<SongEntity>> get() = _listMostPlayedSong.asStateFlow()

    private val _listDownloadedSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listDownloadedSong: StateFlow<List<SongEntity>> get() = _listDownloadedSong.asStateFlow()

    /**
     * One month's top songs, filled in only once a route names the month.
     *
     * Unlike the four lists above it is not started in [init] and not observed: there is no
     * "current" month here — the screen may be showing any of the last twelve — so loading is
     * driven by [getMonthlyRecapSong].
     */
    private val _listMonthlyRecapSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listMonthlyRecapSong: StateFlow<List<SongEntity>> get() = _listMonthlyRecapSong.asStateFlow()

    /**
     * The name of the month [_listMonthlyRecapSong] currently holds, resolved when it was loaded.
     *
     * Resolved there rather than where the queue is built because "Recap January" needs a format
     * argument, and the only `getString` that takes one suspends.
     */
    private var loadedRecapName: String? = null
    private var monthlyRecapJob: Job? = null

    /**
     * Liked songs crediting one artist, filled in once a route names the artist — the same shape as
     * [_listMonthlyRecapSong], since there is no artist to observe until then.
     */
    private val _listArtistLikedSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listArtistLikedSong: StateFlow<List<SongEntity>> get() = _listArtistLikedSong.asStateFlow()

    /** That artist's name for the header, or null when the artist was never stored. */
    private val _artistLikedName: MutableStateFlow<String?> = MutableStateFlow(null)
    val artistLikedName: StateFlow<String?> get() = _artistLikedName.asStateFlow()
    private var artistLikedJob: Job? = null

    /**
     * Songs the player cache holds in full and that are not downloaded — what plays offline without
     * having been downloaded. Loaded on demand like the recap: the player cache is no database
     * table, so there is nothing to observe, and the screen reloads it each time it opens.
     */
    private val _listCachedSong: MutableStateFlow<List<SongEntity>> = MutableStateFlow(emptyList())
    val listCachedSong: StateFlow<List<SongEntity>> get() = _listCachedSong.asStateFlow()
    private var cachedSongJob: Job? = null
    private var playJob: Job? = null

    init {
        getFavoriteSong()
        getFavoriteAlbums()
        getFollowedArtist()
        getMostPlayedSong()
        getDownloadedSong()
    }

    private fun getFavoriteAlbums() {
        viewModelScope.launch {
            albumRepository.getLikedAlbums().collectLatest { albums ->
                _listFavoriteAlbums.value =
                    withContext(sortDispatcher) {
                        albums.sortedByDescending {
                            it.favoriteAt ?: it.inLibrary
                        }
                    }
            }
        }
    }

    private fun getFavoriteSong() {
        viewModelScope.launch {
            songRepository.getLikedSongs().collectLatest { likedSong ->
                _listFavoriteSong.value =
                    withContext(sortDispatcher) {
                        likedSong.sortedByDescending {
                            it.favoriteAt ?: REMOVED_SONG_DATE_TIME
                        }
                    }
            }
        }
    }

    private fun getFollowedArtist() {
        viewModelScope.launch {
            artistRepository.getFollowedArtists().collectLatest { followedArtist ->
                _listFollowedArtist.value =
                    withContext(sortDispatcher) {
                        followedArtist.sortedByDescending {
                            it.followedAt ?: REMOVED_SONG_DATE_TIME
                        }
                    }
            }
        }
    }

    private fun getMostPlayedSong() {
        viewModelScope.launch {
            songRepository.getMostPlayedSongs().collectLatest { mostPlayedSong ->
                _listMostPlayedSong.value =
                    withContext(sortDispatcher) {
                        mostPlayedSong.sortedByDescending { it.totalPlayTime }
                    }
            }
        }
    }

    private fun getDownloadedSong() {
        viewModelScope.launch {
            songRepository.getDownloadedSongs().collectLatest { downloadedSong ->
                _listDownloadedSong.value =
                    withContext(sortDispatcher) {
                        (downloadedSong ?: emptyList()).sortedByDescending {
                            it.downloadedAt ?: REMOVED_SONG_DATE_TIME
                        }
                    }
            }
        }
    }

    /**
     * One calendar month's top songs, newest ranking first.
     *
     * Same two steps the Analytics screen's top-tracks list takes — the ranking from
     * [com.maxrave.domain.repository.AnalyticsRepository], then each row's `videoId` paired with
     * its stored [SongEntity] — so a recap and the Analytics list can never disagree about what
     * was played.
     *
     * The month's bounds are local wall-clock and inclusive at both ends, matching
     * `WrappedViewModel.yearRange`: the query underneath matches with `BETWEEN`, so ending at
     * midnight on the 1st of the next month would drop the last day of this one.
     */
    fun getMonthlyRecapSong(recap: LibraryDynamicPlaylistType.MonthlyRecap) {
        monthlyRecapJob?.cancel()
        monthlyRecapJob =
            viewModelScope.launch {
                loadedRecapName = recapName(recap)
                val firstDay = LocalDate(recap.year, recap.month, 1)
                val lastDay = firstDay.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
                analyticsRepository
                    .queryTopPlayedSongsInRange(
                        startTimestamp = firstDay.atTime(0, 0),
                        endTimestamp = lastDay.atTime(23, 59, 59),
                    ).collectLatest { rows ->
                        _listMonthlyRecapSong.value =
                            rows
                                // Capped after resolving, not before: a row whose song row is gone
                                // would otherwise leave a "top 50" 49 long. The query already stops at
                                // 100, so this reaches at most that far — the same shape as
                                // `WrappedViewModel.resolveTop`.
                                .mapNotNull { songRepository.getSongById(it.videoId).lastOrNull() }
                                .take(MONTHLY_RECAP_LIMIT)
                    }
            }
    }

    /**
     * Liked songs crediting [artistLiked]'s artist, ordered like [getFavoriteSong] so this list and
     * Favorites agree. Observed rather than read once: unliking a song here drops it from the list.
     */
    fun getArtistLikedSong(artistLiked: LibraryDynamicPlaylistType.ArtistLiked) {
        artistLikedJob?.cancel()
        artistLikedJob =
            viewModelScope.launch {
                launch {
                    _artistLikedName.value = artistRepository.getArtistById(artistLiked.channelId).firstOrNull()?.name
                }
                launch {
                    songRepository.getLikedSongsByArtist(artistLiked.channelId).collectLatest { likedSong ->
                        _listArtistLikedSong.value =
                            withContext(sortDispatcher) {
                                likedSong.sortedByDescending {
                                    it.favoriteAt ?: REMOVED_SONG_DATE_TIME
                                }
                            }
                    }
                }
            }
    }

    fun getCachedSong() {
        cachedSongJob?.cancel()
        cachedSongJob =
            viewModelScope.launch {
                _listCachedSong.value = loadCachedSongs(cacheRepository, songRepository, sortDispatcher)
            }
    }

    /**
     * Removes the downloads behind the Downloaded list's multi-select action, the same way the
     * song menu's Download toggle does.
     *
     * The rows leave the list first: [SongRepository.getDownloadedSongs] is read once rather than
     * observed, so nothing else would take them off the screen.
     */
    fun removeDownloads(videoIds: List<String>) {
        if (videoIds.isEmpty()) return
        _listDownloadedSong.update { songs -> songs.filterNot { it.videoId in videoIds } }
        viewModelScope.launch {
            // Off the main thread: Desktop's removeDownload scans the downloads folder once per
            // song, and a selection can hold 25 of them.
            withContext(Dispatchers.IO) {
                videoIds.forEach { videoId ->
                    downloadUtils.removeDownload(videoId)
                    songRepository.updateDownloadState(videoId, DownloadState.STATE_NOT_DOWNLOADED)
                }
            }
            // One toast for the batch, as the other selection actions do.
            makeToast(resolveString(Res.string.removed_download))
        }
    }

    fun removeFromCache(videoId: String) {
        viewModelScope.launch {
            cacheRepository.removeCachedSong(videoId)
            getCachedSong()
        }
    }

    /** "Recap January", or "Recap January 2025" once the year stops being obvious. */
    private suspend fun recapName(recap: LibraryDynamicPlaylistType.MonthlyRecap): String {
        val month =
            org.jetbrains.compose.resources
                .getString(monthFullNameResource(Month(recap.month)))
        return if (recap.year == now().date.year) {
            org.jetbrains.compose.resources
                .getString(Res.string.wrapped_recap_month, month)
        } else {
            org.jetbrains.compose.resources
                .getString(Res.string.wrapped_recap_month_year, month, recap.year.toString())
        }
    }

    /**
     * What the Now Playing screen calls the queue this screen started.
     *
     * A recap cannot answer [LibraryDynamicPlaylistType.name] with its own name, so it is the one
     * case read from the name resolved at load time instead.
     */
    private suspend fun playlistName(type: LibraryDynamicPlaylistType): String {
        val name =
            when (type) {
                is LibraryDynamicPlaylistType.MonthlyRecap -> loadedRecapName ?: resolveString(type.name())
                is LibraryDynamicPlaylistType.ArtistLiked ->
                    listOfNotNull(resolveString(type.name()), _artistLikedName.value).joinToString(" · ")
                else -> resolveString(type.name())
            }
        return "${resolveString(Res.string.playlist)} $name"
    }

    fun playSong(
        videoId: String,
        type: LibraryDynamicPlaylistType,
    ) {
        val (targetList, playTrack) =
            when (type) {
                LibraryDynamicPlaylistType.Favorite -> listFavoriteSong.value to listFavoriteSong.value.find { it.videoId == videoId }
                LibraryDynamicPlaylistType.Downloaded -> listDownloadedSong.value to listDownloadedSong.value.find { it.videoId == videoId }
                LibraryDynamicPlaylistType.Cached -> listCachedSong.value to listCachedSong.value.find { it.videoId == videoId }
                LibraryDynamicPlaylistType.Followed -> return
                LibraryDynamicPlaylistType.MostPlayed -> listMostPlayedSong.value to listMostPlayedSong.value.find { it.videoId == videoId }
                is LibraryDynamicPlaylistType.MonthlyRecap ->
                    listMonthlyRecapSong.value to listMonthlyRecapSong.value.find { it.videoId == videoId }
                is LibraryDynamicPlaylistType.ArtistLiked ->
                    listArtistLikedSong.value to listArtistLikedSong.value.find { it.videoId == videoId }
                else -> return
            }
        if (playTrack == null) return
        playJob?.cancel()
        playJob =
            viewModelScope.launch {
                val resolvedName = playlistName(type)
                setQueueData(
                    QueueData.Data(
                        listTracks = targetList.toArrayListTrack(),
                        firstPlayedTrack = playTrack.toTrack(),
                        playlistId = null,
                        playlistName = resolvedName,
                        playlistType = PlaylistType.RADIO,
                        continuation = null,
                    ),
                )
                loadMediaItem(
                    playTrack.toTrack(),
                    Config.PLAYLIST_CLICK,
                    targetList.indexOf(playTrack).coerceAtLeast(0),
                )
            }
    }

    private fun getSongList(type: LibraryDynamicPlaylistType): List<SongEntity> =
        when (type) {
            LibraryDynamicPlaylistType.Favorite -> listFavoriteSong.value
            LibraryDynamicPlaylistType.Downloaded -> listDownloadedSong.value
            LibraryDynamicPlaylistType.Cached -> listCachedSong.value
            LibraryDynamicPlaylistType.MostPlayed -> listMostPlayedSong.value
            is LibraryDynamicPlaylistType.MonthlyRecap -> listMonthlyRecapSong.value
            is LibraryDynamicPlaylistType.ArtistLiked -> listArtistLikedSong.value
            else -> emptyList()
        }

    fun playAll(type: LibraryDynamicPlaylistType) {
        val targetList = getSongList(type)
        val firstTrack = targetList.firstOrNull() ?: return
        playJob?.cancel()
        playJob =
            viewModelScope.launch {
                val resolvedName = playlistName(type)
                setQueueData(
                    QueueData.Data(
                        listTracks = targetList.toArrayListTrack(),
                        firstPlayedTrack = firstTrack.toTrack(),
                        playlistId = null,
                        playlistName = resolvedName,
                        playlistType = PlaylistType.RADIO,
                        continuation = null,
                    ),
                )
                loadMediaItem(
                    firstTrack.toTrack(),
                    Config.PLAYLIST_CLICK,
                    0,
                )
            }
    }

    fun shuffle(type: LibraryDynamicPlaylistType) {
        val targetList = getSongList(type)
        if (targetList.isEmpty()) return
        playJob?.cancel()
        playJob =
            viewModelScope.launch {
                val shuffledList = targetList.shuffled()
                val firstTrack = shuffledList.first()
                val resolvedName = playlistName(type)
                setQueueData(
                    QueueData.Data(
                        listTracks = shuffledList.toArrayListTrack(),
                        firstPlayedTrack = firstTrack.toTrack(),
                        playlistId = null,
                        playlistName = resolvedName,
                        playlistType = PlaylistType.RADIO,
                        continuation = null,
                    ),
                )
                loadMediaItem(
                    firstTrack.toTrack(),
                    Config.PLAYLIST_CLICK,
                    0,
                )
            }
    }

    companion object {
        /** Songs a monthly recap holds. The ranking underneath already stops at 100. */
        private const val MONTHLY_RECAP_LIMIT = 50
    }
}

/**
 * Songs the player cache holds in full and that are not downloaded, last played first — the
 * "Cached" list, and the card in Library that previews it. A cached song whose row was swept by
 * "clear listening history" has nothing to show, so it is left out.
 */
internal suspend fun loadCachedSongs(
    cacheRepository: CacheRepository,
    songRepository: SongRepository,
    sortDispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<SongEntity> {
    val ids = cacheRepository.getFullyCachedSongIds()
    if (ids.isEmpty()) return emptyList()
    val songs = songRepository.getSongsByListVideoId(ids).first()
    return withContext(sortDispatcher) {
        songs
            .filter { it.downloadState != DownloadState.STATE_DOWNLOADED }
            .sortedByDescending { it.inLibrary }
    }
}