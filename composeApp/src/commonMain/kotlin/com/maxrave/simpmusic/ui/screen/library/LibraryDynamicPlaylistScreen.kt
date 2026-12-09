package com.maxrave.simpmusic.ui.screen.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.utils.LocalResource
import com.maxrave.domain.utils.toArrayListTrack
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.extension.getStringBlocking
import com.maxrave.simpmusic.extension.ultraThinBarStyle
import com.maxrave.simpmusic.ui.component.SearchBarExit
import com.maxrave.simpmusic.ui.component.SearchBarEnter
import com.maxrave.simpmusic.ui.component.AddToPlaylistModalBottomSheet
import com.maxrave.simpmusic.ui.component.ArtistFullWidthItems
import com.maxrave.simpmusic.ui.component.Chip
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.PlaylistFullWidthItems
import com.maxrave.simpmusic.ui.component.RippleIconButton
import com.maxrave.simpmusic.ui.component.SongFullWidthItems
import com.maxrave.simpmusic.ui.component.selection.SelectedSongsBottomSheet
import com.maxrave.simpmusic.ui.component.selection.SongSelectionAction
import com.maxrave.simpmusic.ui.component.selection.SongSelectionTopAppBar
import com.maxrave.simpmusic.ui.component.selection.rememberSongSelectionState
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.PlayCircle
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.screen.home.analytics.monthFullName
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.maxrave.simpmusic.ui.screen.home.analytics.formatNumericSpan
import com.maxrave.simpmusic.ui.screen.home.analytics.labelRes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.album_length
import simpmusic.composeapp.generated.resources.albums
import simpmusic.composeapp.generated.resources.artists
import simpmusic.composeapp.generated.resources.cached
import simpmusic.composeapp.generated.resources.downloaded
import simpmusic.composeapp.generated.resources.favorite
import simpmusic.composeapp.generated.resources.followed
import simpmusic.composeapp.generated.resources.liked_songs
import simpmusic.composeapp.generated.resources.liked_songs_count
import simpmusic.composeapp.generated.resources.lower_plays
import simpmusic.composeapp.generated.resources.most_played
import simpmusic.composeapp.generated.resources.no_album
import simpmusic.composeapp.generated.resources.remove_download
import simpmusic.composeapp.generated.resources.search
import simpmusic.composeapp.generated.resources.seconds
import simpmusic.composeapp.generated.resources.songs
import simpmusic.composeapp.generated.resources.wrapped
import simpmusic.composeapp.generated.resources.wrapped_recap_month
import simpmusic.composeapp.generated.resources.wrapped_recap_month_year
import simpmusic.composeapp.generated.resources.wrapped_recap_subtitle
import simpmusic.composeapp.generated.resources.your_top_albums
import simpmusic.composeapp.generated.resources.your_top_artists
import simpmusic.composeapp.generated.resources.your_top_tracks

enum class FavoriteTab {
    Songs,
    Albums,
}

