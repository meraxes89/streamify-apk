package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.data.io.readLocalImageBytes
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.download.DownloadProgress
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.AddToQueueBlock
import com.maxrave.domain.mediaservice.version.MediaVersionMode
import com.maxrave.domain.mediaservice.version.MediaVersionSwitchState
import com.maxrave.domain.mediaservice.version.SwitchPhase
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.roles.PlaybackStateReader
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.addToQueueBlock
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.utils.connectArtists
import com.maxrave.domain.utils.toListName
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.expect.copyToClipboard
import com.maxrave.simpmusic.expect.shareUrl
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.expect.ui.persistPickedImage
import com.maxrave.simpmusic.expect.ui.photoPickerResult
import com.maxrave.simpmusic.extension.displayNameRes
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.greyScale
import com.maxrave.simpmusic.ui.icon.AccessAlarm
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.AddCircleOutline
import com.maxrave.simpmusic.ui.icon.AddPhotoAlternate
import com.maxrave.simpmusic.ui.icon.Album
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.ContentCopy
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.Done
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.DownloadForOfflineOutlined
import com.maxrave.simpmusic.ui.icon.Downloading
import com.maxrave.simpmusic.ui.icon.Edit
import com.maxrave.simpmusic.ui.icon.Favorite
import com.maxrave.simpmusic.ui.icon.FavoriteBorder
import com.maxrave.simpmusic.ui.icon.Info
import com.maxrave.simpmusic.ui.icon.KeyboardArrowDown
import com.maxrave.simpmusic.ui.icon.KeyboardDoubleArrowDown
import com.maxrave.simpmusic.ui.icon.KeyboardDoubleArrowUp
import com.maxrave.simpmusic.ui.icon.SkipNext
import com.maxrave.simpmusic.ui.icon.Lyrics
import com.maxrave.simpmusic.ui.icon.Movie
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.MusicOff
import com.maxrave.simpmusic.ui.icon.PeopleAlt
import com.maxrave.simpmusic.ui.icon.PlayCircle
import com.maxrave.simpmusic.ui.icon.PlaylistAdd
import com.maxrave.simpmusic.ui.icon.QueueMusic
import com.maxrave.simpmusic.ui.icon.Remove
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Sensors
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Speed
import com.maxrave.simpmusic.ui.icon.Sync
import com.maxrave.simpmusic.ui.icon.SyncDisabled
import com.maxrave.simpmusic.ui.icon.ThumbDownOutline
import com.maxrave.simpmusic.ui.icon.Tune
import com.maxrave.simpmusic.ui.icon.Update
import com.maxrave.simpmusic.ui.icon.VisibilityOff
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.motionSpec
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.ui.theme.typo
import androidx.compose.ui.text.style.TextOverflow
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetUIEvent
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetUIState
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.expect.ui.AppHaptic
import com.maxrave.simpmusic.expect.ui.rememberAppHaptics
import com.maxrave.simpmusic.ui.component.menu.IosMenuOverlayEntry
import com.maxrave.simpmusic.ui.component.menu.IosMenuQuickAction
import com.maxrave.simpmusic.ui.component.menu.IosMenuQuickActions
import com.maxrave.simpmusic.ui.component.menu.IosMenuRow
import com.maxrave.simpmusic.ui.component.menu.IosMenuSeparator
import com.maxrave.simpmusic.ui.component.menu.LocalMenuOriginRegistry
import com.maxrave.simpmusic.ui.component.menu.LocalMenuOverlayController
import com.maxrave.simpmusic.ui.component.menu.iosMenuColors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.add_lyrics
import simpmusic.composeapp.generated.resources.add_to_a_playlist
import simpmusic.composeapp.generated.resources.add_to_queue
import simpmusic.composeapp.generated.resources.add_to_queue_disabled_endless
import simpmusic.composeapp.generated.resources.add_to_queue_disabled_radio
import simpmusic.composeapp.generated.resources.album
import simpmusic.composeapp.generated.resources.artists
import simpmusic.composeapp.generated.resources.baseline_favorite_24
import simpmusic.composeapp.generated.resources.better_lyrics
import simpmusic.composeapp.generated.resources.bitrate
import simpmusic.composeapp.generated.resources.bpm
import simpmusic.composeapp.generated.resources.brain_hide_artist_from_home
import simpmusic.composeapp.generated.resources.brain_not_interested_song
import simpmusic.composeapp.generated.resources.can_not_be_empty
import simpmusic.composeapp.generated.resources.cancel
import simpmusic.composeapp.generated.resources.cancel_download
import simpmusic.composeapp.generated.resources.crop_cover
import simpmusic.composeapp.generated.resources.codec
import simpmusic.composeapp.generated.resources.copied_to_clipboard
import simpmusic.composeapp.generated.resources.create_new_queue_and_play
import simpmusic.composeapp.generated.resources.delete
import simpmusic.composeapp.generated.resources.delete_playlist
import simpmusic.composeapp.generated.resources.delete_song_from_playlist
import simpmusic.composeapp.generated.resources.description
import simpmusic.composeapp.generated.resources.dislike_on_youtube
import simpmusic.composeapp.generated.resources.disliked
import simpmusic.composeapp.generated.resources.disliking
import simpmusic.composeapp.generated.resources.download
import simpmusic.composeapp.generated.resources.download_disabled_live
import simpmusic.composeapp.generated.resources.download_speed
import simpmusic.composeapp.generated.resources.download_this_song_video_file_to_your_device
import simpmusic.composeapp.generated.resources.downloaded
import simpmusic.composeapp.generated.resources.downloading
import simpmusic.composeapp.generated.resources.downloading_audio
import simpmusic.composeapp.generated.resources.downloading_video
import simpmusic.composeapp.generated.resources.edit_thumbnail
import simpmusic.composeapp.generated.resources.edit_title
import simpmusic.composeapp.generated.resources.endless_queue
import simpmusic.composeapp.generated.resources.error_occurred
import simpmusic.composeapp.generated.resources.extract_source
import simpmusic.composeapp.generated.resources.itag
import simpmusic.composeapp.generated.resources.key
import simpmusic.composeapp.generated.resources.like
import simpmusic.composeapp.generated.resources.like_and_dislike
import simpmusic.composeapp.generated.resources.liked
import simpmusic.composeapp.generated.resources.list_all_cookies_of_this_page
import simpmusic.composeapp.generated.resources.lrclib
import simpmusic.composeapp.generated.resources.main_lyrics_provider
import simpmusic.composeapp.generated.resources.merging_audio_and_video
import simpmusic.composeapp.generated.resources.mime_type
import simpmusic.composeapp.generated.resources.move_down
import simpmusic.composeapp.generated.resources.move_up
import simpmusic.composeapp.generated.resources.move_to_play_next
import simpmusic.composeapp.generated.resources.delete_from_queue
import simpmusic.composeapp.generated.resources.no_album
import simpmusic.composeapp.generated.resources.no_description
import simpmusic.composeapp.generated.resources.no_playlist_found
import simpmusic.composeapp.generated.resources.no_results_found
import simpmusic.composeapp.generated.resources.now_playing
import simpmusic.composeapp.generated.resources.now_playing_upper
import simpmusic.composeapp.generated.resources.ok
import simpmusic.composeapp.generated.resources.pitch
import simpmusic.composeapp.generated.resources.play_next
import simpmusic.composeapp.generated.resources.playback_speed
import simpmusic.composeapp.generated.resources.playback_speed_pitch
import simpmusic.composeapp.generated.resources.playback_speed_pitch_disabled
import simpmusic.composeapp.generated.resources.playlist_name_cannot_be_empty
import simpmusic.composeapp.generated.resources.plays
import simpmusic.composeapp.generated.resources.processing
import simpmusic.composeapp.generated.resources.queue
import simpmusic.composeapp.generated.resources.radio
import simpmusic.composeapp.generated.resources.remove_download
import simpmusic.composeapp.generated.resources.remove_from_cache
import simpmusic.composeapp.generated.resources.save
import simpmusic.composeapp.generated.resources.save_to_local_playlist
import simpmusic.composeapp.generated.resources.saved_to_local_playlist
import simpmusic.composeapp.generated.resources.scale
import simpmusic.composeapp.generated.resources.search
import simpmusic.composeapp.generated.resources.set
import simpmusic.composeapp.generated.resources.share
import simpmusic.composeapp.generated.resources.share_url
import simpmusic.composeapp.generated.resources.simpmusic_lyrics
import simpmusic.composeapp.generated.resources.sleep_minutes
import simpmusic.composeapp.generated.resources.sleep_timer
import simpmusic.composeapp.generated.resources.sleep_timer_end_of_song
import simpmusic.composeapp.generated.resources.sleep_timer_off
import simpmusic.composeapp.generated.resources.sleep_timer_set_error
import simpmusic.composeapp.generated.resources.sleep_timer_warning
import simpmusic.composeapp.generated.resources.sort_by
import simpmusic.composeapp.generated.resources.start_radio
import simpmusic.composeapp.generated.resources.sync
import simpmusic.composeapp.generated.resources.sync_first
import simpmusic.composeapp.generated.resources.synced
import simpmusic.composeapp.generated.resources.title
import simpmusic.composeapp.generated.resources.to_download_folder
import simpmusic.composeapp.generated.resources.unknown
import simpmusic.composeapp.generated.resources.update_playlist
import simpmusic.composeapp.generated.resources.warning
import simpmusic.composeapp.generated.resources.yes
import simpmusic.composeapp.generated.resources.your_discord_token
import simpmusic.composeapp.generated.resources.your_playlists
import simpmusic.composeapp.generated.resources.your_sp_dc_param_of_spotify_cookie
import simpmusic.composeapp.generated.resources.your_youtube_cookie
import simpmusic.composeapp.generated.resources.your_youtube_playlists
import simpmusic.composeapp.generated.resources.youtube_transcript
import simpmusic.composeapp.generated.resources.youtube_url

// ─────────────────────────────────────────────────────────────────────────────
// Sentinel value used by SleepTimerBottomSheet to signal "end of current song"
// Handle this in NowPlayingBottomSheetViewModel / SharedViewModel:
//   if (minutes == END_OF_SONG_SENTINEL) → stop after current track finishes
// ─────────────────────────────────────────────────────────────────────────────
const val END_OF_SONG_SENTINEL = Int.MAX_VALUE

