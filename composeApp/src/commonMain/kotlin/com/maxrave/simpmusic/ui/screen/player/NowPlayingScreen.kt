@file:OptIn(ExperimentalMaterial3Api::class)

package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.animation.Animatable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.displayName
import androidx.compose.material3.ExperimentalMaterial3Api
import com.maxrave.simpmusic.ui.icon.MusicCast
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.streamify.navigation.BackLayer
import com.streamify.navigation.PlatformPredictiveBackHandler
import com.streamify.navigation.settlePredictiveRelease
import androidx.navigation.NavController
import com.maxrave.common.Config.MAIN_PLAYER
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.domain.extension.isVideo
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.roles.PlaybackStateReader
import com.maxrave.domain.mediaservice.roles.QueueController
import com.maxrave.domain.mediaservice.version.MediaVersionMode
import com.maxrave.domain.mediaservice.version.resolveEffectiveMediaMode
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.data.bestpart.BestPartRepository
import com.maxrave.simpmusic.data.bestpart.TimedLyric
import com.maxrave.simpmusic.expect.ui.defaultNowPlayingStyle
import com.maxrave.simpmusic.expect.ui.rememberVideoAspectRatio
import com.maxrave.simpmusic.extension.GradientAngle
import com.maxrave.simpmusic.extension.GradientOffset
import com.maxrave.simpmusic.extension.KeepScreenOn
import com.maxrave.simpmusic.ui.theme.ArtworkPaletteCache
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.hsvToColor
import com.maxrave.simpmusic.extension.parseTimestampToMilliseconds
import com.maxrave.simpmusic.extension.rememberIsInPipMode
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.AddLyricsSheet
import com.maxrave.simpmusic.ui.component.lyrics.LyricsProviderSheetHost
import com.maxrave.simpmusic.ui.component.lyrics.lyricsCaptionLabel
import com.maxrave.simpmusic.ui.component.AddToPlaylistModalBottomSheet
import com.maxrave.simpmusic.ui.component.FullscreenLyricsContent
import com.maxrave.simpmusic.ui.component.FullscreenLyricsSheet
import com.maxrave.simpmusic.ui.component.CommentsBottomSheet
import com.maxrave.simpmusic.ui.component.InfoPlayerBottomSheet
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.utils.YouTubeLikeStatus
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.QueueBottomSheet
import com.maxrave.simpmusic.ui.component.QueuePosition
import com.maxrave.simpmusic.ui.component.VoteLyricsDialog
import com.maxrave.simpmusic.ui.component.YouTubeDislikeState
import com.maxrave.simpmusic.ui.icon.KeyboardArrowDown
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.LoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.player.FullscreenDestination
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentAppleMusic
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentSoundCloud
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentM3Expressive
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentSpotify
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.PlayerBackdropColor
import com.maxrave.simpmusic.ui.screen.player.content.fullscreenCanvas
import com.maxrave.simpmusic.ui.screen.player.content.toAudioQualityLabel
import com.maxrave.simpmusic.viewModel.LyricsProvider
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetUIEvent
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import kotlin.math.abs

private const val TAG = "NowPlayingScreen"

// Desktop's fullscreen lyrics page: in a little slower than out, so opening reads as arriving and
// closing gets out of the way.
private const val FULLSCREEN_LYRICS_ENTER_MS = 300
private const val FULLSCREEN_LYRICS_EXIT_MS = 220