@Composable
@ExperimentalMaterial3Api
fun LibraryDynamicPlaylistScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    type: String,
    viewModel: LibraryDynamicPlaylistViewModel = koinViewModel(),
    analyticsViewModel: AnalyticsViewModel = koinViewModel(),
    sharedViewModel: SharedViewModel = koinInject(),
) {
    val parsedType = remember(type) { LibraryDynamicPlaylistType.toType(type) }

    val nowPlayingVideoId by viewModel.nowPlayingVideoId.collectAsStateWithLifecycle()

    var chosenSong: SongEntity? by remember { mutableStateOf(null) }
    var showBottomSheet by rememberSaveable { mutableStateOf(false) }
    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var debouncedQuery by rememberSaveable { mutableStateOf("") }

    val selectionState = rememberSongSelectionState()
    val selectionViewModel: SongSelectionViewModel = koinViewModel()
    var showSelectionSheet by rememberSaveable { mutableStateOf(false) }
    var showSelectionAddToPlaylist by rememberSaveable { mutableStateOf(false) }

    var selectedFavoriteTab by rememberSaveable { mutableStateOf(FavoriteTab.Songs) }
    val artistLikedName =
        if (parsedType is LibraryDynamicPlaylistType.ArtistLiked) {
            viewModel.artistLikedName.collectAsStateWithLifecycle().value
        } else {
            null
        }
    val hazeState =
        rememberHazeState()

    // The other lists are observed from the database and are already loaded by the time this
    // screen opens; a recap is one month's ranking, so it can only be fetched once the route says
    // which month. Keyed on the route argument rather than the parsed type so re-entering the same
    // month does not re-query.
    LaunchedEffect(type) {
        if (parsedType is LibraryDynamicPlaylistType.MonthlyRecap) {
            viewModel.getMonthlyRecapSong(parsedType)
        }
        if (parsedType is LibraryDynamicPlaylistType.ArtistLiked) {
            viewModel.getArtistLikedSong(parsedType)
        }
        // Read afresh on every visit: the player cache is not a table anything can observe.
        if (parsedType == LibraryDynamicPlaylistType.Cached) {
            viewModel.getCachedSong()
        }
        // A top list opened from an older period. This screen gets its own analytics view model,
        // which starts on the latest period, so without this every older period opened as the
        // newest one.
        parsedType.topListRange()?.let { (start, end) -> analyticsViewModel.showRange(start, end) }
    }

    LaunchedEffect(query, showSearchBar) {
        if (!showSearchBar || query.isEmpty()) {
            debouncedQuery = ""
        } else {
            kotlinx.coroutines.delay(150)
            debouncedQuery = query
        }
    }

    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier =
            Modifier
                .hazeSource(hazeState)
                .semantics {
                    traversalIndex = 1f
                    liveRegion = LiveRegionMode.Polite
                },
        contentPadding = innerPadding,
    ) {
        item(key = "top_spacer") {
            Spacer(Modifier.height(64.dp))
        }
        item(key = "search_spacer") {
            AnimatedVisibility(showSearchBar) {
                Spacer(Modifier.height(55.dp))
            }
        }
        if (parsedType == LibraryDynamicPlaylistType.Favorite) {
            item(key = "favorite_tabs_spacer") {
                Spacer(Modifier.height(48.dp))
            }
        }
        val activeQuery = if (showSearchBar && debouncedQuery.isNotEmpty()) debouncedQuery else ""
        if (parsedType == LibraryDynamicPlaylistType.Followed) {
            val followed = viewModel.listFollowedArtist.collectAsStateWithLifecycle().value
            val displayFollowed =
                remember(activeQuery, followed) {
                    if (activeQuery.isEmpty()) {
                        followed
                    } else {
                        followed.filter { it.name.contains(activeQuery, ignoreCase = true) }
                    }
                }
            items(
                displayFollowed,
                key = { it.channelId },
                contentType = { "artist" },
            ) { artist ->
                ArtistFullWidthItems(
                    artist,
                    onClickListener = {
                        navController.navigate(
                            ArtistDestination(
                                channelId = artist.channelId,
                            ),
                        )
                    },
                )
            }
        } else if (parsedType is LibraryDynamicPlaylistType.TopArtists) {
            val analyticsUIState = analyticsViewModel.analyticsUIState.collectAsStateWithLifecycle().value
            when (analyticsUIState.topArtists) {
                is LocalResource.Success if (!analyticsUIState.topArtists.data.isNullOrEmpty()) -> {
                    val data = analyticsUIState.topArtists.data ?: emptyList()
                    val displayArtists =
                        remember(activeQuery, data) {
                            if (activeQuery.isEmpty()) {
                                data
                            } else {
                                data.filter { it.second.name.contains(activeQuery, ignoreCase = true) }
                            }
                        }
                    items(
                        displayArtists,
                        key = { it.second.channelId },
                        contentType = { "top_artist" },
                    ) { artist ->
                        ArtistFullWidthItems(
                            artist.second,
                            rightView = {
                                Box(Modifier.padding(horizontal = 8.dp)) {
                                    Text(
                                        text = "${artist.first.playCount} ${stringResource(Res.string.lower_plays)}",
                                        style = typo().bodySmall,
                                    )
                                }
                            },
                            onClickListener = {
                                navController.navigate(
                                    ArtistDestination(
                                        channelId = artist.second.channelId,
                                    ),
                                )
                            },
                        )
                    }
                }

                else -> {}
            }
        } else if (parsedType is LibraryDynamicPlaylistType.TopAlbums) {
            val analyticsUIState = analyticsViewModel.analyticsUIState.collectAsStateWithLifecycle().value
            when (analyticsUIState.topAlbums) {
                is LocalResource.Success if (!analyticsUIState.topAlbums.data.isNullOrEmpty()) -> {
                    val data = analyticsUIState.topAlbums.data ?: emptyList()
                    val displayAlbums =
                        remember(activeQuery, data) {
                            if (activeQuery.isEmpty()) {
                                data
                            } else {
                                data.filter { matchesQuery(it.second.title, it.second.artistName, activeQuery) }
                            }
                        }
                    items(
                        displayAlbums,
                        key = { it.second.browseId },
                        contentType = { "top_album" },
                    ) { album ->
                        PlaylistFullWidthItems(
                            album.second,
                            rightView = {
                                Box(Modifier.padding(horizontal = 8.dp)) {
                                    Text(
                                        text = "${album.first.playCount} ${stringResource(Res.string.lower_plays)}",
                                        style = typo().bodySmall,
                                    )
                                }
                            },
                            onClickListener = {
                                navController.navigate(
                                    AlbumDestination(
                                        browseId = album.second.browseId,
                                    ),
                                )
                            },
                        )
                    }
                }

                else -> {}
            }
        } else if (parsedType is LibraryDynamicPlaylistType.TopTracks) {
            val analyticsUIState = analyticsViewModel.analyticsUIState.collectAsStateWithLifecycle().value
            when (analyticsUIState.topTracks) {
                is LocalResource.Success if (!analyticsUIState.topTracks.data.isNullOrEmpty()) -> {
                    val data = analyticsUIState.topTracks.data ?: emptyList()
                    val displayTracks =
                        remember(activeQuery, data) {
                            if (activeQuery.isEmpty()) {
                                data
                            } else {
                                data.filter { it.second.matches(activeQuery) }
                            }
                        }
                    items(
                        displayTracks,
                        key = { it.second.videoId },
                        contentType = { "top_track" },
                    ) { song ->
                        SongFullWidthItems(
                            songEntity = song.second,
                            isPlaying = song.second.videoId == nowPlayingVideoId,
                            modifier = Modifier.fillMaxWidth(),
                            onMoreClickListener = {
                                chosenSong = song.second
                                showBottomSheet = true
                            },
                            onClickListener = { videoId ->
                                val targetList = data.map { it.second }
                                val playTrack = song.second
                                with(sharedViewModel) {
                                    setQueueData(
                                        QueueData.Data(
                                            listTracks = targetList.toArrayListTrack(),
                                            firstPlayedTrack = playTrack.toTrack(),
                                            playlistId = null,
                                            playlistName = getStringBlocking(Res.string.your_top_tracks),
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
                            },
                            onAddToQueue = {
                                sharedViewModel.addListToQueue(
                                    arrayListOf(song.second.toTrack()),
                                )
                            },
                            selectionMode = selectionState.isActive,
                            isSelected = selectionState.isSelected(song.second.videoId),
                            onLongClick =
                                if (selectionState.isActive) {
                                    { selectionState.toggle(it) }
                                } else {
                                    {
                                        chosenSong = song.second
                                        showBottomSheet = true
                                    }
                                },
                            onSelectToggle = { selectionState.toggle(it) },
                            rightView = {
                                Column(
                                    modifier = Modifier.wrapContentWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "${song.first.totalListeningTime} ${stringResource(Res.string.seconds)}",
                                        style = typo().bodySmall,
                                    )
                                    Text(
                                        text = "${song.first.playCount} ${stringResource(Res.string.lower_plays)}",
                                        style = typo().bodySmall,
                                    )
                                }
                            },
                        )
                    }
                }

                else -> {}
            }
        } else {
            if (parsedType == LibraryDynamicPlaylistType.Favorite && selectedFavoriteTab == FavoriteTab.Albums) {
                val favoriteAlbums = viewModel.listFavoriteAlbums.collectAsStateWithLifecycle().value
                val displayAlbums =
                    remember(activeQuery, favoriteAlbums) {
                        if (activeQuery.isEmpty()) {
                            favoriteAlbums
                        } else {
                            favoriteAlbums.filter { album ->
                                album.title.contains(activeQuery, ignoreCase = true) ||
                                    album.artistName?.any { it.contains(activeQuery, ignoreCase = true) } == true
                            }
                        }
                    }
                if (displayAlbums.isEmpty()) {
                    item(key = "no_album") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(top = 40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(Res.string.no_album),
                                style = typo().bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                            )
                        }
                    }
                } else {
                    items(
                        displayAlbums,
                        key = { it.browseId },
                        contentType = { "album" },
                    ) { album ->
                        PlaylistFullWidthItems(
                            data = album,
                            modifier = Modifier.fillMaxWidth(),
                            onClickListener = {
                                navController.navigate(
                                    AlbumDestination(
                                        browseId = album.browseId,
                                    ),
                                )
                            },
                        )
                    }
                }
            } else {
                val activeSongs =
                    when (parsedType) {
                        LibraryDynamicPlaylistType.Downloaded ->
                            viewModel.listDownloadedSong.collectAsStateWithLifecycle().value

                        LibraryDynamicPlaylistType.Cached ->
                            viewModel.listCachedSong.collectAsStateWithLifecycle().value

                        LibraryDynamicPlaylistType.Favorite ->
                            viewModel.listFavoriteSong.collectAsStateWithLifecycle().value

                        LibraryDynamicPlaylistType.MostPlayed ->
                            viewModel.listMostPlayedSong.collectAsStateWithLifecycle().value

                        // Kept as an explicit branch rather than an `else`: the three cases above are
                        // reachable only because the `if` chain around this block has already ruled
                        // out every other object, and an `else` here would silently swallow the next
                        // case someone adds to the sealed class.
                        is LibraryDynamicPlaylistType.MonthlyRecap ->
                            viewModel.listMonthlyRecapSong.collectAsStateWithLifecycle().value

                        is LibraryDynamicPlaylistType.ArtistLiked ->
                            viewModel.listArtistLikedSong.collectAsStateWithLifecycle().value

                        else -> emptyList()
                    }
                val displaySongs =
                    remember(activeQuery, activeSongs) {
                        if (activeQuery.isEmpty()) {
                            activeSongs
                        } else {
                            activeSongs.filter { it.matches(activeQuery) }
                        }
                    }
                items(
                    displaySongs,
                    key = { it.videoId },
                    contentType = { "song" },
                ) { song ->
                    SongFullWidthItems(
                        songEntity = song,
                        isPlaying = song.videoId == nowPlayingVideoId,
                        modifier = Modifier.fillMaxWidth(),
                        onMoreClickListener = {
                            chosenSong = song
                            showBottomSheet = true
                        },
                        onClickListener = { videoId ->
                            viewModel.playSong(videoId, type = parsedType)
                        },
                        onAddToQueue = {
                            sharedViewModel.addListToQueue(
                                arrayListOf(song.toTrack()),
                            )
                        },
                        selectionMode = selectionState.isActive,
                        isSelected = selectionState.isSelected(song.videoId),
                        onLongClick =
                            if (selectionState.isActive) {
                                { selectionState.toggle(it) }
                            } else {
                                {
                                    chosenSong = song
                                    showBottomSheet = true
                                }
                            },
                        onSelectToggle = { selectionState.toggle(it) },
                    )
                }
            }
        }
        item {
            EndOfPage()
        }
    }
    VerticalScrollBar(
        scrollState = listState,
        modifier = Modifier.padding(top = innerPadding.calculateTopPadding(), bottom = DesktopMiniPlayerClearance),
    )
    if (showSelectionSheet) {
        DynamicPlaylistSelectionSheetHost(
            isDownloadedList = parsedType == LibraryDynamicPlaylistType.Downloaded,
            selectionState = selectionState,
            selectionViewModel = selectionViewModel,
            viewModel = viewModel,
            onDismiss = { showSelectionSheet = false },
            onAddToPlaylist = { showSelectionAddToPlaylist = true },
        )
    }
    if (showSelectionAddToPlaylist) {
        DynamicPlaylistAddToPlaylistHost(
            selectionState = selectionState,
            selectionViewModel = selectionViewModel,
            onDismiss = { showSelectionAddToPlaylist = false },
        )
    }
    if (showBottomSheet) {
        val song = chosenSong ?: return
        NowPlayingBottomSheet(
            onDismiss = {
                showBottomSheet = false
                chosenSong = null
            },
            navController = navController,
            song = song,
            onRemoveFromCache =
                if (parsedType == LibraryDynamicPlaylistType.Cached) {
                    { viewModel.removeFromCache(song.videoId) }
                } else {
                    null
                },
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics { traversalIndex = -1f },
    ) {
        val type = parsedType
        val isSongType =
            type != LibraryDynamicPlaylistType.Followed &&
                type !is LibraryDynamicPlaylistType.TopArtists &&
                type !is LibraryDynamicPlaylistType.TopAlbums
        // Counts always come from the unfiltered lists, so the subtitle keeps reporting the
        // library total while the user is typing in the search bar.
        val subtitle =
            when (type) {
                LibraryDynamicPlaylistType.Favorite ->
                    if (selectedFavoriteTab == FavoriteTab.Songs) {
                        stringResource(Res.string.album_length, favorite.size.toString(), "")
                    } else {
                        "${favoriteAlbums.size} ${stringResource(Res.string.albums)}"
                    }
                LibraryDynamicPlaylistType.MostPlayed ->
                    stringResource(Res.string.album_length, mostPlayed.size.toString(), "")
                LibraryDynamicPlaylistType.Downloaded ->
                    stringResource(Res.string.album_length, downloaded.size.toString(), "")
                LibraryDynamicPlaylistType.Cached ->
                    stringResource(Res.string.album_length, cached.size.toString(), "")
                LibraryDynamicPlaylistType.Followed ->
                    "${followed.size} ${stringResource(Res.string.artists)}"
                is LibraryDynamicPlaylistType.MonthlyRecap ->
                    stringResource(Res.string.wrapped_recap_subtitle)
                is LibraryDynamicPlaylistType.ArtistLiked ->
                    listOfNotNull(
                        pluralStringResource(Res.plurals.liked_songs_count, artistLiked.size, artistLiked.size),
                        artistLikedName,
                    ).joinToString(" · ")
                is LibraryDynamicPlaylistType.TopTracks,
                is LibraryDynamicPlaylistType.TopArtists,
                is LibraryDynamicPlaylistType.TopAlbums -> topListSubtitle(type)
                else -> null
            }
        Box {
            TopAppBar(
                title = {
                    Column(modifier = Modifier.semantics { heading() }) {
                        Text(
                            text = type.title(),
                            style = typo().titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = typo().bodySmall,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    Box(Modifier.padding(horizontal = 5.dp)) {
                        RippleIconButton(
                            SimpIcons.ArrowBackIosNew,
                            Modifier
                                .size(32.dp),
                            true,
                            tint = MaterialTheme.colorScheme.onBackground,
                            contentDescription = stringResource(simpmusic.composeapp.generated.resources.Res.string.back),
                        ) {
                            navController.navigateUp()
                        }
                    }
                },
                actions = {
                    if (isSongType && (type != LibraryDynamicPlaylistType.Favorite || selectedFavoriteTab == FavoriteTab.Songs)) {
                        RippleIconButton(
                            SimpIcons.PlayCircle,
                            Modifier
                                .size(48.dp),
                            fillMaxSize = true,
                            tint = MaterialTheme.colorScheme.onBackground,
                            contentDescription = stringResource(simpmusic.composeapp.generated.resources.Res.string.play),
                        ) {
                            if (type is LibraryDynamicPlaylistType.TopTracks) {
                                val data = analyticsViewModel.analyticsUIState.value.topTracks.data
                                if (!data.isNullOrEmpty()) {
                                    val first = data.first().second
                                    sharedViewModel.setQueueData(
                                        QueueData.Data(
                                            listTracks = data.map { it.second }.toArrayListTrack(),
                                            firstPlayedTrack = first.toTrack(),
                                            playlistId = null,
                                            playlistName = getStringBlocking(Res.string.your_top_tracks),
                                            playlistType = PlaylistType.RADIO,
                                            continuation = null,
                                        ),
                                    )
                                    sharedViewModel.loadMediaItem(
                                        first.toTrack(),
                                        Config.PLAYLIST_CLICK,
                                        0,
                                    )
                                }
                            } else {
                                viewModel.playAll(type)
                            }
                        }
                        RippleIconButton(
                            SimpIcons.Shuffle,
                            Modifier.size(32.dp),
                            true,
                            tint = MaterialTheme.colorScheme.onBackground,
                            contentDescription = stringResource(simpmusic.composeapp.generated.resources.Res.string.shuffle),
                        ) {
                            if (type is LibraryDynamicPlaylistType.TopTracks) {
                                val data = analyticsViewModel.analyticsUIState.value.topTracks.data
                                if (!data.isNullOrEmpty()) {
                                    val shuffled = data.shuffled()
                                    val first = shuffled.first().second
                                    sharedViewModel.setQueueData(
                                        QueueData.Data(
                                            listTracks = shuffled.map { it.second }.toArrayListTrack(),
                                            firstPlayedTrack = first.toTrack(),
                                            playlistId = null,
                                            playlistName = getStringBlocking(Res.string.your_top_tracks),
                                            playlistType = PlaylistType.RADIO,
                                            continuation = null,
                                        ),
                                    )
                                    sharedViewModel.loadMediaItem(
                                        first.toTrack(),
                                        Config.PLAYLIST_CLICK,
                                        0,
                                    )
                                }
                            } else {
                                viewModel.shuffle(type)
                            }
                        }
                    }
                    Box(Modifier.padding(horizontal = 5.dp)) {
                        RippleIconButton(
                            if (showSearchBar) SimpIcons.Close else SimpIcons.Search,
                            Modifier
                                .size(32.dp),
                            true,
                            tint = MaterialTheme.colorScheme.onBackground,
                            contentDescription =
                                stringResource(
                                    if (showSearchBar) {
                                        simpmusic.composeapp.generated.resources.Res.string.cancel
                                    } else {
                                        simpmusic.composeapp.generated.resources.Res.string.search
                                    },
                                ),
                        ) {
                            showSearchBar = !showSearchBar
                        }
                    }
                },
                modifier =
                    Modifier
                        .hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle()),
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                    ),
            )
            // Drawn last inside the same Box, with an opaque colour, so it covers the normal bar
            // instead of pushing it around — the search bar below keeps its position either way.
            if (selectionState.isActive) {
                SongSelectionTopAppBar(
                    state = selectionState,
                    onSelectAll = {
                        val activeFilterQuery = if (showSearchBar && debouncedQuery.isNotEmpty()) debouncedQuery else ""
                        val visible =
                            when (type) {
                                is LibraryDynamicPlaylistType.TopTracks -> {
                                    val data = analyticsViewModel.analyticsUIState.value.topTracks.data ?: emptyList()
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.second.matches(activeFilterQuery) })
                                        .map { it.second.videoId }
                                }

                                LibraryDynamicPlaylistType.Downloaded -> {
                                    val data = viewModel.listDownloadedSong.value
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.matches(activeFilterQuery) })
                                        .map { it.videoId }
                                }

                                LibraryDynamicPlaylistType.Cached -> {
                                    val data = viewModel.listCachedSong.value
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.matches(activeFilterQuery) })
                                        .map { it.videoId }
                                }

                                LibraryDynamicPlaylistType.Favorite -> {
                                    val data = viewModel.listFavoriteSong.value
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.matches(activeFilterQuery) })
                                        .map { it.videoId }
                                }

                                LibraryDynamicPlaylistType.MostPlayed -> {
                                    val data = viewModel.listMostPlayedSong.value
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.matches(activeFilterQuery) })
                                        .map { it.videoId }
                                }

                                is LibraryDynamicPlaylistType.ArtistLiked -> {
                                    val data = viewModel.listArtistLikedSong.value
                                    (if (activeFilterQuery.isEmpty()) data else data.filter { it.matches(activeFilterQuery) })
                                        .map { it.videoId }
                                }

                                else -> emptyList()
                            }
                        selectionState.toggleSelectAll(visible)
                    },
                    onOpenActions = { showSelectionSheet = true },
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showSearchBar,
            enter = SearchBarEnter,
            exit = SearchBarExit,
        ) {
            SearchBar(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(45.dp)
                        .padding(horizontal = 12.dp),
                inputField = {
                    CompositionLocalProvider(LocalTextStyle provides typo().bodySmall) {
                        SearchBarDefaults.InputField(
                            query = query,
                            onQueryChange = { query = it },
                            onSearch = { showSearchBar = false },
                            expanded = showSearchBar,
                            onExpandedChange = { showSearchBar = it },
                            placeholder = {
                                Text(
                                    stringResource(Res.string.search),
                                    style = typo().bodySmall,
                                )
                            },
                            leadingIcon = { Icon(SimpIcons.Search, contentDescription = null) },
                        )
                    }
                },
                expanded = false,
                onExpandedChange = {},
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) {
            }
        }
        if (type == LibraryDynamicPlaylistType.Favorite) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle())
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Chip(
                    isSelected = selectedFavoriteTab == FavoriteTab.Songs,
                    text = stringResource(Res.string.songs),
                ) {
                    selectedFavoriteTab = FavoriteTab.Songs
                }
                Chip(
                    isSelected = selectedFavoriteTab == FavoriteTab.Albums,
                    text = stringResource(Res.string.albums),
                ) {
                    selectedFavoriteTab = FavoriteTab.Albums
                }
            }
        }
    }
}