@ExperimentalMaterial3Api
@Composable
fun InfoPlayerBottomSheet(
    onDismiss: () -> Unit,
    sharedViewModel: SharedViewModel = koinInject(),
) {
    val coroutineScope = rememberCoroutineScope()
    val localDensity = LocalDensity.current
    val windowInsets = WindowInsets.systemBars
    val scrollState = rememberScrollState()
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        )

    val screenDataState by sharedViewModel.nowPlayingScreenData.collectAsStateWithLifecycle()
    val songEntity by remember(sharedViewModel) {
        sharedViewModel.nowPlayingState.map { it?.songEntity }
    }.collectAsStateWithLifecycle(null)
    val format by sharedViewModel.format.collectAsStateWithLifecycle(null)
    val extractSource by sharedViewModel.extractSource.collectAsStateWithLifecycle()
    val downloadProgress by sharedViewModel.downloadFileProgress.collectAsStateWithLifecycle()

    ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        containerColor = rememberSurfaceDarkColors().container,
        contentColor = Color.Transparent,
        dragHandle = {},
        scrimColor = Color.Black.copy(alpha = .5f),
        sheetState = sheetState,
        modifier = Modifier.fillMaxWidth().heightIn(max = (getScreenSizeInfo().hDP * 0.95f).dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RectangleShape,
    ) {
        // This dialog MUST stay inside the sheet's content lambda. A Dialog is its own window
        // (Android ComponentDialog) / scene layer (skiko), so nothing in the layout tree orders
        // it — the layer attached LAST wins, and DisposableEffects attach in composition order.
        // Written as a sibling BEFORE ModalBottomSheet it lost to the sheet whenever both entered
        // composition in the same pass: reopening the sheet mid-download, or an Android config
        // change (downloadProgress lives in the ViewModel, so it survives this composable leaving).
        // Nested here, the sheet's layer necessarily exists first, so the dialog is always on top.
        if (downloadProgress != DownloadProgress.INIT) {
            BasicAlertDialog(
                onDismissRequest = { },
                modifier = Modifier.wrapContentSize(),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = rememberSurfaceDarkColors().container,
                    tonalElevation = AlertDialogDefaults.TonalElevation,
                    shadowElevation = 1.dp,
                ) {
                    Column(
                        Modifier.padding(
                            horizontal = 20.dp,
                            vertical = 20.dp,
                        ),
                    ) {
                        Text(
                            stringResource(Res.string.downloading),
                            style = typo().headlineMedium,
                        )
                        Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!downloadProgress.isDone && !downloadProgress.isError) {
                                CircularProgressIndicator()
                                Spacer(Modifier.size(15.dp))
                            }
                            Crossfade(downloadProgress) {
                                if (it.isMerging) {
                                    Text(
                                        text = stringResource(Res.string.merging_audio_and_video),
                                        modifier = Modifier.padding(vertical = 5.dp),
                                        style = typo().bodyMedium,
                                    )
                                } else if (it.isError) {
                                    Column {
                                        Text(
                                            text = stringResource(Res.string.error_occurred),
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            style = typo().bodyMedium,
                                        )
                                        Text(
                                            text = downloadProgress.errorMessage,
                                            modifier = Modifier.padding(bottom = 5.dp),
                                            maxLines = 2,
                                            style = typo().bodyMedium,
                                        )
                                    }
                                } else if (it.isDone) {
                                    Text(
                                        text =
                                            stringResource(Res.string.downloaded) +
                                                stringResource(Res.string.to_download_folder)
                                                    .replace("\"", ""),
                                        modifier = Modifier.padding(vertical = 5.dp),
                                        style = typo().bodyMedium,
                                    )
                                } else {
                                    Column {
                                        if (it.audioDownloadProgress != 0f) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        Res.string.downloading_audio,
                                                        (downloadProgress.audioDownloadProgress * 100).toString() + "%",
                                                    ),
                                                modifier = Modifier.padding(vertical = 5.dp),
                                                style = typo().bodyMedium,
                                            )
                                        }
                                        if (it.videoDownloadProgress != 0f) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        Res.string.downloading_video,
                                                        (downloadProgress.videoDownloadProgress * 100).toString() + "%",
                                                    ),
                                                modifier = Modifier.padding(vertical = 5.dp),
                                                style = typo().bodyMedium,
                                            )
                                        }
                                        if (downloadProgress.downloadSpeed != 0) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        Res.string.download_speed,
                                                        downloadProgress.downloadSpeed.toString() + " kb/s",
                                                    ),
                                                modifier = Modifier.padding(vertical = 5.dp),
                                                style = typo().bodyMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Crossfade(downloadProgress) {
                            if (it.isError) {
                                Column {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(onClick = {
                                        sharedViewModel.downloadFileDone()
                                    }) { Text(stringResource(Res.string.ok)) }
                                }
                            }
                            if (it.isDone) {
                                Column {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(onClick = {
                                        sharedViewModel.downloadFileDone()
                                    }) { Text(stringResource(Res.string.ok)) }
                                }
                            }
                        }
                    }
                }
            }
        }

        Card(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
            shape = RectangleShape,
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(
                modifier =
                    Modifier
                        .verticalScroll(scrollState)
                        .padding(
                            top =
                                with(localDensity) {
                                    windowInsets.getTop(localDensity).toDp()
                                },
                        ),
            ) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors =
                        TopAppBarDefaults.topAppBarColors().copy(
                            containerColor = Color.Transparent,
                        ),
                    title = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = stringResource(Res.string.now_playing_upper),
                                style = typo().bodyMedium,
                                color = rememberSurfaceDarkColors().content,
                            )
                            Text(
                                text = screenDataState.nowPlayingTitle,
                                style = typo().labelMedium,
                                color = rememberSurfaceDarkColors().content,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .wrapContentHeight(align = Alignment.CenterVertically)
                                        .basicMarquee(
                                            iterations = Int.MAX_VALUE,
                                            animationMode = MarqueeAnimationMode.Immediately,
                                        ).focusable(),
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            coroutineScope.launch {
                                sheetState.hide()
                                onDismiss()
                            }
                        }) {
                            Icon(
                                imageVector = SimpIcons.KeyboardArrowDown,
                                contentDescription = "",
                                tint = rememberSurfaceDarkColors().content,
                            )
                        }
                    },
                    actions = {
                        Box(
                            modifier = Modifier.size(48.dp),
                        )
                    },
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(Res.string.title),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = screenDataState.nowPlayingTitle,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .padding(horizontal = 10.dp)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.artists),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = screenDataState.artistName,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.album),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = songEntity?.albumName ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.itag),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.itag?.toString() ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.mime_type),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.mimeType ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.codec),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.codecs ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.bitrate),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.bitrate?.toString() ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.bpm),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.bpm?.toString() ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.key),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.musicKey ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.scale),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = format?.keyScale ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(Res.string.extract_source),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = extractSource ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(Res.string.plays),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = screenDataState.songInfoData?.viewCount?.toString() ?: stringResource(Res.string.unknown),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.like),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text =
                        stringResource(
                            Res.string.like_and_dislike,
                            screenDataState.songInfoData?.like ?: 0,
                            screenDataState.songInfoData?.dislike ?: 0,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable()
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.description),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text = screenDataState.songInfoData?.description ?: stringResource(Res.string.no_description),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .padding(horizontal = 10.dp),
                    style = typo().bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.youtube_url),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = typo().labelMedium,
                    color = rememberSurfaceDarkColors().content,
                )
                Text(
                    text =
                        buildAnnotatedString {
                            withLink(
                                LinkAnnotation.Url(
                                    "https://music.youtube.com/watch?v=${songEntity?.videoId}",
                                    TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.Underline)),
                                ),
                            ) {
                                append("https://music.youtube.com/watch?v=${songEntity?.videoId}")
                            }
                        },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).focusable(),
                    style = typo().bodyMedium,
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(
                    enabled = screenDataState.bitmap != null,
                    onClick = {
                        sharedViewModel.downloadFile(
                            bitmap = screenDataState.bitmap ?: return@OutlinedButton,
                        )
                    },
                    modifier =
                        Modifier
                            .wrapContentSize()
                            .align(Alignment.CenterHorizontally)
                            .padding(vertical = 10.dp),
                ) {
                    Text(text = stringResource(Res.string.download_this_song_video_file_to_your_device))
                }
                Spacer(modifier = Modifier.height(10.dp))

                EndOfModalBottomSheet()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalFoundationApi::class)
