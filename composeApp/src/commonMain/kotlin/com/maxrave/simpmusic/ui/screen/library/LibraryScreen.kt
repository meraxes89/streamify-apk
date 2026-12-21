package com.maxrave.simpmusic.ui.screen.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.maxrave.simpmusic.ui.component.LocalPlaylistArtMap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.common.LibraryChipType
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.taste.TasteProfile
import com.maxrave.domain.data.type.RecentlyType
import com.maxrave.domain.utils.LocalResource
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.BindSovereignScrollPacing
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.expect.ui.LocalWindowBackdrop
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.streamify.navigation.LocalNavAnimatedVisibilityScope
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.extension.copy
import com.maxrave.simpmusic.extension.isScrollingUp
import com.maxrave.simpmusic.extension.ultraThinBarStyle
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.AddToPlaylistModalBottomSheet
import com.maxrave.simpmusic.ui.component.Chip
import com.maxrave.simpmusic.ui.component.CreateLocalPlaylistSheet
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.GridLibraryPlaylist
import com.maxrave.simpmusic.ui.component.HomeItemContentPlaylist
import com.maxrave.simpmusic.ui.component.LibraryItem
import com.maxrave.simpmusic.ui.component.LibraryItemState
import com.maxrave.simpmusic.ui.component.LibraryItemType
import com.maxrave.simpmusic.ui.component.LibraryTilingBox
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.SectionHeaderButton
import com.maxrave.simpmusic.ui.component.recentlyAddedSection
import com.maxrave.simpmusic.ui.component.taste.ShareTasteSheet
import com.maxrave.simpmusic.ui.component.taste.TasteCard
import com.maxrave.simpmusic.ui.component.ListenTogetherIconButton
import com.maxrave.simpmusic.ui.component.RippleIconButton
import com.maxrave.simpmusic.ui.component.selection.SelectedSongsBottomSheet
import com.maxrave.simpmusic.ui.component.selection.SongSelectionTopAppBar
import com.maxrave.simpmusic.ui.component.selection.rememberSongSelectionState
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.Groups
import com.maxrave.simpmusic.ui.icon.PeopleAlt
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.maxrave.simpmusic.ui.screen.vault.VaultLibraryEntryCard
import com.maxrave.simpmusic.ui.screen.vault.navigateToVaultEntry
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultUnlockState
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.streamify.motion.StaggeredEntranceHost
import com.streamify.motion.staggeredEnter
import com.streamify.navigation.LocalNavEntranceInfo
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.TasteUiState
import com.maxrave.simpmusic.viewModel.TasteViewModel
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.chart
import simpmusic.composeapp.generated.resources.create_playlist
import simpmusic.composeapp.generated.resources.downloaded_playlists
import simpmusic.composeapp.generated.resources.favorite_playlists
import simpmusic.composeapp.generated.resources.favorite_podcasts
import simpmusic.composeapp.generated.resources.library
import simpmusic.composeapp.generated.resources.mix_for_you
import simpmusic.composeapp.generated.resources.more
import simpmusic.composeapp.generated.resources.no_YouTube_playlists
import simpmusic.composeapp.generated.resources.no_charts_found
import simpmusic.composeapp.generated.resources.no_favorite_playlists
import simpmusic.composeapp.generated.resources.no_favorite_podcasts
import simpmusic.composeapp.generated.resources.no_playlists_added
import simpmusic.composeapp.generated.resources.no_playlists_downloaded
import simpmusic.composeapp.generated.resources.simpmusic_charts
import simpmusic.composeapp.generated.resources.wrapped
import simpmusic.composeapp.generated.resources.your_library
import simpmusic.composeapp.generated.resources.your_playlists
import simpmusic.composeapp.generated.resources.your_youtube_playlists

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    innerPadding: PaddingValues,
    viewModel: LibraryViewModel = koinInject(),
    sharedViewModel: SharedViewModel = koinInject(),
    navController: NavController,
    onScrolling: (onTop: Boolean) -> Unit = {},
) {
    val density = LocalDensity.current

    val loggedIn by viewModel.youtubeLoggedIn.collectAsStateWithLifecycle(initialValue = false)
    // Wrapped and its recaps are built entirely from playback_event, so the chip follows the same
    // setting the Analytics tab does.
    val localTrackingEnabled by viewModel.localTrackingEnabled.collectAsStateWithLifecycle(initialValue = false)
    // The player cache is no table to observe, so the Cached card is read again each time the
    // screen is shown — coming back from the list after removing a song included.
    if (getPlatform() == Platform.Android) {
        LaunchedEffect(Unit) { viewModel.refreshCachedPreview() }
    }

    val selectionState = rememberSongSelectionState()
    val selectionViewModel: SongSelectionViewModel = koinViewModel()
    val tasteViewModel: TasteViewModel = koinViewModel()
    // Held here rather than inside the list item, so the sheet does not close if its card scrolls
    // out of composition behind it.
    var sharingTaste by remember { mutableStateOf<TasteProfile?>(null) }
    var showSelectionSheet by rememberSaveable { mutableStateOf(false) }
    var showSelectionAddToPlaylist by rememberSaveable { mutableStateOf(false) }
    val accountThumbnail by viewModel.accountThumbnail.collectAsStateWithLifecycle()
    val hazeState =
        rememberHazeState()

    var topAppBarHeight by remember {
        mutableStateOf(TopAppBarDefaults.TopAppBarExpandedHeight + 48.dp)
    }
    var showAddSheet by remember { mutableStateOf(false) }

    val chipRowState = rememberScrollState()
    val currentFilter by viewModel.currentScreen.collectAsStateWithLifecycle()
    var showOnlyBlends by rememberSaveable { mutableStateOf(false) }
    // A chip asked for by a deep link (simpmusic://library?tab=…), applied once and cleared.
    val libraryTabRequest by sharedViewModel.libraryTabRequest.collectAsStateWithLifecycle()
    LaunchedEffect(libraryTabRequest) {
        libraryTabRequest?.let {
            viewModel.setCurrentScreen(it)
            sharedViewModel.requestLibraryTab(null)
        }
    }

    LaunchedEffect(currentFilter) {
        when (currentFilter) {
            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> {
                if (viewModel.youTubePlaylist.value.data.isNullOrEmpty()) {
                    viewModel.getYouTubePlaylist()
                }
            }

            // Mix for you has its own nav tab now. The filter is persisted, so a build upgraded
            // while it was selected would land here with no chip to match — send it back to the
            // default. The enum value itself stays so older persisted values still parse.
            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> {
                viewModel.setCurrentScreen(LibraryChipType.YOUR_LIBRARY)
            }

            LibraryChipType.YOUR_LIBRARY -> {
                if (viewModel.listCanvasSong.value.data.isNullOrEmpty()) {
                    viewModel.getCanvasSong()
                }
                if (viewModel.recentlyAdded.value.data.isNullOrEmpty()) {
                    viewModel.getRecentlyAdded()
                }
                if (viewModel.yourLocalPlaylist.value.data.isNullOrEmpty()) {
                    viewModel.getLocalPlaylist()
                }
            }

            LibraryChipType.LOCAL_PLAYLIST -> {
                viewModel.getLocalPlaylist()
            }

            LibraryChipType.FAVORITE_PLAYLIST -> {
                viewModel.getPlaylistFavorite()
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                viewModel.getDownloadedPlaylist()
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                viewModel.getFavoritePodcasts()
            }

            LibraryChipType.CHART -> {
                if (viewModel.chartPlaylists.value.data.isNullOrEmpty()) {
                    viewModel.getChartPlaylists()
                }
            }

            LibraryChipType.WRAPPED -> {
                viewModel.getMonthlyRecaps()
            }
        }
    }

    // The floating chip row refracts the page scrolling under it, so the page is the glass source and
    // the row its sibling (nesting the row inside the source is the RuntimeShader feedback loop).
    val playlistArtMap by viewModel.playlistArtMap.collectAsStateWithLifecycle()
    val windowBackdrop = LocalWindowBackdrop.current
    val chipBackdrop = windowBackdrop ?: rememberBackdrop(MaterialTheme.colorScheme.background)
    val entranceInfo = LocalNavEntranceInfo.current
    CompositionLocalProvider(LocalPlaylistArtMap provides playlistArtMap) {
    StaggeredEntranceHost(
        entranceKey = entranceInfo?.entryId,
        shouldAnimate = entranceInfo?.shouldAnimateEntrance() ?: true,
    ) {
    Crossfade(
        modifier =
            Modifier
                .then(if (windowBackdrop == null && LocalLiquidGlassEnabled.current && LocalNavAnimatedVisibilityScope.current?.transition?.isRunning != true) Modifier.layerBackdrop(chipBackdrop) else Modifier)
                .hazeSource(hazeState)
                .semantics {
                    traversalIndex = 1f
                    liveRegion = LiveRegionMode.Polite
                },
        targetState = currentFilter,
    ) { filter ->
        when (filter) {
            LibraryChipType.YOUR_LIBRARY -> {
                YourLibraryTabContent(
                    innerPadding = innerPadding,
                    topAppBarHeight = topAppBarHeight,
                    localTrackingEnabled = localTrackingEnabled,
                    viewModel = viewModel,
                    sharedViewModel = sharedViewModel,
                    tasteViewModel = tasteViewModel,
                    navController = navController,
                    selectionState = selectionState,
                    onScrolling = onScrolling,
                    onShowAddSheet = { showAddSheet = true },
                    onShareTaste = { sharingTaste = it },
                )
            }

            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> {
                val youTubePlaylist by viewModel.youTubePlaylist.collectAsStateWithLifecycle()
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    youTubePlaylist,
                    emptyText = Res.string.no_YouTube_playlists,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getYouTubePlaylist()
                }
            }

            // Nothing to draw: MixForYouScreen owns this content now, and the effect above bounces
            // the filter back to YOUR_LIBRARY the moment it lands here.
            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> Unit

            LibraryChipType.LOCAL_PLAYLIST -> {
                val yourLocalPlaylist by viewModel.yourLocalPlaylist.collectAsStateWithLifecycle()
                val blendRegistry =
                    remember {
                        org.koin.mp.KoinPlatform.getKoin().getOrNull<com.streamify.brain.adapter.BlendPlaylistRegistry>()
                    }
                val blendLocalIds by (blendRegistry?.blendLocalIds ?: kotlinx.coroutines.flow.flowOf(emptySet()))
                    .collectAsStateWithLifecycle(emptySet())
                val blendSyncUuids by (blendRegistry?.blendSyncUuids ?: kotlinx.coroutines.flow.flowOf(emptySet()))
                    .collectAsStateWithLifecycle(emptySet())
                LaunchedEffect(yourLocalPlaylist, blendSyncUuids) {
                    val items = yourLocalPlaylist.data.orEmpty()
                    if (blendRegistry != null && items.isNotEmpty() && blendSyncUuids.isNotEmpty()) {
                        for (pl in items) {
                            val syncId = pl.syncId
                            if (syncId != null && syncId in blendSyncUuids && pl.id !in blendLocalIds) {
                                blendRegistry.registerBlendPlaylist(localId = pl.id, syncUuid = syncId)
                            }
                        }
                    }
                }
                val displayedLocalPlaylists =
                    remember(yourLocalPlaylist, showOnlyBlends, blendLocalIds, blendSyncUuids) {
                        if (!showOnlyBlends) {
                            yourLocalPlaylist
                        } else {
                            val filtered =
                                yourLocalPlaylist.data.orEmpty().filter { pl ->
                                    pl.id in blendLocalIds || (pl.syncId != null && pl.syncId in blendSyncUuids)
                                }
                            com.maxrave.domain.utils.LocalResource.Success(filtered)
                        }
                    }
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    displayedLocalPlaylists,
                    onScrolling = onScrolling,
                    emptyText = Res.string.no_playlists_added,
                    createNewPlaylist = {
                        showAddSheet = true
                    },
                ) {
                    viewModel.getLocalPlaylist()
                }
            }

            LibraryChipType.FAVORITE_PLAYLIST -> {
                val favoritePlaylist by viewModel.favoritePlaylist.collectAsStateWithLifecycle()
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    favoritePlaylist,
                    emptyText = Res.string.no_favorite_playlists,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getPlaylistFavorite()
                }
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                val downloadedPlaylist by viewModel.downloadedPlaylist.collectAsStateWithLifecycle()
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    downloadedPlaylist,
                    emptyText = Res.string.no_playlists_downloaded,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getDownloadedPlaylist()
                }
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                val favoritePodcasts by viewModel.favoritePodcasts.collectAsStateWithLifecycle()
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    favoritePodcasts,
                    emptyText = Res.string.no_favorite_podcasts,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getFavoritePodcasts()
                }
            }

            LibraryChipType.CHART -> {
                val chartPlaylists by viewModel.chartPlaylists.collectAsStateWithLifecycle()
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    chartPlaylists,
                    emptyText = Res.string.no_charts_found,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getChartPlaylists()
                }
            }

            LibraryChipType.WRAPPED -> {
                val monthlyRecaps by viewModel.monthlyRecaps.collectAsStateWithLifecycle()
                LibraryWrappedTab(
                    navController = navController,
                    contentPadding = innerPadding.copy(top = topAppBarHeight),
                    recaps = monthlyRecaps,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getMonthlyRecaps()
                }
            }
        }
    }
    }
    }
    sharingTaste?.let { profile ->
        ShareTasteSheet(profile = profile, onDismiss = { sharingTaste = null })
    }
    if (showAddSheet) {
        CreateLocalPlaylistSheet(
            onDismiss = { showAddSheet = false },
            onCreate = viewModel::createPlaylist,
        )
    }
    Column(
        Modifier
            .background(Color.Transparent)
            .semantics { traversalIndex = -1f }
            .hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle()).onGloballyPositioned { coordinates ->
                topAppBarHeight = with(density) { coordinates.size.height.toDp() }
            },
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(Res.string.library),
                    style = typo().titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
            },
            colors =
                TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            navigationIcon = {
                AnimatedVisibility(
                    !accountThumbnail.isNullOrEmpty(),
                    modifier = Modifier.padding(horizontal = 12.dp),
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    val context = LocalPlatformContext.current
                    val avatarPx = with(density) { 26.dp.roundToPx().coerceAtLeast(1) }
                    val avatarRequest =
                        remember(accountThumbnail, avatarPx, context) {
                            ImageRequest
                                .Builder(context)
                                .data(accountThumbnail)
                                .size(avatarPx, avatarPx)
                                .crossfade(150)
                                .build()
                        }
                    AsyncImage(
                        model = avatarRequest,
                        placeholder = rememberVectorPainter(SimpIcons.PeopleAlt),
                        error = rememberVectorPainter(SimpIcons.PeopleAlt),
                        contentDescription = null,
                        modifier =
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape),
                    )
                }
            },
            // The Library bar had no actions slot at all — added for the Listen Together entry,
            // which the design canvas puts on Home AND Library.
            actions = {
                ListenTogetherIconButton { navController.navigate(ListenTogetherDestination) }
            },
        )
        AnimatedVisibility(visible = selectionState.isActive) {
            SongSelectionTopAppBar(
                state = selectionState,
                // Stacked BELOW the Library TopAppBar in the same Column, which already consumed
                // the status-bar inset — leaving the default here reserved it twice and opened a
                // status-bar-sized band of dead blur between the two bars. Same fix as Search;
                // the overlay-style call sites (Album, Artist, Recently…) keep the default because
                // they COVER their normal bar instead of standing under it.
                windowInsets = WindowInsets(0),
                onSelectAll = {
                    selectionState.toggleSelectAll(
                        (viewModel.recentlyAdded.value.data ?: emptyList())
                            .filterIsInstance<SongEntity>()
                            .map { it.videoId },
                    )
                },
                onOpenActions = { showSelectionSheet = true },
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
            )
        }
        Row(
            modifier =
                Modifier
                    .horizontalScroll(chipRowState)
                    .padding(horizontal = 15.dp)
                    .padding(bottom = 8.dp)
                    .background(Color.Transparent),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LibraryChipType.entries.forEach { type ->
                // Mix for you left this row for a tab of its own.
                if (type == LibraryChipType.YOUTUBE_MIX_FOR_YOU) {
                    return@forEach
                }
                if (type == LibraryChipType.YOUTUBE_MUSIC_PLAYLIST && !loggedIn) {
                    return@forEach
                }
                // Nothing to recap without the plays — gated exactly as the YouTube chip above
                // is gated on being logged in.
                if (type == LibraryChipType.WRAPPED && !localTrackingEnabled) {
                    return@forEach
                }
                Chip(
                    isAnimated = false,
                    isSelected = type == currentFilter && !(type == LibraryChipType.LOCAL_PLAYLIST && showOnlyBlends),
                    text =
                        when (type) {
                            LibraryChipType.YOUR_LIBRARY -> stringResource(Res.string.your_library)
                            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> stringResource(Res.string.your_youtube_playlists)
                            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> stringResource(Res.string.mix_for_you)
                            LibraryChipType.LOCAL_PLAYLIST -> stringResource(Res.string.your_playlists)
                            LibraryChipType.FAVORITE_PLAYLIST -> stringResource(Res.string.favorite_playlists)
                            LibraryChipType.DOWNLOADED_PLAYLIST -> stringResource(Res.string.downloaded_playlists)
                            LibraryChipType.FAVORITE_PODCAST -> stringResource(Res.string.favorite_podcasts)
                            LibraryChipType.CHART -> stringResource(Res.string.simpmusic_charts)
                            LibraryChipType.WRAPPED -> stringResource(Res.string.wrapped)
                        },
                    backdrop = chipBackdrop,
                ) {
                    viewModel.setCurrentScreen(type)
                    showOnlyBlends = false
                }
            }
            val blendRegistry =
                remember {
                    org.koin.mp.KoinPlatform.getKoin().getOrNull<com.streamify.brain.adapter.BlendPlaylistRegistry>()
                }
            val blendLocalIds by (blendRegistry?.blendLocalIds ?: kotlinx.coroutines.flow.flowOf(emptySet()))
                .collectAsStateWithLifecycle(emptySet())
            val blendSyncUuids by (blendRegistry?.blendSyncUuids ?: kotlinx.coroutines.flow.flowOf(emptySet()))
                .collectAsStateWithLifecycle(emptySet())
            if (blendLocalIds.isNotEmpty() || blendSyncUuids.isNotEmpty()) {
                Chip(
                    isAnimated = false,
                    isSelected = currentFilter == LibraryChipType.LOCAL_PLAYLIST && showOnlyBlends,
                    text = "Blends",
                    backdrop = chipBackdrop,
                ) {
                    showOnlyBlends = true
                    viewModel.setCurrentScreen(LibraryChipType.LOCAL_PLAYLIST)
                }
            }
        }
        if (showSelectionSheet) {
            LibrarySelectionSheetHost(
                selectionState = selectionState,
                selectionViewModel = selectionViewModel,
                onDismiss = { showSelectionSheet = false },
                onAddToPlaylist = { showSelectionAddToPlaylist = true },
            )
        }
        if (showSelectionAddToPlaylist) {
            LibrarySelectionAddToPlaylistHost(
                selectionState = selectionState,
                selectionViewModel = selectionViewModel,
                onDismiss = { showSelectionAddToPlaylist = false },
            )
        }
    }
}