sealed class LibraryDynamicPlaylistType {
    data object Favorite : LibraryDynamicPlaylistType()

    data object Followed : LibraryDynamicPlaylistType()

    data object MostPlayed : LibraryDynamicPlaylistType()

    data object Downloaded : LibraryDynamicPlaylistType()

    /**
     * Songs the player cache holds in full and that are not downloaded. Android only: Desktop keeps
     * no song cache on disk.
     */
    data object Cached : LibraryDynamicPlaylistType()

    /**
     * The three top lists carry the period they were opened for, so the list on screen is the one
     * the user was looking at rather than whatever period this screen's own view model starts on.
     *
     * Both ends null means no period was given — the deep link and anything else that names the
     * list without a range — and the list follows the navigator's current period, as it always has.
     * [dayRange] is only the NAME the Analytics dropdown had selected, kept for the header; the
     * dates alone decide what is loaded.
     */
    data class TopTracks(
        val start: LocalDate? = null,
        val end: LocalDate? = null,
        val dayRange: AnalyticsUiState.DayRange? = null,
    ) : LibraryDynamicPlaylistType()

    data class TopArtists(
        val start: LocalDate? = null,
        val end: LocalDate? = null,
        val dayRange: AnalyticsUiState.DayRange? = null,
    ) : LibraryDynamicPlaylistType()