@Composable
fun QueueBottomSheet(
    onDismiss: () -> Unit,
    navController: NavController,
    /** Closes whatever screen hosts this sheet, before a row's sheet opens an artist or album page. */
    onNavigateToOtherScreen: () -> Unit,
    sharedViewModel: SharedViewModel = koinInject(),
    musicServiceHandler: MediaPlayerHandler = koinInject<MediaPlayerHandler>(),
    dataStoreManager: DataStoreManager = koinInject(),
) {
    val coroutineScope = rememberCoroutineScope()
    val localDensity = LocalDensity.current
    val windowInsets = WindowInsets.systemBars
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        )
    val lazyListState = rememberLazyListState()
    val dragDropState =
        rememberDragDropState(lazyListState) { from, to ->
            sharedViewModel.swapQueueItems(from, to)
        }
    var overscrollJob by remember { mutableStateOf<Job?>(null) }
    // The row whose ⋯ was tapped, as its queue position and the track that was there.
    var moreFor by remember { mutableStateOf<Pair<Int, Track>?>(null) }
    val screenDataState by sharedViewModel.nowPlayingScreenData.collectAsStateWithLifecycle()
    val playbackSurface by sharedViewModel.playbackSurface.collectAsStateWithLifecycle()
    val songEntity by sharedViewModel.nowPlayingState.map { it?.songEntity }.collectAsStateWithLifecycle(null)
    val queueData by musicServiceHandler.queueData.collectAsStateWithLifecycle()
    val queue by remember {
        derivedStateOf {
            if (playbackSurface.isRemoteControlling) {
                playbackSurface.windowTracks.map { item ->
                    Track(
                        album = null,
                        artists = item.artist.takeIf { it.isNotBlank() }?.split(", ")?.map { name ->
                            com.maxrave.domain.data.model.searchResult.songs.Artist(id = null, name = name)
                        },
                        duration = null,
                        durationSeconds = (item.durationMs / 1000L).toInt().takeIf { it > 0 },
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = null,
                        thumbnails = item.artworkUrl?.let { url ->
                            listOf(com.maxrave.domain.data.model.searchResult.songs.Thumbnail(height = 0, url = url, width = 0))
                        },
                        title = item.title,
                        videoId = item.trackId,
                        videoType = null,
                        category = null,
                        feedbackTokens = null,
                        resultType = null,
                    )
                }
            } else {
                queueData?.data?.listTracks ?: emptyList()
            }
        }
    }
    val loadMoreState by remember {
        derivedStateOf {
            queueData?.queueState ?: QueueData.StateSource.STATE_CREATED
        }
    }
    val endlessQueueEnable by dataStoreManager.endlessQueue.map { it == DataStoreManager.TRUE }.collectAsStateWithLifecycle(false)

    val shouldLoadMore =
        remember {
            derivedStateOf {
                val layoutInfo = lazyListState.layoutInfo
                val lastVisibleItem =
                    layoutInfo.visibleItemsInfo.lastOrNull()
                        ?: return@derivedStateOf true

                lastVisibleItem.index >= layoutInfo.totalItemsCount - 3 && layoutInfo.totalItemsCount > 0
            }
        }

    // Convert the state into a cold flow and collect
    LaunchedEffect(shouldLoadMore) {
        snapshotFlow { shouldLoadMore.value }
            .collect {
                // if should load more, then invoke loadMore
                if (it && loadMoreState == QueueData.StateSource.STATE_INITIALIZED) musicServiceHandler.loadMore()
            }
    }

    DisposableEffect(Unit) {
        val currentSongIndex = musicServiceHandler.currentOrderIndex().takeIf { i -> i > -1 } ?: 0
        Logger.d("QueueBottomSheet", "currentSongIndex: $currentSongIndex")
        coroutineScope.launch {
            lazyListState.requestScrollToItem(currentSongIndex)
        }
        onDispose { }
    }

    val showQueueItemBottomSheet: (Int) -> Unit = { index ->
        moreFor = queue.getOrNull(index)?.let { index to it }
    }

    // Composed before the queue's own sheet but entered later, on a tap, so it attaches on top.
    moreFor?.let { (index, track) ->
        NowPlayingBottomSheet(
            onDismiss = { moreFor = null },
            navController = navController,
            song = track.toSongEntity(),
            queuePosition = QueuePosition(index, track.videoId),
            onNavigateToOtherScreen = onNavigateToOtherScreen,
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        containerColor = rememberSurfaceDarkColors().container,
        contentColor = Color.Transparent,
        dragHandle = {},
        scrimColor = Color.Black.copy(alpha = .5f),
        sheetState = sheetState,
        modifier = Modifier.fillMaxWidth().heightIn(max = (getScreenSizeInfo().hDP * 0.95f).dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RectangleShape,
    ) {
        Card(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
            shape = RectangleShape,
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(
                modifier =
                    Modifier.padding(
                        top =
                            with(localDensity) {
                                windowInsets.getTop(localDensity).toDp()
                            },
                    ),
            ) {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors =
                        TopAppBarDefaults.topAppBarColors().copy(
                            containerColor = Color.Transparent,
                        ),
                    title = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = stringResource(Res.string.now_playing_upper),
                                style = typo().bodyMedium,
                                color = rememberSurfaceDarkColors().content,
                            )
                            Text(
                                text = screenDataState.playlistName,
                                style = typo().labelMedium,
                                color = rememberSurfaceDarkColors().content,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .wrapContentHeight(align = Alignment.CenterVertically)
                                        .basicMarquee(
                                            iterations = Int.MAX_VALUE,
                                            animationMode = MarqueeAnimationMode.Immediately,
                                        ).focusable(),
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            coroutineScope.launch {
                                sheetState.hide()
                                onDismiss()
                            }
                        }) {
                            Icon(
                                imageVector = SimpIcons.KeyboardArrowDown,
                                contentDescription = "",
                                tint = rememberSurfaceDarkColors().content,
                            )
                        }
                    },
                    actions = {
                        Box(
                            modifier = Modifier.size(32.dp),
                        )
                    },
                )

                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = stringResource(Res.string.now_playing),
                    style = typo().titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                SongFullWidthItems(
                    songEntity = songEntity,
                    isPlaying = false,
                    onAddToQueue = null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(Res.string.queue),
                        style = typo().titleMedium,
                        modifier =
                            Modifier
                                .padding(horizontal = 20.dp)
                                .weight(1f),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(Res.string.endless_queue),
                            style = typo().bodySmall,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                        Switch(
                            checked = endlessQueueEnable,
                            onCheckedChange = {
                                coroutineScope.launch {
                                    dataStoreManager.setEndlessQueue(it)
                                }
                            },
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                val queueRowKeys =
                    remember(queue) {
                        val seen = HashMap<String, Int>(queue.size)
                        queue.map { track ->
                            val occurrence = seen.getOrElse(track.videoId) { 0 }
                            seen[track.videoId] = occurrence + 1
                            "${track.videoId}#$occurrence"
                        }
                    }
                // Wraps the list so the Desktop scrollbar can lie over its right edge; sized by the list alone.
                Box {
                    LazyColumn(
                        horizontalAlignment = Alignment.Start,
                        state = lazyListState,
                        modifier =
                            Modifier
                                .pointerInput(Unit) {
                                    detectDragGesturesAfterLongPress(
                                        onDrag = { change, offset ->
                                            change.consume()
                                            dragDropState.onDrag(offset = offset)

                                            if (overscrollJob?.isActive == true) {
                                                return@detectDragGesturesAfterLongPress
                                            }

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
                                        },
                                        onDragStart = { offset ->
                                            dragDropState.onDragStart(offset)
                                        },
                                        onDragEnd = {
                                            dragDropState.onDragInterrupted(true)
                                            overscrollJob?.cancel()
                                        },
                                        onDragCancel = {
                                            dragDropState.onDragInterrupted()
                                            overscrollJob?.cancel()
                                        },
                                    )
                                },
                    ) {
                        itemsIndexed(
                            queue,
                            // Keyed by the track, NOT by its position: a radio queue drops played
                            // tracks off the front, and a position-based key changes for every row
                            // when that happens, so the list loses its scroll anchor and jumps under
                            // the user. The occurrence number keeps the key unique when a radio
                            // repeats a song.
                            key = { i, t -> queueRowKeys.getOrElse(i) { t.videoId } },
                        ) { index, track ->
                            if (index != -1) {
                                DraggableItem(
                                    dragDropState = dragDropState,
                                    index = index,
                                    modifier = Modifier,
                                ) { _ ->
                                    SongFullWidthItems(
                                        track = track,
                                        isPlaying = if (playbackSurface.isRemoteControlling) {
                                            track.videoId == playbackSurface.remoteTrack?.trackId
                                        } else {
                                            track.videoId == songEntity?.videoId
                                        },
                                        modifier =
                                            Modifier
                                                .fillMaxWidth(),
                                        onClickListener = { videoId ->
                                            if (videoId == track.videoId) {
                                                sharedViewModel.playMediaItemInMediaSource(index, debounced = false)
                                            }
                                        },
                                        onMoreClickListener = {
                                            showQueueItemBottomSheet(index)
                                        },
                                        onAddToQueue = {
                                            sharedViewModel.addListToQueue(
                                                arrayListOf(track),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        item {
                            if (loadMoreState == QueueData.StateSource.STATE_INITIALIZING) {
                                CenterLoadingBox(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(80.dp),
                                )
                            }
                        }
                        item {
                            EndOfPage()
                        }
                    }
                    VerticalScrollBar(
                        scrollState = lazyListState,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }
}

/** A queue row a song sheet was opened from: its position, and the track that sat there then. */
data class QueuePosition(
    val index: Int,
    val videoId: String,
)

/** What the YouTube Dislike action in the song sheet shows. */
enum class YouTubeDislikeState {
    DISLIKE,
    DISLIKING,
    DISLIKED,
}

/**
 * The rows only a queue track has: move it up, down or to play next, or take it out of the queue.
 *
 * They act by POSITION, and a radio trims its played history off the front while the sheet can be
 * open, which moves every row. If the track is no longer at its position they do nothing rather
 * than move or delete whatever slid into its place.
 */
@Composable
private fun QueueItemActions(
    position: QueuePosition,
    onDone: () -> Unit,
    musicServiceHandler: MediaPlayerHandler = koinInject<MediaPlayerHandler>(),
    sharedViewModel: SharedViewModel = koinInject(),
) {
    val playbackSurface by sharedViewModel.playbackSurface.collectAsStateWithLifecycle()
    val index = position.index
    val isRemote = playbackSurface.isRemoteControlling
    val queueSize =
        if (isRemote) {
            playbackSurface.windowTracks.size
        } else {
            musicServiceHandler.queueData.value
                ?.data
                ?.listTracks
                ?.size ?: 0
        }
    val current =
        if (isRemote) {
            playbackSurface.windowTracks
                .indexOfFirst { it.queueItemId == playbackSurface.currentQueueItemId }
                .takeIf { it >= 0 } ?: 0
        } else {
            musicServiceHandler.currentOrderIndex()
        }
    val act: (() -> Unit) -> Unit = { action ->
        val stillThere =
            if (isRemote) {
                playbackSurface.windowTracks.getOrNull(index)?.trackId == position.videoId
            } else {
                musicServiceHandler.queueData.value
                    ?.data
                    ?.listTracks
                    ?.getOrNull(index)
                    ?.videoId == position.videoId
            }
        if (stillThere) action()
        onDone()
    }
    if (index > 0) {
        ActionButton(icon = SimpIcons.KeyboardDoubleArrowUp, text = Res.string.move_up) {
            act { sharedViewModel.moveQueueItemUp(index) }
        }
    }
    if (index < queueSize - 1) {
        ActionButton(icon = SimpIcons.KeyboardDoubleArrowDown, text = Res.string.move_down) {
            act { sharedViewModel.moveQueueItemDown(index) }
        }
    }
    // Hidden on the playing track and on the one already next: there is nowhere to move them.
    if (current >= 0 && index != current && index != current + 1) {
        ActionButton(icon = SimpIcons.SkipNext, text = Res.string.move_to_play_next) {
            act { sharedViewModel.moveQueueItemToPlayNext(index) }
        }
    }
    ActionButton(icon = SimpIcons.Delete, text = Res.string.delete_from_queue) {
        act { sharedViewModel.removeQueueItem(index) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NowPlayingBottomSheet(
    onDismiss: () -> Unit,
    navController: NavController,
    song: SongEntity?,
    viewModel: NowPlayingBottomSheetViewModel = koinViewModel(),
    setSleepTimerEnable: Boolean = false,
    onNavigateToOtherScreen: () -> Unit = {},
    onDelete: (() -> Unit)? = null,
    onHideFromBlend: (() -> Unit)? = null,
    onLibraryDelete: (() -> Unit)? = null,
    /** Set when opened from the "Cached" list: adds a row that drops the song from the player cache. */
    onRemoveFromCache: (() -> Unit)? = null,
    /** Set while the song playing has no lyrics: adds Add lyrics under Main Lyrics Provider. */
    onAddLyrics: (() -> Unit)? = null,
    /** Set when opened from a queue row: adds that row's move and delete actions at the top. */
    queuePosition: QueuePosition? = null,
    /**
     * The now-playing track's YouTube dislike state, set only by the Now Playing screen (where the
     * rating is fetched) and only while signed in to YouTube; null hides the Dislike action.
     */
    youTubeDislike: YouTubeDislikeState? = null,
    /** Called with the videoId of the track this sheet shows. */
    onYouTubeDislike: (videoId: String) -> Unit = {},
    /** Avoids live backdrop blur over active video/Canvas surfaces to prevent HWUI/decoder artifacts. */
    preferOpaqueOverVideo: Boolean = false,
    /** Epoch-fenced per-track audio↔video switch state (ADR-040). Null hides the toggle row. */
    mediaVersionSwitchState: MediaVersionSwitchState? = null,
    /** Invoked when tapping "Switch to video" / "Switch to audio" in the 3-dots menu (ADR-040). */
    onToggleMediaVersion: (() -> Unit)? = null,
    dataStoreManager: DataStoreManager = koinInject<DataStoreManager>(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        )
    val hideModalBottomSheet: () -> Unit =
        {
            coroutineScope.launch {
                modelBottomSheetState.hide()
                onDismiss()
            }
        }

    var addToAPlaylist by remember { mutableStateOf(false) }
    var artist by remember { mutableStateOf(false) }
    var sleepTimer by remember { mutableStateOf(false) }
    var sleepTimerWarning by remember { mutableStateOf(false) }
    var isBottomSheetVisible by rememberSaveable { mutableStateOf(false) }
    var changePlaybackSpeedPitch by remember { mutableStateOf(false) }
    var showTrackCredits by remember { mutableStateOf(false) }
    val crossfadeEnabled by dataStoreManager.crossfadeEnabled.collectAsStateWithLifecycle(DataStoreManager.FALSE)

    LaunchedEffect(uiState) {
        if (uiState.songUIState.videoId.isNotEmpty() && !isBottomSheetVisible) {
            isBottomSheetVisible = true
        }
    }

    LaunchedEffect(key1 = song) {
        viewModel.setSongEntity(song)
    }

    if (changePlaybackSpeedPitch) {
        val playbackSpeed by dataStoreManager.playbackSpeed.collectAsStateWithLifecycle(1f)
        val pitch by dataStoreManager.pitch.collectAsStateWithLifecycle(0)
        PlaybackSpeedPitchBottomSheet(
            onDismiss = { changePlaybackSpeedPitch = false },
            playbackSpeed = playbackSpeed,
            pitch = pitch,
        ) { speed, p ->
            viewModel.onUIEvent(
                NowPlayingBottomSheetUIEvent.ChangePlaybackSpeedPitch(
                    speed = speed,
                    pitch = p,
                ),
            )
        }
    }

    if (addToAPlaylist) {
        AddToPlaylistModalBottomSheet(
            isBottomSheetVisible = true,
            listLocalPlaylist = uiState.listLocalPlaylist,
            listYouTubePlaylist = uiState.listYouTubePlaylist,
            onDismiss = { addToAPlaylist = false },
            onClick = {
                viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.AddToPlaylist(it.id))
            },
            onYTPlaylistClick = {
                viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.AddToYouTubePlaylist(it.browseId))
            },
            videoId = uiState.songUIState.videoId,
        )
    }
    if (artist) {
        ArtistModalBottomSheet(
            isBottomSheetVisible = true,
            artists = uiState.songUIState.listArtists,
            navController = navController,
            onNavigateToOtherScreen = onNavigateToOtherScreen,
            onDismiss = { artist = false },
        )
    }

    if (sleepTimer) {
        SleepTimerBottomSheet(onDismiss = { sleepTimer = false }) { minutes: Int ->
            if (setSleepTimerEnable) {
                viewModel.onUIEvent(
                    NowPlayingBottomSheetUIEvent.SetSleepTimer(
                        cancel = false,
                        minutes = minutes,
                    ),
                )
            }
        }
    }

    if (sleepTimerWarning) {
        AlertDialog(
            containerColor = rememberSurfaceDarkColors().container,
            onDismissRequest = { sleepTimerWarning = false },
            confirmButton = {
                TextButton(onClick = {
                    sleepTimerWarning = false
                    viewModel.onUIEvent(
                        NowPlayingBottomSheetUIEvent.SetSleepTimer(
                            cancel = true,
                        ),
                    )
                }) {
                    Text(text = stringResource(Res.string.yes), style = typo().labelSmall)
                }
            },
            dismissButton = {
                TextButton(onClick = { sleepTimerWarning = false }) {
                    Text(text = stringResource(Res.string.cancel), style = typo().labelSmall)
                }
            },
            title = {
                Text(text = stringResource(Res.string.warning), style = typo().labelSmall)
            },
            text = {
                Text(text = stringResource(Res.string.sleep_timer_warning), style = typo().bodyMedium)
            },
        )
    }

    if (showTrackCredits) {
        TrackCreditsBottomSheet(
            songTitle = uiState.songUIState.title,
            artistLine = uiState.songUIState.listArtists.joinToString(", ") { it.name },
            state = uiState.trackCredits,
            onRetry = { viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.LoadTrackCredits) },
            onDismiss = { showTrackCredits = false },
        )
    }

    val hasChildSheetOpen =
        addToAPlaylist || artist || sleepTimer || sleepTimerWarning || changePlaybackSpeedPitch || showTrackCredits
    val overlayController = LocalMenuOverlayController.current
    val originRegistry = LocalMenuOriginRegistry.current
    val appHaptics = rememberAppHaptics()

    if (overlayController != null) {
        val entryId = remember { Any() }
        val menuActive = isBottomSheetVisible && !hasChildSheetOpen
        val consumedOrigin = remember(menuActive) { if (menuActive) originRegistry.consume() else null }
        val dismissOverlay: () -> Unit = {
            overlayController.dismiss(entryId)
            onDismiss()
        }
        val closeForSubSheet: () -> Unit = {
            overlayController.dismiss(entryId)
        }
        androidx.compose.runtime.DisposableEffect(overlayController, menuActive, consumedOrigin, preferOpaqueOverVideo) {
            if (menuActive) {
                overlayController.show(
                    IosMenuOverlayEntry(
                        id = entryId,
                        origin = consumedOrigin,
                        preferOpaqueOverVideo = preferOpaqueOverVideo,
                        forceDark = true,
                        onDismiss = dismissOverlay,
                        content = {
                            val menuColors = iosMenuColors(forceDark = true)
                            var drawnAny = false
                            fun startsGroup(): Boolean = drawnAny.also { drawnAny = true }

                            val liked = uiState.songUIState.liked
                            val artistSubtitle = uiState.songUIState.listArtists
                                .toListName()
                                .connectArtists()
                                .takeIf { it.isNotBlank() }

                            // Quick-actions strip (Like / Dislike / Share)
                            if (startsGroup()) IosMenuSeparator(menuColors)
                            IosMenuQuickActions {
                                IosMenuQuickAction(
                                    icon = if (liked) SimpIcons.Favorite else SimpIcons.FavoriteBorder,
                                    label = stringResource(if (liked) Res.string.liked else Res.string.like),
                                    tint = if (liked) seed else null,
                                    colors = menuColors,
                                    onClick = {
                                        appHaptics.play(if (liked) AppHaptic.ToggleOff else AppHaptic.ToggleOn)
                                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.ToggleLike)
                                    },
                                )
                                if (youTubeDislike != null) {
                                    IosMenuQuickAction(
                                        icon = SimpIcons.ThumbDownOutline,
                                        label = stringResource(
                                            when (youTubeDislike) {
                                                YouTubeDislikeState.DISLIKE -> Res.string.dislike_on_youtube
                                                YouTubeDislikeState.DISLIKING -> Res.string.disliking
                                                YouTubeDislikeState.DISLIKED -> Res.string.disliked
                                            },
                                        ),
                                        enabled = youTubeDislike == YouTubeDislikeState.DISLIKE,
                                        colors = menuColors,
                                        onClick = { onYouTubeDislike(uiState.songUIState.videoId) },
                                    )
                                }
                                IosMenuQuickAction(
                                    icon = SimpIcons.Share,
                                    label = stringResource(Res.string.share),
                                    colors = menuColors,
                                    onClick = {
                                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.Share)
                                        dismissOverlay()
                                    },
                                )
                            }

                            // Group 1: Contextual Queue / Removal
                            val hasContextual =
                                queuePosition != null ||
                                    onDelete != null ||
                                    onHideFromBlend != null ||
                                    onLibraryDelete != null ||
                                    onRemoveFromCache != null
                            if (hasContextual) {
                                if (startsGroup()) IosMenuSeparator(menuColors)
                                if (queuePosition != null) {
                                    QueueItemActions(position = queuePosition, onDone = dismissOverlay)
                                }
                                if (onDelete != null) {
                                    IosMenuRow(
                                        label = stringResource(Res.string.delete_song_from_playlist),
                                        icon = SimpIcons.Delete,
                                        colors = menuColors,
                                        onClick = {
                                            dismissOverlay()
                                            onDelete()
                                        },
                                    )
                                }
                                if (onHideFromBlend != null) {
                                    IosMenuRow(
                                        label = "Hide from Blend",
                                        icon = SimpIcons.VisibilityOff,
                                        colors = menuColors,
                                        onClick = {
                                            dismissOverlay()
                                            onHideFromBlend()
                                        },
                                    )
                                }
                                if (onLibraryDelete != null) {
                                    IosMenuRow(
                                        label = stringResource(Res.string.delete),
                                        icon = SimpIcons.Delete,
                                        colors = menuColors,
                                        onClick = {
                                            dismissOverlay()
                                            onLibraryDelete()
                                        },
                                    )
                                }
                                if (onRemoveFromCache != null) {
                                    IosMenuRow(
                                        label = stringResource(Res.string.remove_from_cache),
                                        icon = SimpIcons.Delete,
                                        colors = menuColors,
                                        onClick = {
                                            dismissOverlay()
                                            onRemoveFromCache()
                                        },
                                    )
                                }
                            }

                            // Group 2: Playback & Library
                            if (startsGroup()) IosMenuSeparator(menuColors)
                            if (
                                onToggleMediaVersion != null &&
                                mediaVersionSwitchState != null &&
                                mediaVersionSwitchState.isVideoAvailableForCurrentTrack
                            ) {
                                val isSwitching =
                                    mediaVersionSwitchState.phase == SwitchPhase.RESOLVING_STREAM ||
                                        mediaVersionSwitchState.phase == SwitchPhase.SWAPPING_PLAYER
                                val isVideoMode = mediaVersionSwitchState.targetMode == MediaVersionMode.VIDEO
                                IosMenuRow(
                                    label =
                                        when {
                                            isSwitching -> "Switching…"
                                            isVideoMode -> "Switch to audio"
                                            else -> "Switch to video"
                                        },
                                    icon = if (isVideoMode) SimpIcons.MusicNote else SimpIcons.Movie,
                                    enabled = !isSwitching,
                                    colors = menuColors,
                                    trailing =
                                        if (isSwitching) {
                                            {
                                                CircularProgressIndicator(
                                                    color = menuColors.label,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                    onClick = {
                                        onToggleMediaVersion()
                                        dismissOverlay()
                                    },
                                )
                            }
                            IosMenuRow(
                                label = stringResource(Res.string.start_radio),
                                icon = SimpIcons.Sensors,
                                colors = menuColors,
                                onClick = {
                                    viewModel.onUIEvent(
                                        NowPlayingBottomSheetUIEvent.StartRadio(
                                            videoId = uiState.songUIState.videoId,
                                            name = "\"${uiState.songUIState.title}\" ${runBlocking { getString(Res.string.radio) }}",
                                        ),
                                    )
                                    dismissOverlay()
                                },
                            )
                            if (queuePosition == null) {
                                val addToQueueBlock = rememberAddToQueueBlock()
                                if (addToQueueBlock == null) {
                                    IosMenuRow(
                                        label = stringResource(Res.string.play_next),
                                        icon = SimpIcons.PlayCircle,
                                        colors = menuColors,
                                        onClick = {
                                            viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.PlayNext)
                                            dismissOverlay()
                                        },
                                    )
                                }
                                IosMenuRow(
                                    label = stringResource(
                                        if (addToQueueBlock != null) Res.string.play_next else addToQueueBlock.addToQueueLabel(),
                                    ),
                                    icon = if (addToQueueBlock != null) SimpIcons.PlayCircle else SimpIcons.QueueMusic,
                                    colors = menuColors,
                                    onClick = {
                                        viewModel.onUIEvent(
                                            if (addToQueueBlock != null) {
                                                NowPlayingBottomSheetUIEvent.PlayNext
                                            } else {
                                                NowPlayingBottomSheetUIEvent.AddToQueue
                                            },
                                        )
                                        dismissOverlay()
                                    },
                                )
                            }
                            IosMenuRow(
                                label = stringResource(Res.string.add_to_a_playlist),
                                icon = SimpIcons.PlaylistAdd,
                                colors = menuColors,
                                onClick = {
                                    viewModel.resetPlaylists()
                                    closeForSubSheet()
                                    addToAPlaylist = true
                                },
                            )
                            val downloadBlockedAsLive =
                                uiState.songUIState.isLive &&
                                    uiState.songUIState.downloadState == DownloadState.STATE_NOT_DOWNLOADED
                            IosMenuRow(
                                label = stringResource(
                                    if (downloadBlockedAsLive) {
                                        Res.string.download_disabled_live
                                    } else {
                                        when (uiState.songUIState.downloadState) {
                                            DownloadState.STATE_NOT_DOWNLOADED -> Res.string.download
                                            DownloadState.STATE_DOWNLOADING -> Res.string.cancel_download
                                            DownloadState.STATE_DOWNLOADED -> Res.string.remove_download
                                            DownloadState.STATE_PREPARING -> Res.string.cancel_download
                                            else -> Res.string.download
                                        }
                                    },
                                ),
                                icon = when (uiState.songUIState.downloadState) {
                                    DownloadState.STATE_NOT_DOWNLOADED -> SimpIcons.DownloadForOfflineOutlined
                                    DownloadState.STATE_DOWNLOADING -> SimpIcons.Downloading
                                    DownloadState.STATE_DOWNLOADED -> SimpIcons.DownloadForOffline
                                    DownloadState.STATE_PREPARING -> SimpIcons.Downloading
                                    else -> SimpIcons.DownloadForOfflineOutlined
                                },
                                iconTint = if (uiState.songUIState.downloadState == DownloadState.STATE_DOWNLOADED) {
                                    Color(0xFF00A0CB)
                                } else {
                                    null
                                },
                                enabled = !downloadBlockedAsLive,
                                colors = menuColors,
                                onClick = {
                                    viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.Download)
                                    dismissOverlay()
                                },
                            )

                            // Group 3: Navigate & Info
                            if (startsGroup()) IosMenuSeparator(menuColors)
                            val album = uiState.songUIState.album
                            val albumSubtitle = album?.name?.takeIf { it.isNotBlank() }
                            IosMenuRow(
                                label = stringResource(
                                    when {
                                        album == null -> Res.string.no_album
                                        else -> Res.string.album
                                    },
                                ),
                                description = albumSubtitle,
                                icon = SimpIcons.Album,
                                enabled = album != null,
                                colors = menuColors,
                                onClick = {
                                    album?.id?.let { id ->
                                        dismissOverlay()
                                        onNavigateToOtherScreen()
                                        navController.navigate(AlbumDestination(browseId = id))
                                    }
                                },
                            )
                            IosMenuRow(
                                label = stringResource(Res.string.artists),
                                description = artistSubtitle,
                                icon = SimpIcons.PeopleAlt,
                                colors = menuColors,
                                onClick = {
                                    closeForSubSheet()
                                    artist = true
                                },
                            )
                            if (onAddLyrics != null) {
                                IosMenuRow(
                                    label = stringResource(Res.string.add_lyrics),
                                    icon = SimpIcons.Edit,
                                    colors = menuColors,
                                    onClick = {
                                        dismissOverlay()
                                        onAddLyrics()
                                    },
                                )
                            }
                            IosMenuRow(
                                label = "Track Credits",
                                icon = SimpIcons.Info,
                                colors = menuColors,
                                onClick = {
                                    viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.LoadTrackCredits)
                                    closeForSubSheet()
                                    showTrackCredits = true
                                },
                            )

                            // Group 4: Player Extras (Sleep timer & Speed/Pitch)
                            if (setSleepTimerEnable) {
                                if (startsGroup()) IosMenuSeparator(menuColors)
                                val sleepTimerState = uiState.sleepTimer
                                val isEndOfSong = sleepTimerState.timeRemaining == -1
                                val isRunning = sleepTimerState.timeRemaining > 0 || isEndOfSong
                                IosMenuRow(
                                    label = if (isRunning) {
                                        if (isEndOfSong) {
                                            stringResource(Res.string.sleep_timer_end_of_song)
                                        } else {
                                            stringResource(Res.string.sleep_timer, sleepTimerState.timeRemaining.toString())
                                        }
                                    } else {
                                        stringResource(Res.string.sleep_timer_off)
                                    },
                                    icon = SimpIcons.AccessAlarm,
                                    iconTint = if (isRunning) seed else null,
                                    labelColor = if (isRunning) seed else null,
                                    colors = menuColors,
                                    onClick = {
                                        closeForSubSheet()
                                        if (isRunning) sleepTimerWarning = true else sleepTimer = true
                                    },
                                )
                                IosMenuRow(
                                    label = stringResource(
                                        if (crossfadeEnabled != DataStoreManager.TRUE) {
                                            Res.string.playback_speed_pitch
                                        } else {
                                            Res.string.playback_speed_pitch_disabled
                                        },
                                    ),
                                    icon = SimpIcons.Speed,
                                    enabled = crossfadeEnabled != DataStoreManager.TRUE,
                                    colors = menuColors,
                                    onClick = {
                                        closeForSubSheet()
                                        changePlaybackSpeedPitch = true
                                    },
                                )
                            }

                            // Group 5: Taste / Feedback
                            if (uiState.songUIState.videoId.isNotBlank()) {
                                if (startsGroup()) IosMenuSeparator(menuColors)
                                IosMenuRow(
                                    label = stringResource(Res.string.brain_not_interested_song),
                                    icon = SimpIcons.ThumbDownOutline,
                                    colors = menuColors,
                                    onClick = {
                                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.NotInterestedTrack)
                                        dismissOverlay()
                                    },
                                )
                                val vetoArtist = uiState.songUIState.listArtists.firstOrNull { !it.id.isNullOrBlank() }
                                if (vetoArtist != null) {
                                    IosMenuRow(
                                        label = stringResource(Res.string.brain_hide_artist_from_home, vetoArtist.name),
                                        icon = SimpIcons.MusicOff,
                                        colors = menuColors,
                                        onClick = {
                                            viewModel.onUIEvent(
                                                NowPlayingBottomSheetUIEvent.NotInterestedArtist(
                                                    artistId = vetoArtist.id.orEmpty(),
                                                    artistName = vetoArtist.name,
                                                ),
                                            )
                                            dismissOverlay()
                                        },
                                    )
                                }
                            }
                        },
                    ),
                )
            } else {
                overlayController.dismiss(entryId)
            }
            onDispose {
                overlayController.dismiss(entryId)
            }
        }
    } else if (isBottomSheetVisible && !hasChildSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = modelBottomSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .heightIn(max = (getScreenSizeInfo().hDP * 0.85f).dp),
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Card(
                        modifier =
                            Modifier
                                .width(32.dp)
                                .height(4.dp),
                        colors =
                            CardDefaults.cardColors().copy(
                                containerColor = rememberSurfaceDarkColors().handle,
                            ),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val thumb = uiState.songUIState.thumbnails
                        AsyncImage(
                            model =
                                ImageRequest
                                    .Builder(LocalPlatformContext.current)
                                    .data(thumb)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .diskCacheKey(thumb)
                                    .crossfade(550)
                                    .build(),
                            placeholder = rememberHolderPainter(),
                            error = rememberHolderPainter(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .align(Alignment.CenterVertically)
                                    .size(44.dp)
                                    .clip(ArtworkShape),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = uiState.songUIState.title,
                                style = typo().labelSmall,
                                // typo() bakes a colour into the style, computed from the app's own
                                // scheme — on this always-dark sheet that reads as washed out next
                                // to the ActionButton rows below, which take their colour from here.
                                color = rememberSurfaceDarkColors().content,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .wrapContentHeight(Alignment.CenterVertically)
                                        .basicMarquee(animationMode = MarqueeAnimationMode.Immediately)
                                        .focusable(),
                            )
                            Text(
                                text =
                                    uiState.songUIState.listArtists
                                        .toListName()
                                        .connectArtists(),
                                style = typo().bodySmall,
                                color = rememberSurfaceDarkColors().subtitle,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .wrapContentHeight(Alignment.CenterVertically)
                                        .basicMarquee(animationMode = MarqueeAnimationMode.Immediately)
                                        .focusable(),
                            )
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        thickness = 1.dp,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    if (queuePosition != null) {
                        QueueItemActions(position = queuePosition, onDone = hideModalBottomSheet)
                    }
                    Crossfade(targetState = onDelete != null) {
                        if (it) {
                            ActionButton(
                                icon = SimpIcons.Delete,
                                text = Res.string.delete_song_from_playlist,
                            ) {
                                hideModalBottomSheet()
                                onDelete?.invoke()
                            }
                        }
                    }
                    Crossfade(targetState = onHideFromBlend != null) {
                        if (it) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            hideModalBottomSheet()
                                            onHideFromBlend?.invoke()
                                        }.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Icon(
                                    imageVector = SimpIcons.VisibilityOff,
                                    contentDescription = "Hide from Blend",
                                )
                                Text(
                                    text = "Hide from Blend",
                                    style = typo().labelLarge,
                                )
                            }
                        }
                    }
                    Crossfade(targetState = onLibraryDelete != null) {
                        if (it) {
                            ActionButton(
                                icon = SimpIcons.Delete,
                                text = Res.string.delete,
                            ) {
                                hideModalBottomSheet()
                                onLibraryDelete?.invoke()
                            }
                        }
                    }
                    if (onRemoveFromCache != null) {
                        ActionButton(
                            icon = SimpIcons.Delete,
                            text = Res.string.remove_from_cache,
                        ) {
                            hideModalBottomSheet()
                            onRemoveFromCache()
                        }
                    }
                    CheckBoxActionButton(
                        defaultChecked = uiState.songUIState.liked,
                        isHeartIcon = true,
                        onChangeListener = {
                            viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.ToggleLike)
                        },
                    )
                    if (youTubeDislike != null) {
                        ActionButton(
                            icon = SimpIcons.ThumbDownOutline,
                            text =
                                when (youTubeDislike) {
                                    YouTubeDislikeState.DISLIKE -> Res.string.dislike_on_youtube
                                    YouTubeDislikeState.DISLIKING -> Res.string.disliking
                                    YouTubeDislikeState.DISLIKED -> Res.string.disliked
                                },
                            enable = youTubeDislike == YouTubeDislikeState.DISLIKE,
                        ) {
                            onYouTubeDislike(uiState.songUIState.videoId)
                        }
                    }
                    // A live broadcast has no file to keep. The row stays visible, disabled, so the
                    // reason can be read — the same way Add to queue says why it is blocked.
                    val downloadBlockedAsLive =
                        uiState.songUIState.isLive &&
                            uiState.songUIState.downloadState == DownloadState.STATE_NOT_DOWNLOADED
                    ActionButton(
                        icon =
                            when (uiState.songUIState.downloadState) {
                                DownloadState.STATE_NOT_DOWNLOADED -> SimpIcons.DownloadForOfflineOutlined
                                DownloadState.STATE_DOWNLOADING -> SimpIcons.Downloading
                                DownloadState.STATE_DOWNLOADED -> SimpIcons.DownloadForOffline
                                DownloadState.STATE_PREPARING -> SimpIcons.Downloading
                                else -> SimpIcons.DownloadForOfflineOutlined
                            },
                        // The old baseline_downloaded.xml carried #FF00A0CB baked in; the shared
                        // symbol is neutral, so the "done" state has to say the colour out loud.
                        iconColor =
                            if (uiState.songUIState.downloadState == DownloadState.STATE_DOWNLOADED) {
                                Color(0xFF00A0CB)
                            } else {
                                Color.Unspecified
                            },
                        // The row names what a tap does rather than the state: the icon already
                        // shows the state, and a label that only repeated it hid the one place a
                        // single download could be removed (#2176).
                        text =
                            if (downloadBlockedAsLive) {
                                Res.string.download_disabled_live
                            } else {
                                when (uiState.songUIState.downloadState) {
                                    DownloadState.STATE_NOT_DOWNLOADED -> Res.string.download
                                    DownloadState.STATE_DOWNLOADING -> Res.string.cancel_download
                                    DownloadState.STATE_DOWNLOADED -> Res.string.remove_download
                                    DownloadState.STATE_PREPARING -> Res.string.cancel_download
                                    else -> Res.string.download
                                }
                            },
                        enable = !downloadBlockedAsLive,
                    ) {
                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.Download)
                    }
                    ActionButton(
                        icon = SimpIcons.PlaylistAdd,
                        text = Res.string.add_to_a_playlist,
                    ) {
                        viewModel.resetPlaylists()
                        addToAPlaylist = true
                    }
                    // A queue row is already in the queue: its own rows above move it instead.
                    if (queuePosition == null) {
                        val addToQueueBlock = rememberAddToQueueBlock()
                        // Blocked (radio/endless queue): appending has no end to land on, so
                        // the Add button becomes Play next instead of a disabled dead end —
                        // the same reroute the song-row swipe already does. The dedicated
                        // Play next button above would duplicate it, so it hides then.
                        if (addToQueueBlock == null) {
                            ActionButton(
                                icon = SimpIcons.PlayCircle,
                                text = Res.string.play_next,
                            ) {
                                viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.PlayNext)
                            }
                        }
                        ActionButton(
                            icon = if (addToQueueBlock != null) SimpIcons.PlayCircle else SimpIcons.QueueMusic,
                            text = if (addToQueueBlock != null) Res.string.play_next else addToQueueBlock.addToQueueLabel(),
                            enable = true,
                        ) {
                            viewModel.onUIEvent(
                                if (addToQueueBlock != null) {
                                    NowPlayingBottomSheetUIEvent.PlayNext
                                } else {
                                    NowPlayingBottomSheetUIEvent.AddToQueue
                                },
                            )
                        }
                    }
                    ActionButton(
                        icon = SimpIcons.PeopleAlt,
                        text = Res.string.artists,
                    ) {
                        artist = true
                    }
                    ActionButton(
                        icon = SimpIcons.Album,
                        // Three states, not two. A track can carry an album ID with no title: the
                        // row it was parsed from links an album but never spells its name out.
                        // That case still navigates, so it must not read "No album" — but the name
                        // is genuinely unknown, so fall back to the generic label rather than
                        // showing a blank row. The parser deliberately leaves the name empty
                        // instead of inventing one, because a made-up title would travel out to
                        // MediaSession and into external scrobblers.
                        text =
                            when {
                                uiState.songUIState.album == null -> Res.string.no_album
                                uiState.songUIState.album
                                    ?.name
                                    .isNullOrBlank() -> Res.string.album
                                else -> null
                            },
                        textString =
                            uiState.songUIState.album
                                ?.name
                                ?.takeIf { it.isNotBlank() },
                        enable = uiState.songUIState.album != null,
                    ) {
                        uiState.songUIState.album?.id?.let { id ->
                            onNavigateToOtherScreen()
                            navController.navigate(AlbumDestination(browseId = id))
                        }
                    }
                    ActionButton(
                        icon = SimpIcons.Sensors,
                        text = Res.string.start_radio,
                    ) {
                        viewModel.onUIEvent(
                            NowPlayingBottomSheetUIEvent.StartRadio(
                                videoId = uiState.songUIState.videoId,
                                name = "\"${uiState.songUIState.title}\" ${runBlocking { getString(Res.string.radio) }}",
                            ),
                        )
                        hideModalBottomSheet()
                    }
                    if (onAddLyrics != null) {
                        ActionButton(
                            icon = SimpIcons.Edit,
                            text = Res.string.add_lyrics,
                        ) {
                            hideModalBottomSheet()
                            onAddLyrics()
                        }
                    }
                    Crossfade(targetState = setSleepTimerEnable) {
                        val sleepTimerState = uiState.sleepTimer
                        if (it) {
                            // timeRemaining > 0 → countdown mode, -1 → end-of-song mode, 0 → off
                            val isEndOfSong = sleepTimerState.timeRemaining == -1
                            val isRunning = sleepTimerState.timeRemaining > 0 || isEndOfSong
                            Crossfade(targetState = isRunning) { running ->
                                if (running) {
                                    ActionButton(
                                        icon = SimpIcons.AccessAlarm,
                                        textString =
                                            if (isEndOfSong) {
                                                stringResource(Res.string.sleep_timer_end_of_song)
                                            } else {
                                                stringResource(Res.string.sleep_timer, sleepTimerState.timeRemaining.toString())
                                            },
                                        text = null,
                                        textColor = seed,
                                        iconColor = seed,
                                    ) {
                                        sleepTimerWarning = true
                                    }
                                } else {
                                    ActionButton(
                                        icon = SimpIcons.AccessAlarm,
                                        text = Res.string.sleep_timer_off,
                                    ) {
                                        sleepTimer = true
                                    }
                                }
                            }
                        }
                    }
                    Crossfade(targetState = setSleepTimerEnable) {
                        if (it) {
                            ActionButton(
                                icon = SimpIcons.Speed,
                                text =
                                    if (crossfadeEnabled != DataStoreManager.TRUE) {
                                        Res.string.playback_speed_pitch
                                    } else {
                                        Res.string.playback_speed_pitch_disabled
                                    },
                                enable = crossfadeEnabled != DataStoreManager.TRUE,
                            ) {
                                changePlaybackSpeedPitch = true
                            }
                        }
                    }
                    if (uiState.songUIState.videoId.isNotBlank()) {
                        ActionButton(
                            icon = SimpIcons.ThumbDownOutline,
                            text = Res.string.brain_not_interested_song,
                        ) {
                            viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.NotInterestedTrack)
                            hideModalBottomSheet()
                        }
                        val vetoArtist = uiState.songUIState.listArtists.firstOrNull { !it.id.isNullOrBlank() }
                        if (vetoArtist != null) {
                            ActionButton(
                                icon = SimpIcons.MusicOff,
                                text = null,
                                textString = stringResource(Res.string.brain_hide_artist_from_home, vetoArtist.name),
                            ) {
                                viewModel.onUIEvent(
                                    NowPlayingBottomSheetUIEvent.NotInterestedArtist(
                                        artistId = vetoArtist.id.orEmpty(),
                                        artistName = vetoArtist.name,
                                    ),
                                )
                                hideModalBottomSheet()
                            }
                        }
                    }
                    ActionButton(
                        icon = SimpIcons.Info,
                        text = null,
                        textString = "Track Credits",
                    ) {
                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.LoadTrackCredits)
                        showTrackCredits = true
                    }
                    ActionButton(
                        icon = SimpIcons.Share,
                        text = Res.string.share,
                    ) {
                        viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.Share)
                    }
                    EndOfModalBottomSheet()
                }
            }
        }
    }
}