@OptIn(ExperimentalFoundationApi::class)
@ExperimentalMaterial3Api
@Composable
fun NowPlayingScreen(
    sharedViewModel: SharedViewModel = koinInject(),
    navController: NavController,
    onDismiss: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        )

    val hideSheet: () -> Unit = {
        coroutineScope.launch {
            sheetState.hide()
            onDismiss()
        }
    }

    val predictiveSheetScale = remember { androidx.compose.animation.core.Animatable(1f) }
    var isSettlingPredictiveRelease by remember { mutableStateOf(false) }
    val predictiveProgressFlow = remember {
        kotlinx.coroutines.flow.MutableSharedFlow<Float>(
            extraBufferCapacity = 1,
            onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
        )
    }
    LaunchedEffect(predictiveProgressFlow) {
        predictiveProgressFlow.collect { progress ->
            if (!isSettlingPredictiveRelease) {
                predictiveSheetScale.snapTo(1f - 0.08f * progress)
            }
        }
    }

    ModalBottomSheet(
        modifier =
            Modifier
                .fillMaxHeight()
                .graphicsLayer {
                    scaleX = predictiveSheetScale.value
                    scaleY = predictiveSheetScale.value
                },
        onDismissRequest = {
            onDismiss()
        },
        properties = androidx.compose.material3.ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        containerColor = Color.Black,
        dragHandle = {},
        scrimColor = Color.Black.copy(alpha = .5f),
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RectangleShape,
    ) {
        PlatformPredictiveBackHandler(
            layer = BackLayer.MODAL_SHEET,
            enabled = true,
            onProgress = { progress ->
                isSettlingPredictiveRelease = false
                predictiveProgressFlow.tryEmit(progress)
            },
            onCancel = {
                isSettlingPredictiveRelease = true
                coroutineScope.launch {
                    try {
                        predictiveSheetScale.settlePredictiveRelease(commit = false)
                    } finally {
                        isSettlingPredictiveRelease = false
                    }
                }
            },
            onCommit = {
                hideSheet()
            },
        )
        NowPlayingScreenContent(
            sharedViewModel = sharedViewModel,
            navController = navController,
            isExpanded = sheetState.currentValue == SheetValue.Expanded,
            dismissIcon = SimpIcons.KeyboardArrowDown,
            onDismiss = {
                hideSheet()
            },
        )
        com.streamify.sdui.ui.SduiPlayerOverlayHost(
            navController = navController,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreenContent(
    sharedViewModel: SharedViewModel = koinInject(),
    mediaPlayerHandler: MediaPlayerHandler = koinInject(),
    navController: NavController,
    isExpanded: Boolean,
    // Before onDismiss: the tablet/desktop call site passes onDismiss as a trailing
    // lambda, which must keep binding to the last parameter (#557 follow-up).
    isSheetCollapsed: Boolean = false,
    dismissIcon: ImageVector,
    onDismiss: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val queueController: QueueController = koinInject()
    val playbackStateReader: PlaybackStateReader = koinInject()

    // ViewModel State
    val controllerState by sharedViewModel.surfaceControllerState.collectAsStateWithLifecycle()
    val playbackSurface by sharedViewModel.playbackSurface.collectAsStateWithLifecycle()
    val screenDataState by sharedViewModel.surfaceScreenData.collectAsStateWithLifecycle()
    // Audio-delay correction, read here for in-line word sweeps (Apple Music lyric strip).
    val lyricsOffsetMs by sharedViewModel.getLyricsOffsetMs().collectAsStateWithLifecycle(0)
    val autoBluetoothDelayMs by com.streamify.lyrics.slyr.BluetoothLatencyTracker.dynamicDelayMs.collectAsStateWithLifecycle()
    val effectiveLyricsOffsetMs = lyricsOffsetMs + autoBluetoothDelayMs
    val likeStatus by sharedViewModel.likeStatus.collectAsStateWithLifecycle()
    val isDislikePending by sharedViewModel.isDislikePending.collectAsStateWithLifecycle()
    val castState by sharedViewModel.castState.collectAsStateWithLifecycle()
    val audioOutputs by mediaPlayerHandler.player.audioOutputs.collectAsStateWithLifecycle()
    val activeAudioOutput = audioOutputs.firstOrNull { it.isActive }
    val activeAudioOutputDisplayName = activeAudioOutput?.displayName()
    val activeOutput =
        remember(playbackSurface, castState, activeAudioOutput, activeAudioOutputDisplayName) {
            com.maxrave.simpmusic.ui.screen.player.content.resolveActiveOutputUiState(
                playbackSurface = playbackSurface,
                castState = castState,
                activeAudioOutput = activeAudioOutput,
                activeOutputDisplayName = activeAudioOutputDisplayName,
            )
        }
    // Apple Music style's quality line under the progress bar — see NowPlayingContentState.toAudioQualityLabel.
    val formatState by sharedViewModel.format.collectAsStateWithLifecycle(initialValue = null)
    val activePlaybackQuality by sharedViewModel.activePlaybackQuality.collectAsStateWithLifecycle(initialValue = null)

    val shouldShowVideo by sharedViewModel.getVideo.collectAsStateWithLifecycle()
    val mediaVersionSwitchState by sharedViewModel.mediaVersionSwitchState.collectAsStateWithLifecycle()
    val videoQualityState by sharedViewModel.videoQualityState.collectAsStateWithLifecycle()
    val mediaVersionOverride by sharedViewModel.mediaVersionOverride.collectAsStateWithLifecycle()
    val translatedVoteState by sharedViewModel.translatedVoteState.collectAsStateWithLifecycle()
    val lyricsVoteState by sharedViewModel.lyricsVoteState.collectAsStateWithLifecycle()
    val isUserLoggedIn by sharedViewModel
        .isUserLoggedInFlow()
        .collectAsStateWithLifecycle(initialValue = false)

    // Which Now Playing style renders the content layer (Settings → Now Playing style).
    val nowPlayingStyle by sharedViewModel
        .getNowPlayingStyle()
        .collectAsStateWithLifecycle(initialValue = defaultNowPlayingStyle())

    // Artwork Pager state — Spotify-style horizontal swipe between queue tracks.
    // The pager wraps the Canvas + Thumbnail layers. Controller layout below stays fixed.
    val nowPlayingState by sharedViewModel.nowPlayingState.collectAsStateWithLifecycle()
    val queueDataState by sharedViewModel.getQueueDataState().collectAsStateWithLifecycle()
    val artworkQueue =
        remember(queueDataState, playbackSurface.isRemoteControlling) {
            if (playbackSurface.isRemoteControlling) {
                emptyList()
            } else {
                queueDataState?.data?.listTracks ?: emptyList()
            }
        }
    // Note: Use track.videoId (already prefix-stripped at MediaServiceHandlerImpl.kt:386).
    // Do NOT use mediaItem.mediaId — it carries the "Video" prefix for video items.
    val nowPlayingVideoId: String? =
        if (playbackSurface.isRemoteControlling) {
            playbackSurface.remoteTrack?.trackId
        } else {
            nowPlayingState?.track?.videoId
        }
    // The comments sheet reads the id off the media item instead: track is null whenever the item
    // was not in the queue list at the moment it started, and comments exist for every track.
    val commentsVideoId: String? =
        if (playbackSurface.isRemoteControlling) {
            playbackSurface.remoteTrack?.trackId
        } else {
            nowPlayingState
                ?.mediaItem
                ?.let { if (it.isVideo()) it.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO) else it.mediaId }
                ?.takeIf { it.isNotEmpty() }
        }
    // currentOrderIndex() is a plain getter over the player, NOT Compose state, so it is read
    // inside this remember block — whose keys (the queue, and the track now playing) are exactly
    // the two things that can move the player's position. nowPlayingState is published FROM the
    // player's own transition callback, so by the time nowPlayingVideoId changes here the player
    // index has already moved; reading it any earlier would sample the outgoing track.
    val currentOrderIndex by remember(artworkQueue, nowPlayingVideoId) {
        derivedStateOf {
            deriveOrderIndex(
                queue = artworkQueue,
                nowPlayingVideoId = nowPlayingVideoId,
                playerOrderIndex = mediaPlayerHandler.currentOrderIndex(),
            )
        }
    }
    // Single PagerState — the unified ArtworkPager renders BOTH the fullscreen canvas
    // background and the centered square thumbnail in each page, so we don't need two
    // pagers + state mirroring.
    val artworkPagerState =
        rememberPagerState(
            initialPage = currentOrderIndex.coerceAtLeast(0),
            pageCount = { artworkQueue.size.coerceAtLeast(1) },
        )
    var isAnimatingFromPlayer by remember { mutableStateOf(false) }
    var isUserDraggingActive by remember { mutableStateOf(false) }
    // Whether a real finger-drag is waiting to be turned into a seek. See the latch below.
    var pendingUserSwipe by remember { mutableStateOf(false) }

    // Drag detection — `isScrollInProgress` is `true` for both user drags (forwarded
    // by the outer Modifier.scrollable on the Column) and programmatic
    // `animateScrollToPage`. We disambiguate via `isAnimatingFromPlayer`, which we
    // set explicitly around the player → pager animation (try/finally).
    LaunchedEffect(artworkPagerState) {
        snapshotFlow {
            artworkPagerState.isScrollInProgress to isAnimatingFromPlayer
        }.collect { (scrolling, animating) ->
            isUserDraggingActive = scrolling && !animating
            // Latched, and cleared only once a seek has been dispatched for it. settledPage can
            // move for reasons that are NOT a swipe — the pager being composed for the first time,
            // or re-composed after the Apple Music style spent a while on its Queue/Lyrics tab,
            // where the pager does not exist at all and its settledPage stays frozen on the track
            // that was playing when the user left MAIN. Without this latch, coming back from that
            // tab replays a stale page as though it had just been swiped to.
            if (isUserDraggingActive) pendingUserSwipe = true
        }
    }

    // ① Player → Pager: animate to new track when player advances.
    //
    // Keyed on the track ALONE. It used to be keyed on the queue SIZE as well, and a changing key
    // cancels the running effect — including the animateScrollToPage in flight. A cancelled scroll
    // simply stops where it is; nothing snaps it to a page afterwards, because snapping belongs to
    // the gesture path, not to a programmatic scroll. Turning on the radio appends to the queue
    // repeatedly, so the size changed again and again and cut the animation short each time,
    // leaving the pager parked between two pages. The size is still read below — just as a value,
    // not as a trigger; ③ handles the case where the queue shrinks under the current page.
    LaunchedEffect(currentOrderIndex) {
        val target = currentOrderIndex
        if (!isUserDraggingActive &&
            artworkQueue.isNotEmpty() &&
            target in 0 until artworkQueue.size &&
            target != artworkPagerState.currentPage
        ) {
            isAnimatingFromPlayer = true
            try {
                // Animate only a neighbouring page — that is a track change, and the slide IS the
                // feedback. A jump of many pages is not: trimming a radio queue's history drops the
                // current track's index by dozens without changing the track, and animating that
                // flings the pager through dozens of covers to land on the same song.
                if (abs(target - artworkPagerState.currentPage) <= 1) {
                    artworkPagerState.animateScrollToPage(target)
                } else {
                    artworkPagerState.scrollToPage(target)
                }
            } finally {
                isAnimatingFromPlayer = false
            }
        }
    }

    // ② Pager → Player: seek when user settles on a different page.
    // Adjacent (±1) → Next/Previous (preserves crossfade flow on Android).
    // Far skip → playMediaItemInMediaSource (handles unshuffling internally).
    //
    // Keyed on artworkPagerState ALONE — deliberately NOT on currentOrderIndex/queue size, which
    // are read through rememberUpdatedState instead. This effect exists to catch a user SWIPE, and
    // the only thing that moves settledPage is the pager. Re-keying it on the track built a NEW
    // snapshotFlow on every track change, and a new flow's FIRST emission is whatever settledPage
    // happens to hold — distinctUntilChanged has no previous value to suppress it against — so a
    // STALE page was dispatched as though the user had just swiped to it.
    //
    // That is what broke the Apple Music queue: its pager lives inside MAIN, so while QUEUE is on
    // screen the pager is not composed at all and settledPage still points at the previous track.
    // Tapping a row seeked correctly, the track changed, this effect was rebuilt, and it
    // immediately read the stale page — computeSeekAction(previous, current) == Previous — which
    // sent the player straight back to the song that had just been playing.
    // AppleMusicQueueView already uses rememberUpdatedState for exactly this hazard (its offset).
    val latestOrderIndex by rememberUpdatedState(currentOrderIndex)
    val latestQueueSize by rememberUpdatedState(artworkQueue.size)
    LaunchedEffect(artworkPagerState) {
        snapshotFlow { artworkPagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                if (isAnimatingFromPlayer) return@collect
                // The seek is a response to a SWIPE, so there must have been one. This is what
                // stops the Apple Music queue from being overruled: tapping a row seeks correctly,
                // the track changes, and then this effect would otherwise notice the pager sitting
                // on the old page and "correct" it right back.
                if (!pendingUserSwipe) return@collect
                pendingUserSwipe = false
                val queueSize = latestQueueSize
                val orderIndex = latestOrderIndex
                if (queueSize == 0) return@collect
                if (settled !in 0 until queueSize) return@collect
                if (settled == orderIndex) return@collect

                runCatching {
                    when (val action = computeSeekAction(settled, orderIndex)) {
                        ArtworkSeekAction.Next -> {
                            sharedViewModel.onUIEvent(UIEvent.Next)
                        }
                        // Use SkipToPrevious so a swipe always goes to the previous track —
                        // UIEvent.Previous would seek to 0 of the current track once the
                        // playhead has passed the 3-second mark.
                        ArtworkSeekAction.Previous -> {
                            sharedViewModel.onUIEvent(UIEvent.SkipToPrevious)
                        }
                        is ArtworkSeekAction.Skip -> {
                            sharedViewModel.playMediaItemInMediaSource(action.index, debounced = true)
                        }
                        ArtworkSeekAction.NoOp -> {
                            Unit
                        }
                    }
                }.onFailure { error ->
                    Logger.w(TAG, "ArtworkPager seek failed: ${error.message}")
                }
            }
    }

    // ③ Queue mutation guard — when queue shrinks below currentPage, scroll to last index
    // to avoid IndexOutOfBoundsException during recomposition.
    LaunchedEffect(artworkQueue.size) {
        if (artworkQueue.isNotEmpty() && artworkPagerState.currentPage >= artworkQueue.size) {
            runCatching { artworkPagerState.scrollToPage(artworkQueue.lastIndex) }
        }
    }

    // State
    val isInPipMode = rememberIsInPipMode()

    val mainScrollState = rememberScrollState()

    var showHideMiddleLayout by rememberSaveable {
        mutableStateOf(true)
    }

    var showSheet by rememberSaveable {
        mutableStateOf(false)
    }

    var showFullscreenLyrics by rememberSaveable {
        mutableStateOf(false)
    }
    val fullscreenLyricsRequested by sharedViewModel.fullscreenLyricsRequest.collectAsStateWithLifecycle()
    LaunchedEffect(fullscreenLyricsRequested) {
        if (fullscreenLyricsRequested) {
            showFullscreenLyrics = true
            sharedViewModel.consumeFullscreenLyricsRequest()
        }
    }

    var showQueueBottomSheet by rememberSaveable {
        mutableStateOf(false)
    }
    // A queue row's ⋯ in the Apple Music style, whose queue is a tab of this screen rather than a
    // sheet: its position and the track that was there. The other styles' queue sheet hosts its own.
    var queueMoreFor by remember { mutableStateOf<Pair<Int, Track>?>(null) }
    // The song Add lyrics was opened for, as its id, title and artist. Typing a song's lyrics by hand
    // can outlast the song, and Save must still go to this one; saveable, because a rotation or a
    // theme change recreates the activity mid-typing.
    var addLyricsFor by rememberSaveable { mutableStateOf<List<String>?>(null) }

    var showInfoBottomSheet by rememberSaveable {
        mutableStateOf(false)
    }

    var showCommentsSheet by rememberSaveable {
        mutableStateOf(false)
    }
    var commentDraft by rememberSaveable { mutableStateOf("") }

    var showVoteDialog by rememberSaveable {
        mutableStateOf(false)
    }

    // NEW: Add to Playlist state
    var showAddToPlaylistDirectly by rememberSaveable {
        mutableStateOf(false)
    }

    var shouldShowToolbar by remember {
        mutableStateOf(false)
    }

    // Palette state
    val startColor =
        remember {
            Animatable(Color.Black)
        }
    val endColor =
        remember {
            Animatable(Color.Black)
        }
    val gradientOffset by remember {
        mutableStateOf(GradientOffset(GradientAngle.CW135))
    }

    var spotShadowColor by remember {
        mutableStateOf(Color.White)
    }

    LaunchedEffect(screenDataState) {
        // Only a canvas that fills the page replaces it; animated artwork sits at its top.
        showHideMiddleLayout = screenDataState.fullscreenCanvas() == null
    }

    // Palette generation lives in its own NEVER-restarting effect. Keyed on screenDataState it
    // was cancelled mid-generate every time ANOTHER field of the data class arrived (canvasData,
    // lyrics, songInfo), and kmpalette parks on Loading when generate() is cancelled — palette
    // stays null, startColor stays black, and the M3E style falls back to the app seed (the
    // "canvas songs are always cyan" bug). Canvas songs hit this deterministically because the
    // canvas fetch always lands after the artwork bitmap.
    LaunchedEffect(Unit) {
        snapshotFlow {
            val bmp = screenDataState.bitmap ?: return@snapshotFlow null
            val key =
                screenDataState.thumbnailURL?.takeIf { it.isNotBlank() }
                    ?: screenDataState.nowPlayingTitle.takeIf { it.isNotBlank() }
                    ?: "bitmap:${bmp.width}x${bmp.height}"
            key to bmp
        }
            .filterNotNull()
            .distinctUntilChanged { old, new -> old.first == new.first && old.second === new.second }
            .collectLatest { (cacheKey, bmp) ->
                val extracted = ArtworkPaletteCache.shared.getOrExtract(cacheKey, bmp)
                val dominant = extracted.dominantColor
                spotShadowColor = dominant
                startColor.animateTo(dominant)
                // Lands on the same backdrop colour the fade and the area below the gradient
                // use, so the palette ramp resolves into the surface instead of a black patch.
                if (endColor.targetValue != PlayerBackdropColor) {
                    endColor.animateTo(PlayerBackdropColor)
                }
            }
    }

    LaunchedEffect(spotShadowColor) {
        Logger.d(TAG, "spotShadowColor: $spotShadowColor")
    }

    // Show ControlLayout Or Show Artist Badge
    var showHideControlLayout by rememberSaveable {
        mutableStateOf(true)
    }
    val controlLayoutAlpha: Float by animateFloatAsState(
        targetValue = if (showHideControlLayout) 1f else 0f,
        animationSpec =
            tween(
                durationMillis = 500,
                easing = LinearEasing,
            ),
        label = "ControlLayoutAlpha",
    )

    var showHideJob by remember {
        mutableStateOf(true)
    }

    LaunchedEffect(key1 = showHideJob) {
        if (!showHideJob) {
            delay(5000)
            if (mainScrollState.value == 0) showHideControlLayout = false
            showHideJob = true
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow {
            screenDataState
        }.distinctUntilChangedBy {
            it.canvasData?.url
        }.collectLatest {
            if (it.fullscreenCanvas() != null && mainScrollState.value == 0) {
                showHideJob = false
            } else {
                showHideJob = true
                showHideControlLayout = true
            }
        }
    }

    LaunchedEffect(key1 = showHideControlLayout) {
        if (showHideControlLayout && screenDataState.fullscreenCanvas() != null && mainScrollState.value == 0) {
            showHideJob = false
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { mainScrollState.value }
            .distinctUntilChanged()
            .collect {
                if (it > 0 && !showHideControlLayout && screenDataState.fullscreenCanvas() != null) {
                    showHideJob = true
                    showHideControlLayout = true
                } else if (showHideControlLayout && it == 0 && screenDataState.fullscreenCanvas() != null) {
                    showHideJob = false
                }
            }
    }

    if (screenDataState.lyricsData != null && controllerState.isPlaying) {
        KeepScreenOn()
    }

    // Best Part: resolved from the heat curve plus the synced lyrics already loaded for this
    // track. Re-resolves when the lyrics land (the chorus fallback needs them); the curve
    // itself is cached in BestPartRepository, so a re-resolve after lyrics is a cache hit.
    // Unsynced lyrics carry no usable times, so they never reach the chorus search.
    val bestPartLines =
        remember(screenDataState.lyricsData) {
            val lyrics = screenDataState.lyricsData?.lyrics
            if (lyrics == null || lyrics.syncType == null || lyrics.syncType == "UNSYNCED") {
                emptyList()
            } else {
                lyrics.lines.orEmpty().mapNotNull { line ->
                    line.startTimeMs.toLongOrNull()?.let { TimedLyric(it, line.words) }
                }
            }
        }
    val showBestPartPill by BestPartRepository.shared.showPill.collectAsStateWithLifecycle()
    val lyricsLadderSourceState by sharedViewModel.lyricsLadderSource.collectAsStateWithLifecycle()
    val showLyricsProvidersState = rememberSaveable { mutableStateOf(false) }
    val captionLabel =
        screenDataState.lyricsData?.let { lyricsCaptionLabel(lyricsLadderSourceState, it.lyricsProvider) }
    val bestPartStartMs by
        produceState<Long?>(null, commentsVideoId, bestPartLines, showBestPartPill) {
            value =
                runCatching {
                    BestPartRepository.shared.startFor(
                        videoId = commentsVideoId,
                        durationMs = sharedViewModel.surfaceTimeline.value.total,
                        lines = bestPartLines,
                    )
                }.getOrNull()
        }

    val effectiveShouldShowVideo =
        resolveEffectiveMediaMode(
            queueItemId = commentsVideoId,
            globalWatchVideo = shouldShowVideo,
            override = mediaVersionOverride,
        ) == MediaVersionMode.VIDEO
    val state =
        NowPlayingContentState(
            screenData = screenDataState,
            controllerState = controllerState,
            timelineFlow = sharedViewModel.surfaceTimeline,
            currentLyricLineIndexFlow = sharedViewModel.currentLyricLineIndex,
            likeStatus = if (playbackSurface.isRemoteControlling) {
                controllerState.isLiked
            } else {
                likeStatus == YouTubeLikeStatus.LIKE
            },
            castState = castState,
            shouldShowVideo = effectiveShouldShowVideo,
            isUserLoggedIn = isUserLoggedIn,
            artworkQueue = artworkQueue,
            currentOrderIndex = currentOrderIndex,
            artworkPagerState = artworkPagerState,
            startColor = startColor,
            endColor = endColor,
            spotShadowColor = spotShadowColor,
            gradientOffset = gradientOffset,
            showControlLayout = showHideControlLayout,
            controlLayoutAlpha = controlLayoutAlpha,
            showHideMiddleLayout = showHideMiddleLayout,
            shouldShowToolbar = shouldShowToolbar,
            isInPipMode = isInPipMode,
            mainScrollState = mainScrollState,
            isExpanded = isExpanded,
            isSheetCollapsed = isSheetCollapsed,
            dismissIcon = dismissIcon,
            audioQualityLabel = formatState.toAudioQualityLabel(),
            activePlaybackQuality = activePlaybackQuality,
            lyricsOffsetMs = effectiveLyricsOffsetMs.toLong(),
            videoAspectRatio = rememberVideoAspectRatio(MAIN_PLAYER) ?: 16f / 9,
            videoId = commentsVideoId,
            bestPartStartMs = bestPartStartMs,
            showBestPartPill = showBestPartPill,
            lyricsCaptionLabel = captionLabel,
            activeOutput = activeOutput,
            mediaVersionSwitchState = mediaVersionSwitchState,
            videoQualityState = videoQualityState,
        )
    val currentScreenDataState by rememberUpdatedState(screenDataState)
    val currentBestPartStartMs by rememberUpdatedState(bestPartStartMs)
    val actions =
        remember(sharedViewModel, mediaPlayerHandler, navController, onDismiss, coroutineScope) {
            NowPlayingContentActions(
                onUIEvent = { sharedViewModel.onUIEvent(it) },
                onSeekToQueueIndex = { index ->
                    sharedViewModel.playMediaItemInMediaSource(index, debounced = false)
                },
                onArtworkBitmap = { sharedViewModel.setBitmap(it) },
                onSliderChange = {},
                onSliderChangeFinished = {},
                onToggleControls = {
                    showHideJob = true
                    showHideControlLayout = !showHideControlLayout
                },
                onNavigateToArtist = {
                    val song = sharedViewModel.nowPlayingState.value?.songEntity
                    (
                        song?.artistId?.firstOrNull()?.takeIf { it.isNotEmpty() }
                            ?: currentScreenDataState.songInfoData?.authorId
                    )?.let { channelId ->
                        onDismiss()
                        navController.navigate(
                            ArtistDestination(
                                channelId = channelId,
                            ),
                        )
                    }
                },
                onOpenListenTogether = {
                    onDismiss()
                    navController.navigate(ListenTogetherDestination)
                },
                onAddToYouTubeLiked = { sharedViewModel.addToYouTubeLiked() },
                onShowMoreSheet = { showSheet = true },
                onShowQueue = { showQueueBottomSheet = true },
                onShowInfo = { showInfoBottomSheet = true },
                onShowAddToPlaylist = { showAddToPlaylistDirectly = true },
                onShowComments = {
                    commentDraft = ""
                    showCommentsSheet = true
                },
                onWriteComment = { draft ->
                    commentDraft = draft
                    showCommentsSheet = true
                },
                onShowFullscreenLyrics = { showFullscreenLyrics = true },
                onShowVoteDialog = { showVoteDialog = true },
                onLyricsOffsetChange = { sharedViewModel.setLyricsOffsetMs(it) },
                onOpenOutputSheet = { sharedViewModel.openConnectSheet() },
                onVideoFirstFrameRendered = { sharedViewModel.onVideoFirstFrameRendered() },
                onSelectVideoQuality = { sharedViewModel.setVideoQuality(it) },
                onSyncAudioToVideo = { sharedViewModel.requestSyncAudioToVideo() },
                onEnterFullscreenVideo = {
                    onDismiss()
                    navController.navigate(FullscreenDestination)
                },
                onDismiss = onDismiss,
                onToolbarVisibilityChange = { shouldShowToolbar = it },
                onMoveQueueItem = { from, to ->
                    val epoch = playbackStateReader.queueState.value.queueEpoch
                    queueController.moveItem(from, to, expectedQueueEpoch = epoch, source = CommandSource.UI)
                },
                onRemoveQueueItem = { index ->
                    val epoch = playbackStateReader.queueState.value.queueEpoch
                    queueController.removeItem(index, expectedQueueEpoch = epoch, source = CommandSource.UI)
                },
                onQueueItemMore = { index, track -> queueMoreFor = index to track },
                onShowLyricsProviders = { showLyricsProvidersState.value = true },
                onBestPartClick = {
                    currentBestPartStartMs?.let { ms ->
                        sharedViewModel.onUIEvent(UIEvent.SeekToPositionMs(ms))
                    }
                },
            )
        }

    // Below `state`/`actions`: the landscape lyrics layout renders the current style's own track row
    // and playback controls, so it takes the same contract the style content does.
    if (showFullscreenLyrics) {
        if (getPlatform() == Platform.Desktop) {
            // Desktop's Now Playing is a side panel, not a sheet, so the page opens as a Popup over
            // the whole window — the custom title bar included. A Popup that stops below the bar
            // leaves the bar outside it, and a focusable Popup dismisses on any press outside
            // itself, so a click on the bar used to close the page.
            val windowSize = LocalWindowInfo.current.containerSize
            val density = LocalDensity.current
            // DesktopApp makes the window transparent and clips its content to 12dp corners exactly
            // when it draws the custom title bar (both macOS-only). A Popup is a layer of its own
            // that clip never reaches, so the page rounds itself. getScreenSizeInfo() subtracts that
            // same bar, which makes the height difference the one signal commonMain can read.
            val windowIsRounded = windowSize.height > getScreenSizeInfo().hPX
            val popupPositionProvider =
                remember {
                    object : PopupPositionProvider {
                        override fun calculatePosition(
                            anchorBounds: IntRect,
                            windowSize: IntSize,
                            layoutDirection: LayoutDirection,
                            popupContentSize: IntSize,
                        ): IntOffset = IntOffset.Zero
                    }
                }
            // A Popup appears in a single frame, which reads as a flash over the whole window. The
            // page fades and scales in instead, and a close plays the reverse first: the flag only
            // drops once the exit has finished, or the Popup would leave mid-animation.
            val pageVisibility = remember { MutableTransitionState(false).apply { targetState = true } }
            val closePage = { pageVisibility.targetState = false }
            LaunchedEffect(pageVisibility.currentState, pageVisibility.isIdle) {
                if (pageVisibility.isIdle && !pageVisibility.currentState) {
                    showFullscreenLyrics = false
                }
            }
            Popup(
                popupPositionProvider = popupPositionProvider,
                onDismissRequest = closePage,
                properties = PopupProperties(focusable = true),
            ) {
                AnimatedVisibility(
                    visibleState = pageVisibility,
                    enter =
                        fadeIn(tween(FULLSCREEN_LYRICS_ENTER_MS)) +
                            scaleIn(tween(FULLSCREEN_LYRICS_ENTER_MS, easing = FastOutSlowInEasing), initialScale = 0.96f),
                    exit =
                        fadeOut(tween(FULLSCREEN_LYRICS_EXIT_MS)) +
                            scaleOut(tween(FULLSCREEN_LYRICS_EXIT_MS, easing = FastOutSlowInEasing), targetScale = 0.96f),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(
                                    with(density) { windowSize.width.toDp() },
                                    with(density) { windowSize.height.toDp() },
                                ).then(
                                    if (windowIsRounded) Modifier.clip(RoundedCornerShape(12.dp)) else Modifier,
                                ),
                    ) {
                        FullscreenLyricsContent(
                            sharedViewModel = sharedViewModel,
                            navController = navController,
                            color = startColor.value,
                            state = state,
                            actions = actions,
                            nowPlayingStyle = nowPlayingStyle,
                            onDismiss = closePage,
                        )
                    }
                }
            }
        } else {
            FullscreenLyricsSheet(
                sharedViewModel = sharedViewModel,
                navController = navController,
                color = startColor.value,
                state = state,
                actions = actions,
                nowPlayingStyle = nowPlayingStyle,
            ) {
                showFullscreenLyrics = false
            }
        }
    }

    // Declared AFTER the lyrics host on purpose. A rotation recreates the activity, so every open
    // sheet re-enters composition in one pass and attaches in declaration order: the landscape
    // lyrics page opens these same sheets (more, queue, add to playlist) on top of itself, and
    // declaring them first would bury them under the page after the device is turned.
    if (showSheet) {
        NowPlayingBottomSheet(
            onDismiss = {
                showSheet = false
            },
            navController = navController,
            onNavigateToOtherScreen = {
                onDismiss()
            },
            song = null, // Auto set now playing
            setSleepTimerEnable = true,
            // Offered only once every provider and the offline cache came back empty for this song.
            onAddLyrics =
                nowPlayingState
                    ?.songEntity
                    ?.takeIf { screenDataState.lyricsNotFound && screenDataState.lyricsData == null }
                    ?.let { song ->
                        { addLyricsFor = arrayListOf(song.videoId, song.title, song.artistName?.joinToString(", ").orEmpty()) }
                    },
            youTubeDislike =
                when {
                    !isUserLoggedIn -> null
                    likeStatus == YouTubeLikeStatus.DISLIKE -> YouTubeDislikeState.DISLIKED
                    isDislikePending -> YouTubeDislikeState.DISLIKING
                    else -> YouTubeDislikeState.DISLIKE
                },
            onYouTubeDislike = { videoId -> sharedViewModel.addToYouTubeDisliked(videoId) },
            preferOpaqueOverVideo =
                (nowPlayingState?.mediaItem?.isVideo() == true && effectiveShouldShowVideo) ||
                    !screenDataState.canvasData?.url.isNullOrBlank(),
            mediaVersionSwitchState = mediaVersionSwitchState,
            onToggleMediaVersion = { sharedViewModel.toggleCurrentTrackMediaVersion() },
        )
    }

    if (showQueueBottomSheet) {
        QueueBottomSheet(
            onDismiss = {
                showQueueBottomSheet = false
            },
            navController = navController,
            onNavigateToOtherScreen = {
                showQueueBottomSheet = false
                onDismiss()
            },
        )
    }

    queueMoreFor?.let { (index, track) ->
        NowPlayingBottomSheet(
            onDismiss = { queueMoreFor = null },
            navController = navController,
            song = track.toSongEntity(),
            queuePosition = QueuePosition(index, track.videoId),
            onNavigateToOtherScreen = { onDismiss() },
        )
    }

    if (showInfoBottomSheet) {
        InfoPlayerBottomSheet(
            onDismiss = {
                showInfoBottomSheet = false
            },
        )
    }

    if (showCommentsSheet) {
        val videoId = commentsVideoId
        if (videoId == null) {
            // Nothing is playing: drop the request rather than open it on whatever plays next.
            LaunchedEffect(Unit) { showCommentsSheet = false }
        } else {
            CommentsBottomSheet(
                videoId = videoId,
                isLoggedIn = isUserLoggedIn,
                onTimestamp = { raw ->
                    // The rule the Info card's description follows: only a time inside the track seeks.
                    val timestamp = parseTimestampToMilliseconds(raw)
                    val total = sharedViewModel.surfaceTimeline.value.total
                    if (timestamp != 0.0 && timestamp < total) {
                        sharedViewModel.onUIEvent(UIEvent.UpdateProgress(((timestamp * 100) / total).toFloat()))
                    }
                },
                onLogIn = {
                    showCommentsSheet = false
                    onDismiss()
                    navController.navigate(LoginDestination)
                },
                onDismiss = { showCommentsSheet = false },
                initialDraft = commentDraft,
            )
        }
    }

    addLyricsFor?.let { (videoId, title, artist) ->
        AddLyricsSheet(
            songTitle = title,
            artist = artist,
            onSave = { lyrics -> sharedViewModel.saveUserLyrics(videoId, lyrics) },
            onDismiss = { addLyricsFor = null },
        )
    }

    // NEW: Add to Playlist Bottom Sheet
    if (showAddToPlaylistDirectly) {
        val viewModel: NowPlayingBottomSheetViewModel = koinViewModel()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()

        LaunchedEffect(Unit) {
            viewModel.resetPlaylists()
            viewModel.setSongEntity(null) // Uses current playing song
        }

        AddToPlaylistModalBottomSheet(
            isBottomSheetVisible = true,
            listLocalPlaylist = uiState.listLocalPlaylist,
            listYouTubePlaylist = uiState.listYouTubePlaylist,
            onDismiss = { showAddToPlaylistDirectly = false },
            onClick = { playlist ->
                viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.AddToPlaylist(playlist.id))
                showAddToPlaylistDirectly = false
            },
            onYTPlaylistClick = { playlist ->
                viewModel.onUIEvent(NowPlayingBottomSheetUIEvent.AddToYouTubePlaylist(playlist.browseId))
                showAddToPlaylistDirectly = false
            },
            videoId = uiState.songUIState.videoId,
        )
    }

    // Vote Dialog
    if (showVoteDialog) {
        val canVoteLyrics =
            screenDataState.lyricsData?.lyricsProvider == LyricsProvider.SIMPMUSIC &&
                screenDataState.lyricsData
                    ?.lyrics
                    ?.simpMusicLyrics != null
        val canVoteTranslatedLyrics =
            screenDataState.lyricsData?.translatedLyrics?.second == LyricsProvider.SIMPMUSIC &&
                screenDataState.lyricsData
                    ?.translatedLyrics
                    ?.first
                    ?.simpMusicLyrics != null

        VoteLyricsDialog(
            canVoteLyrics = canVoteLyrics,
            canVoteTranslatedLyrics = canVoteTranslatedLyrics,
            lyricsVoteState = lyricsVoteState,
            translatedLyricsVoteState = translatedVoteState,
            onVoteLyrics = { upvote ->
                sharedViewModel.voteLyrics(upvote)
            },
            onVoteTranslatedLyrics = { upvote ->
                sharedViewModel.voteTranslatedLyrics(upvote)
            },
            onDismiss = {
                showVoteDialog = false
            },
        )
    }

    val playerSheetState = LocalPlayerSheetState.current
    Box(
        modifier = if (playerSheetState != null) {
            Modifier.fillMaxSize().nestedScroll(playerSheetState.preUpPostDownNestedScrollConnection)
        } else {
            Modifier.fillMaxSize()
        },
    ) {
        when (nowPlayingStyle) {
            DataStoreManager.NOW_PLAYING_STYLE_M3_EXPRESSIVE ->
                NowPlayingContentM3Expressive(
                    state = state,
                    actions = actions,
                )

            DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC ->
                NowPlayingContentAppleMusic(
                    state = state,
                    actions = actions,
                )

            DataStoreManager.NOW_PLAYING_STYLE_SOUNDCLOUD ->
                NowPlayingContentSoundCloud(
                    state = state,
                    actions = actions,
                )

            else ->
                NowPlayingContentSpotify(
                    state = state,
                    actions = actions,
                )
        }
    }

    if (showLyricsProvidersState.value) {
        LyricsProviderSheetHost(
            sharedViewModel = sharedViewModel,
            onDismiss = { showLyricsProvidersState.value = false },
        )
    }
}