    data class TopAlbums(
        val start: LocalDate? = null,
        val end: LocalDate? = null,
        val dayRange: AnalyticsUiState.DayRange? = null,
    ) : LibraryDynamicPlaylistType()

    /**
     * One calendar month's top songs — the Wrapped tab's "Recap January".
     *
     * The only case carrying data, which is the whole reason [title] exists: every other entry
     * names itself with a fixed [StringResource], and a month cannot.
     *
     * [month] is 1..12, matching `kotlinx.datetime.Month.number`, so the round trip stays readable
     * in a URL and needs no enum lookup to serialise.
     */
    data class MonthlyRecap(
        val year: Int,
        val month: Int,
    ) : LibraryDynamicPlaylistType()

    /**
     * Liked songs crediting one artist — opened from the "Liked songs" row on that artist's page
     * (issue #2524).
     *
     * Carries only the channel id: the header's artist name is looked up by the view model, since a
     * name can hold any character and would have to survive the route string.
     */
    data class ArtistLiked(
        val channelId: String,
    ) : LibraryDynamicPlaylistType()

    /**
     * The fixed name, for the callers that resolve a resource without composition.
     *
     * [MonthlyRecap] has no honest answer here — its name is assembled from a month and sometimes
     * a year — so it falls back to the tab it belongs to. Nothing renders that fallback as a
     * heading: the screen prints [title], which knows the month. It exists because the `when` must
     * cover the sealed hierarchy, and because
     * [com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel] still needs *some* answer
     * on the path where it names a queue — that view model resolves the recap's real name itself.
     */
    fun name(): StringResource =
        when (this) {
            Favorite -> Res.string.favorite
            Followed -> Res.string.followed
            MostPlayed -> Res.string.most_played
            Downloaded -> Res.string.downloaded
            Cached -> Res.string.cached
            is TopAlbums -> Res.string.your_top_albums
            is TopArtists -> Res.string.your_top_artists
            is TopTracks -> Res.string.your_top_tracks
            is MonthlyRecap -> Res.string.wrapped
            is ArtistLiked -> Res.string.liked_songs
        }