/**
 * Why Add to queue is unavailable for the queue playing now, or null when it is not; see
 * [addToQueueBlock]. Each sheet reads it itself, so every Add to queue button follows the same rule
 * without its screen having to pass anything in.
 */
@Composable
fun rememberAddToQueueBlock(): AddToQueueBlock? {
    val stateReader = koinInject<PlaybackStateReader>()
    val dataStoreManager = koinInject<DataStoreManager>()
    val queueState by stateReader.queueState.collectAsStateWithLifecycle()
    val endlessQueueFlow =
        remember(dataStoreManager) {
            dataStoreManager.endlessQueue.map { it == DataStoreManager.TRUE }
        }
    val endlessQueue by endlessQueueFlow.collectAsStateWithLifecycle(false)
    return queueState.queueData.addToQueueBlock(endlessQueue)
}

/**
 * The Add to queue label, with the reason in brackets while it is blocked. With nothing queued it
 * reads "Create a new queue and add to play", since adding there starts a new queue and plays it (#2596).
 */
@Composable
fun AddToQueueBlock?.addToQueueLabel(): StringResource {
    val queueState by koinInject<PlaybackStateReader>().queueState.collectAsStateWithLifecycle()
    return when (this) {
        null -> if (queueState.queueData?.data?.listTracks.isNullOrEmpty()) Res.string.create_new_queue_and_play else Res.string.add_to_queue
        AddToQueueBlock.RADIO -> Res.string.add_to_queue_disabled_radio
        AddToQueueBlock.ENDLESS_QUEUE -> Res.string.add_to_queue_disabled_endless
    }
}

