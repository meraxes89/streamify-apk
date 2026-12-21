package com.maxrave.simpmusic.viewModel

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.compose.LazyPagingItems
import androidx.paging.filter
import androidx.paging.insertFooterItem
import com.maxrave.common.ASC
import com.maxrave.common.CUSTOM_ORDER
import com.maxrave.common.Config
import com.maxrave.common.DESC
import com.maxrave.common.LOCAL_PLAYLIST_ID
import com.maxrave.common.TITLE
import com.maxrave.data.db.Converters
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADED
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADING
import com.maxrave.domain.data.entities.DownloadState.STATE_NOT_DOWNLOADED
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SetVideoIdEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistArtworkRepository
import com.maxrave.simpmusic.ui.component.PlaylistArtSpec
import com.maxrave.simpmusic.ui.component.toArtSpec
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.utils.collectLatestResource
import com.maxrave.domain.utils.collectResource
import com.maxrave.domain.utils.toArrayListTrack
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.logger.LogLevel
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import com.maxrave.simpmusic.pagination.PagingActions
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import org.koin.core.component.inject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.add_to_queue
import simpmusic.composeapp.generated.resources.added_to_playlist
import simpmusic.composeapp.generated.resources.added_to_queue
import simpmusic.composeapp.generated.resources.added_to_youtube_playlist
import simpmusic.composeapp.generated.resources.can_t_add_to_youtube_playlist
import simpmusic.composeapp.generated.resources.can_t_delete_from_youtube_playlist
import simpmusic.composeapp.generated.resources.delete
import simpmusic.composeapp.generated.resources.delete_song_from_playlist
import simpmusic.composeapp.generated.resources.error
import simpmusic.composeapp.generated.resources.playlist
import simpmusic.composeapp.generated.resources.playlist_is_empty
import simpmusic.composeapp.generated.resources.removed_from_YouTube_playlist
import simpmusic.composeapp.generated.resources.suggest
import simpmusic.composeapp.generated.resources.synced
import simpmusic.composeapp.generated.resources.syncing
import simpmusic.composeapp.generated.resources.unsynced
import simpmusic.composeapp.generated.resources.unsyncing
import simpmusic.composeapp.generated.resources.updated
import simpmusic.composeapp.generated.resources.updated_to_youtube_playlist
import simpmusic.composeapp.generated.resources.updating