    /**
     * What the header actually shows.
     *
     * A `@Composable` rather than a [StringResource] because "Recap January" is a format string
     * plus an argument, and a resource reference cannot carry the argument. The year is printed
     * only when it is not the current one — two Januaries a year apart would otherwise be the same
     * playlist as far as the reader can tell.
     */
    @Composable
    fun title(): String =
        when (this) {
            is MonthlyRecap ->
                if (year == now().date.year) {
                    stringResource(Res.string.wrapped_recap_month, monthFullName(Month(month)))
                } else {
                    stringResource(
                        Res.string.wrapped_recap_month_year,
                        monthFullName(Month(month)),
                        year.toString(),
                    )
                }

            else -> stringResource(name())
        }

    /** The span a top list was opened for, or null when it follows the navigator's own period. */
    fun topListRange(): Pair<LocalDate, LocalDate>? {
        // Named apart from the properties on purpose: inside each branch `this` is smart-cast, so a
        // local called `start` would sit one character away from the property it is reading.
        val (rangeStart, rangeEnd) =
            when (this) {
                is TopTracks -> Pair(start, end)
                is TopArtists -> Pair(start, end)
                is TopAlbums -> Pair(start, end)
                else -> return null
            }
        return if (rangeStart != null && rangeEnd != null) Pair(rangeStart, rangeEnd) else null
    }