@Composable
fun ActionButton(
    icon: ImageVector,
    text: StringResource?,
    textString: String? = null,
    textColor: Color? = null,
    iconColor: Color = Color.Unspecified,
    enable: Boolean = true,
    onClick: () -> Unit,
) {
    val c = rememberSurfaceDarkColors()
    val resolvedIconColor = if (iconColor == Color.Unspecified) c.content else iconColor
    val labelText = if (text != null) stringResource(text) else textString ?: ""
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    if (!enable) disabled()
                }
                .then(
                    if (enable) Modifier.clickable { onClick.invoke() } else Modifier.greyScale(),
                ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            Image(
                imageVector = icon,
                contentDescription = null,
                modifier =
                    Modifier
                        .wrapContentSize(Alignment.Center)
                        .padding(12.dp),
                colorFilter =
                    if (enable) {
                        ColorFilter.tint(resolvedIconColor)
                    } else {
                        ColorFilter.tint(c.disabled)
                    },
            )
            Text(
                text = labelText,
                style = typo().labelSmall,
                color = if (enable) textColor ?: c.content else c.disabled,
                modifier =
                    Modifier
                        .padding(start = 10.dp)
                        .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}

@Composable
fun CheckBoxActionButton(
    defaultChecked: Boolean,
    isHeartIcon: Boolean,
    onChangeListener: (checked: Boolean) -> Unit,
) {
    var stateChecked by remember { mutableStateOf(defaultChecked) }
    val likedLabel = stringResource(Res.string.liked)
    val likeLabel = stringResource(Res.string.like)
    val stateLabel = if (stateChecked) likedLabel else likeLabel
    val clickLabel = if (stateChecked) likeLabel else likedLabel
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = if (stateChecked) ToggleableState.On else ToggleableState.Off
                    stateDescription = stateLabel
                }
                .clickable(onClickLabel = clickLabel) {
                    stateChecked = !stateChecked
                    onChangeListener(stateChecked)
                },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .padding(horizontal = 20.dp)
                    .fillMaxWidth(),
        ) {
            Box(Modifier.padding(10.dp)) {
                if (isHeartIcon) {
                    HeartCheckBox(checked = stateChecked, size = 30)
                } else {
                    Crossfade(
                        targetState = stateChecked,
                        animationSpec = motionSpec(tween()),
                    ) {
                        if (it) {
                            Icon(SimpIcons.CheckCircle, null)
                        } else {
                            Icon(SimpIcons.AddCircleOutline, null)
                        }
                    }
                }
            }
            Text(
                text = stateLabel,
                style = typo().labelSmall,
                // Matches [ActionButton], which this sits directly above in every sheet that uses
                // both — without it the label alone falls back to the colour typo() carries.
                color = rememberSurfaceDarkColors().content,
                modifier =
                    Modifier
                        .padding(start = 10.dp)
                        .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}

@Composable
fun HeartCheckBox(
    size: Int = 24,
    checked: Boolean,
    tint: Color = rememberSurfaceDarkColors().content,
    onStateChange: (() -> Unit)? = null,
) {
    val burstState = rememberHeartBurstState()
    val reduceMotion = LocalReduceMotion.current
    val likedLabel = stringResource(Res.string.liked)
    val likeLabel = stringResource(Res.string.like)
    val interactiveModifier =
        if (onStateChange != null) {
            Modifier
                .semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                    stateDescription = if (checked) likedLabel else likeLabel
                }
                .clickable(onClickLabel = if (checked) likeLabel else likedLabel) {
                    // Judged at TAP time: tapping an unchecked heart is a like. Firing from the
                    // tap — not from watching `checked` — is what keeps a track change onto an
                    // already-liked song from celebrating a like nobody gave.
                    if (!checked && !reduceMotion) burstState.fire()
                    onStateChange.invoke()
                }
        } else {
            Modifier
        }
    Box(
        modifier =
            Modifier
                .size(size.dp)
                // Before .clip: the burst draws outside the button bounds and the circle clip
                // would trim it to the heart's own circle.
                .heartBurst(burstState)
                .clip(CircleShape)
                .then(interactiveModifier),
    ) {
        Crossfade(
            targetState = checked,
            animationSpec = motionSpec(tween()),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (it) {
                Image(
                    painter = painterResource(Res.drawable.baseline_favorite_24),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                )
            } else {
                Image(
                    imageVector = SimpIcons.FavoriteBorder,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    colorFilter = ColorFilter.tint(tint),
                )
            }
        }
    }
}