class LocalPlaylistViewModel(
    private val dataStoreManager: DataStoreManager,
    private val songRepository: SongRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    playlistArtworkRepository: PlaylistArtworkRepository? = null,
) : BaseViewModel() {
    val playlistArtMap: StateFlow<Map<Long, PlaylistArtSpec>> =
        playlistArtworkRepository
            ?.observeAllPlaylistArt()
            ?.map { map -> map.mapValues { (_, proj) -> proj.toArtSpec() } }
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
            ?: MutableStateFlow(emptyMap())
    private val converter = Converters()
    private val downloadUtils: DownloadHandler by inject<DownloadHandler>()
    private val playlistSyncEngine: com.streamify.sync.playlist.PlaylistSyncEngine? by lazy {
        runCatching { getKoin().getOrNull<com.streamify.sync.playlist.PlaylistSyncEngine>() }.getOrNull()
    }

    private fun triggerPlaneGPushIfSynced(syncId: String? = _uiState.value.syncId) {
        val targetSyncId = syncId?.takeIf { it.isNotBlank() } ?: return
        if (!com.streamify.sync.StreamifySyncEngine.planeGPlaylistFenceEnabled) return
        val engine = playlistSyncEngine ?: return
        viewModelScope.launch {
            engine.pushPendingForPlaylist(targetSyncId)
        }
    }

    private var _offset: MutableStateFlow<Int> = MutableStateFlow(0)
    val offset: StateFlow<Int> get() = _offset.asStateFlow()

    fun setOffset(offset: Int) {
        _offset.value = offset
    }

    private val _loading: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val loading: StateFlow<Boolean> get() = _loading.asStateFlow()

    private val _uiState: MutableStateFlow<LocalPlaylistState> = MutableStateFlow(LocalPlaylistState.initial())
    val uiState: StateFlow<LocalPlaylistState> get() = _uiState.asStateFlow()

    private var filterChosen = false
    private var filterLoadJob: Job? = null

    private fun setFilter(filterState: FilterState) {
        _uiState.update {
            it.copy(
                filterState = filterState,
            )
        }
    }

    fun setBrush(brush: List<Color>) {
        _uiState.update {
            it.copy(
                colors = brush,
            )
        }
    }

    private var newUpdateJob: Job? = null

    init {
        filterLoadJob =
            viewModelScope.launch {
                val savedFilter =
                    when (dataStoreManager.localPlaylistFilter.first()) {
                        DataStoreManager.LOCAL_PLAYLIST_FILTER_OLDER_FIRST -> FilterState.OlderFirst
                        DataStoreManager.LOCAL_PLAYLIST_FILTER_NEWER_FIRST -> FilterState.NewerFirst
                        DataStoreManager.LOCAL_PLAYLIST_FILTER_TITLE -> FilterState.Title
                        DataStoreManager.LOCAL_PLAYLIST_FILTER_CUSTOM_ORDER -> FilterState.CustomOrder
                        else -> FilterState.OlderFirst
                    }
                if (!filterChosen) {
                    setFilter(savedFilter)
                }
            }
        viewModelScope.launch {
            val listTrackStringJob =
                launch {
                    uiState
                        .map { it.downloadState }
                        .distinctUntilChanged()
                        .collectLatest { downloadState ->
                            if (downloadState == STATE_DOWNLOADED || downloadState == STATE_DOWNLOADING) {
                                newUpdateJob?.cancel()
                                newUpdateJob =
                                    launch(Dispatchers.IO) {
                                        localPlaylistRepository
                                            .listTrackFlow(uiState.value.id)
                                            .distinctUntilChanged()
                                            .collectLatest { list ->
                                                val currentList = uiState.value.trackCount
                                                val newList = list.size
                                                log("newList: $list")
                                                log("currentList: $currentList, newList: $newList")
                                                if (newList > currentList) {
                                                    updatePlaylistState(uiState.value.id, refresh = true)
                                                }
                                                val fullTracks = localPlaylistRepository.getFullPlaylistTracks(id = uiState.value.id)
                                                val notDownloadedList =
                                                    fullTracks
                                                        .filter {
                                                            it.downloadState != STATE_DOWNLOADED &&
                                                                it.downloadState != STATE_DOWNLOADING
                                                        }.map { it.videoId }
                                                if (fullTracks.isEmpty()) {
                                                    updatePlaylistDownloadState(uiState.value.id, STATE_NOT_DOWNLOADED)
                                                } else if (fullTracks.all { it.downloadState == STATE_DOWNLOADED } &&
                                                    downloadState != STATE_DOWNLOADED
                                                ) {
                                                    updatePlaylistDownloadState(uiState.value.id, STATE_DOWNLOADED)
                                                } else if (
                                                    fullTracks.any { it.downloadState == STATE_DOWNLOADING } &&
                                                    fullTracks.any { it.downloadState != STATE_DOWNLOADED } &&
                                                    downloadState != STATE_DOWNLOADING
                                                ) {
                                                    updatePlaylistDownloadState(uiState.value.id, STATE_DOWNLOADING)
                                                } else if (notDownloadedList.isNotEmpty()) {
                                                    updatePlaylistDownloadState(uiState.value.id, STATE_DOWNLOADING)
                                                    downloadTracks(notDownloadedList)
                                                }
                                            }
                                    }
                            }
                        }
                }
            val resetSuggestions =
                launch {
                    uiState
                        .map {
                            it.id
                        }.distinctUntilChanged()
                        .collectLatest {
                            _uiState.update {
                                it.copy(
                                    suggestions = null,
                                )
                            }
                        }
                }
            listTrackStringJob.join()
            resetSuggestions.join()
        }
    }

    private val _tracksPagingState: MutableStateFlow<PagingData<Pair<SongEntity, PairSongLocalPlaylist>>> =
        MutableStateFlow(
            PagingData.empty(),
        )
    val tracksPagingState: StateFlow<PagingData<Pair<SongEntity, PairSongLocalPlaylist>>> get() = _tracksPagingState.asStateFlow()

    private val _searchQuery: MutableStateFlow<String> = MutableStateFlow("")
    val searchQuery: StateFlow<String> get() = _searchQuery.asStateFlow()

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    /**
     * Results for the search box, entirely separate from [tracksPagingState].
     *
     * Deliberately not a filter over the paged list: PagingData.filter only sees pages already
     * loaded, so on a long playlist a track would be findable or not depending on how far the
     * user had scrolled. This queries the database instead and returns a plain list.
     *
     * Below two characters it emits nothing — a single letter matches most of a playlist, which
     * is neither useful to read nor cheap to fetch.
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val searchResults: StateFlow<List<Pair<SongEntity, PairSongLocalPlaylist>>> =
        _searchQuery
            .debounce(250)
            .distinctUntilChanged()
            .flatMapLatest { raw ->
                val query = raw.trim()
                if (query.length < 2) {
                    flowOf(emptyList())
                } else {
                    localPlaylistRepository.searchTracks(uiState.value.id, query)
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val lazyTrackPagingItems: MutableStateFlow<LazyPagingItems<Pair<SongEntity, PairSongLocalPlaylist>>?> = MutableStateFlow(null)
    private var playJob: Job? = null
    private var tracksPagingJob: Job? = null
    private var playlistStateJob: Job? = null
    private var downloadFullPlaylistJob: Job? = null
    private var downloadTracksJob: Job? = null
    private var setVideoIdJob: Job? = null

    fun setLazyTrackPagingItems(lazyPagingItems: LazyPagingItems<Pair<SongEntity, PairSongLocalPlaylist>>) {
        lazyTrackPagingItems.value = lazyPagingItems
        Logger.d(tag, "setLazyTrackPagingItems: ${lazyTrackPagingItems.value?.itemCount}")
    }

    private val modifications = MutableStateFlow<List<PagingActions<Pair<SongEntity, PairSongLocalPlaylist>>>>(emptyList())

    private fun getTracksPagingState(
        id: Long,
        filterState: FilterState,
    ) {
        tracksPagingJob?.cancel()
        tracksPagingJob =
            viewModelScope.launch {
                Logger.w("LocalPlaylistViewModel", "getTracksPagingState: ${uiState.value}")
                modifications.value = listOf()
                localPlaylistRepository
                    .getTracksPaging(
                        id,
                        filterState,
                    ).distinctUntilChanged()
                    .cachedIn(viewModelScope)
                    .combine(modifications) { pagingData, modifications ->
                        modifications.fold(pagingData) { data, actions ->
                            applyActions(data, actions)
                        }
                    }.collectLatest {
                        _tracksPagingState.value = it
                    }
            }
    }

    private fun applyActions(
        pagingData: PagingData<Pair<SongEntity, PairSongLocalPlaylist>>,
        actions: PagingActions<Pair<SongEntity, PairSongLocalPlaylist>>,
    ): PagingData<Pair<SongEntity, PairSongLocalPlaylist>> =
        when (actions) {
            is PagingActions.Insert -> {
                val loadState = lazyTrackPagingItems.value?.loadState
                val list =
                    lazyTrackPagingItems.value
                        ?.itemSnapshotList
                        ?.toList()
                        ?.filterNotNull()
                        ?.map { it.first.videoId }
                        ?: emptyList()
                Logger.w(tag, "applyActions: $loadState")
                if (loadState?.refresh is LoadState.NotLoading &&
                    loadState.append is LoadState.NotLoading &&
                    !list.contains(actions.item.first.videoId)
                ) {
                    pagingData
                        .insertFooterItem(item = actions.item)
                } else {
                    pagingData
                }
            }

            is PagingActions.Remove -> {
                pagingData.filter {
                    actions.item.first.videoId != it.first.videoId
                }
            }
        }

    private fun onApplyActions(actions: PagingActions<Pair<SongEntity, PairSongLocalPlaylist>>) {
        modifications.value += actions
    }

    fun getSuggestions(playlistId: Long) {
        _loading.value = true
        viewModelScope.launch {
            localPlaylistRepository.getSuggestionsTrackForPlaylist(playlistId).collectLatestResource(
                onSuccess = { res ->
                    val reloadParams = res?.first
                    val songs = res?.second
                    if (reloadParams != null && songs != null) {
                        _uiState.update {
                            it.copy(
                                suggestions =
                                    LocalPlaylistState.SuggestionSongs(
                                        reloadParams = reloadParams,
                                        songs = songs,
                                    ),
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                suggestions = null,
                            )
                        }
                    }
                    _loading.value = false
                },
                onError = { e ->
                    makeToast(e)
                    _loading.value = false
                    _uiState.update {
                        it.copy(
                            suggestions = null,
                        )
                    }
                },
            )
        }
    }

    fun reloadSuggestion() {
        _loading.value = true
        viewModelScope.launch {
            val param = uiState.value.suggestions?.reloadParams
            if (param != null) {
                val errorText = resolveString(Res.string.error)
                localPlaylistRepository.reloadSuggestionPlaylist(param).collectLatestResource(
                    onSuccess = { res ->
                        val reloadParams = res?.first
                        val songs = res?.second
                        if (reloadParams != null && songs != null) {
                            _uiState.update {
                                it.copy(
                                    suggestions =
                                        LocalPlaylistState.SuggestionSongs(
                                            reloadParams = reloadParams,
                                            songs = songs,
                                        ),
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    suggestions = null,
                                )
                            }
                        }
                        _loading.value = false
                    },
                    onError = {
                        _uiState.update { it.copy(suggestions = null) }
                        makeToast(errorText)
                        _loading.value = false
                    },
                )
            }
        }
    }

    fun updatePlaylistDownloadState(
        id: Long,
        state: Int,
    ) {
        viewModelScope.launch {
            localPlaylistRepository
                .updateDownloadState(
                    id,
                    state,
                    getString(Res.string.updated),
                ).collectLatestResource(
                    onSuccess = { mess ->
                        Logger.d(tag, "updatePlaylistDownloadState: $mess")
                        _uiState.update {
                            it.copy(
                                downloadState = state,
                            )
                        }
                    },
                )
        }
    }

    private val _listJob: MutableStateFlow<ArrayList<SongEntity>> = MutableStateFlow(arrayListOf())
    val listJob: StateFlow<ArrayList<SongEntity>> get() = _listJob.asStateFlow()

//        var downloadState: StateFlow<List<Download?>>
//        viewModelScope.launch {
//            downloadState = downloadUtils.getAllDownloads().stateIn(viewModelScope)
//            downloadState.collectLatest { down ->
//                if (down.isNotEmpty()){
//                    var count = 0
//                    down.forEach { downloadItem ->
//                        if (downloadItem?.state == Download.STATE_COMPLETED) {
//                            count++
//                        }
//                        else if (downloadItem?.state == Download.STATE_FAILED) {
//                            updatePlaylistDownloadState(id, DownloadState.STATE_DOWNLOADING)
//                        }
//                    }
//                    if (count == down.size) {
//                        mainRepository.getLocalPlaylist(id).collect{ playlist ->
//                            mainRepository.getSongsByListVideoId(playlist.tracks!!).collect{ tracks ->
//                                tracks.forEach { track ->
//                                    if (track.downloadState != DownloadState.STATE_DOWNLOADED) {
//                                        mainRepository.updateDownloadState(track.videoId, DownloadState.STATE_NOT_DOWNLOADED)
//                                        Toast.makeText(getApplication(), "Download Failed", Toast.LENGTH_SHORT).show()
//                                    }
//                                }
//                            }
//                        }
//                        Logger.d("Check Downloaded", "Downloaded")
//                        updatePlaylistDownloadState(id, DownloadState.STATE_DOWNLOADED)
//                        Toast.makeText(getApplication(), "Download Completed", Toast.LENGTH_SHORT).show()
//                    }
//                    else {
//                        updatePlaylistDownloadState(id, DownloadState.STATE_DOWNLOADING)
//                    }
//                }
//                else {
//                    updatePlaylistDownloadState(id, DownloadState.STATE_NOT_DOWNLOADED)
//                }
//            }
//        }
//    }

    fun updatePlaylistTitle(
        title: String,
        id: Long,
    ) {
        viewModelScope.launch {
            showLoadingDialog(message = resolveString(Res.string.updating))
            localPlaylistRepository
                .updateTitleLocalPlaylist(
                    id,
                    title,
                    resolveString(Res.string.updated),
                    resolveString(Res.string.updated_to_youtube_playlist),
                    resolveString(Res.string.error),
                ).collectResource(
                    onSuccess = {
                        makeToast(it)
                        updatePlaylistState(id)
                        triggerPlaneGPushIfSynced()
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        hideLoadingDialog()
                    },
                )
        }
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    fun deletePlaylist(id: Long) {
        viewModelScope.launch {
            val deleteText = resolveString(Res.string.delete)
            showLoadingDialog(message = deleteText)
            val playlistResource = localPlaylistRepository.getLocalPlaylist(id).firstOrNull()
            val playlist = playlistResource?.data
            val syncId = resolveCloudDeleteSyncId(playlist?.syncId)
            _uiState.value = LocalPlaylistState.initial()
            localPlaylistRepository
                .deleteLocalPlaylist(id, deleteText)
                .collectLatestResource(
                    onSuccess = {
                        if (syncId != null) {
                            viewModelScope.launch {
                                val engine = playlistSyncEngine
                                if (com.streamify.sync.StreamifySyncEngine.planeGPlaylistFenceEnabled && engine != null) {
                                    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                                    val deviceId =
                                        runCatching {
                                            org.koin.mp.KoinPlatform.getKoin()
                                                .getOrNull<com.streamify.sync.StreamifySyncEngine>()
                                                ?.getOrCreateDeviceId()
                                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "local"
                                    engine.enqueueAndPushOp(
                                        com.streamify.sync.playlist.QueuedPlaylistOp(
                                            mutationId = kotlin.uuid.Uuid.random().toString(),
                                            playlistSyncId = syncId,
                                            opKind = "playlist_deleted",
                                            targetKey = syncId,
                                            payloadJson = "{}",
                                            hlc = now shl 22,
                                            deviceId = deviceId,
                                            createdAtEpochMs = now,
                                        ),
                                    )
                                } else {
                                    com.streamify.supabase.SupabaseLibrarySync.deleteCloudPlaylist(syncId)
                                }
                            }
                        }
                        makeToast(it)
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        hideLoadingDialog()
                    },
                )
        }
    }

    fun updatePlaylistThumbnail(
        uri: String,
        id: Long,
    ) {
        viewModelScope.launch {
            showLoadingDialog(message = resolveString(Res.string.updating))
            localPlaylistRepository
                .updateThumbnailLocalPlaylist(id, uri, resolveString(Res.string.updated))
                .collectResource(
                    onSuccess = {
                        makeToast(it)
                        updatePlaylistState(id)
                        triggerPlaneGPushIfSynced()
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        hideLoadingDialog()
                    },
                )
        }
    }

    fun deleteItem(
        id: Long,
        song: SongEntity,
    ) {
        viewModelScope.launch {
            val pair = localPlaylistRepository.getPlaylistPairOfSong(id, song.videoId).lastOrNull() ?: return@launch
            localPlaylistRepository
                .removeTrackFromLocalPlaylist(
                    id,
                    song,
                    resolveString(Res.string.delete_song_from_playlist),
                    resolveString(Res.string.removed_from_YouTube_playlist),
                    resolveString(Res.string.can_t_delete_from_youtube_playlist),
                ).collectLatestResource(
                    onSuccess = {
                        makeToast(it)
                        onApplyActions(PagingActions.Remove(song to pair))
                        updatePlaylistState(id)
                        triggerPlaneGPushIfSynced()
                    },
                    onError = {
                        makeToast(it)
                    },
                )
        }
    }

    /**
     * Mirrors the download state of [listJob] onto the playlist while the batch runs.
     *
     * A missing entry in `downloadTask` means "nothing reported yet", which is NOT the same as
     * "finished and not downloaded" — collapsing the two into a trailing `else` is what pinned
     * every playlist to STATE_NOT_DOWNLOADED whenever the map had not been populated. An
     * unresolved batch therefore leaves the current state alone instead of overwriting it.
     *
     * The repository write also has to happen OUTSIDE `_uiState.update`: that helper is a
     * compare-and-set retry loop, so a lambda with a suspending side effect in it can run more
     * than once per emission and issue duplicate writes.
     */
    fun downloadFullPlaylistState(
        id: Long,
        listJob: List<String>,
    ) {
        if (listJob.isEmpty()) return
        downloadFullPlaylistJob?.cancel()
        downloadFullPlaylistJob =
            viewModelScope.launch {
                downloadUtils.downloadTask.collect { download ->
                    val states = listJob.map { download[it] }
                    val resolved =
                        when {
                            // Checked before completeness: one track actively downloading is enough
                            // to call the playlist downloading, even if the rest are still unreported.
                            states.any { it == STATE_DOWNLOADING } -> STATE_DOWNLOADING
                            states.all { it == STATE_DOWNLOADED } -> STATE_DOWNLOADED
                            states.any { it == null } -> null
                            else -> STATE_NOT_DOWNLOADED
                        }
                    if (resolved == null || resolved == uiState.value.downloadState) return@collect
                    localPlaylistRepository.updateLocalPlaylistDownloadState(resolved, id)
                    _uiState.update { it.copy(downloadState = resolved) }
                }
            }
    }

    private var _listSetVideoId: MutableStateFlow<List<SetVideoIdEntity>?> =
        MutableStateFlow(null)
    val listSetVideoId: StateFlow<List<SetVideoIdEntity>?> get() = _listSetVideoId.asStateFlow()

    fun getSetVideoId(youtubePlaylistId: String) {
        setVideoIdJob?.cancel()
        setVideoIdJob =
            viewModelScope.launch {
                localPlaylistRepository.getYouTubeSetVideoId(youtubePlaylistId).collectLatest {
                    _listSetVideoId.value = it
                }
            }
    }

    fun syncPlaylistWithYouTubePlaylist(id: Long) {
        viewModelScope.launch {
            val syncingText = resolveString(Res.string.syncing)
            val syncedText = resolveString(Res.string.synced)
            val errorText = resolveString(Res.string.error)
            makeToast(syncingText)
            showLoadingDialog(message = syncingText)
            localPlaylistRepository
                .syncLocalPlaylistToYouTubePlaylist(id, syncedText, errorText)
                .collectLatestResource(
                    onSuccess = { ytId ->
                        _uiState.update {
                            it.copy(
                                syncState = LocalPlaylistEntity.YouTubeSyncState.Synced,
                                ytPlaylistId = ytId,
                            )
                        }
                        makeToast(syncedText)
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        updateLocalPlaylistSyncState(id, LocalPlaylistEntity.YouTubeSyncState.NotSynced)
                        hideLoadingDialog()
                    },
                )
//            mainRepository.createYouTubePlaylist(playlist).collect {
//                if (it != null) {
//                    val ytId = "VL$it"
//                    mainRepository.updateLocalPlaylistYouTubePlaylistId(playlist.id, ytId)
//                    mainRepository.updateLocalPlaylistYouTubePlaylistSynced(playlist.id, 1)
//                    mainRepository.getLocalPlaylistByYoutubePlaylistId(ytId).collect { yt ->
//                        if (yt != null) {
//                            mainRepository.updateLocalPlaylistYouTubePlaylistSyncState(
//                                yt.id,
//                                LocalPlaylistEntity.YouTubeSyncState.Synced,
//                            )
//                            mainRepository.getLocalPlaylist(playlist.id).collect { last ->
//                                _localPlaylist.emit(last)
//                                Toast
//                                    .makeText(
//                                        application,
//                                        application.getString(Res.string.synced),
//                                        Toast.LENGTH_SHORT,
//                                    ).show()
//                            }
//                        }
//                    }
//                } else {
//                    Toast
//                        .makeText(
//                            application,
//                            application.getString(Res.string.error),
//                            Toast.LENGTH_SHORT,
//                        ).show()
//                }
//            }
        }
    }

    private fun updateLocalPlaylistSyncState(
        id: Long,
        syncState: Int,
        ytId: String? = null,
    ) {
        showLoadingDialog()
        viewModelScope.launch {
            localPlaylistRepository
                .updateSyncState(id, syncState, resolveString(Res.string.synced))
                .collectLatestResource(
                    onSuccess = { mess ->
                        makeToast(mess)
                        _uiState.update {
                            it.copy(
                                syncState = syncState,
                            )
                        }
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        hideLoadingDialog()
                    },
                )
            if (ytId != null) {
                localPlaylistRepository
                    .updateYouTubePlaylistId(id, ytId, resolveString(Res.string.updated))
                    .collectLatestResource(
                        onSuccess = { mess ->
                            Logger.d(tag, "updateLocalPlaylistSyncState: $mess")
                            _uiState.update {
                                it.copy(
                                    ytPlaylistId = ytId,
                                )
                            }
                        },
                    )
            }
        }
    }

    fun unsyncPlaylistWithYouTubePlaylist(id: Long) {
        viewModelScope.launch {
            val unsyncingText = resolveString(Res.string.unsyncing)
            makeToast(unsyncingText)
            showLoadingDialog(message = unsyncingText)
            localPlaylistRepository
                .unsyncLocalPlaylist(id, resolveString(Res.string.unsynced))
                .collectLatestResource(
                    onSuccess = { mess ->
                        makeToast(mess)
                        _uiState.update {
                            it.copy(
                                syncState = LocalPlaylistEntity.YouTubeSyncState.NotSynced,
                                ytPlaylistId = null,
                            )
                        }
                        hideLoadingDialog()
                    },
                    onError = {
                        makeToast(it)
                        hideLoadingDialog()
                    },
                )
        }
    }

    fun updateListTrackSynced(id: Long) {
        viewModelScope.launch {
            val syncingText = resolveString(Res.string.syncing)
            makeToast(syncingText)
            showLoadingDialog(message = syncingText)
            localPlaylistRepository.updateListTrackSynced(id).collectLatest { done ->
                if (done) {
                    makeToast(resolveString(Res.string.updated))
                    updatePlaylistState(id, refresh = true)
                }
                hideLoadingDialog()
            }
        }
    }

    fun removeListSuggestion() {
        _uiState.update { it.copy(suggestions = null) }
    }

    fun addSuggestTrackToListTrack(track: Track) {
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    suggestions =
                        state.suggestions?.copy(
                            songs = state.suggestions.songs.filter { it.videoId != track.videoId },
                        ),
                )
            }
            _uiState.value.id.let { id ->
                localPlaylistRepository
                    .addTrackToLocalPlaylist(
                        id,
                        track.toSongEntity(),
                        resolveString(Res.string.added_to_playlist),
                        resolveString(Res.string.added_to_youtube_playlist),
                        resolveString(Res.string.can_t_add_to_youtube_playlist),
                    ).collectLatestResource(
                        onSuccess = {
                            makeToast(it)
                            triggerPlaneGPushIfSynced()
                            viewModelScope.launch {
                                localPlaylistRepository.getPlaylistPairOfSong(id, track.videoId).lastOrNull()?.let { pair ->
                                    // Add to UI
                                    onApplyActions(PagingActions.Insert(track.toSongEntity() to pair))
                                }
                            }
                        },
                        onError = {
                            makeToast(it)
                        },
                    )
            }
        }
    }

    fun onUIEvent(ev: LocalPlaylistUIEvent) {
        when (ev) {
            is LocalPlaylistUIEvent.ChangeFilter -> {
                filterChosen = true
                viewModelScope.launch {
                    dataStoreManager.setLocalPlaylistFilter(
                        when (ev.filterState) {
                            FilterState.OlderFirst -> DataStoreManager.LOCAL_PLAYLIST_FILTER_OLDER_FIRST
                            FilterState.NewerFirst -> DataStoreManager.LOCAL_PLAYLIST_FILTER_NEWER_FIRST
                            FilterState.Title -> DataStoreManager.LOCAL_PLAYLIST_FILTER_TITLE
                            FilterState.CustomOrder -> DataStoreManager.LOCAL_PLAYLIST_FILTER_CUSTOM_ORDER
                        },
                    )
                }
                setFilter(ev.filterState)
                Logger.w("PlaylistScreen", "new filterState: ${ev.filterState}")
                getTracksPagingState(uiState.value.id, ev.filterState)
            }

            is LocalPlaylistUIEvent.ItemClick -> {
                playJob?.cancel()
                val id = uiState.value.id
                val title = uiState.value.title
                val clickedVideoId = ev.videoId
                playJob =
                    viewModelScope.launch {
                        val fullTracks =
                            try {
                                localPlaylistRepository.getFullPlaylistTracks(id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Logger.e(tag, "Failed to load full tracks for local playlist $id", e)
                                emptyList()
                            }
                        if (fullTracks.isEmpty()) {
                            makeToast(resolveString(Res.string.playlist_is_empty))
                            return@launch
                        }
                        val tracksList = fullTracks.toArrayListTrack()
                        val clickedSongIndex = tracksList.indexOfFirst { it.videoId == clickedVideoId }
                        val firstPlayedTrack =
                            if (clickedSongIndex != -1) {
                                tracksList[clickedSongIndex]
                            } else {
                                songRepository.getSongById(clickedVideoId).firstOrNull()?.toTrack() ?: tracksList.first()
                            }
                        val playIndex = if (clickedSongIndex != -1) clickedSongIndex else 0

                        setQueueData(
                            QueueData.Data(
                                listTracks = tracksList,
                                firstPlayedTrack = firstPlayedTrack,
                                playlistId = LOCAL_PLAYLIST_ID + id,
                                playlistName = "${resolveString(Res.string.playlist)} \"$title\"",
                                playlistType = PlaylistType.LOCAL_PLAYLIST,
                                continuation = null,
                            ),
                        )
                        loadMediaItem(
                            firstPlayedTrack,
                            Config.PLAYLIST_CLICK,
                            playIndex,
                        )
                    }
            }

            is LocalPlaylistUIEvent.SuggestionsItemClick -> {
                val suggestionsList = uiState.value.suggestions?.songs ?: return
                val clickedSong = suggestionsList.find { it.videoId == ev.videoId } ?: return
                val title = uiState.value.title
                playJob?.cancel()
                playJob =
                    viewModelScope.launch {
                        setQueueData(
                            QueueData.Data(
                                listTracks = suggestionsList.toCollection(ArrayList()),
                                firstPlayedTrack = clickedSong,
                                playlistId = "RDAMVM${clickedSong.videoId}",
                                playlistName = "${
                                    resolveString(
                                        Res.string.playlist,
                                    )
                                } \"$title\" ${
                                    resolveString(Res.string.suggest)
                                }",
                                playlistType = PlaylistType.RADIO,
                                continuation = null,
                            ),
                        )
                        loadMediaItem(
                            clickedSong,
                            Config.PLAYLIST_CLICK,
                            0,
                        )
                    }
            }

            is LocalPlaylistUIEvent.PlayClick -> {
                playJob?.cancel()
                val id = uiState.value.id
                val title = uiState.value.title
                playJob =
                    viewModelScope.launch {
                        val fullTracks =
                            try {
                                localPlaylistRepository.getFullPlaylistTracks(id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Logger.e(tag, "Failed to load full tracks for local playlist $id", e)
                                emptyList()
                            }
                        if (fullTracks.isEmpty()) {
                            makeToast(resolveString(Res.string.playlist_is_empty))
                            return@launch
                        }
                        val tracksList = fullTracks.toArrayListTrack()
                        val firstPlayTrack = tracksList.first()
                        setQueueData(
                            QueueData.Data(
                                listTracks = tracksList,
                                firstPlayedTrack = firstPlayTrack,
                                playlistId = LOCAL_PLAYLIST_ID + id,
                                playlistName = "${resolveString(Res.string.playlist)} \"$title\"",
                                playlistType = PlaylistType.LOCAL_PLAYLIST,
                                continuation = null,
                            ),
                        )
                        loadMediaItem(
                            firstPlayTrack,
                            Config.PLAYLIST_CLICK,
                            0,
                        )
                    }
            }

            is LocalPlaylistUIEvent.ShuffleClick -> {
                playJob?.cancel()
                val id = uiState.value.id
                val title = uiState.value.title
                playJob =
                    viewModelScope.launch {
                        val fullTracks =
                            try {
                                localPlaylistRepository.getFullPlaylistTracks(id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Logger.e(tag, "Failed to load full tracks for local playlist $id", e)
                                emptyList()
                            }
                        if (fullTracks.isEmpty()) {
                            makeToast(resolveString(Res.string.playlist_is_empty))
                            return@launch
                        }
                        val tracksList = fullTracks.toArrayListTrack()
                        val randomIndex = tracksList.indices.random()
                        val firstPlayedTrack = tracksList[randomIndex]
                        setQueueData(
                            QueueData.Data(
                                listTracks = tracksList,
                                firstPlayedTrack = firstPlayedTrack,
                                playlistId = LOCAL_PLAYLIST_ID + id,
                                playlistName = "${resolveString(Res.string.playlist)} \"$title\"",
                                playlistType = PlaylistType.LOCAL_PLAYLIST,
                                continuation = "",
                            ),
                        )
                        shufflePlaylist(randomIndex)
                    }
            }
        }
    }

    fun updatePlaylistState(
        id: Long,
        refresh: Boolean = false,
    ) {
        playlistStateJob?.cancel()
        playlistStateJob =
            viewModelScope.launch {
                filterLoadJob?.join()
                kotlinx.coroutines.flow.combine(
                    localPlaylistRepository.getLocalPlaylist(id),
                    localPlaylistRepository.observeTrackCount(id),
                ) { resource, pairCount ->
                    resource to pairCount
                }.collectLatest { (resource, pairCount) ->
                    when (resource) {
                        is com.maxrave.domain.utils.LocalResource.Success -> {
                            val pl = resource.data
                            if (pl != null) {
                                val resolvedCount =
                                    if (pl.sortKeysReady || pl.tracks == null) {
                                        pairCount
                                    } else {
                                        pl.tracks?.size ?: pairCount
                                    }
                                _uiState.update {
                                    it.copy(
                                        id = pl.id,
                                        title = pl.title,
                                        thumbnail = pl.thumbnail,
                                        inLibrary = pl.inLibrary,
                                        downloadState = pl.downloadState,
                                        syncState = pl.syncState,
                                        ytPlaylistId = pl.youtubePlaylistId,
                                        syncId = pl.syncId,
                                        trackCount = resolvedCount,
                                        tracks = pl.tracks ?: emptyList(),
                                    )
                                }
                                if (refresh) {
                                    getTracksPagingState(id, _uiState.value.filterState)
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
    }

    private fun downloadTracks(listJob: List<String>) {
        downloadTracksJob?.cancel()
        downloadTracksJob =
            viewModelScope.launch {
                listJob.forEach { videoId ->
                    songRepository.getSongById(videoId).singleOrNull()?.let { song ->
                        if (song.downloadState != STATE_DOWNLOADED && song.downloadState != STATE_DOWNLOADING) {
                            downloadUtils.downloadTrack(videoId, song.title, song.thumbnails ?: "")
                        }
                    }
                }
            }
    }

    fun downloadFullPlaylist() {
        viewModelScope.launch {
            val fullTracks = localPlaylistRepository.getFullPlaylistTracks(id = uiState.value.id)
            val listJob = fullTracks.filter { it.downloadState != STATE_DOWNLOADED }.map { it.videoId }
            if (listJob.isNotEmpty()) {
                downloadTracks(listJob)
                downloadFullPlaylistState(uiState.value.id, listJob)
            } else if (fullTracks.isNotEmpty() && fullTracks.all { it.downloadState == STATE_DOWNLOADED }) {
                updatePlaylistDownloadState(uiState.value.id, STATE_DOWNLOADED)
            } else {
                makeToast(resolveString(Res.string.playlist_is_empty))
            }
        }
    }

    fun addAllToQueue() {
        viewModelScope.launch {
            showLoadingDialog(resolveString(Res.string.add_to_queue))
            val fullTracks = localPlaylistRepository.getFullPlaylistTracks(id = uiState.value.id)
            if (fullTracks.isNotEmpty()) {
                val trackList = fullTracks.toArrayListTrack()
                val gateway = playbackGateway
                if (gateway != null) {
                    gateway.addToQueue(trackList)
                } else {
                    mediaPlayerHandler.loadMoreCatalog(trackList, true)
                }
                makeToast(resolveString(Res.string.added_to_queue))
                hideLoadingDialog()
            } else {
                makeToast(resolveString(Res.string.playlist_is_empty))
                hideLoadingDialog()
            }
        }
    }

    suspend fun changeLocalPlaylistItemPosition(
        from: Int,
        to: Int,
    ) {
        val isSynced =
            uiState.value.syncState == LocalPlaylistEntity.YouTubeSyncState.Synced
        if (isSynced) {
            // Synced playlist: show loading dialog to block user interaction during API call
            showLoadingDialog(message = resolveString(Res.string.updating))
            val errorText = resolveString(Res.string.error)
            localPlaylistRepository
                .moveItemInSyncedPlaylist(
                    playlistId = uiState.value.id,
                    fromIndex = from,
                    toIndex = to,
                ).collectResource(
                    onLoading = {
                        log("changeLocalPlaylistItemPosition (synced): loading")
                    },
                    onSuccess = {
                        log("changeLocalPlaylistItemPosition (synced): success $it")
                        hideLoadingDialog()
                    },
                    onError = { message ->
                        log("changeLocalPlaylistItemPosition (synced): error $message", LogLevel.WARN)
                        makeToast(message ?: errorText)
                        hideLoadingDialog()
                    },
                )
        } else {
            // Unsynced playlist: local only, no loading dialog needed
            localPlaylistRepository
                .moveItemInLocalPlaylist(
                    playlistId = uiState.value.id,
                    fromIndex = from,
                    toIndex = to,
                ).collectResource(
                    onLoading = {
                        log("changeLocalPlaylistItemPosition (local): loading")
                    },
                    onSuccess = {
                        log("changeLocalPlaylistItemPosition (local): success $it")
                    },
                    onError = { message ->
                        log("changeLocalPlaylistItemPosition (local): error $message", LogLevel.WARN)
                        makeToast(message)
                    },
                )
        }
    }
}

sealed class LocalPlaylistUIEvent {
    data class ChangeFilter(
        val filterState: FilterState,
    ) : LocalPlaylistUIEvent()

    data class ItemClick(
        val videoId: String,
    ) : LocalPlaylistUIEvent()

    data class SuggestionsItemClick(
        val videoId: String,
    ) : LocalPlaylistUIEvent()

    data object PlayClick : LocalPlaylistUIEvent()

    data object ShuffleClick : LocalPlaylistUIEvent()
}

@Immutable
data class LocalPlaylistState(
    val id: Long,
    val title: String,
    val thumbnail: String? = null,
    val colors: List<Color> =
        listOf(
            Color.Black,
            Color.Black,
        ),
    val inLibrary: LocalDateTime? = null,
    val downloadState: Int = DownloadState.STATE_NOT_DOWNLOADED,
    val syncState: Int = LocalPlaylistEntity.YouTubeSyncState.NotSynced,
    val ytPlaylistId: String? = null,
    val syncId: String? = null,
    val trackCount: Int = 0,
    val page: Int = 0,
    val isLoadedFull: Boolean = false,
    val loadState: PlaylistLoadState = PlaylistLoadState.Loading,
    val filterState: FilterState = FilterState.OlderFirst,
    val suggestions: SuggestionSongs? = null,
    val tracks: List<String> = emptyList(),
) {
    sealed class SuggestionState {
        data object Loading : SuggestionState()

        data object Error : SuggestionState()

        data class Success(
            val suggestSongs: SuggestionSongs,
        ) : SuggestionState()
    }

    sealed class PlaylistLoadState {
        data object Loading : PlaylistLoadState()

        data object Error : PlaylistLoadState()

        data object Success : PlaylistLoadState()
    }

    data class SuggestionSongs(
        val reloadParams: String,
        val songs: List<Track>,
    )

    companion object {
        fun initial(): LocalPlaylistState =
            LocalPlaylistState(
                id = 0,
                title = "",
                thumbnail = null,
                inLibrary = null,
                downloadState = 0,
                syncState = 0,
                trackCount = 0,
            )
    }
}

private const val LEGACY_DETERMINISTIC_SYNC_ID_PREFIX = "00000000-0000-4000-8000-"

/**
 * Returns a durable cloud `syncId` eligible for remote playlist deletion, or `null` when
 * the playlist has no `syncId` or only carries a legacy colliding deterministic prefix.
 */
internal fun resolveCloudDeleteSyncId(syncId: String?): String? =
    syncId
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.startsWith(LEGACY_DETERMINISTIC_SYNC_ID_PREFIX) }