    /** The Analytics dropdown range a top list was opened from, or null. */
    fun topListDayRange(): AnalyticsUiState.DayRange? =
        when (this) {
            is TopTracks -> dayRange
            is TopArtists -> dayRange
            is TopAlbums -> dayRange
            else -> null
        }

    // `_LAST_30_DAYS_2026-09-01_2026-10-01`, or nothing. The dates go LAST because they contain no
    // underscore while the enum name does, which is what lets the parser read them off the end.
    private fun periodSuffix(): String {
        val (start, end) = topListRange() ?: return ""
        val range = topListDayRange()?.let { "_${it.name}" }.orEmpty()
        return "${range}_${start}_$end"
    }

    // For serialization and navigation
    fun toStringParams(): String =
        when (this) {
            Favorite -> "favorite"
            Followed -> "followed"
            MostPlayed -> "most_played"
            Downloaded -> "downloaded"
            Cached -> "cached"
            is TopAlbums -> TOP_ALBUMS + periodSuffix()
            is TopArtists -> TOP_ARTISTS + periodSuffix()
            is TopTracks -> TOP_TRACKS + periodSuffix()
            // Zero-padded so the strings sort the way the months do, which makes a list of these
            // readable in a log or a deep link without parsing it back.
            is MonthlyRecap -> "${RECAP_PREFIX}${year}_${month.toString().padStart(2, '0')}"
            is ArtistLiked -> ARTIST_LIKED_PREFIX + channelId
        }

