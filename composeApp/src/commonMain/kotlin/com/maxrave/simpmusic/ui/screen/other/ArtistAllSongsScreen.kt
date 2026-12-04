package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.ui.component.CenterLoadingBox
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.HeartCheckBox
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.SongFullWidthItems
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.ArtistAllSongsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.all_songs
import simpmusic.composeapp.generated.resources.download
import simpmusic.composeapp.generated.resources.play
import simpmusic.composeapp.generated.resources.shuffle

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
    val listState = rememberLazyListState()

    var sheetTrack by remember { mutableStateOf<SongEntity?>(null) }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val total = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 6
        }
    }

    LaunchedEffect(shouldLoadMore, uiState.hasMore, uiState.isLoadingMore) {
        if (shouldLoadMore && uiState.hasMore && !uiState.isLoadingMore) {
            viewModel.loadMore()
        }
    }

    sheetTrack?.let { song ->
        NowPlayingBottomSheet(
            onDismiss = { sheetTrack = null },
            navController = navController,
            song = song,
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = uiState.artistName.ifBlank { stringResource(Res.string.all_songs) },
                        style = typo().titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (uiState.artistName.isNotBlank()) {
                        Text(
                            text = stringResource(Res.string.all_songs),
                            style = typo().bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            },
            navigationIcon = {
                IconButton(onClick = { navController.navigateUp() }) {
                    androidx.compose.material3.Icon(
                        imageVector = SimpIcons.ArrowBackIosNew,
                        contentDescription = null,
                    )
                }
            },
        )

        when {
            uiState.isLoading -> {
                CenterLoadingBox(Modifier.fillMaxSize())
            }
            uiState.error != null && uiState.tracks.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = uiState.error.orEmpty(),
                        style = typo().bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> {
                val playTracks: (List<Track>, Int) -> Unit = { queue, startIndex ->
                    val first = queue.getOrNull(startIndex)
                    if (first != null) {
                        sharedViewModel.setQueueData(
                            QueueData.Data(
                                listTracks = ArrayList(queue),
                                firstPlayedTrack = first,
                                playlistId = "RDAMVM${first.videoId}",
                                playlistName = "${uiState.artistName} — ${first.title}",
                                playlistType = com.maxrave.domain.mediaservice.handler.PlaylistType.RADIO,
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
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 120.dp),
                ) {
                    if (uiState.tracks.isNotEmpty()) {
                        item(key = "actions_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = { playTracks(uiState.tracks, 0) },
                                ) {
                                    Icon(
                                        imageVector = SimpIcons.PlayArrow,
                                        contentDescription = stringResource(Res.string.play),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(Res.string.play))
                                }
                                FilledTonalButton(
                                    onClick = { playTracks(uiState.tracks.shuffled(), 0) },
                                ) {
                                    Icon(
                                        imageVector = SimpIcons.Shuffle,
                                        contentDescription = stringResource(Res.string.shuffle),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(Res.string.shuffle))
                                }
                                Spacer(Modifier.weight(1f))
                                HeartCheckBox(
                                    size = 26,
                                    checked = uiState.isFollowed,
                                    onStateChange = { viewModel.toggleFollowed() },
                                )
                                IconButton(
                                    onClick = { viewModel.downloadAllTracks() },
                                    enabled = !uiState.isDownloadingAll,
                                ) {
                                    if (uiState.isDownloadingAll) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = SimpIcons.DownloadForOffline,
                                            contentDescription = stringResource(Res.string.download),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    itemsIndexed(
                        items = uiState.tracks,
                        key = { _, track -> track.videoId },
                    ) { index, track ->
                        SongFullWidthItems(
                            track = track,
                            isPlaying = track.videoId == playingTrack?.songEntity?.videoId,
                            modifier = Modifier.fillMaxWidth(),
                            onMoreClickListener = { sheetTrack = track.toSongEntity() },
                            onClickListener = {
                                playTracks(uiState.tracks, index)
                            },
                        )
                    }
                    if (uiState.isLoadingMore) {
                        item(key = "loading_more") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    item(key = "end_of_page") {
                        EndOfPage()
                    }
                }
            }
        }
    }
}
