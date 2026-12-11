package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.kmpalette.rememberPaletteState
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.data.discography.DiscographySort
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.rememberPaletteColor
import com.maxrave.simpmusic.extension.sovereignBarBlurStyle
import com.maxrave.simpmusic.ui.component.CenterLoadingBox
import com.maxrave.simpmusic.ui.component.CollectionHeroHeader
import com.maxrave.simpmusic.ui.component.CollectionHeroState
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.SearchBarEnter
import com.maxrave.simpmusic.ui.component.SearchBarExit
import com.maxrave.simpmusic.ui.component.SongFullWidthItems
import com.maxrave.simpmusic.ui.component.seededBackgroundColor
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.ArtworkPaletteCache
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.utils.normalizeArtworkUrl
import com.maxrave.simpmusic.viewModel.ArtistAllSongsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.streamify.navigation.LocalNavigationSeedStore
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.all_songs
import simpmusic.composeapp.generated.resources.search

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistAllSongsScreen(
    channelId: String,
    artistName: String,
    navController: NavController,
    viewModel: ArtistAllSongsViewModel = koinViewModel(),
    sharedViewModel: SharedViewModel = koinInject(),
) {
    LaunchedEffect(channelId) {
        viewModel.load(channelId = channelId, artistName = artistName)
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playingTrack by sharedViewModel.nowPlayingState.collectAsStateWithLifecycle()
    val isDark = LocalIsDarkTheme.current
    val screenInfo = getScreenSizeInfo()
    val isPortrait = screenInfo.wDP < 840
    val listState = rememberLazyListState()
    val hazeState = rememberHazeState()

    val resolvedArtUrl = normalizeArtworkUrl(uiState.artworkUrl) ?: uiState.artworkUrl
    val paletteState = rememberPaletteState()
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(bitmap, resolvedArtUrl) {
        val bmp = bitmap ?: return@LaunchedEffect
        paletteState.generate(bmp)
        resolvedArtUrl?.let { ArtworkPaletteCache.shared.getOrExtract(it, bmp) }
        if (resolvedArtUrl != null) {
            // Release the full-res pin (#591); both extractions above hold their own refs.
            bitmap = null
        }
    }

    val seededFallbackBg = MaterialTheme.colorScheme.surface
    val mutedPaletteBg = rememberPaletteColor(paletteState.palette, isDark = isDark, fallback = seededFallbackBg)
    val allSongsLabel = stringResource(Res.string.all_songs)

    var sheetTrack by remember { mutableStateOf<SongEntity?>(null) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showBulkDownloadConfirm by remember { mutableStateOf(false) }

    val showStickyTopBar by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 280
        }
    }

    sheetTrack?.let { song ->
        NowPlayingBottomSheet(
            onDismiss = { sheetTrack = null },
            navController = navController,
            song = song,
        )
    }

    if (showBulkDownloadConfirm) {
        AlertDialog(
            onDismissRequest = { showBulkDownloadConfirm = false },
            title = { Text("Download all songs?") },
            text = {
                Text(
                    "Queue ${uiState.tracks.size} songs for offline download?" +
                        if (uiState.isIndexing) " (More tracks are still being indexed.)" else "",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBulkDownloadConfirm = false
                        viewModel.downloadAllTracks()
                    },
                ) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBulkDownloadConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val playTracks: (List<Track>, Int) -> Unit = { queue, startIndex ->
        val first = queue.getOrNull(startIndex)
        if (first != null) {
            sharedViewModel.setQueueData(
                QueueData.Data(
                    listTracks = ArrayList(queue),
                    firstPlayedTrack = first,
                    playlistId = "RDAMVM${first.videoId}",
                    playlistName = "${uiState.artistName} — $allSongsLabel",
                    playlistType = PlaylistType.RADIO,
                    continuation = null,
                ),
            )
            sharedViewModel.loadMediaItem(
                first,
                type = Config.PLAYLIST_CLICK,
                index = startIndex,
            )
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(mutedPaletteBg),
    ) {
        when {
            uiState.isLoading && uiState.tracks.isEmpty() -> {
                CenterLoadingBox(Modifier.fillMaxSize())
            }
            uiState.error != null && uiState.tracks.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = uiState.error.orEmpty(),
                            style = typo().bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { viewModel.refreshDiscography() }) {
                            Text("Retry")
                        }
                    }
                }
            }
            else -> {
                val trackCountLabel = "${uiState.tracks.size} songs"
                val metaText =
                    listOfNotNull(
                        stringResource(Res.string.all_songs),
                        uiState.yearRangeLabel,
                        trackCountLabel,
                    ).joinToString(" • ")

                val dlState =
                    if (uiState.isDownloadingAll) {
                        DownloadState.STATE_DOWNLOADING
                    } else {
                        DownloadState.STATE_NOT_DOWNLOADED
                    }

                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .hazeSource(hazeState),
                    contentPadding = PaddingValues(bottom = DesktopMiniPlayerClearance + 120.dp),
                ) {
                    item(key = "hero_header") {
                        CollectionHeroHeader(
                            state =
                                CollectionHeroState(
                                    title = uiState.artistName.ifBlank { stringResource(Res.string.all_songs) },
                                    subtitle = null,
                                    metaText = metaText,
                                    artworkUrl = resolvedArtUrl,
                                    artworkCacheKey = null,
                                    heroKey = null,
                                    mutedPaletteBg = mutedPaletteBg,
                                    isDark = isDark,
                                    isPortrait = isPortrait,
                                    screenHeightDp = screenInfo.hDP,
                                    isFavorite = uiState.isFollowed,
                                    showFavorite = true,
                                    showShuffle = true,
                                    showDownload = true,
                                    downloadState = dlState,
                                    isThisPlaying = false,
                                    indexingProgress = if (uiState.isIndexing) uiState.indexingProgress else null,
                                ),
                            onBack = { navController.navigateUp() },
                            onFavoriteToggle = { viewModel.toggleFollowed() },
                            onSearchToggle = { viewModel.toggleSearchExpanded() },
                            onMoreClick = { showMoreMenu = true },
                            onPlayClick = { playTracks(uiState.tracks, 0) },
                            onShuffleClick = { playTracks(uiState.tracks.shuffled(), 0) },
                            onDownloadClick = {
                                if (uiState.tracks.size > 30 || uiState.isIndexing) {
                                    showBulkDownloadConfirm = true
                                } else {
                                    viewModel.downloadAllTracks()
                                }
                            },
                            onImageBitmapReady = { bitmap = it },
                            trailingPillExtra = {
                                ArtistMoreMenu(
                                    expanded = showMoreMenu,
                                    onDismiss = { showMoreMenu = false },
                                    currentSort = uiState.sortOption,
                                    includeCompilations = uiState.includeCompilations,
                                    onSelectSort = { sort ->
                                        viewModel.setSortOption(sort)
                                        showMoreMenu = false
                                    },
                                    onToggleCompilations = {
                                        viewModel.toggleIncludeCompilations()
                                        showMoreMenu = false
                                    },
                                    onRefresh = {
                                        viewModel.refreshDiscography()
                                        showMoreMenu = false
                                    },
                                )
                            },
                        )
                    }

                    item(key = "inline_search") {
                        AnimatedVisibility(
                            visible = uiState.isSearchExpanded,
                            enter = SearchBarEnter,
                            exit = SearchBarExit,
                        ) {
                            OutlinedTextField(
                                value = uiState.searchQuery,
                                onValueChange = { viewModel.setSearchQuery(it) },
                                placeholder = { Text(stringResource(Res.string.search)) },
                                singleLine = true,
                                leadingIcon = {
                                    Icon(imageVector = SimpIcons.Search, contentDescription = null)
                                },
                                trailingIcon = {
                                    if (uiState.searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                            Icon(imageVector = SimpIcons.Close, contentDescription = null)
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(24.dp),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    }

                    itemsIndexed(
                        items = uiState.tracks,
                        key = { _, track -> track.videoId },
                    ) { index, track ->
                        SongFullWidthItems(
                            track = track,
                            isPlaying =
                                track.videoId == playingTrack?.songEntity?.videoId ||
                                    track.videoId == playingTrack?.track?.videoId,
                            modifier = Modifier.fillMaxWidth(),
                            onMoreClickListener = {
                                sheetTrack = track.toSongEntity()
                            },
                            onClickListener = {
                                playTracks(uiState.tracks, index)
                            },
                        )
                    }

                    if (uiState.remainingPausedCount > 0) {
                        item(key = "load_remaining_footer") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp, horizontal = 24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                OutlinedButton(onClick = { viewModel.loadRemainingReleases() }) {
                                    Text("Load remaining ${uiState.remainingPausedCount} older releases")
                                }
                            }
                        }
                    }

                    item(key = "end_of_page") {
                        EndOfPage()
                    }
                }

                VerticalScrollBar(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    scrollState = listState,
                )
            }
        }

        if (showStickyTopBar) {
            TopAppBar(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .hazeBlur(HazeInput.Sources(hazeState), sovereignBarBlurStyle(mutedPaletteBg, 0.55f))
                        .windowInsetsPadding(WindowInsets.statusBars),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = {
                    Text(
                        text = uiState.artistName.ifBlank { stringResource(Res.string.all_songs) },
                        style = typo().titleMedium,
                        color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(
                            imageVector = SimpIcons.ArrowBackIosNew,
                            contentDescription = null,
                            tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.toggleSearchExpanded() }) {
                        Icon(
                            imageVector = SimpIcons.Search,
                            contentDescription = null,
                            tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(
                                imageVector = SimpIcons.MoreVert,
                                contentDescription = "More",
                                tint = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun ArtistMoreMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    currentSort: DiscographySort,
    includeCompilations: Boolean,
    onSelectSort: (DiscographySort) -> Unit,
    onToggleCompilations: () -> Unit,
    onRefresh: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        DiscographySort.entries.forEach { sort ->
            val label =
                when (sort) {
                    DiscographySort.POPULAR -> "Sort: Popular"
                    DiscographySort.NEWEST -> "Sort: Newest"
                    DiscographySort.OLDEST -> "Sort: Oldest (Debut → Latest)"
                    DiscographySort.TITLE -> "Sort: Title (A–Z)"
                }
            DropdownMenuItem(
                text = { Text(if (sort == currentSort) "✓ $label" else label) },
                onClick = { onSelectSort(sort) },
            )
        }
        DropdownMenuItem(
            text = { Text(if (includeCompilations) "✓ Include Compilations" else "Include Compilations") },
            onClick = onToggleCompilations,
        )
        DropdownMenuItem(
            text = { Text("Refresh Discography") },
            onClick = onRefresh,
        )
    }
}