    companion object {
        private const val RECAP_PREFIX = "recap_"
        private const val ARTIST_LIKED_PREFIX = "artist_liked_"
        private const val TOP_TRACKS = "top_tracks"
        private const val TOP_ARTISTS = "top_artists"
        private const val TOP_ALBUMS = "top_albums"

        fun toType(input: String): LibraryDynamicPlaylistType =
            when (input) {
                "favorite" -> Favorite
                "followed" -> Followed
                "most_played" -> MostPlayed
                "downloaded" -> Downloaded
                "cached" -> Cached
                TOP_ALBUMS -> TopAlbums()
                TOP_ARTISTS -> TopArtists()
                TOP_TRACKS -> TopTracks()
                else ->
                    parseTopList(input)
                        ?: parseMonthlyRecap(input)
                        ?: parseArtistLiked(input)
                        ?: throw IllegalArgumentException("Unknown type: $input")
            }

        /**
         * `artist_liked_UC…` back into an [ArtistLiked], or null. The remainder is taken whole —
         * channel ids contain `_` and `-` — and only has to be non-blank: an id matching no song
         * just opens an empty list.
         */
        private fun parseArtistLiked(input: String): ArtistLiked? =
            input
                .takeIf { it.startsWith(ARTIST_LIKED_PREFIX) }
                ?.removePrefix(ARTIST_LIKED_PREFIX)
                ?.takeIf { it.isNotBlank() }
                ?.let(::ArtistLiked)

        /**
         * `top_tracks_2026-08-01_2026-08-31` back into a top list with its period, or null.
         *
         * Validated for the same reason as [parseMonthlyRecap] — this can arrive through the deep
         * link from outside the app — and a start after its end is rejected rather than handed to a
         * query that would quietly return nothing.
         */
        private fun parseTopList(input: String): LibraryDynamicPlaylistType? {
            val key = listOf(TOP_TRACKS, TOP_ARTISTS, TOP_ALBUMS).firstOrNull { input.startsWith("${it}_") } ?: return null
            // Read from the RIGHT: the two dates are last and never contain an underscore, while the
            // range name before them is an enum name that does (`LAST_30_DAYS`).
            val parts = input.removePrefix("${key}_").split("_")
            if (parts.size < 2) return null
            val start = runCatching { LocalDate.parse(parts[parts.size - 2]) }.getOrNull() ?: return null
            val end = runCatching { LocalDate.parse(parts.last()) }.getOrNull() ?: return null
            if (start > end) return null
            val rangeName = parts.dropLast(2).joinToString("_")
            val dayRange =
                if (rangeName.isEmpty()) {
                    null
                } else {
                    runCatching { AnalyticsUiState.DayRange.valueOf(rangeName) }.getOrNull() ?: return null
                }
            return when (key) {
                TOP_TRACKS -> TopTracks(start, end, dayRange)
                TOP_ARTISTS -> TopArtists(start, end, dayRange)
                else -> TopAlbums(start, end, dayRange)
            }
        }

        /**
         * `recap_2026_01` back into a [MonthlyRecap], or null for anything else.
         *
         * Validated rather than trusted: this arrives from a persisted navigation argument and,
         * through the `simpmusic://library?type=` deep link, from outside the app entirely. A month
         * of 0 or 13 would reach `Month(month)` and throw somewhere far away from here.
         */
        private fun parseMonthlyRecap(input: String): MonthlyRecap? {
            if (!input.startsWith(RECAP_PREFIX)) return null
            val parts = input.removePrefix(RECAP_PREFIX).split("_")
            if (parts.size != 2) return null
            val year = parts[0].toIntOrNull() ?: return null
            val month = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
            return MonthlyRecap(year = year, month = month)
        }
    }
}