@ExperimentalMaterial3Api
@Composable
fun PlaybackSpeedPitchBottomSheet(
    onDismiss: () -> Unit,
    playbackSpeed: Float,
    pitch: Int,
    onSet: (playbackSpeed: Float, pitch: Int) -> Unit,
) {
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Card(
                    modifier = Modifier.width(40.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                    shape = RoundedCornerShape(50),
                ) {}
                Spacer(modifier = Modifier.height(16.dp))
                // Playback Speed row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        imageVector = SimpIcons.Speed,
                        contentDescription = stringResource(Res.string.playback_speed),
                        modifier = Modifier.size(24.dp),
                        colorFilter = ColorFilter.tint(rememberSurfaceDarkColors().subtitle),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            val newSpeed = (kotlin.math.floor((playbackSpeed - 0.1f) * 10f) / 10f).coerceIn(0.2f, 2f)
                            onSet(
                                newSpeed,
                                pitch,
                            )
                        },
                    ) {
                        Icon(
                            SimpIcons.Remove,
                            contentDescription = "Decrease speed",
                            tint = rememberSurfaceDarkColors().subtitle,
                        )
                    }
                    Text(
                        text = "x${String.format("%.1f", playbackSpeed)}",
                        style = typo().titleMedium,
                        color = rememberSurfaceDarkColors().subtitle,
                        modifier = Modifier.widthIn(min = 60.dp),
                        textAlign = TextAlign.Center,
                    )
                    IconButton(
                        onClick = {
                            val newSpeed = (kotlin.math.floor((playbackSpeed + 0.1f) * 10f) / 10f).coerceIn(0.2f, 2f)
                            onSet(
                                newSpeed,
                                pitch,
                            )
                        },
                    ) {
                        Icon(
                            SimpIcons.Add,
                            contentDescription = "Increase speed",
                            tint = rememberSurfaceDarkColors().subtitle,
                        )
                    }
                }
                // Shown on every platform. It used to be hidden on Desktop because LibVLC had no
                // independent pitch control, but that backend is long gone — mpv shifts pitch with
                // its rubberband filter. The control is still locked out while crossfade is on,
                // handled by the caller: crossfade owns mpv's filter chain and the two would fight
                // over it.
                run {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            SimpIcons.Tune,
                            contentDescription = stringResource(Res.string.pitch),
                            modifier = Modifier.size(24.dp),
                            tint = rememberSurfaceDarkColors().subtitle,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                val newPitch = (pitch - 1).coerceIn(-12, 12)
                                onSet(playbackSpeed, newPitch)
                            },
                        ) {
                            Icon(
                                SimpIcons.Remove,
                                contentDescription = "Decrease pitch",
                                tint = rememberSurfaceDarkColors().subtitle,
                            )
                        }
                        Text(
                            text = "$pitch",
                            style = typo().titleMedium,
                            color = rememberSurfaceDarkColors().subtitle,
                            modifier = Modifier.widthIn(min = 60.dp),
                            textAlign = TextAlign.Center,
                        )
                        IconButton(
                            onClick = {
                                val newPitch = (pitch + 1).coerceIn(-12, 12)
                                onSet(playbackSpeed, newPitch)
                            },
                        ) {
                            Icon(
                                SimpIcons.Add,
                                contentDescription = "Increase pitch",
                                tint = rememberSurfaceDarkColors().subtitle,
                            )
                        }
                    }
                }
                EndOfModalBottomSheet()
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// REDESIGNED SleepTimerBottomSheet
// Quick presets (5, 10, 15, 30, 45 min, 1 hour) + End of Song + Custom input
// Passes END_OF_SONG_SENTINEL (Int.MAX_VALUE) for "End of Song" option.
// ─────────────────────────────────────────────────────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerBottomSheet(
    onDismiss: () -> Unit,
    onSetTimer: (minutes: Int) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // -1 = nothing selected, Int.MAX_VALUE = End of Song, else = minutes
    var selectedPreset by rememberSaveable { mutableIntStateOf(-1) }
    var showCustomInput by rememberSaveable { mutableStateOf(false) }
    var customMinutes by rememberSaveable { mutableStateOf("") }

    data class Preset(
        val label: String,
        val minutes: Int,
    )

    val presets =
        listOf(
            Preset("5 min", 5),
            Preset("10 min", 10),
            Preset("15 min", 15),
            Preset("30 min", 30),
            Preset("45 min", 45),
            Preset("1 hour", 60),
        )

    // Whether the Set button should be enabled
    val isSetEnabled =
        when {
            selectedPreset == END_OF_SONG_SENTINEL -> true
            selectedPreset > 0 && !showCustomInput -> true
            showCustomInput && (customMinutes.toIntOrNull() ?: 0) > 0 -> true
            else -> false
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                // Drag handle
                Card(
                    modifier = Modifier.width(40.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().disabled),
                    shape = RoundedCornerShape(50),
                ) {}

                Spacer(modifier = Modifier.height(16.dp))

                // Title row with alarm icon
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        imageVector = SimpIcons.AccessAlarm,
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(seed),
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(Res.string.sleep_timer_off),
                        style = typo().titleMedium,
                        color = rememberSurfaceDarkColors().content,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ── Preset grid: 3 columns × 2 rows ──────────────────────
                val presetRows = presets.chunked(3)
                presetRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { preset ->
                            val isSelected = selectedPreset == preset.minutes && !showCustomInput
                            OutlinedButton(
                                onClick = {
                                    selectedPreset = preset.minutes
                                    showCustomInput = false
                                    customMinutes = ""
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors =
                                    ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (isSelected) seed.copy(alpha = 0.15f) else Color.Transparent,
                                    ),
                                border =
                                    BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) seed else rememberSurfaceDarkColors().disabled,
                                    ),
                                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Text(
                                    text = preset.label,
                                    style = typo().bodySmall,
                                    color = if (isSelected) seed else rememberSurfaceDarkColors().subtitle,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // ── End of Song + Custom row ─────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // End of Song
                    val isEndSelected = selectedPreset == END_OF_SONG_SENTINEL && !showCustomInput
                    OutlinedButton(
                        onClick = {
                            selectedPreset = END_OF_SONG_SENTINEL
                            showCustomInput = false
                            customMinutes = ""
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isEndSelected) seed.copy(alpha = 0.15f) else Color.Transparent,
                            ),
                        border =
                            BorderStroke(
                                width = if (isEndSelected) 1.5.dp else 1.dp,
                                color = if (isEndSelected) seed else rememberSurfaceDarkColors().disabled,
                            ),
                        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp),
                    ) {
                        Text(
                            text = "End of song",
                            style = typo().bodySmall,
                            color = if (isEndSelected) seed else rememberSurfaceDarkColors().subtitle,
                            fontWeight = if (isEndSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }

                    // Custom
                    val isCustomSelected = showCustomInput
                    OutlinedButton(
                        onClick = {
                            showCustomInput = true
                            selectedPreset = -1
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isCustomSelected) seed.copy(alpha = 0.15f) else Color.Transparent,
                            ),
                        border =
                            BorderStroke(
                                width = if (isCustomSelected) 1.5.dp else 1.dp,
                                color = if (isCustomSelected) seed else rememberSurfaceDarkColors().disabled,
                            ),
                        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp),
                    ) {
                        Text(
                            text = "Custom",
                            style = typo().bodySmall,
                            color = if (isCustomSelected) seed else rememberSurfaceDarkColors().subtitle,
                            fontWeight = if (isCustomSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }

                // ── Custom input (animated expand) ───────────────────────
                AnimatedVisibility(visible = showCustomInput) {
                    Column {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = customMinutes,
                            onValueChange = { value ->
                                if (value.all { it.isDigit() } && value.length <= 4) {
                                    customMinutes = value
                                }
                            },
                            label = {
                                Text(
                                    text = stringResource(Res.string.sleep_minutes),
                                    style = typo().bodySmall,
                                )
                            },
                            suffix = {
                                Text(
                                    text = "min",
                                    style = typo().bodySmall,
                                    color = rememberSurfaceDarkColors().disabled,
                                )
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ── Set button ───────────────────────────────────────────
                Button(
                    onClick = {
                        when {
                            selectedPreset == END_OF_SONG_SENTINEL -> {
                                onSetTimer(END_OF_SONG_SENTINEL)
                                coroutineScope.launch {
                                    modelBottomSheetState.hide()
                                    onDismiss()
                                }
                            }
                            showCustomInput -> {
                                val mins = customMinutes.toIntOrNull() ?: 0
                                if (mins > 0) {
                                    onSetTimer(mins)
                                    coroutineScope.launch {
                                        modelBottomSheetState.hide()
                                        onDismiss()
                                    }
                                } else {
                                    showToast(
                                        runBlocking { getString(Res.string.sleep_timer_set_error) },
                                        ToastGravity.Bottom,
                                    )
                                }
                            }
                            selectedPreset > 0 -> {
                                onSetTimer(selectedPreset)
                                coroutineScope.launch {
                                    modelBottomSheetState.hide()
                                    onDismiss()
                                }
                            }
                            else -> {
                                showToast(
                                    runBlocking { getString(Res.string.sleep_timer_set_error) },
                                    ToastGravity.Bottom,
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = seed,
                            disabledContainerColor = seed.copy(alpha = 0.3f),
                        ),
                    enabled = isSetEnabled,
                ) {
                    Text(
                        text = stringResource(Res.string.set),
                        style = typo().labelSmall,
                        color = rememberSurfaceDarkColors().content,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                EndOfModalBottomSheet()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistModalBottomSheet(
    isBottomSheetVisible: Boolean,
    listLocalPlaylist: List<LocalPlaylistEntity>,
    listYouTubePlaylist: List<PlaylistsResult>,
    videoId: String? = null,
    onClick: (LocalPlaylistEntity) -> Unit,
    onYTPlaylistClick: (PlaylistsResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val hideModalBottomSheet: () -> Unit =
        {
            coroutineScope.launch {
                modelBottomSheetState.hide()
                onDismiss()
            }
        }
    if (isBottomSheetVisible) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = modelBottomSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier =
                    Modifier
                        .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                        .fillMaxWidth()
                        .wrapContentHeight(),
                shape = BottomSheetDefaults.ExpandedShape,
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier =
                        Modifier
                            .padding(horizontal = 10.dp)
                            // The sheet is handed no insets, so nothing else lifts the list above the keyboard.
                            // Navigation bars are left out: EndOfModalBottomSheet already pads for them.
                            .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars)),
                ) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Card(
                        modifier = Modifier.width(60.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(5.dp))

                    var query by remember { mutableStateOf("") }
                    var isSearchFocused by remember { mutableStateOf(false) }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = typo().labelSmall.copy(color = rememberSurfaceDarkColors().content),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 4.dp)
                                .height(40.dp)
                                .clip(CircleShape)
                                .background(rememberSurfaceDarkColors().content.copy(alpha = 0.08f))
                                .onFocusChanged { focusState ->
                                    isSearchFocused = focusState.isFocused
                                    // A half-open sheet would leave the results under the keyboard.
                                    if (focusState.isFocused) coroutineScope.launch { modelBottomSheetState.expand() }
                                },
                        decorationBox = { innerTextField ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Spacer(modifier = Modifier.width(12.dp))
                                Icon(
                                    imageVector = SimpIcons.Search,
                                    contentDescription = null,
                                    tint = rememberSurfaceDarkColors().subtitle,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (query.isEmpty()) {
                                        Text(
                                            text = stringResource(Res.string.search),
                                            style = typo().labelSmall,
                                            color = rememberSurfaceDarkColors().subtitle,
                                        )
                                    }
                                    innerTextField()
                                }
                                if (query.isEmpty()) {
                                    Spacer(modifier = Modifier.width(12.dp))
                                } else {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(
                                            imageVector = SimpIcons.Close,
                                            contentDescription = "Clear",
                                            tint = rememberSurfaceDarkColors().subtitle,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        },
                    )

                    val chipRowState = rememberScrollState()
                    var isYouTubePlaylistClicked by remember { mutableStateOf(false) }
                    if (listYouTubePlaylist.isNotEmpty()) {
                        Row(
                            modifier =
                                Modifier
                                    .horizontalScroll(chipRowState)
                                    .padding(horizontal = 12.dp)
                                    .padding(vertical = 8.dp)
                                    .background(Color.Transparent),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Chip(
                                isAnimated = false,
                                isSelected = !isYouTubePlaylistClicked,
                                text = stringResource(Res.string.your_playlists),
                                onClick = { isYouTubePlaylistClicked = false },
                            )
                            Chip(
                                isAnimated = false,
                                isSelected = isYouTubePlaylistClicked,
                                text = stringResource(Res.string.your_youtube_playlists),
                                onClick = { isYouTubePlaylistClicked = true },
                            )
                        }
                    }

                    val keyword = query.trim()
                    val shownLocalPlaylist =
                        remember(listLocalPlaylist, keyword) { listLocalPlaylist.filter { it.title.contains(keyword, ignoreCase = true) } }
                    val shownYouTubePlaylist =
                        remember(listYouTubePlaylist, keyword) { listYouTubePlaylist.filter { it.title.contains(keyword, ignoreCase = true) } }
                    // While searching, the list takes the rest of the sheet. Otherwise the sheet resizes with every
                    // keystroke and drags the field along with it.
                    val listModifier = if (isSearchFocused || query.isNotEmpty()) Modifier.weight(1f) else Modifier
                    if ((shownLocalPlaylist.isEmpty() && !isYouTubePlaylistClicked) ||
                        (shownYouTubePlaylist.isEmpty() && isYouTubePlaylistClicked)
                    ) {
                        val tabHasPlaylists =
                            if (isYouTubePlaylistClicked) listYouTubePlaylist.isNotEmpty() else listLocalPlaylist.isNotEmpty()
                        Text(
                            text = stringResource(if (tabHasPlaylists) Res.string.no_results_found else Res.string.no_playlist_found),
                            style = typo().labelSmall,
                            modifier = listModifier.padding(20.dp),
                            color = rememberSurfaceDarkColors().disabled,
                        )
                    } else {
                        Crossfade(isYouTubePlaylistClicked, modifier = listModifier) { clicked ->
                            if (clicked) {
                                LazyColumn {
                                    items(shownYouTubePlaylist, key = { it.browseId }) { playlist ->
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 3.dp)
                                                    .clickable(onClick = {
                                                        onYTPlaylistClick(playlist)
                                                        hideModalBottomSheet()
                                                    }),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(12.dp).align(Alignment.CenterStart),
                                            ) {
                                                Image(
                                                    imageVector = SimpIcons.PlaylistAdd,
                                                    contentDescription = "",
                                                    colorFilter = ColorFilter.tint(rememberSurfaceDarkColors().content),
                                                )
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Text(
                                                    text = playlist.title,
                                                    style = typo().labelSmall,
                                                    color = rememberSurfaceDarkColors().content,
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                LazyColumn {
                                    items(shownLocalPlaylist, key = { it.id }) { playlist ->
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 3.dp)
                                                    .clickable(
                                                        enabled = playlist.tracks?.contains(videoId) != true,
                                                        onClick = {
                                                            onClick(playlist)
                                                            hideModalBottomSheet()
                                                        },
                                                    ),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(12.dp).align(Alignment.CenterStart),
                                            ) {
                                                Crossfade(targetState = playlist.tracks?.contains(videoId) == true) {
                                                    if (it) {
                                                        Image(
                                                            imageVector = SimpIcons.Done,
                                                            contentDescription = "",
                                                            colorFilter = ColorFilter.tint(rememberSurfaceDarkColors().content),
                                                        )
                                                    } else {
                                                        Image(
                                                            imageVector = SimpIcons.PlaylistAdd,
                                                            contentDescription = "",
                                                            colorFilter = ColorFilter.tint(rememberSurfaceDarkColors().content),
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Text(
                                                    text = playlist.title,
                                                    style = typo().labelSmall,
                                                    color =
                                                        if (playlist.tracks?.contains(videoId) ==
                                                            true
                                                        ) {
                                                            rememberSurfaceDarkColors().disabled
                                                        } else {
                                                            rememberSurfaceDarkColors().content
                                                        },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    EndOfModalBottomSheet()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistModalBottomSheet(
    isBottomSheetVisible: Boolean,
    artists: List<Artist>,
    navController: NavController,
    onNavigateToOtherScreen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hideModalBottomSheet: () -> Unit =
        {
            coroutineScope.launch {
                modelBottomSheetState.hide()
                onDismiss()
            }
        }
    if (isBottomSheetVisible) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = modelBottomSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Card(
                        modifier = Modifier.width(60.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(5.dp))
                    LazyColumn {
                        items(artists, key = { it.id ?: it.name }) { artist ->
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val id = artist.id
                                            if (!id.isNullOrBlank()) {
                                                onNavigateToOtherScreen()
                                                navController.navigate(ArtistDestination(id))
                                            }
                                        },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(20.dp).align(Alignment.CenterStart),
                                ) {
                                    Image(
                                        imageVector = SimpIcons.PeopleAlt,
                                        contentDescription = "",
                                        colorFilter = ColorFilter.tint(rememberSurfaceDarkColors().content),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(text = artist.name, style = typo().labelSmall)
                                }
                            }
                        }
                        item { EndOfModalBottomSheet() }
                    }
                }
            }
        }
    }
}

@Composable
@ExperimentalMaterial3Api
fun PlaylistBottomSheet(
    onDismiss: () -> Unit,
    playlistId: String,
    playlistName: String,
    isYourYouTubePlaylist: Boolean,
    onEditTitle: (newTitle: String) -> Unit = {},
    onSaveToLocal: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    localPlaylistRepository: LocalPlaylistRepository = koinInject(),
) {
    val coroutineScope = rememberCoroutineScope()
    var isSavedToLocal by remember { mutableStateOf(false) }
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hideModalBottomSheet: () -> Unit =
        {
            coroutineScope.launch {
                modelBottomSheetState.hide()
                onDismiss()
            }
        }
    var showEditTitle by remember { mutableStateOf(false) }
    if (showEditTitle) {
        var newTitle by remember { mutableStateOf(playlistName) }
        val showEditTitleSheetState =
            rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val hideEditTitleBottomSheet: () -> Unit =
            {
                coroutineScope.launch {
                    showEditTitleSheetState.hide()
                    showEditTitle = false
                }
            }
        ModalBottomSheet(
            onDismissRequest = { showEditTitle = false },
            sheetState = showEditTitleSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Card(
                        modifier = Modifier.width(60.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(5.dp))
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { s -> newTitle = s },
                        label = { Text(text = stringResource(Res.string.title)) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    val playlistNameError = stringResource(Res.string.playlist_name_cannot_be_empty)
                    TextButton(
                        onClick = {
                            if (newTitle.isBlank()) {
                                showToast(playlistNameError, ToastGravity.Bottom)
                            } else {
                                onEditTitle(newTitle)
                                hideEditTitleBottomSheet()
                                hideModalBottomSheet()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().align(Alignment.CenterHorizontally),
                    ) {
                        Text(text = stringResource(Res.string.save))
                    }
                    EndOfModalBottomSheet()
                }
            }
        }
    }

    LaunchedEffect(true) {
        localPlaylistRepository.getAllLocalPlaylists().collect {
            isSavedToLocal = it.any { playlist -> playlist.youtubePlaylistId == playlistId }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(5.dp))
                Card(
                    modifier = Modifier.width(60.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                    shape = RoundedCornerShape(50),
                ) {}
                Spacer(modifier = Modifier.height(5.dp))
                if (onAddToQueue != null) {
                    val addToQueueBlock = rememberAddToQueueBlock()
                    // Blocked (radio/endless): onAddToQueue routes through addListToQueue,
                    // which plays a single track next and appends a whole list at the end —
                    // both work on a radio queue, so the button stays enabled instead of
                    // rendering as a disabled dead end.
                    ActionButton(
                        icon = SimpIcons.QueueMusic,
                        text = if (addToQueueBlock != null) Res.string.add_to_queue else addToQueueBlock.addToQueueLabel(),
                        enable = true,
                    ) {
                        onAddToQueue()
                        hideModalBottomSheet()
                    }
                }
                if (isYourYouTubePlaylist) {
                    ActionButton(icon = SimpIcons.Edit, text = Res.string.edit_title) {
                        showEditTitle = true
                    }
                    ActionButton(
                        icon =
                            if (isSavedToLocal) {
                                SimpIcons.SyncDisabled
                            } else {
                                SimpIcons.Sync
                            },
                        text =
                            if (isSavedToLocal) {
                                Res.string.saved_to_local_playlist
                            } else {
                                Res.string.save_to_local_playlist
                            },
                        enable = !isSavedToLocal,
                    ) {
                        onSaveToLocal.invoke()
                        hideModalBottomSheet()
                    }
                }
                val shareTitle = stringResource(Res.string.share)
                ActionButton(icon = SimpIcons.Share, text = Res.string.share) {
                    val url = "https://music.youtube.com/playlist?list=${playlistId.replaceFirst("VL", "")}"
                    shareUrl(shareTitle, url)
                }
                EndOfModalBottomSheet()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalPlaylistBottomSheet(
    isBottomSheetVisible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    ytPlaylistId: String? = null,
    onEditTitle: (newTitle: String) -> Unit,
    onEditThumbnail: (newThumbnailUri: String) -> Unit,
    onAddToQueue: () -> Unit,
    onSync: () -> Unit,
    onUpdatePlaylist: () -> Unit,
    onDelete: () -> Unit,
    isBlend: Boolean = false,
    onLeaveBlend: (() -> Unit)? = null,
) {
    val coroutineScope = rememberCoroutineScope()
    var showEditTitle by remember { mutableStateOf(false) }
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hideModalBottomSheet: () -> Unit =
        {
            coroutineScope.launch {
                modelBottomSheetState.hide()
                onDismiss()
            }
        }
    // The picked file is cropped before it is used. A cover slot is square, so an uncropped 16:9
    // photo would be squashed to fit — which is what it used to do.
    var imageAwaitingCrop by remember { mutableStateOf<ByteArray?>(null) }
    val resultLauncher =
        photoPickerResult { pickedUri ->
            pickedUri?.let { uri ->
                coroutineScope.launch { imageAwaitingCrop = readLocalImageBytes(uri) }
            }
        }
    imageAwaitingCrop?.let { bytes ->
        ImageCropperDialog(
            imageBytes = bytes,
            titleText = stringResource(Res.string.crop_cover),
            confirmText = stringResource(Res.string.save),
            cancelText = stringResource(Res.string.cancel),
            onDismiss = { imageAwaitingCrop = null },
            onCropped = { cropped ->
                imageAwaitingCrop = null
                coroutineScope.launch {
                    // Written into the app's own storage, NOT reused from the picker's uri: that
                    // one still points at the original uncropped file, and on Android the read
                    // permission granted for it does not outlive the process.
                    // Named after the CONTENT, not the clock. A fixed name would be overwritten
                    // in place and Coil, which caches by url, would keep showing the previous
                    // cover; a timestamp would leave a new file behind every time the user
                    // re-picked the same picture. Hashing gives a fresh name for a new image and
                    // the same name for the same one.
                    persistPickedImage(cropped, "cover_${cropped.contentHashCode().toUInt()}.jpg")
                        ?.let(onEditThumbnail)
                }
            },
        )
    }
    if (showEditTitle) {
        var newTitle by remember { mutableStateOf(title) }
        val showEditTitleSheetState =
            rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val hideEditTitleBottomSheet: () -> Unit =
            {
                coroutineScope.launch {
                    showEditTitleSheetState.hide()
                    showEditTitle = false
                }
            }
        ModalBottomSheet(
            onDismissRequest = { showEditTitle = false },
            sheetState = showEditTitleSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Card(
                        modifier = Modifier.width(60.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(5.dp))
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { s -> newTitle = s },
                        label = { Text(text = stringResource(Res.string.title)) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    val playlistNameError = stringResource(Res.string.playlist_name_cannot_be_empty)
                    TextButton(
                        onClick = {
                            if (newTitle.isBlank()) {
                                showToast(playlistNameError, ToastGravity.Bottom)
                            } else {
                                onEditTitle(newTitle)
                                hideEditTitleBottomSheet()
                                hideModalBottomSheet()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().align(Alignment.CenterHorizontally),
                    ) {
                        Text(text = stringResource(Res.string.save))
                    }
                    EndOfModalBottomSheet()
                }
            }
        }
    }
    if (isBottomSheetVisible) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = modelBottomSheetState,
            containerColor = Color.Transparent,
            contentColor = Color.Transparent,
            dragHandle = null,
            scrimColor = Color.Black.copy(alpha = .5f),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            Card(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Card(
                        modifier = Modifier.width(60.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                    Spacer(modifier = Modifier.height(5.dp))
                    if (!isBlend) {
                        ActionButton(icon = SimpIcons.Edit, text = Res.string.edit_title) {
                            showEditTitle = true
                        }
                        ActionButton(icon = SimpIcons.AddPhotoAlternate, text = Res.string.edit_thumbnail) {
                            resultLauncher.launch()
                        }
                    }
                    val addToQueueBlock = rememberAddToQueueBlock()
                    // Blocked (radio/endless): onAddToQueue routes through addListToQueue,
                    // which plays a single track next and appends a whole list at the end —
                    // both work on a radio queue, so the button stays enabled instead of
                    // rendering as a disabled dead end.
                    ActionButton(
                        icon = SimpIcons.QueueMusic,
                        text = if (addToQueueBlock != null) Res.string.add_to_queue else addToQueueBlock.addToQueueLabel(),
                        enable = true,
                    ) {
                        onAddToQueue()
                    }
                    if (!isBlend) {
                        ActionButton(
                            icon =
                                if (ytPlaylistId != null) {
                                    SimpIcons.SyncDisabled
                                } else {
                                    SimpIcons.Sync
                                },
                            text =
                                if (ytPlaylistId != null) {
                                    Res.string.synced
                                } else {
                                    Res.string.sync
                                },
                        ) {
                            onSync()
                        }
                        ActionButton(
                            icon = SimpIcons.Update,
                            text = Res.string.update_playlist,
                            enable = (ytPlaylistId != null),
                        ) {
                            onUpdatePlaylist()
                        }
                        ActionButton(icon = SimpIcons.Delete, text = Res.string.delete_playlist) {
                            onDelete()
                            hideModalBottomSheet()
                        }
                    } else if (onLeaveBlend != null) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        hideModalBottomSheet()
                                        onLeaveBlend()
                                    }.padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(
                                imageVector = SimpIcons.Delete,
                                contentDescription = "Leave Blend",
                            )
                            Text(
                                text = "Leave Blend",
                                style = typo().labelLarge,
                            )
                        }
                    }
                    val shareTitle = stringResource(Res.string.share_url)
                    ActionButton(
                        icon = SimpIcons.Share,
                        text = if (ytPlaylistId != null) Res.string.share else Res.string.sync_first,
                        enable = (ytPlaylistId != null),
                    ) {
                        val url = "https://music.youtube.com/playlist?list=${ytPlaylistId?.replaceFirst("VL", "")}"
                        shareUrl(shareTitle, url)
                    }
                    EndOfModalBottomSheet()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortPlaylistBottomSheet(
    selectedState: FilterState,
    onDismiss: () -> Unit,
    onSortChanged: (FilterState) -> Unit,
) {
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val filterOptions =
        remember {
            listOf(
                FilterState.CustomOrder,
                FilterState.NewerFirst,
                FilterState.OlderFirst,
                FilterState.Title,
            )
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(5.dp))
                Card(
                    modifier = Modifier.width(60.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                    shape = RoundedCornerShape(50),
                ) {}
                Text(
                    stringResource(Res.string.sort_by),
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .padding(start = 16.dp, top = 16.dp, bottom = 24.dp)
                            .align(Alignment.Start),
                )
                LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp)) {
                    items(filterOptions, key = { it::class.simpleName ?: it.toString() }) { filterOption ->
                        val isSelected = filterOption == selectedState
                        Row(
                            Modifier
                                .padding(vertical = 4.dp)
                                .clickable {
                                    onSortChanged(filterOption)
                                    onDismiss()
                                }.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(filterOption.displayNameRes()),
                                style = typo().labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (isSelected) seed else rememberSurfaceDarkColors().content,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            if (isSelected) {
                                Image(
                                    imageVector = SimpIcons.Done,
                                    contentDescription = "Selected",
                                    colorFilter = ColorFilter.tint(seed),
                                    modifier = Modifier.size(32.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.size(32.dp))
                            }
                        }
                    }
                }
                EndOfModalBottomSheet()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevLogInBottomSheet(
    onDismiss: () -> Unit,
    type: DevLogInType,
    onDone: (String) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var value by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(5.dp))
                Card(
                    modifier = Modifier.width(60.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                    shape = RoundedCornerShape(50),
                ) {}
                Spacer(modifier = Modifier.height(10.dp))
                Text(text = runBlocking { type.getTitle() }, style = typo().labelSmall)
                Spacer(modifier = Modifier.height(5.dp))
                OutlinedTextField(
                    value = value,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    onValueChange = { value = it },
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.height(5.dp))
                TextButton(
                    onClick = {
                        if (value.isNotEmpty() && value.isNotBlank()) {
                            showToast(runBlocking { getString(Res.string.processing) }, ToastGravity.Bottom)
                            onDismiss()
                            onDone(value)
                        } else {
                            showToast(runBlocking { getString(Res.string.can_not_be_empty) }, ToastGravity.Bottom)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                ) {
                    Text(text = stringResource(Res.string.set), style = typo().labelSmall)
                }
                Spacer(modifier = Modifier.height(5.dp))
                EndOfModalBottomSheet()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevCookieLogInBottomSheet(
    onDismiss: () -> Unit,
    type: DevLogInType,
    cookies: List<Pair<String, String?>>,
) {
    val clipboardManager = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val modelBottomSheetState =
        rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modelBottomSheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().container),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(5.dp))
                Card(
                    modifier = Modifier.width(60.dp).height(4.dp),
                    colors = CardDefaults.cardColors().copy(containerColor = rememberSurfaceDarkColors().handle),
                    shape = RoundedCornerShape(50),
                ) {}
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(Res.string.list_all_cookies_of_this_page),
                    style = typo().labelSmall,
                )
                cookies.forEach { cookie ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        Text(text = cookie.first, style = typo().bodyMedium, modifier = Modifier.weight(1f))
                        SelectionContainer(modifier = Modifier.weight(2f)) {
                            Text(text = cookie.second ?: "", style = typo().bodyMedium)
                        }
                        val copied = stringResource(Res.string.copied_to_clipboard)
                        IconButton(onClick = {
                            copyToClipboard(cookie.first, cookie.second ?: "")
                            showToast(copied, ToastGravity.Bottom)
                        }) {
                            Icon(imageVector = SimpIcons.ContentCopy, contentDescription = "Copy")
                        }
                    }
                }
                EndOfModalBottomSheet()
            }
        }
    }
}

@Composable
fun EndOfModalBottomSheet() {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(
                    WindowInsets.navigationBars
                        .asPaddingValues()
                        .calculateBottomPadding()
                        .value
                        .toInt()
                        .dp + 8.dp,
                ),
    ) {}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackCreditsBottomSheet(
    songTitle: String,
    artistLine: String,
    state: NowPlayingBottomSheetUIState.TrackCreditsUiState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val surfaceColors = rememberSurfaceDarkColors()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .heightIn(max = (getScreenSizeInfo().hDP * 0.75f).dp),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = surfaceColors.container),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Card(
                        modifier = Modifier.width(32.dp).height(4.dp),
                        colors = CardDefaults.cardColors().copy(containerColor = surfaceColors.handle),
                        shape = RoundedCornerShape(50),
                    ) {}
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Track Credits",
                    style = typo().titleMedium,
                    color = surfaceColors.content,
                )
                if (songTitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = listOf(songTitle, artistLine).filter { it.isNotBlank() }.joinToString(" • "),
                        style = typo().bodySmall,
                        color = surfaceColors.subtitle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = surfaceColors.disabled, thickness = 0.5.dp)
                Spacer(modifier = Modifier.height(12.dp))

                when {
                    state.isLoading -> {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                color = seed,
                                strokeWidth = 2.5.dp,
                            )
                        }
                    }

                    state.credits != null -> {
                        val credits = state.credits
                        val artistsText = credits.primaryArtists.joinToString(", ") { it.name }.ifBlank { artistLine }
                        TrackCreditRow("Title", credits.title, surfaceColors.content, surfaceColors.subtitle)
                        if (artistsText.isNotBlank()) {
                            TrackCreditRow("Performed by", artistsText, surfaceColors.content, surfaceColors.subtitle)
                        }
                        credits.album?.name?.takeIf { it.isNotBlank() }?.let { albumName ->
                            TrackCreditRow("Album", albumName, surfaceColors.content, surfaceColors.subtitle)
                        }
                        val releaseText =
                            credits.releaseDate?.takeIf { it.isNotBlank() }
                                ?: credits.releaseYear?.toString()
                        if (!releaseText.isNullOrBlank()) {
                            TrackCreditRow("Release Date", releaseText, surfaceColors.content, surfaceColors.subtitle)
                        }
                        if (credits.label.isNotBlank()) {
                            TrackCreditRow("Label", credits.label, surfaceColors.content, surfaceColors.subtitle)
                        }
                        if (credits.copyright.isNotBlank()) {
                            TrackCreditRow("Copyright", credits.copyright, surfaceColors.content, surfaceColors.subtitle)
                        }
                        if (credits.language.isNotBlank()) {
                            TrackCreditRow("Language", credits.language, surfaceColors.content, surfaceColors.subtitle)
                        }
                        if (credits.asin.isNotBlank()) {
                            TrackCreditRow("Catalog ASIN", credits.asin, surfaceColors.content, surfaceColors.subtitle)
                        }
                        TrackCreditRow("Source", credits.source, surfaceColors.content, surfaceColors.subtitle)
                    }

                    else -> {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = state.error ?: "No catalog credits found for this track.",
                                style = typo().bodyMedium,
                                color = surfaceColors.subtitle,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            TextButton(onClick = onRetry) {
                                Text(text = "Retry", style = typo().labelSmall, color = seed)
                            }
                        }
                    }
                }
                EndOfModalBottomSheet()
            }
        }
    }
}

@Composable
private fun TrackCreditRow(
    label: String,
    value: String,
    contentColor: Color,
    mutedColor: Color,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            text = label,
            style = typo().bodySmall,
            color = mutedColor,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = typo().labelSmall,
            color = contentColor,
        )
    }
}

sealed class DevLogInType {
    data object Spotify : DevLogInType()

    data object YouTube : DevLogInType()

    data object Discord : DevLogInType()

    suspend fun getTitle(): String =
        when (this) {
            is Spotify -> getString(Res.string.your_sp_dc_param_of_spotify_cookie)
            is YouTube -> getString(Res.string.your_youtube_cookie)
            is Discord -> getString(Res.string.your_discord_token)
        }
}