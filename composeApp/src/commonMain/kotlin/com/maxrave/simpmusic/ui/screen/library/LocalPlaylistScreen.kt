package com.maxrave.simpmusic.ui.screen.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import com.maxrave.simpmusic.expect.ui.BindSovereignScrollPacing
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.extension.sovereignBarBlurStyle
import com.maxrave.simpmusic.ui.component.DownloadingIndicator
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Close
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import coil3.compose.AsyncImage
import com.kyant.backdrop.highlight.Highlight
import com.kmpalette.rememberPaletteState
import com.maxrave.common.LOCAL_PLAYLIST_ID
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.utils.toTrack
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.extension.artworkScrimBrush
import com.maxrave.simpmusic.extension.displayNameRes
import com.maxrave.simpmusic.extension.getColorFromPalette
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.rememberPaletteColor
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.SearchBarExit
import com.maxrave.simpmusic.ui.component.SearchBarEnter
import com.maxrave.simpmusic.ui.component.AddToPlaylistModalBottomSheet
import com.maxrave.simpmusic.ui.component.CenterLoadingBox
import com.maxrave.simpmusic.ui.component.rememberSurfaceDarkColors
import com.maxrave.simpmusic.ui.component.DraggableItem
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.LiquidGlassIconButton
import com.maxrave.simpmusic.ui.component.LoadingDialog
import com.maxrave.simpmusic.ui.component.LocalPlaylistBottomSheet
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.PlaylistArtwork
import com.maxrave.simpmusic.ui.component.RippleIconButton
import com.maxrave.simpmusic.ui.component.SongFullWidthItems
import com.maxrave.simpmusic.ui.component.selection.SelectedSongsBottomSheet
import com.maxrave.simpmusic.ui.component.selection.SongSelectionAction
import com.maxrave.simpmusic.ui.component.selection.SongSelectionTopAppBar
import com.maxrave.simpmusic.ui.component.selection.rememberSongSelectionState
import com.maxrave.simpmusic.ui.component.SortPlaylistBottomSheet
import com.maxrave.simpmusic.ui.component.SuggestItems
import com.maxrave.simpmusic.ui.component.liquidGlass
import com.maxrave.simpmusic.ui.component.painterPlaylistThumbnail
import com.maxrave.simpmusic.ui.component.playlistTitleGradient
import com.maxrave.simpmusic.ui.component.rememberDragDropState
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Sort
import com.maxrave.simpmusic.ui.icon.TipsAndUpdates
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.LocalPlaylistUIEvent
import com.maxrave.simpmusic.viewModel.LocalPlaylistViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.UIEvent
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.format
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.char
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.album_length
import simpmusic.composeapp.generated.resources.back
import simpmusic.composeapp.generated.resources.baseline_downloaded
import simpmusic.composeapp.generated.resources.cancel
import simpmusic.composeapp.generated.resources.collab_invite_link_title
import simpmusic.composeapp.generated.resources.collab_report_submitted
import simpmusic.composeapp.generated.resources.created_at
import simpmusic.composeapp.generated.resources.download
import simpmusic.composeapp.generated.resources.downloaded
import simpmusic.composeapp.generated.resources.downloading
import simpmusic.composeapp.generated.resources.more
import simpmusic.composeapp.generated.resources.move_down
import simpmusic.composeapp.generated.resources.move_up
import simpmusic.composeapp.generated.resources.pause
import simpmusic.composeapp.generated.resources.play
import simpmusic.composeapp.generated.resources.reload
import simpmusic.composeapp.generated.resources.remove_from_playlist
import simpmusic.composeapp.generated.resources.search
import simpmusic.composeapp.generated.resources.search_in_playlist
import simpmusic.composeapp.generated.resources.shuffle
import simpmusic.composeapp.generated.resources.sort_by
import simpmusic.composeapp.generated.resources.suggest
import simpmusic.composeapp.generated.resources.suggestions_hidden
import simpmusic.composeapp.generated.resources.suggestions_shown
import simpmusic.composeapp.generated.resources.sync_playlist_warning
import simpmusic.composeapp.generated.resources.synced_playlist_cannot_change_order
import simpmusic.composeapp.generated.resources.unsync_playlist_warning
import simpmusic.composeapp.generated.resources.warning
import simpmusic.composeapp.generated.resources.yes
import simpmusic.composeapp.generated.resources.your_playlist

private const val TAG = "LocalPlaylistScreen"