/**
 * `Last 30 days (1/9-1/10/2026)` — the period a top list was opened on, named exactly as the
 * Analytics dropdown names it so the two screens read the same. Null when the list names no period,
 * which keeps the header to a single line.
 */
@Composable
private fun topListSubtitle(type: LibraryDynamicPlaylistType): String? {
    val (start, end) = type.topListRange() ?: return null
    val span = formatNumericSpan(start, end)
    val dayRange = type.topListDayRange() ?: return span
    return "${stringResource(dayRange.labelRes())} ($span)"
}

/**
 * Whether a title or any of its artists contains [query].
 *
 * Artist names count as well as the title: people look for "everything by X" at least as often as
 * for one track, and typing an artist into a search box that only reads titles looks broken.
 *
 * [artists] is a converted `List<String>`, so every entry is checked — a featured artist matches
 * as readily as the lead.
 */
private fun matchesQuery(
    title: String,
    artists: List<String>?,
    query: String,
): Boolean =
    title.contains(query, ignoreCase = true) ||
        artists?.any { it.contains(query, ignoreCase = true) } == true

private fun SongEntity.matches(query: String): Boolean = matchesQuery(title, artistName, query)

@Composable
private fun DynamicPlaylistSelectionSheetHost(
    isDownloadedList: Boolean,
    selectionState: com.maxrave.simpmusic.ui.component.selection.SongSelectionState,
    selectionViewModel: SongSelectionViewModel,
    viewModel: LibraryDynamicPlaylistViewModel,
    onDismiss: () -> Unit,
    onAddToPlaylist: () -> Unit,
) {
    val selectedIds = selectionState.selected.toList()
    val removeDownloadLabel = stringResource(Res.string.remove_download)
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
        // Everything in the Downloaded list is downloaded already, so Download would do nothing.
        onDownload =
            if (isDownloadedList) {
                null
            } else {
                {
                    selectionViewModel.download(selectedIds)
                    selectionState.exit()
                }
            },
        onAddToFavorite = {
            selectionViewModel.addToFavorite(selectedIds)
            selectionState.exit()
        },
        extraActions =
            if (isDownloadedList) {
                listOf(
                    SongSelectionAction(
                        icon = SimpIcons.Delete,
                        label = removeDownloadLabel,
                    ) {
                        viewModel.removeDownloads(selectedIds)
                        selectionState.exit()
                    },
                )
            } else {
                emptyList()
            },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DynamicPlaylistAddToPlaylistHost(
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