@Composable
private fun LibrarySelectionSheetHost(
    selectionState: com.maxrave.simpmusic.ui.component.selection.SongSelectionState,
    selectionViewModel: SongSelectionViewModel,
    onDismiss: () -> Unit,
    onAddToPlaylist: () -> Unit,
) {
    val selectedIds = selectionState.selected.toList()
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
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibrarySelectionAddToPlaylistHost(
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YourLibraryTabContent(
    innerPadding: PaddingValues,
    topAppBarHeight: androidx.compose.ui.unit.Dp,
    localTrackingEnabled: Boolean,
    viewModel: LibraryViewModel,
    sharedViewModel: SharedViewModel,
    tasteViewModel: TasteViewModel,
    navController: NavController,
    selectionState: com.maxrave.simpmusic.ui.component.selection.SongSelectionState,
    onScrolling: (onTop: Boolean) -> Unit,
    onShowAddSheet: () -> Unit,
    onShareTaste: (TasteProfile) -> Unit,
) {
    val nowPlaying by viewModel.nowPlayingVideoId.collectAsStateWithLifecycle()
    val collabViewModel: com.maxrave.simpmusic.viewModel.PlaylistCollaborationViewModel = koinViewModel()
    val collabUiState by collabViewModel.uiState.collectAsStateWithLifecycle()
    var showPendingInvitesSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (collabViewModel.isCollabAvailable()) {
            collabViewModel.loadPendingInvites()
        }
    }
    val listCanvasSong by viewModel.listCanvasSong.collectAsStateWithLifecycle()
    val yourLocalPlaylist by viewModel.yourLocalPlaylist.collectAsStateWithLifecycle()
    val recentlyAdded by viewModel.recentlyAdded.collectAsStateWithLifecycle()
    val libraryOverview by viewModel.libraryOverview.collectAsStateWithLifecycle()
    val cachedPreview by viewModel.cachedPreview.collectAsStateWithLifecycle()
    val vaultEntryEnabled by VaultUiFeatureFlags.vaultUiEntryEnabled.collectAsStateWithLifecycle()
    val koin = org.koin.compose.getKoin()
    val vaultApi = remember(koin) { koin.getOrNull<VaultApi>() }
    val vaultUnlockState by (
        vaultApi?.observeUnlockState() ?: kotlinx.coroutines.flow.flowOf(VaultUnlockState.UNSUPPORTED)
    ).collectAsStateWithLifecycle(
        initialValue = vaultApi?.observeUnlockState()?.value ?: if (vaultApi?.capabilities()?.supported == true) VaultUnlockState.LOCKED else VaultUnlockState.UNSUPPORTED,
    )

    LaunchedEffect(nowPlaying) {
        Logger.w("LibraryScreen", "Check nowPlaying: $nowPlaying")
        viewModel.getRecentlyAdded()
    }

    var recentSheetSong by remember { mutableStateOf<SongEntity?>(null) }
    recentSheetSong?.let { song ->
        NowPlayingBottomSheet(
            onDismiss = { recentSheetSong = null },
            navController = navController,
            song = song,
            onLibraryDelete = {
                viewModel.deleteSong(song.videoId)
            },
        )
    }

    com.streamify.sdui.ui.SduiHostedScreen(
        screenId = com.streamify.sdui.SduiRuntimeConfig.LIBRARY_SCREEN_ID,
        navController = navController,
        modifier = Modifier.fillMaxSize(),
    ) {
        val state = rememberLazyListState()
        BindSovereignScrollPacing(state)
        val isScrollingUp = state.isScrollingUp()
        LaunchedEffect(state) {
            snapshotFlow { state.firstVisibleItemIndex }
                .collect {
                    if (it <= 1) {
                        onScrolling.invoke(true)
                    } else {
                        onScrolling.invoke(isScrollingUp.value)
                    }
                }
        }
        val recentlyItems =
            remember(recentlyAdded.data) {
                recentlyAdded.data?.filterIsInstance<RecentlyType>() ?: emptyList()
            }
        val renderList: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { sideInset ->
            val layoutDirection = LocalLayoutDirection.current
            val innerStart = innerPadding.calculateStartPadding(layoutDirection)
            val innerEnd = innerPadding.calculateEndPadding(layoutDirection)
            LazyColumn(
                contentPadding =
                    innerPadding.copy(
                        start = innerStart + sideInset,
                        top = topAppBarHeight,
                        end = innerEnd + sideInset,
                    ),
                state = state,
            ) {
                if (collabViewModel.isCollabAvailable() && collabUiState.pendingInvites.isNotEmpty()) {
                    item(key = "pending_collab_invites_banner", contentType = "pending_collab_invites_banner") {
                        com.maxrave.simpmusic.ui.component.PendingInvitesBanner(
                            invites = collabUiState.pendingInvites,
                            inFlightActions = collabUiState.inFlightActions,
                            onAccept = { inviteId ->
                                collabUiState.pendingInvites.firstOrNull { it.inviteId == inviteId }?.let { invite ->
                                    collabViewModel.acceptPendingInvite(invite)
                                }
                            },
                            onDecline = { inviteId -> collabViewModel.declineTargetedInvite(inviteId) },
                            onReviewAll = {
                                collabViewModel.loadPendingInvites()
                                showPendingInvitesSheet = true
                            },
                        )
                    }
                }

                item(key = "library_tiling_box", contentType = "library_tiling_box") {
                    Box(modifier = Modifier.staggeredEnter(index = 0)) {
                        LibraryTilingBox(navController, libraryOverview, cachedPreview)
                    }
                }

                if (vaultEntryEnabled && vaultApi?.capabilities()?.supported == true) {
                    item(key = "vault_entry_card", contentType = "vault_entry_card") {
                        VaultLibraryEntryCard(
                            unlockState = vaultUnlockState,
                            onClick = { navigateToVaultEntry(navController, vaultUnlockState) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                // Playlists carousel section on the main Library page
                val localPlaylistsList = yourLocalPlaylist.data
                if (!localPlaylistsList.isNullOrEmpty() || yourLocalPlaylist is LocalResource.Success) {
                    item(key = "playlists_section", contentType = "playlists_section") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                                .staggeredEnter(index = 1),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(Res.string.your_playlists),
                                    style = typo().titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f).semantics { heading() },
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SectionHeaderButton(
                                        text = "+",
                                        contentDescription = stringResource(Res.string.create_playlist),
                                        onClick = onShowAddSheet,
                                    )
                                    if (!localPlaylistsList.isNullOrEmpty()) {
                                        SectionHeaderButton(
                                            text = stringResource(Res.string.more),
                                            onClick = { viewModel.setCurrentScreen(LibraryChipType.LOCAL_PLAYLIST) },
                                        )
                                    }
                                }
                            }

                            if (!localPlaylistsList.isNullOrEmpty()) {
                                val localPlaylistsRowState = rememberLazyListState()
                                BindSovereignScrollPacing(localPlaylistsRowState)
                                LazyRow(
                                    state = localPlaylistsRowState,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    items(localPlaylistsList, key = { it.id }) { playlist ->
                                        Box(
                                            modifier = Modifier.animateItem(
                                                fadeInSpec = tween(durationMillis = 180, delayMillis = 40),
                                                fadeOutSpec = tween(durationMillis = 100),
                                                placementSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                                            ),
                                        ) {
                                            HomeItemContentPlaylist(
                                                onClick = {
                                                    navController.navigate(LocalPlaylistDestination(playlist.id))
                                                },
                                                data = playlist,
                                                thumbSize = 135.dp,
                                            )
                                        }
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f))
                                        .clickable(onClick = onShowAddSheet)
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        androidx.compose.material3.Icon(
                                            imageVector = SimpIcons.Add,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = stringResource(Res.string.no_playlists_added) + " — tap to create or import",
                                            style = typo().bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // The reading is drawn from playback_event, so the card follows the same
                // setting the Wrapped chip and the Analytics tab do.
                if (localTrackingEnabled) {
                    item(key = "taste", contentType = "taste") {
                        val tasteState by tasteViewModel.uiState.collectAsStateWithLifecycle()
                        if (tasteState != TasteUiState.Hidden) {
                            TasteCard(
                                state = tasteState,
                                onGenerate = tasteViewModel::generate,
                                onOpenSettings = { navController.navigate(SettingsDestination) },
                                onShare = onShareTaste,
                                modifier = Modifier
                                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
                                    .staggeredEnter(index = 2),
                            )
                        }
                    }
                }

                if (!listCanvasSong.data.isNullOrEmpty()) {
                    item(key = "canvas_songs", contentType = "canvas_songs") {
                        Box(modifier = Modifier.staggeredEnter(index = 3)) {
                            LibraryItem(
                                state =
                                    LibraryItemState(
                                        type = LibraryItemType.CanvasSong,
                                        data = listCanvasSong.data ?: emptyList(),
                                        isLoading = listCanvasSong is LocalResource.Loading,
                                    ),
                                navController = navController,
                            )
                        }
                    }
                }

                recentlyAddedSection(
                    recentlyItems = recentlyItems,
                    isLoading = recentlyAdded is LocalResource.Loading,
                    playingVideoId = nowPlaying,
                    viewModel = viewModel,
                    sharedViewModel = sharedViewModel,
                    navController = navController,
                    selectionState = selectionState,
                    onMoreSongClick = { recentSheetSong = it },
                )

                item(key = "end_of_page", contentType = "end_of_page") {
                    EndOfPage()
                }
            }
            VerticalScrollBar(
                scrollState = state,
                modifier = Modifier.padding(top = topAppBarHeight, bottom = DesktopMiniPlayerClearance),
            )
        }
        // Desktop windows run wide; this tab keeps to the floating capsule player's width
        // so its cards line up with the capsule instead of stretching edge to edge.
        if (getPlatform() == Platform.Desktop) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val layoutDirection = LocalLayoutDirection.current
                val innerStart = innerPadding.calculateStartPadding(layoutDirection)
                val innerEnd = innerPadding.calculateEndPadding(layoutDirection)
                val sideInset = ((maxWidth - innerStart - innerEnd - YOUR_LIBRARY_MAX_WIDTH) / 2).coerceAtLeast(0.dp)
                renderList(sideInset)
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                renderList(0.dp)
            }
        }
    }
    if (showPendingInvitesSheet) {
        com.maxrave.simpmusic.ui.component.PendingInvitesModalSheet(
            invites = collabUiState.pendingInvites,
            inFlightActions = collabUiState.inFlightActions,
            onAccept = { inviteId ->
                val invite = collabUiState.pendingInvites.firstOrNull { it.inviteId == inviteId }
                if (invite != null) {
                    collabViewModel.acceptPendingInvite(invite) { _, _, _, _ ->
                        if (collabUiState.pendingInvites.size <= 1) {
                            showPendingInvitesSheet = false
                        }
                    }
                }
            },
            onDecline = { inviteId -> collabViewModel.declineTargetedInvite(inviteId) },
            onDismiss = { showPendingInvitesSheet = false },
        )
    }
}

/**
 * How wide the Your Library tab may get on Desktop: the floating capsule player's own width plus
 * the 10dp gutter every row of this list already carries, so the cards' edges land on the
 * capsule's. The capsule has no width constant of its own — `MiniPlayer`'s Desktop row sums to
 * 16 + 200 (controls) + 29 (divider) + 300 (track) + 29 (divider) + 232 (heart cell 40 + four
 * 48dp icon buttons) + 16 = 822dp — so this must follow if that row changes.
 */
private val YOUR_LIBRARY_MAX_WIDTH = 842.dp