@ExperimentalFoundationApi
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalCoroutinesApi::class,
)
@Composable
fun LocalPlaylistScreen(
    id: Long,
    sharedViewModel: SharedViewModel = koinInject(),
    viewModel: LocalPlaylistViewModel = koinViewModel(),
    collabViewModel: com.maxrave.simpmusic.viewModel.PlaylistCollaborationViewModel = koinViewModel(),
    navController: NavController,
) {

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val collabUiState by collabViewModel.uiState.collectAsStateWithLifecycle()
    val blendState by collabViewModel.blendState.collectAsStateWithLifecycle()
    val addedByMap by collabViewModel.addedByMap.collectAsStateWithLifecycle()
    var showManageCollabSheet by rememberSaveable { mutableStateOf(false) }
    var showInviteLinkSheet by rememberSaveable { mutableStateOf(false) }
    var showActivitySheet by rememberSaveable { mutableStateOf(false) }
    var showReportDialog by rememberSaveable { mutableStateOf(false) }

    val reportSubmittedText = stringResource(simpmusic.composeapp.generated.resources.Res.string.collab_report_submitted)
    LaunchedEffect(collabUiState.reportSubmitted) {
        if (collabUiState.reportSubmitted) {
            viewModel.makeToast(reportSubmittedText)
            collabViewModel.clearReportStatus()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(uiState.syncId) {
        val syncId = uiState.syncId
        if (!syncId.isNullOrBlank() && collabViewModel.isCollabAvailable()) {
            collabViewModel.observeBlendState(syncId)
            collabViewModel.loadPlaylistCollabState(syncId)
            collabViewModel.touchBlendOpenedIfNeeded(syncId)
        }
    }
    LaunchedEffect(blendState.isBlend, uiState.syncId, id) {
        val syncId = uiState.syncId
        if (blendState.isBlend && !syncId.isNullOrBlank() && id > 0L) {
            org.koin.mp.KoinPlatform.getKoin()
                .getOrNull<com.streamify.sync.blend.BlendOverlayStore>()
                ?.registerKnownBlend(syncId, id)
        }
    }
    val isCollabOrBlend = collabUiState.isCollaborative || blendState.isBlend

    val aiPainter = rememberVectorPainter(SimpIcons.TipsAndUpdates)
    val limit = 1.5f
    var shouldShowSuggestButton by rememberSaveable { mutableStateOf(false) }
    var shouldShowSuggestions by rememberSaveable { mutableStateOf(false) }
    val progressAnimated =
        if (shouldShowSuggestButton) {
            val transition = rememberInfiniteTransition(label = "shimmer")
            transition.animateFloat(
                initialValue = -limit,
                targetValue = limit,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(5000, easing = LinearEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "shimmer",
            ).value
        } else {
            0f
        }

    val lazyState = rememberLazyListState()
    BindSovereignScrollPacing(lazyState)
    val firstItemVisible by remember {
        derivedStateOf {
            lazyState.firstVisibleItemIndex == 0
        }
    }
    val downloadStateFlow =
        remember(viewModel) {
            viewModel.uiState.map { it.downloadState }.distinctUntilChanged()
        }
    val downloadState by downloadStateFlow.collectAsStateWithLifecycle(
        initialValue = DownloadState.STATE_NOT_DOWNLOADED,
    )
    val downloadedMessage = stringResource(Res.string.downloaded)
    val downloadingMessage = stringResource(Res.string.downloading)
    val backLabel = stringResource(Res.string.back)
    val searchInPlaylistLabel = stringResource(Res.string.search_in_playlist)
    val moreLabel = stringResource(Res.string.more)
    val shuffleLabel = stringResource(Res.string.shuffle)
    val playLabel = stringResource(Res.string.play)
    val pauseLabel = stringResource(Res.string.pause)
    val downloadLabel = stringResource(Res.string.download)
    val suggestLabel = stringResource(Res.string.suggest)
    val suggestionsShownLabel = stringResource(Res.string.suggestions_shown)
    val suggestionsHiddenLabel = stringResource(Res.string.suggestions_hidden)
    val moveUpLabel = stringResource(Res.string.move_up)
    val moveDownLabel = stringResource(Res.string.move_down)
    var shouldHideTopBar by rememberSaveable { mutableStateOf(false) }

    val selectionState = rememberSongSelectionState()
    val selectionViewModel: SongSelectionViewModel = koinViewModel()
    var showSelectionSheet by rememberSaveable { mutableStateOf(false) }
    var showSelectionAddToPlaylist by rememberSaveable { mutableStateOf(false) }

    val playingTrack by remember(sharedViewModel) {
        sharedViewModel.nowPlayingState
            .mapLatest {
                it?.songEntity
            }
    }.collectAsStateWithLifecycle(initialValue = null)
    val isPlaying by remember(sharedViewModel) {
        sharedViewModel.controllerState.map { it.isPlaying }
    }.collectAsStateWithLifecycle(initialValue = false)

    val queueData by sharedViewModel.getQueueDataState().collectAsStateWithLifecycle()
    val playingPlaylistId by remember {
        derivedStateOf {
            queueData?.data?.playlistId
        }
    }

    val suggestedTracks by remember(viewModel) {
        viewModel.uiState.map { it.suggestions?.songs ?: emptyList() }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val suggestionsLoading by viewModel.loading.collectAsStateWithLifecycle()
    var showSyncAlertDialog by rememberSaveable { mutableStateOf(false) }
    var showUnsyncAlertDialog by rememberSaveable { mutableStateOf(false) }
    var firstTimeGetLocalPlaylist by rememberSaveable {
        mutableStateOf(false)
    }

    var currentItem by remember {
        mutableStateOf<SongEntity?>(null)
    }

    var itemBottomSheetShow by remember {
        mutableStateOf(false)
    }
    var playlistBottomSheetShow by remember {
        mutableStateOf(false)
    }

    var sortBottomSheetShow by remember {
        mutableStateOf(false)
    }

    var changingOrder by remember {
        mutableStateOf(false)
    }

    val trackPagingItems: LazyPagingItems<Pair<SongEntity, PairSongLocalPlaylist>> = viewModel.tracksPagingState.collectAsLazyPagingItems()
    LaunchedEffect(isCollabOrBlend, uiState.syncId, lifecycleOwner) {
        val syncId = uiState.syncId
        if (isCollabOrBlend && !syncId.isNullOrBlank() && collabViewModel.isCollabAvailable()) {
            val syncEngine = org.koin.mp.KoinPlatform.getKoin().getOrNull<com.streamify.sync.playlist.PlaylistSyncEngine>()
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    try {
                        syncEngine?.observeForegroundPlaylist(syncId)?.collect {
                            trackPagingItems.refresh()
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep 30s fallback refresh alive.
                    }
                }
                while (true) {
                    kotlinx.coroutines.delay(30_000L)
                    collabViewModel.refreshPlaylist(syncId)
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow {
            trackPagingItems.loadState
        }.collectLatest {
            Logger.d("PlaylistScreen", "loadState: ${trackPagingItems.loadState}")
            viewModel.setLazyTrackPagingItems(trackPagingItems)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            firstTimeGetLocalPlaylist = true
        }
    }

    val onPlaylistItemClick: (videoId: String) -> Unit = { videoId ->
        viewModel.onUIEvent(
            LocalPlaylistUIEvent.ItemClick(
                videoId = videoId,
            ),
        )
    }
    val onItemMoreClick: (videoId: String) -> Unit = { videoId ->
        currentItem = trackPagingItems.itemSnapshotList.findLast { it?.first?.videoId == videoId }?.first
        if (currentItem != null) {
            itemBottomSheetShow = true
        }
    }
    val onPlaylistMoreClick: () -> Unit = {
        playlistBottomSheetShow = true
    }

    LaunchedEffect(key1 = shouldShowSuggestions) {
        if (suggestedTracks.isEmpty() && uiState.syncState != LocalPlaylistEntity.YouTubeSyncState.NotSynced) {
            viewModel.getSuggestions(uiState.id)
        }
    }

    LaunchedEffect(key1 = id) {
        if (id != uiState.id) {
            Logger.w("PlaylistScreen", "new id: $id")
            viewModel.setOffset(0)
            viewModel.removeListSuggestion()
            viewModel.updatePlaylistState(id, true)
            delay(100)
            firstTimeGetLocalPlaylist = true
        }
    }
    LaunchedEffect(uiState.ytPlaylistId, uiState.syncState) {
        shouldShowSuggestButton =
            !uiState.ytPlaylistId.isNullOrEmpty() &&
            uiState.syncState == LocalPlaylistEntity.YouTubeSyncState.Synced
    }
    LaunchedEffect(key1 = firstItemVisible) {
        shouldHideTopBar = !firstItemVisible
    }
    val paletteState = rememberPaletteState()
    val hazeState = rememberHazeState()
    var bitmap by remember {
        mutableStateOf<ImageBitmap?>(null)
    }
    // Track which thumbnail we've already extracted a palette from.
    // Prevents palette flash when LazyColumn recycles the header item on scroll —
    // AsyncImage re-mount fires onSuccess again, but we skip the regenerate.
    var paletteGeneratedFor by remember {
        mutableStateOf<String?>(null)
    }
    val playlistArtMap by viewModel.playlistArtMap.collectAsStateWithLifecycle()
    val projectedArtThumbnails = playlistArtMap[uiState.id]?.resolvedThumbnails.orEmpty()
    val trackThumbnails =
        remember(trackPagingItems.itemCount, projectedArtThumbnails) {
            val snapshot = trackPagingItems.itemSnapshotList
            val collected = ArrayList<String>(4)
            val seen = HashSet<String>(8)
            for (thumb in projectedArtThumbnails) {
                if (thumb.isNotBlank() && seen.add(thumb)) {
                    collected.add(thumb)
                    if (collected.size == 4) break
                }
            }
            if (collected.size < 4) {
                for (i in 0 until snapshot.size) {
                    val thumb = snapshot[i]?.first?.thumbnails ?: continue
                    if (thumb.isNotBlank() && seen.add(thumb)) {
                        collected.add(thumb)
                        if (collected.size == 4) break
                    }
                }
            }
            collected
        }
    val paletteKey = uiState.thumbnail ?: "${uiState.id}_${trackThumbnails.firstOrNull().orEmpty()}"

    LaunchedEffect(bitmap) {
        val bm = bitmap
        if (bm != null) {
            if (paletteGeneratedFor != paletteKey) {
                paletteState.generate(bm)
                paletteGeneratedFor = paletteKey
            }
            // Release the full-res pin (#593); extraction holds its own ref during compute.
            bitmap = null
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { paletteState.palette }
            .distinctUntilChanged()
            .collectLatest {
                viewModel.setBrush(listOf(it.getColorFromPalette(), Color.Black))
            }
    }

    // Apple Music-inspired immersive treatment. Which header is used depends on the window's
    // aspect ratio alone, not on the platform: a portrait window (a phone held upright, or a
    // narrow desktop window) gets the edge-to-edge artwork header, a landscape one gets the
    // side-by-side header. Everything else on the page — the palette background, the row
    // dividers, the blurred top bar — is shared by both.
    val isDark = LocalIsDarkTheme.current
    val screenInfo = getScreenSizeInfo()
    val isPortrait = screenInfo.wDP < screenInfo.hDP
    // Apple Music-style page background. When the playlist has real artwork we pick a vivid
    // swatch from its palette (getColorFromPalette). Many local playlists have NO artwork —
    // AsyncImage shows the title placeholder and onSuccess never fires, so the palette stays
    // null; in that case we fall back to the SAME deterministic title gradient the placeholder
    // draws, so the background still matches the thumbnail. Darkened slightly for readability.
    // Held and faded (see UIExt.rememberPaletteColor).
    val titleColors = playlistTitleGradient(uiState.title)
    val titleBase =
        if (titleColors.size >= 2) {
            lerp(titleColors[0], titleColors[1], 0.5f)
        } else {
            titleColors.firstOrNull() ?: if (isDark) Color.Black else Color(0xFFFAFAFA)
        }
    val mutedPaletteBg =
        rememberPaletteColor(
            paletteState.palette,
            isDark = isDark,
            fallback = if (isDark) lerp(titleBase, Color.Black, 0.3f) else lerp(titleBase, Color.White, 0.85f),
        )

    val formattedCreatedAt =
        remember(uiState.inLibrary) {
            uiState.inLibrary?.format(LOCAL_PLAYLIST_DATE_FORMAT) ?: ""
        }
    val mutedScrimBrush =
        remember(mutedPaletteBg) {
            artworkScrimBrush(mutedPaletteBg)
        }
    // Loading dialog
    val showLoadingDialog by viewModel.showLoadingDialog.collectAsStateWithLifecycle()
    if (showLoadingDialog.first) {
        LoadingDialog(
            true,
            showLoadingDialog.second,
        )
    }
    val coroutineScope = rememberCoroutineScope()
    val dragDropState =
        rememberDragDropState(lazyState) { from, to ->
            coroutineScope.launch {
                Logger.d(TAG, "onMove from $from to $to")
                viewModel.changeLocalPlaylistItemPosition(from - 1, to - 1)
                trackPagingItems.refresh()
            }
        }
    var overscrollJob by remember { mutableStateOf<Job?>(null) }
    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
//    Box {
    LazyColumn(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(mutedPaletteBg)
                .hazeSource(hazeState)
                .pointerInput(changingOrder) {
                    if (!changingOrder) return@pointerInput
                    val onDrag: (change: androidx.compose.ui.input.pointer.PointerInputChange, offset: Offset) -> Unit =
                        { change, offset ->
                            Logger.d(TAG, "onDrag $offset")
                            change.consume()
                            dragDropState.onDrag(offset = offset)

                            if (overscrollJob?.isActive != true) {
                                dragDropState
                                    .checkForOverScroll()
                                    .takeIf { it != 0f }
                                    ?.let {
                                        overscrollJob =
                                            coroutineScope.launch {
                                                dragDropState.state.animateScrollBy(
                                                    it * 1.3f,
                                                    tween(easing = FastOutLinearInEasing),
                                                )
                                            }
                                    }
                                    ?: run { overscrollJob?.cancel() }
                            }
                        }
                    val onDragStart: (Offset) -> Unit = { offset ->
                        Logger.d(TAG, "onDragStart $offset")
                        dragDropState.onDragStart(offset)
                    }
                    val onDragEnd: () -> Unit = {
                        Logger.d(TAG, "onDragEnd")
                        dragDropState.onDragInterrupted(true)
                        overscrollJob?.cancel()
                    }
                    val onDragCancel: () -> Unit = {
                        Logger.d(TAG, "onDragCancel")
                        dragDropState.onDragInterrupted()
                        overscrollJob?.cancel()
                    }
                    if (getPlatform() == Platform.Desktop) {
                        // Desktop: normal drag (click-and-drag), no long press needed
                        detectDragGestures(
                            onDrag = onDrag,
                            onDragStart = onDragStart,
                            onDragEnd = onDragEnd,
                            onDragCancel = onDragCancel,
                        )
                    } else {
                        // Android: long press then drag (touch-friendly)
                        detectDragGesturesAfterLongPress(
                            onDrag = onDrag,
                            onDragStart = onDragStart,
                            onDragEnd = onDragEnd,
                            onDragCancel = onDragCancel,
                        )
                    }
                },
        state = lazyState,
    ) {
        item(contentType = "header") {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .background(Color.Transparent),
            ) {
                Column(
                    Modifier
                        .background(Color.Transparent),
                ) {
                    Column(
                        horizontalAlignment = Alignment.Start,
                    ) {
                        if (isPortrait) {
                            // Apple Music-style: edge-to-edge artwork + liquid glass buttons.
                            // Glass buttons MUST be siblings of the backdrop source (not children)
                            // to avoid render feedback loop / RuntimeShader crash.
                            val artworkBackdrop = rememberBackdrop(if (isDark) Color.Black else Color.White)
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height((screenInfo.hDP / 2).dp),
                            ) {
                                // Inner Box — backdrop SOURCE (artwork + overlays only, NO glass)
                                Box(modifier = Modifier.fillMaxSize().then(if (LocalLiquidGlassEnabled.current) Modifier.layerBackdrop(artworkBackdrop) else Modifier)) {
                                    BoxWithConstraints(Modifier.fillMaxSize()) {
                                        val heroDensity = LocalDensity.current
                                        PlaylistArtwork(
                                            title = uiState.title,
                                            thumbnailUrl = uiState.thumbnail,
                                            trackIds = uiState.tracks,
                                            resolvedThumbnails = trackThumbnails,
                                            targetSizePx = with(heroDensity) { maxOf(maxWidth, maxHeight).roundToPx() }.coerceAtLeast(1),
                                            shape = RectangleShape,
                                        onSuccessBitmap = {
                                            if (paletteGeneratedFor != paletteKey) {
                                                bitmap = it
                                            }
                                        },
                                            modifier =
                                                Modifier
                                                    .fillMaxSize(),
                                        )
                                    }
                                    // Scrim spans 70% of the artwork (not a fixed 200dp): the shorter the
                                    // ramp, the steeper the alpha, and a steep ramp is what makes the fade
                                    // read as an edge. See artworkScrimBrush for the curve itself.
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height((screenInfo.hDP * 0.35f).dp)
                                                .align(Alignment.BottomCenter)
                                                .background(mutedScrimBrush),
                                    )
                                    Column(
                                        modifier =
                                            Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .padding(horizontal = 20.dp)
                                                .padding(bottom = 16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            text = uiState.title,
                                            style = typo().titleLarge,
                                            color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.semantics { heading(); traversalIndex = 1f },
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = stringResource(Res.string.your_playlist),
                                            style = typo().titleSmall,
                                            color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text =
                                                stringResource(
                                                    Res.string.created_at,
                                                    formattedCreatedAt,
                                                ),
                                            style = typo().bodyMedium,
                                            color = Color(0xC4FFFFFF),
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                                // Back button + right pill (More only) overlays — liquid glass, siblings of source
                                Row(
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopCenter)
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                            .windowInsetsPadding(WindowInsets.statusBars)
                                            .semantics { traversalIndex = -1f },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LiquidGlassIconButton(
                                        backdrop = artworkBackdrop,
                                        imageVector = SimpIcons.ArrowBackIosNew,
                                        contentDescription = backLabel,
                                        modifier =
                                            Modifier
                                                .size(48.dp),
                                    ) {
                                        navController.navigateUp()
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Row(
                                        modifier =
                                            Modifier
                                                .height(48.dp)
                                                .liquidGlass(artworkBackdrop, RoundedCornerShape(24.dp)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        // AI Suggest — only when synced with YouTube
                                        if (shouldShowSuggestButton) {
                                            IconButton(
                                                onClick = {
                                                    shouldShowSuggestions = !shouldShowSuggestions
                                                },
                                                modifier =
                                                    Modifier.semantics {
                                                        contentDescription = suggestLabel
                                                        stateDescription =
                                                            if (shouldShowSuggestions) suggestionsShownLabel else suggestionsHiddenLabel
                                                    },
                                            ) {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .size(24.dp)
                                                            .graphicsLayer {
                                                                compositingStrategy = CompositingStrategy.Offscreen
                                                            }.drawWithContent {
                                                                val width = size.width
                                                                val height = size.height
                                                                val offsetDraw = width * progressAnimated
                                                                val brush =
                                                                    Brush.linearGradient(
                                                                        colors =
                                                                            listOf(
                                                                                Color(0xFF4C82EF),
                                                                                Color(0xFFD96570),
                                                                            ),
                                                                        start = Offset(offsetDraw, 0f),
                                                                        end =
                                                                            Offset(
                                                                                offsetDraw + width,
                                                                                height,
                                                                            ),
                                                                    )
                                                                with(aiPainter) {
                                                                    draw(size = Size(width, height))
                                                                }
                                                                drawRect(
                                                                    brush = brush,
                                                                    blendMode = BlendMode.SrcIn,
                                                                )
                                                            },
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { showSearchBar = true },
                                        ) {
                                            Icon(
                                                imageVector = SimpIcons.Search,
                                                contentDescription = searchInPlaylistLabel,
                                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                        IconButton(
                                            onClick = onPlaylistMoreClick,
                                        ) {
                                            Icon(
                                                imageVector = SimpIcons.MoreVert,
                                                contentDescription = moreLabel,
                                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // Apple Music desktop header: back and the overlay actions on their own
                            // top row, then a square artwork with the text column and the action
                            // cluster laid out beside it rather than under it.
                            // Built exactly like the portrait branch, which renders correctly on both
                            // platforms: the backdrop SOURCE is the content column — artwork included,
                            // so the recorded layer holds something to refract — and the glass buttons
                            // are SIBLINGS placed with align(), never children of the source (that
                            // nesting is the render-feedback loop that kills the RuntimeShader).
                            val headerBackdrop = rememberBackdrop(mutedPaletteBg)
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .then(if (LocalLiquidGlassEnabled.current) Modifier.layerBackdrop(headerBackdrop) else Modifier)
                                            .windowInsetsPadding(WindowInsets.statusBars)
                                            .padding(horizontal = 32.dp, vertical = 16.dp),
                                ) {
                                    // Reserves the strip the sibling glass buttons are drawn over.
                                    Spacer(modifier = Modifier.height(48.dp))
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        PlaylistArtwork(
                                            title = uiState.title,
                                            thumbnailUrl = uiState.thumbnail,
                                            trackIds = uiState.tracks,
                                            resolvedThumbnails = trackThumbnails,
                                            targetSizePx = with(LocalDensity.current) { 280.dp.roundToPx() },
                                            shape = ArtworkShape,
                                            onSuccessBitmap = {
                                                if (paletteGeneratedFor != paletteKey) {
                                                    bitmap = it
                                                }
                                            },
                                            modifier =
                                                Modifier
                                                    .size(280.dp)
                                                    .clip(ArtworkShape),
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(
                                                text = uiState.title,
                                                style = typo().headlineSmall,
                                                color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                modifier = Modifier.semantics { heading(); traversalIndex = 1f },
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = stringResource(Res.string.your_playlist),
                                                style = typo().titleMedium,
                                                // The app accent, standing in for the brand red Apple uses here.
                                                color = seed,
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text =
                                                    stringResource(
                                                        Res.string.created_at,
                                                        formattedCreatedAt,
                                                    ),
                                                style = typo().bodyMedium,
                                                color = if (isDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                textAlign = TextAlign.Center,
                                            )
                                            Spacer(modifier = Modifier.height(20.dp))
                                            // Apple Music-style action row: [Shuffle][Play pill][Download][Suggest]
                                            // centered cluster. Suggest (AI) only shows when synced with YouTube.
                                            val isThisPlaying =
                                                isPlaying && playingPlaylistId == LOCAL_PLAYLIST_ID + uiState.id
                                            Row(
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 8.dp),
                                                horizontalArrangement =
                                                    Arrangement.spacedBy(
                                                        12.dp,
                                                        Alignment.Start,
                                                    ),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .size(48.dp)
                                                            .clip(CircleShape)
                                                            .background(if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest)
                                                            .clickable(
                                                                role = Role.Button,
                                                                onClickLabel = shuffleLabel,
                                                            ) {
                                                                viewModel.onUIEvent(LocalPlaylistUIEvent.ShuffleClick)
                                                            },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = SimpIcons.Shuffle,
                                                        contentDescription = shuffleLabel,
                                                        tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.size(22.dp),
                                                    )
                                                }
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .height(48.dp)
                                                            .widthIn(min = 110.dp)
                                                            .clip(CircleShape)
                                                            .background(if (isDark) Color.White else MaterialTheme.colorScheme.primary)
                                                            .clickable(
                                                                role = Role.Button,
                                                                onClickLabel = if (isThisPlaying) pauseLabel else playLabel,
                                                            ) {
                                                                if (isThisPlaying) {
                                                                    sharedViewModel.onUIEvent(UIEvent.PlayPause)
                                                                } else {
                                                                    viewModel.onUIEvent(LocalPlaylistUIEvent.PlayClick)
                                                                }
                                                            }.padding(horizontal = 20.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(
                                                            imageVector =
                                                                if (isThisPlaying) {
                                                                    SimpIcons.Pause
                                                                } else {
                                                                    SimpIcons.PlayArrow
                                                                },
                                                            contentDescription = null,
                                                            tint = if (isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                                                            modifier = Modifier.size(22.dp),
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(
                                                            text = if (isThisPlaying) pauseLabel else playLabel,
                                                            color = if (isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                                                            style = typo().labelLarge,
                                                        )
                                                    }
                                                }
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .size(48.dp)
                                                            .clip(CircleShape)
                                                            .background(if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Crossfade(targetState = downloadState) { state ->
                                                        when (state) {
                                                            DownloadState.STATE_DOWNLOADED -> {
                                                                Box(
                                                                    modifier =
                                                                        Modifier
                                                                            .fillMaxSize()
                                                                            .semantics {
                                                                                contentDescription = downloadLabel
                                                                                stateDescription = downloadedMessage
                                                                            }.clickable(
                                                                                role = Role.Button,
                                                                                onClickLabel = downloadedMessage,
                                                                            ) {
                                                                                viewModel.makeToast(downloadedMessage)
                                                                            },
                                                                    contentAlignment = Alignment.Center,
                                                                ) {
                                                                    Icon(
                                                                        painter = painterResource(Res.drawable.baseline_downloaded),
                                                                        tint = Color(0xFF00A0CB),
                                                                        contentDescription = null,
                                                                        modifier = Modifier.size(22.dp),
                                                                    )
                                                                }
                                                            }

                                                            DownloadState.STATE_DOWNLOADING -> {
                                                                Box(
                                                                    modifier =
                                                                        Modifier
                                                                            .fillMaxSize()
                                                                            .semantics {
                                                                                contentDescription = downloadLabel
                                                                                stateDescription = downloadingMessage
                                                                            }.clickable(
                                                                                role = Role.Button,
                                                                                onClickLabel = downloadingMessage,
                                                                            ) {
                                                                                viewModel.makeToast(downloadingMessage)
                                                                            },
                                                                    contentAlignment = Alignment.Center,
                                                                ) {
                                                                    DownloadingIndicator(
                                                                        modifier = Modifier.size(28.dp),
                                                                    )
                                                                }
                                                            }

                                                            else -> {
                                                                Box(
                                                                    modifier =
                                                                        Modifier
                                                                            .fillMaxSize()
                                                                            .clickable(
                                                                                role = Role.Button,
                                                                                onClickLabel = downloadLabel,
                                                                            ) {
                                                                                Logger.w("PlaylistScreen", "downloadState: $downloadState")
                                                                                viewModel.downloadFullPlaylist()
                                                                            },
                                                                    contentAlignment = Alignment.Center,
                                                                ) {
                                                                    Icon(
                                                                        imageVector = SimpIcons.DownloadForOffline,
                                                                        tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                                        contentDescription = downloadLabel,
                                                                        modifier = Modifier.size(22.dp),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                // Glass overlays — siblings of the source, over the strip the column reserved.
                                Box(Modifier.padding(start = 12.dp).semantics { traversalIndex = -1f }) {
                                    LiquidGlassIconButton(
                                        backdrop = headerBackdrop,
                                        imageVector = SimpIcons.ArrowBackIosNew,
                                        contentDescription = backLabel,
                                        shape = RoundedCornerShape(24.dp),
                                        // Same directional style as the like/⋯ pill, a touch thicker. The default
                                        // width of 0.5.dp becomes a ~2px stroke (HighlightModifier: ceil(width.toPx()) * 2),
                                        // which reads along the pill's long edge but vanishes around a 48dp circle. 1.dp
                                        // is the smallest step up that stays visible without looking like a border.
                                        highlight = Highlight(width = 1.dp),
                                        modifier =
                                            Modifier
                                                .align(Alignment.TopStart)
                                                .padding(12.dp)
                                                .windowInsetsPadding(WindowInsets.statusBars)
                                                .size(48.dp),
                                    ) {
                                        navController.navigateUp()
                                    }
                                }
                                Row(
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .windowInsetsPadding(WindowInsets.statusBars)
                                            .padding(end = 32.dp, top = 16.dp)
                                            .height(48.dp)
                                            .liquidGlass(headerBackdrop, RoundedCornerShape(24.dp))
                                            .semantics { traversalIndex = -1f },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // AI Suggest — only when synced with YouTube
                                    if (shouldShowSuggestButton) {
                                        IconButton(
                                            onClick = {
                                                shouldShowSuggestions = !shouldShowSuggestions
                                            },
                                            modifier =
                                                Modifier.semantics {
                                                    contentDescription = suggestLabel
                                                    stateDescription =
                                                        if (shouldShowSuggestions) suggestionsShownLabel else suggestionsHiddenLabel
                                                },
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(24.dp)
                                                        .graphicsLayer {
                                                            compositingStrategy = CompositingStrategy.Offscreen
                                                        }.drawWithContent {
                                                            val width = size.width
                                                            val height = size.height
                                                            val offsetDraw = width * progressAnimated
                                                            val brush =
                                                                Brush.linearGradient(
                                                                    colors =
                                                                        listOf(
                                                                            Color(0xFF4C82EF),
                                                                            Color(0xFFD96570),
                                                                        ),
                                                                    start = Offset(offsetDraw, 0f),
                                                                    end =
                                                                        Offset(
                                                                            offsetDraw + width,
                                                                            height,
                                                                        ),
                                                                )
                                                            with(aiPainter) {
                                                                draw(size = Size(width, height))
                                                            }
                                                            drawRect(
                                                                brush = brush,
                                                                blendMode = BlendMode.SrcIn,
                                                            )
                                                        },
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { showSearchBar = true },
                                    ) {
                                        Icon(
                                            imageVector = SimpIcons.Search,
                                            contentDescription = searchInPlaylistLabel,
                                            tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    IconButton(
                                        onClick = onPlaylistMoreClick,
                                    ) {
                                        Icon(
                                            imageVector = SimpIcons.MoreVert,
                                            contentDescription = moreLabel,
                                            tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .wrapContentHeight(),
                        ) {
                            Column(Modifier.padding(horizontal = 32.dp)) {
                                if (isPortrait) {
                                    // Apple Music-style action row: [Shuffle][Play pill][Download][Suggest]
                                    // centered cluster. Suggest (AI) only shows when synced with YouTube.
                                    val isThisPlaying =
                                        isPlaying && playingPlaylistId == LOCAL_PLAYLIST_ID + uiState.id
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                        horizontalArrangement =
                                            Arrangement.spacedBy(
                                                12.dp,
                                                Alignment.CenterHorizontally,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .size(48.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest)
                                                    .clickable(
                                                        role = Role.Button,
                                                        onClickLabel = shuffleLabel,
                                                    ) {
                                                        viewModel.onUIEvent(LocalPlaylistUIEvent.ShuffleClick)
                                                    },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = SimpIcons.Shuffle,
                                                contentDescription = shuffleLabel,
                                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Box(
                                            modifier =
                                                Modifier
                                                    .height(48.dp)
                                                    .widthIn(min = 110.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isDark) Color.White else MaterialTheme.colorScheme.primary)
                                                    .clickable(
                                                        role = Role.Button,
                                                        onClickLabel = if (isThisPlaying) pauseLabel else playLabel,
                                                    ) {
                                                        if (isThisPlaying) {
                                                            sharedViewModel.onUIEvent(UIEvent.PlayPause)
                                                        } else {
                                                            viewModel.onUIEvent(LocalPlaylistUIEvent.PlayClick)
                                                        }
                                                    }.padding(horizontal = 20.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector =
                                                        if (isThisPlaying) {
                                                            SimpIcons.Pause
                                                        } else {
                                                            SimpIcons.PlayArrow
                                                        },
                                                    contentDescription = null,
                                                    tint = if (isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.size(22.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (isThisPlaying) pauseLabel else playLabel,
                                                    color = if (isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                                                    style = typo().labelLarge,
                                                )
                                            }
                                        }
                                        Box(
                                            modifier =
                                                Modifier
                                                    .size(48.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Crossfade(targetState = downloadState) { state ->
                                                when (state) {
                                                    DownloadState.STATE_DOWNLOADED -> {
                                                        Box(
                                                            modifier =
                                                                Modifier
                                                                    .fillMaxSize()
                                                                    .semantics {
                                                                        contentDescription = downloadLabel
                                                                        stateDescription = downloadedMessage
                                                                    }.clickable(
                                                                        role = Role.Button,
                                                                        onClickLabel = downloadedMessage,
                                                                    ) {
                                                                        viewModel.makeToast(downloadedMessage)
                                                                    },
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Icon(
                                                                painter = painterResource(Res.drawable.baseline_downloaded),
                                                                tint = Color(0xFF00A0CB),
                                                                contentDescription = null,
                                                                modifier = Modifier.size(22.dp),
                                                            )
                                                        }
                                                    }

                                                    DownloadState.STATE_DOWNLOADING -> {
                                                        Box(
                                                            modifier =
                                                                Modifier
                                                                    .fillMaxSize()
                                                                    .semantics {
                                                                        contentDescription = downloadLabel
                                                                        stateDescription = downloadingMessage
                                                                    }.clickable(
                                                                        role = Role.Button,
                                                                        onClickLabel = downloadingMessage,
                                                                    ) {
                                                                        viewModel.makeToast(downloadingMessage)
                                                                    },
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            DownloadingIndicator(
                                                                modifier = Modifier.size(28.dp),
                                                            )
                                                        }
                                                    }

                                                    else -> {
                                                        Box(
                                                            modifier =
                                                                Modifier
                                                                    .fillMaxSize()
                                                                    .clickable(
                                                                        role = Role.Button,
                                                                        onClickLabel = downloadLabel,
                                                                    ) {
                                                                        Logger.w("PlaylistScreen", "downloadState: $downloadState")
                                                                        viewModel.downloadFullPlaylist()
                                                                    },
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Icon(
                                                                imageVector = SimpIcons.DownloadForOffline,
                                                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                                contentDescription = downloadLabel,
                                                                modifier = Modifier.size(22.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text =
                                        stringResource(
                                            Res.string.album_length,
                                            (uiState.trackCount).toString(),
                                            "",
                                        ),
                                    color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = typo().bodyMedium,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                                AnimatedVisibility(visible = shouldShowSuggestions) {
                                    Column(
                                        modifier = Modifier.animateContentSize(),
                                    ) {
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        Res.string.suggest,
                                                    ),
                                                color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                modifier =
                                                    Modifier
                                                        .padding(vertical = 8.dp)
                                                        .weight(1f),
                                            )
                                            TextButton(
                                                onClick = { viewModel.reloadSuggestion() },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 8.dp),
                                            ) {
                                                Text(
                                                    text = stringResource(Res.string.reload),
                                                    color = if (isDark) Color.White else MaterialTheme.colorScheme.primary,
                                                    modifier =
                                                        Modifier.align(
                                                            Alignment.CenterVertically,
                                                        ),
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Crossfade(targetState = suggestionsLoading) {
                                            if (it) {
                                                CenterLoadingBox(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .height(200.dp)
                                                            .align(Alignment.CenterHorizontally),
                                                )
                                            } else {
                                                Column {
                                                    suggestedTracks.forEachIndexed { index, track ->
                                                        SuggestItems(
                                                            forceDark = isDark,
                                                            track = track,
                                                            isPlaying = playingTrack?.videoId == track.videoId,
                                                            onAddClickListener = {
                                                                viewModel.addSuggestTrackToListTrack(
                                                                    track,
                                                                )
                                                            },
                                                            onClickListener = {
                                                                viewModel.onUIEvent(LocalPlaylistUIEvent.SuggestionsItemClick(track.videoId))
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.size(12.dp))
                                        HorizontalDivider(
                                            color = if (isDark) Color.Gray else MaterialTheme.colorScheme.outlineVariant,
                                            thickness = 0.5.dp,
                                        )
                                        Spacer(modifier = Modifier.size(8.dp))
                                    }
                                }
                                Column {
                                    Row(horizontalArrangement = Arrangement.SpaceBetween) {
                                        // Match the Apple Music action buttons: flat white@12% pill, white content.
                                        Row(
                                            modifier =
                                                Modifier
                                                    .clip(CircleShape)
                                                    .background(if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest)
                                                    .clickable {
                                                        sortBottomSheetShow = true
                                                    }.padding(vertical = 8.dp, horizontal = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = SimpIcons.Sort,
                                                contentDescription = "Sort playlist",
                                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Spacer(modifier = Modifier.size(6.dp))
                                            Text(
                                                text =
                                                    stringResource(Res.string.sort_by) + ": " +
                                                        stringResource(
                                                            uiState.filterState.displayNameRes(),
                                                        ),
                                                style = typo().bodySmall,
                                                color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        AnimatedVisibility(
                                            visible =
                                                uiState.filterState == FilterState.CustomOrder &&
                                                    !blendState.isBlend &&
                                                    (!collabUiState.isCollaborative || collabUiState.canEditTracks),
                                            enter = fadeIn(),
                                            exit = fadeOut(),
                                        ) {
                                            TextButton(
                                                onClick = {
                                                    changingOrder = !changingOrder
                                                },
                                            ) {
                                                Text(
                                                    text =
                                                        if (changingOrder) {
                                                            "Done"
                                                        } else {
                                                            "Change order"
                                                        },
                                                    style = typo().bodySmall,
                                                    color = if (isDark) Color.White else MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (blendState.isBlend) {
            item(key = "collab_header_bar") {
                com.maxrave.simpmusic.ui.component.BlendMatchHeaderCard(
                    blendState = blendState,
                    totalTrackCount = trackPagingItems.itemCount,
                    onSelectMember = { uid -> collabViewModel.selectMemberFilter(uid) },
                    onOpenStory = { collabViewModel.openStoryModal() },
                )
            }
        } else if (collabUiState.isCollaborative || collabUiState.accessState != com.streamify.sync.playlist.PlaylistSyncAccessState.ACTIVE) {
            item(key = "collab_header_bar") {
                com.maxrave.simpmusic.ui.component.PlaylistCollabHeaderBar(
                    members = collabUiState.members,
                    role = collabUiState.role,
                    isSyncing = collabUiState.isSyncing,
                    accessState = collabUiState.accessState,
                    deadLetterCount = collabUiState.deadLetterCount,
                    onManageClick = { showManageCollabSheet = true },
                    onKeepCopyClick = {
                        val syncId = uiState.syncId ?: return@PlaylistCollabHeaderBar
                        collabViewModel.keepCopyOfRevoked(
                            revokedSyncId = syncId,
                            newSyncId = com.streamify.sync.HybridLogicalClock.randomUuid(),
                            newOwnerId = "",
                            newTitle = "${uiState.title} (Copy)",
                        )
                    },
                    onDiscardClick = {
                        val syncId = uiState.syncId ?: return@PlaylistCollabHeaderBar
                        collabViewModel.discardRevoked(syncId) { navController.navigateUp() }
                    },
                    onActivityClick = {
                        val syncId = uiState.syncId ?: return@PlaylistCollabHeaderBar
                        collabViewModel.loadActivity(syncId, reset = true)
                        showActivitySheet = true
                    },
                    onReportClick = { showReportDialog = true },
                )
            }
        } else if (collabViewModel.isCollabAvailable() && !uiState.syncId.isNullOrBlank() && collabUiState.canManageMembers) {
            item(key = "collab_invite_cta") {
                androidx.compose.material3.OutlinedButton(
                    onClick = { showInviteLinkSheet = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(text = stringResource(simpmusic.composeapp.generated.resources.Res.string.collab_invite_link_title))
                }
            }
        }
        items(count = trackPagingItems.itemCount, key = { index ->
            val pair = trackPagingItems[index]
            localPlaylistTrackItemKey(
                index = index,
                mapId = pair?.second?.id,
                videoId = pair?.first?.videoId,
            )
        }) { index ->
            val item = trackPagingItems[index]?.first
            val selectedMember = blendState.selectedMemberId
            val isVisibleInBlend =
                item != null &&
                    item.videoId !in blendState.hiddenTrackIds &&
                    (
                        selectedMember == null ||
                            addedByMap[item.videoId]?.contributors?.any { it.userId == selectedMember } == true
                        )
            if (item != null && isVisibleInBlend) {
                val content = @Composable { mod: Modifier ->
                    if (playingTrack?.videoId == item.videoId && isPlaying) {
                        SongFullWidthItems(
                            forceDark = isDark,
                            isPlaying = true,
                            shouldShowDragHandle = changingOrder,
                            songEntity = item,
                            onMoreClickListener = { onItemMoreClick(it) },
                            onClickListener = {
                                Logger.w("PlaylistScreen", "index: $index")
                                onPlaylistItemClick(it)
                            },
                            onAddToQueue = {
                                sharedViewModel.addListToQueue(
                                    arrayListOf(item.toTrack()),
                                )
                            },
                            selectionMode = selectionState.isActive,
                            isSelected = selectionState.isSelected(item.videoId),
                            // No long press while reordering: that gesture already belongs to drag.
                            onLongClick =
                                if (changingOrder) {
                                    null
                                } else if (selectionState.isActive) {
                                    { selectionState.toggle(it) }
                                } else {
                                    { onItemMoreClick(it) }
                                },
                            onSelectToggle = { selectionState.toggle(it) },
                            extraCustomActions =
                                if (changingOrder) {
                                    buildList {
                                        if (index > 0) {
                                            add(
                                                CustomAccessibilityAction(moveUpLabel) {
                                                    coroutineScope.launch {
                                                        viewModel.changeLocalPlaylistItemPosition(index, index - 1)
                                                        trackPagingItems.refresh()
                                                    }
                                                    true
                                                },
                                            )
                                        }
                                        if (index < trackPagingItems.itemCount - 1) {
                                            add(
                                                CustomAccessibilityAction(moveDownLabel) {
                                                    coroutineScope.launch {
                                                        viewModel.changeLocalPlaylistItemPosition(index, index + 1)
                                                        trackPagingItems.refresh()
                                                    }
                                                    true
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    emptyList()
                                },
                            addedBy =
                                if (blendState.isBlend || (collabUiState.isCollaborative && collabUiState.memberCount >= 2)) {
                                    addedByMap[item.videoId]
                                } else {
                                    null
                                },
                            onAddedByClick =
                                if (blendState.isBlend) {
                                    {
                                        collabViewModel.openTrackWhySheet(
                                            videoId = item.videoId,
                                            title = item.title,
                                            artistName = item.artistName?.joinToString(", ").orEmpty(),
                                        )
                                    }
                                } else {
                                    null
                                },
                            modifier = mod,
                        )
                    } else {
                        SongFullWidthItems(
                            forceDark = isDark,
                            isPlaying = false,
                            shouldShowDragHandle = changingOrder,
                            songEntity = item,
                            onMoreClickListener = { onItemMoreClick(it) },
                            onClickListener = {
                                Logger.w("PlaylistScreen", "index: $index")
                                onPlaylistItemClick(it)
                            },
                            onAddToQueue = {
                                sharedViewModel.addListToQueue(
                                    arrayListOf(item.toTrack()),
                                )
                            },
                            selectionMode = selectionState.isActive,
                            isSelected = selectionState.isSelected(item.videoId),
                            // No long press while reordering: that gesture already belongs to drag.
                            onLongClick =
                                if (changingOrder) {
                                    null
                                } else if (selectionState.isActive) {
                                    { selectionState.toggle(it) }
                                } else {
                                    { onItemMoreClick(it) }
                                },
                            onSelectToggle = { selectionState.toggle(it) },
                            extraCustomActions =
                                if (changingOrder) {
                                    buildList {
                                        if (index > 0) {
                                            add(
                                                CustomAccessibilityAction(moveUpLabel) {
                                                    coroutineScope.launch {
                                                        viewModel.changeLocalPlaylistItemPosition(index, index - 1)
                                                        trackPagingItems.refresh()
                                                    }
                                                    true
                                                },
                                            )
                                        }
                                        if (index < trackPagingItems.itemCount - 1) {
                                            add(
                                                CustomAccessibilityAction(moveDownLabel) {
                                                    coroutineScope.launch {
                                                        viewModel.changeLocalPlaylistItemPosition(index, index + 1)
                                                        trackPagingItems.refresh()
                                                    }
                                                    true
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    emptyList()
                                },
                            addedBy =
                                if (blendState.isBlend || (collabUiState.isCollaborative && collabUiState.memberCount >= 2)) {
                                    addedByMap[item.videoId]
                                } else {
                                    null
                                },
                            onAddedByClick =
                                if (blendState.isBlend) {
                                    {
                                        collabViewModel.openTrackWhySheet(
                                            videoId = item.videoId,
                                            title = item.title,
                                            artistName = item.artistName?.joinToString(", ").orEmpty(),
                                        )
                                    }
                                } else {
                                    null
                                },
                            modifier = mod,
                        )
                    }
                }
                if (changingOrder) {
                    DraggableItem(
                        dragDropState,
                        index + 1,
                        Modifier.animateItem(),
                    ) {
                        content(Modifier)
                    }
                } else {
                    Column(modifier = Modifier.animateItem()) {
                        content(Modifier)
                        if (index < trackPagingItems.itemCount - 1) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 72.dp, end = 16.dp),
                                thickness = 0.5.dp,
                                color = if (isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
        }
        trackPagingItems.apply {
            item {
                AnimatedVisibility(loadState.refresh is LoadState.Loading || loadState.append is LoadState.Loading) {
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(modifier = Modifier.height(15.dp))
                        CenterLoadingBox(modifier = Modifier.size(80.dp))
                        Spacer(modifier = Modifier.height(15.dp))
                    }
                }
            }
        }
        item {
            EndOfPage()
        }
    }
    VerticalScrollBar(
        scrollState = lazyState,
        modifier = Modifier.padding(bottom = DesktopMiniPlayerClearance),
    )
    AnimatedVisibility(
        visible = selectionState.isActive,
        enter = fadeIn() + slideInVertically(),
        exit = fadeOut() + slideOutVertically(),
    ) {
        SongSelectionTopAppBar(
            state = selectionState,
            onSelectAll = {
                // peek() rather than get(): reading an item is what asks Paging to load its page,
                // and select-all must not drag the whole playlist into memory.
                selectionState.toggleSelectAll(
                    (0 until trackPagingItems.itemCount).mapNotNull {
                        trackPagingItems.peek(it)?.first?.videoId
                    },
                )
            },
            onOpenActions = { showSelectionSheet = true },
            modifier =
                Modifier.hazeBlur(HazeInput.Sources(hazeState), sovereignBarBlurStyle(mutedPaletteBg, 0.55f)),
        )
    }
    if (showSelectionSheet) {
        LocalPlaylistSelectionSheetHost(
            playlistId = uiState.id,
            selectionState = selectionState,
            selectionViewModel = selectionViewModel,
            onDismiss = { showSelectionSheet = false },
            onAddToPlaylist = { showSelectionAddToPlaylist = true },
        )
    }
    if (showSelectionAddToPlaylist) {
        LocalPlaylistAddToPlaylistHost(
            selectionState = selectionState,
            selectionViewModel = selectionViewModel,
            onDismiss = { showSelectionAddToPlaylist = false },
        )
    }
    if (itemBottomSheetShow && currentItem != null) {
        val track = currentItem ?: return
        NowPlayingBottomSheet(
            onDelete =
                if (!blendState.isBlend && (!collabUiState.isCollaborative || collabUiState.canEditTracks)) {
                    { viewModel.deleteItem(uiState.id, track) }
                } else {
                    null
                },
            onHideFromBlend =
                if (blendState.isBlend && !uiState.syncId.isNullOrBlank()) {
                    {
                        val syncId = uiState.syncId!!
                        collabViewModel.requestHideTrackFromBlend(syncId, track.videoId)
                        if (playingTrack?.videoId == track.videoId) {
                            sharedViewModel.onUIEvent(com.maxrave.simpmusic.viewModel.UIEvent.Next)
                        }
                    }
                } else {
                    null
                },
            onDismiss = {
                itemBottomSheetShow = false
                currentItem = null
            },
            navController = navController,
            song = track,
        )
    }
    if (playlistBottomSheetShow) {
        Logger.w("PlaylistScreen", "PlaylistBottomSheet")
        LocalPlaylistBottomSheet(
            isBottomSheetVisible = playlistBottomSheetShow,
            onDismiss = { playlistBottomSheetShow = false },
            title = uiState.title,
            ytPlaylistId = uiState.ytPlaylistId,
            onEditTitle =
                { newTitle ->
                    viewModel.updatePlaylistTitle(newTitle, uiState.id)
                },
            onEditThumbnail =
                { thumbUri ->
                    viewModel.updatePlaylistThumbnail(thumbUri, uiState.id)
                },
            onAddToQueue = {
                viewModel.addAllToQueue()
            },
            onSync = {
                if (uiState.syncState == LocalPlaylistEntity.YouTubeSyncState.Synced) {
                    showUnsyncAlertDialog = true
                } else {
                    showSyncAlertDialog = true
                }
            },
            onUpdatePlaylist = {
                viewModel.updateListTrackSynced(uiState.id)
            },
            onDelete = {
                viewModel.deletePlaylist(uiState.id)
                navController.navigateUp()
            },
            isBlend = blendState.isBlend,
            onLeaveBlend =
                if (blendState.isBlend && !uiState.syncId.isNullOrBlank()) {
                    {
                        val syncId = uiState.syncId!!
                        collabViewModel.leaveBlend(syncId) {
                            navController.navigateUp()
                        }
                    }
                } else {
                    null
                },
        )
    }
    if (showSyncAlertDialog) {
        AlertDialog(
            containerColor = rememberSurfaceDarkColors().container,
            titleContentColor = rememberSurfaceDarkColors().content,
            textContentColor = rememberSurfaceDarkColors().content,
            title = { Text(text = stringResource(Res.string.warning)) },
            text = { Text(text = stringResource(Res.string.sync_playlist_warning)) },
            onDismissRequest = { showSyncAlertDialog = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.syncPlaylistWithYouTubePlaylist(uiState.id)
                    showSyncAlertDialog = false
                }) {
                    Text(text = stringResource(Res.string.yes))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showSyncAlertDialog = false
                }) {
                    Text(text = stringResource(Res.string.cancel))
                }
            },
        )
    }
    if (showManageCollabSheet) {
        com.maxrave.simpmusic.ui.component.ManageCollaboratorsModalSheet(
            members = collabUiState.members,
            isOwner = collabUiState.canManageMembers,
            show50EditorWarning = collabUiState.show50EditorWarning,
            onCreateInvite = {
                showManageCollabSheet = false
                showInviteLinkSheet = true
            },
            onRemoveMember = { targetUserId, removeTracks ->
                val syncId = uiState.syncId ?: return@ManageCollaboratorsModalSheet
                collabViewModel.removeMember(syncId, targetUserId, removeTracks)
            },
            onSetMemberRole = { targetUserId, role ->
                val syncId = uiState.syncId ?: return@ManageCollaboratorsModalSheet
                collabViewModel.setMemberRole(syncId, targetUserId, role)
            },
            onLeavePlaylist = {
                val syncId = uiState.syncId ?: return@ManageCollaboratorsModalSheet
                collabViewModel.leavePlaylist(syncId) {
                    showManageCollabSheet = false
                    navController.navigateUp()
                }
            },
            onDismiss = { showManageCollabSheet = false },
        )
    }
    if (showInviteLinkSheet) {
        val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
        com.maxrave.simpmusic.ui.component.LinkInviteModalSheet(
            generatedUrl = collabUiState.generatedInviteUrl,
            onCopyLink = { url ->
                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(url))
                showInviteLinkSheet = false
            },
            onCreateEditorLink = {
                val syncId = uiState.syncId ?: return@LinkInviteModalSheet
                collabViewModel.createInviteLink(syncId, role = "editor")
            },
            onCreateViewerLink = {
                val syncId = uiState.syncId ?: return@LinkInviteModalSheet
                collabViewModel.createInviteLink(syncId, role = "viewer")
            },
            candidates = collabUiState.candidates,
            invitedUserIds = collabUiState.invitedUserIds,
            onSearchCandidates = { query ->
                val syncId = uiState.syncId ?: return@LinkInviteModalSheet
                collabViewModel.searchCandidates(syncId, query)
            },
            onInviteCandidate = { userId, role ->
                val syncId = uiState.syncId ?: return@LinkInviteModalSheet
                collabViewModel.inviteCandidate(syncId, userId, role)
            },
            onDismiss = { showInviteLinkSheet = false },
        )
    }
    if (showActivitySheet) {
        com.maxrave.simpmusic.ui.component.ActivityHistoryModalSheet(
            entries = collabUiState.activityEntries,
            hasMore = collabUiState.activityHasMore,
            isLoading = collabUiState.isLoadingActivity,
            onLoadMore = {
                val syncId = uiState.syncId ?: return@ActivityHistoryModalSheet
                collabViewModel.loadActivity(syncId, reset = false)
            },
            onDismiss = { showActivitySheet = false },
        )
    }
    if (showReportDialog) {
        com.maxrave.simpmusic.ui.component.ReportPlaylistDialog(
            onSubmit = { reason, details ->
                val syncId = uiState.syncId ?: return@ReportPlaylistDialog
                collabViewModel.reportPlaylist(syncId, reason, details)
                showReportDialog = false
            },
            onDismiss = { showReportDialog = false },
        )
    }
    val blendOverlay = blendState.overlay
    if (blendState.showStoryModal && blendOverlay != null) {
        com.maxrave.simpmusic.ui.component.BlendStoryModal(
            overlay = blendOverlay,
            memberDirectory = blendState.memberDirectory,
            onPlayAnchorTrack = null,
            onShareCard = null,
            onDismiss = { collabViewModel.dismissStoryModal() },
        )
    }
    blendState.selectedTrackWhy?.let { whyUi ->
        val syncId = uiState.syncId
        com.maxrave.simpmusic.ui.component.BlendTrackWhySheet(
            whyUi = whyUi,
            onDismiss = { collabViewModel.dismissTrackWhySheet() },
            onHideFromBlend =
                if (!syncId.isNullOrBlank()) {
                    { collabViewModel.requestHideTrackFromBlend(syncId, whyUi.videoId) }
                } else {
                    null
                },
        )
    }
    blendState.pendingUndoVetoTrackId?.let { hiddenId ->
        val syncId = uiState.syncId
        if (!syncId.isNullOrBlank()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                androidx.compose.material3.Snackbar(
                    action = {
                        TextButton(onClick = { collabViewModel.undoHideTrackFromBlend(syncId, hiddenId) }) {
                            Text("Undo")
                        }
                    },
                ) {
                    Text("Hidden from your Blend — will be replaced in tomorrow's refresh")
                }
            }
        }
    }
    if (showUnsyncAlertDialog) {
        AlertDialog(
            containerColor = rememberSurfaceDarkColors().container,
            titleContentColor = rememberSurfaceDarkColors().content,
            textContentColor = rememberSurfaceDarkColors().content,
            title = { Text(text = stringResource(Res.string.warning)) },
            text = { Text(text = stringResource(Res.string.unsync_playlist_warning)) },
            onDismissRequest = { showUnsyncAlertDialog = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.unsyncPlaylistWithYouTubePlaylist(uiState.id)
                    showUnsyncAlertDialog = false
                }) {
                    Text(text = stringResource(Res.string.yes))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showUnsyncAlertDialog = false
                }) {
                    Text(text = stringResource(Res.string.cancel))
                }
            },
        )
    }
    // A sibling of the paged list, not a branch inside it. The paged reader carries drag
    // reordering, in-place removal and its own scroll state; searching has none of that, and
    // threading a second data source through it would put all of that at risk for a feature that
    // only needs a flat list. This draws over it instead and leaves it untouched.
    //
    // Results come from LocalPlaylistViewModel.searchResults, which queries the database —
    // filtering trackPagingItems would only ever search the pages already scrolled through.
    AnimatedVisibility(
        visible = showSearchBar,
        enter = SearchBarEnter,
        exit = SearchBarExit,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(mutedPaletteBg),
        ) {
            // Same bar as the one on Playlist and Album: blurred over the content behind it,
            // back on the left, clear on the right.
            Box(
                Modifier
                    .fillMaxWidth()
                    .hazeBlur(HazeInput.Sources(hazeState), sovereignBarBlurStyle(mutedPaletteBg, 0.55f)),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                            .windowInsetsPadding(WindowInsets.statusBars),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RippleIconButton(
                        imageVector = SimpIcons.ArrowBackIosNew,
                    ) {
                        navController.navigateUp()
                    }
                    SearchBar(
                        modifier =
                            Modifier
                                .height(50.dp)
                                .padding(horizontal = 12.dp)
                                .weight(1f),
                        colors =
                            SearchBarDefaults.colors().copy(
                                containerColor = Color.Transparent,
                            ),
                        inputField = {
                            CompositionLocalProvider(LocalTextStyle provides typo().bodySmall) {
                                SearchBarDefaults.InputField(
                                    query = searchQuery,
                                    onQueryChange = { viewModel.setSearchQuery(it) },
                                    onSearch = {},
                                    expanded = showSearchBar,
                                    onExpandedChange = { showSearchBar = it },
                                    placeholder = {
                                        Text(
                                            stringResource(Res.string.search),
                                            style = typo().bodyMedium,
                                        )
                                    },
                                )
                            }
                        },
                        expanded = false,
                        onExpandedChange = {},
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    ) {
                    }
                    IconButton(
                        onClick = {
                            showSearchBar = false
                            viewModel.setSearchQuery("")
                        },
                    ) {
                        Icon(
                            SimpIcons.Close,
                            contentDescription = stringResource(Res.string.cancel),
                            tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(
                    searchResults,
                    key = { (song, pair) -> song.videoId + "_" + pair.position },
                ) { (song, _) ->
                    SongFullWidthItems(
                        forceDark = isDark,
                        isPlaying = playingTrack?.videoId == song.videoId && isPlaying,
                        songEntity = song,
                        onMoreClickListener = { onItemMoreClick(it) },
                        onClickListener = { onPlaylistItemClick(it) },
                        onAddToQueue = { sharedViewModel.addListToQueue(arrayListOf(song.toTrack())) },
                        selectionMode = selectionState.isActive,
                        isSelected = selectionState.isSelected(song.videoId),
                        onLongClick =
                            if (selectionState.isActive) {
                                { selectionState.toggle(it) }
                            } else {
                                { onItemMoreClick(it) }
                            },
                        onSelectToggle = { selectionState.toggle(it) },
                        // Required, no default — the paged list passes it down through `mod`.
                        modifier = Modifier,
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 72.dp, end = 16.dp))
                }
            }
        }
    }
    if (sortBottomSheetShow) {
        SortPlaylistBottomSheet(
            selectedState = uiState.filterState,
            onDismiss = { sortBottomSheetShow = false },
            onSortChanged = {
                viewModel.onUIEvent(LocalPlaylistUIEvent.ChangeFilter(it))
                sortBottomSheetShow = false
            },
        )
    }
    AnimatedVisibility(
        visible = shouldHideTopBar && !selectionState.isActive,
        enter = fadeIn() + slideInVertically(),
        exit = fadeOut() + slideOutVertically(),
    ) {
        TopAppBar(
            windowInsets =
                TopAppBarDefaults.windowInsets.exclude(
                    TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Start),
                ),
            title = {
                Text(
                    text = uiState.title,
                    style = typo().titleMedium,
                )
            },
            navigationIcon = {
                Box(Modifier.padding(horizontal = 5.dp)) {
                    RippleIconButton(
                        SimpIcons.ArrowBackIosNew,
                        Modifier
                            .size(32.dp),
                        true,
                        contentDescription = backLabel,
                    ) {
                        navController.navigateUp()
                    }
                }
            },
            colors =
                TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            modifier =
                Modifier.hazeBlur(HazeInput.Sources(hazeState), sovereignBarBlurStyle(mutedPaletteBg, 0.55f)),
        )
    }
}

private val LOCAL_PLAYLIST_DATE_FORMAT =
    LocalDateTime.Format {
        hour()
        char(':')
        minute()
        chars(" - ")
        day()
        char(' ')
        monthName(MonthNames.ENGLISH_FULL)
        char(' ')
        year()
    }

@Composable
private fun LocalPlaylistSelectionSheetHost(
    playlistId: Long,
    selectionState: com.maxrave.simpmusic.ui.component.selection.SongSelectionState,
    selectionViewModel: SongSelectionViewModel,
    onDismiss: () -> Unit,
    onAddToPlaylist: () -> Unit,
) {
    val selectedIds = selectionState.selected.toList()
    val removeLabel = stringResource(Res.string.remove_from_playlist)
    SelectedSongsBottomSheet(
        count = selectedIds.size,
        onDismiss = onDismiss,
        onPlayNext = {
            selectionViewModel.playNext(selectedIds)
            selectionState.exit()
        },
        onAddToQueue = {
            selectionViewModel.addToQueue(selectedIds)
            selectionState.exit()
        },
        onAddToPlaylist = onAddToPlaylist,
        onDownload = {
            selectionViewModel.download(selectedIds)
            selectionState.exit()
        },
        onAddToFavorite = {
            selectionViewModel.addToFavorite(selectedIds)
            selectionState.exit()
        },
        extraActions =
            listOf(
                SongSelectionAction(
                    icon = SimpIcons.Delete,
                    label = removeLabel,
                    tint = Color.Red,
                ) {
                    selectionViewModel.removeFromLocalPlaylist(playlistId, selectedIds)
                    selectionState.exit()
                },
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalPlaylistAddToPlaylistHost(
    selectionState: com.maxrave.simpmusic.ui.component.selection.SongSelectionState,
    selectionViewModel: SongSelectionViewModel,
    onDismiss: () -> Unit,
) {
    val selectedIds = selectionState.selected.toList()
    val localPlaylists by selectionViewModel.listLocalPlaylist.collectAsStateWithLifecycle()
    AddToPlaylistModalBottomSheet(
        isBottomSheetVisible = true,
        listLocalPlaylist = localPlaylists,
        listYouTubePlaylist = emptyList(),
        onDismiss = onDismiss,
        onClick = { playlist ->
            selectionViewModel.addToPlaylist(playlist.id, selectedIds)
            selectionState.exit()
        },
        onYTPlaylistClick = {},
    )
}

/** Always includes [index] so transient Paging 3 duplicate mapping rows never crash LazyColumn. */
internal fun localPlaylistTrackItemKey(
    index: Int,
    mapId: Int?,
    videoId: String?,
): String =
    when {
        mapId != null && mapId != 0 -> "track_item_${mapId}_$index"
        !videoId.isNullOrEmpty() -> "video_${videoId}_$index"
        else -> "index_$index"
    }