package com.maxrave.simpmusic.ui.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerArtworkHandoff
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerSheetState
import com.maxrave.simpmusic.ui.screen.player.reportPlayerSheetBounds
import kotlin.math.abs
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.navigation.NavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.utils.connectArtists
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.expect.toggleMiniPlayer
import com.maxrave.simpmusic.expect.ui.sovereignShadow
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.extension.LeftToRight
import com.maxrave.simpmusic.extension.elapsedLabel
import com.maxrave.simpmusic.extension.formatDuration
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.ExplicitBadge
import com.maxrave.simpmusic.ui.component.HeartCheckBox
import com.maxrave.simpmusic.ui.component.PlayPauseButton
import com.maxrave.simpmusic.ui.component.PlayerControlLayout
import com.maxrave.simpmusic.ui.component.QueueBottomSheet
import com.maxrave.simpmusic.ui.component.liquidGlass
import com.streamify.graphics.material.GlassRole
import com.maxrave.simpmusic.ui.component.rememberGlassLuminance
import com.maxrave.simpmusic.ui.component.rememberHolderPainter
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.OpenInFull
import com.maxrave.simpmusic.ui.icon.PictureInPictureAlt
import com.maxrave.simpmusic.ui.icon.QueueMusic
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.VolumeOff
import com.maxrave.simpmusic.ui.icon.VolumeUp
import com.maxrave.simpmusic.ui.screen.player.content.toAudioQualityLabel
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.crossfading
import simpmusic.composeapp.generated.resources.live_badge
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val TAG = "MiniPlayer"

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MiniPlayer(
    modifier: Modifier,
    backdrop: PlatformBackdrop,
    sharedViewModel: SharedViewModel = koinInject(),
    onClose: () -> Unit,
    onClick: () -> Unit,
    onOpenFullscreenLyrics: () -> Unit = {},
    // ConstraintLayout keeps Gone content composed, so its visibility must gate sampling separately.
    isVisible: Boolean = true,
    /** Lets the queue's song sheets open artist and album pages; the Desktop capsule's queue needs it. */
    navController: NavController? = null,
) {
    val isLiquidGlassEnabled by sharedViewModel.getEnableLiquidGlass().collectAsStateWithLifecycle(DataStoreManager.TRUE)
    val controllerState by sharedViewModel.surfaceControllerState.collectAsStateWithLifecycle()
    val playbackSurface by sharedViewModel.playbackSurface.collectAsStateWithLifecycle()
    val castState by sharedViewModel.castState.collectAsStateWithLifecycle()
    val miniActiveOutput =
        remember(playbackSurface, castState) {
            com.maxrave.simpmusic.ui.screen.player.content.resolveActiveOutputUiState(
                playbackSurface = playbackSurface,
                castState = castState,
                activeAudioOutput = null,
                activeOutputDisplayName = null,
            )
        }
    val queueData by sharedViewModel.getQueueDataState().collectAsStateWithLifecycle()
    // The Desktop capsule's quality line between its timestamps — see toAudioQualityLabel.
    val formatState by sharedViewModel.format.collectAsStateWithLifecycle(initialValue = null)

    val (songEntity, setSongEntity) =
        remember {
            mutableStateOf<SongEntity?>(null)
        }
    var trackEpoch by remember { mutableLongStateOf(0L) }

    val layer = rememberGraphicsLayer()

    // Glass needs both the luminance sampling loop that drives it and the theme-following text
    // colour; without the loop the glass sits at luminance 0, a 2dp blur and a 0.12 darken, which
    // reads as a smear. The setting governs the Android card and the Desktop capsule alike.
    val useGlassSurface = isLiquidGlassEnabled == DataStoreManager.TRUE
    var isSwipeSettled by remember { mutableStateOf(true) }
    val effectiveTrackId = if (playbackSurface.isRemoteControlling) {
        playbackSurface.remoteTrack?.trackId
    } else {
        songEntity?.videoId
    }
    var settledTrackId by remember { mutableStateOf(effectiveTrackId) }
    LaunchedEffect(effectiveTrackId, isSwipeSettled) {
        if (isSwipeSettled && effectiveTrackId != settledTrackId) {
            delay(80L)
            settledTrackId = effectiveTrackId
        }
    }
    val interactiveReady = com.maxrave.simpmusic.startup.LocalColdStartInteractiveReady.current
    val luminance =
        rememberGlassLuminance(
            layer,
            enabled = useGlassSurface && isVisible && interactiveReady,
            trigger = settledTrackId,
        )

    val isDarkTheme = LocalIsDarkTheme.current
    val textColor by animateColorAsState(
        // With liquid glass the surface follows the theme (light = frosted white → black text);
        // without it, the card is a theme surface, so its foreground token.
        targetValue =
            if (useGlassSurface) {
                if (isDarkTheme) Color.White else Color.Black
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        label = "MiniPlayerTextColor",
        animationSpec = tween(500),
    )

    val (liked, setLiked) =
        remember {
            mutableStateOf(false)
        }
    val (isPlaying, setIsPlaying) =
        remember {
            mutableStateOf(false)
        }
    val (isCrossfading, setIsCrossfading) =
        remember {
            mutableStateOf(false)
        }

    val coroutineScope = rememberCoroutineScope()

    val offsetY = remember { Animatable(0f) }
    val density = LocalDensity.current

    var loading by rememberSaveable {
        mutableStateOf(true)
    }

    LaunchedEffect(key1 = true) {
        val job1 =
            launch {
                sharedViewModel.nowPlayingState.collect { item ->
                    if (item != null) {
                        setSongEntity(item.songEntity)
                        trackEpoch++
                    }
                }
            }
        val job2 =
            launch {
                sharedViewModel.surfaceControllerState.collectLatest { state ->
                    setLiked(state.isLiked)
                    setIsPlaying(state.isPlaying)
                    setIsCrossfading(state.isCrossfading)
                }
            }
        val job4 =
            launch {
                sharedViewModel.surfaceTimeline
                    .map { it.loading }
                    .distinctUntilChanged()
                    .collect { isLoading ->
                        loading = isLoading
                    }
            }
        job1.join()
        job2.join()
        job4.join()
    }

    val effectiveSongEntity =
        if (playbackSurface.isRemoteControlling && playbackSurface.remoteTrack != null) {
            val r = playbackSurface.remoteTrack!!
            SongEntity(
                videoId = r.trackId,
                albumId = null,
                albumName = null,
                artistId = null,
                artistName = listOfNotNull(r.artist.takeIf { it.isNotBlank() }),
                duration = "",
                durationSeconds = (r.durationMs / 1000L).toInt(),
                isAvailable = true,
                isExplicit = false,
                likeStatus = "",
                thumbnails = r.artworkUrl,
                title = r.title.ifBlank { "Remote Playback" },
                videoType = "",
                category = "",
                resultType = "",
                liked = false,
                totalPlayTime = 0L,
                downloadState = 0,
            )
        } else {
            songEntity
        }
    val effectiveIsPlaying = if (playbackSurface.isRemoteControlling) playbackSurface.isPlaying else isPlaying
    val effectiveLoading = if (playbackSurface.isRemoteControlling) false else loading

    if (getPlatform() == Platform.Android) {
        // One shape for both the Card and the clip below. They must not diverge: the clip wraps
        // the Card's own background draw, so the larger radius wins and silently becomes the
        // visible one. 16.dp leaves clean clearance around the 8.dp-inset 40.dp thumbnail.
        val miniPlayerShape = RoundedCornerShape(16.dp)
        // Without glass the card follows the theme, not the playing artwork.
        // Elevated to surfaceContainerHigh to guarantee physical separation from the page canvas and cards.
        val cardColor =
            if (isLiquidGlassEnabled == DataStoreManager.TRUE) {
                Color.Transparent
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        val nonGlassBorderColor =
            if (isDarkTheme) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
        val nonGlassSpotColor =
            if (isDarkTheme) Color.Black.copy(alpha = 0.50f) else Color.Black.copy(alpha = 0.12f)
        val nonGlassAmbientColor =
            if (isDarkTheme) Color.Black.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.08f)

        // The flat (default) card: round artwork and controls sitting in filled circles. Glass keeps its own look.
        val isFlat = isLiquidGlassEnabled != DataStoreManager.TRUE
        val playerSheetState = LocalPlayerSheetState.current
        val morphContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        Card(
            shape = miniPlayerShape,
            colors =
                CardDefaults.cardColors(
                    containerColor = cardColor,
                    disabledContainerColor = cardColor,
                ),
            modifier =
                modifier
                    .reportPlayerSheetBounds(
                        color = morphContainerColor,
                        cornerRadius = 16.dp,
                        elevation = if (isLiquidGlassEnabled == DataStoreManager.TRUE) 0.dp else 8.dp,
                    )
                    .then(
                        if (isLiquidGlassEnabled == DataStoreManager.TRUE) {
                            Modifier.liquidGlass(backdrop, layer, luminance, miniPlayerShape, glassRole = GlassRole.CHROME_BAR, isVisible = isVisible)
                        } else {
                            Modifier
                                .sovereignShadow(
                                    elevation = 8.dp,
                                    shape = miniPlayerShape,
                                    clip = false,
                                    spotColor = nonGlassSpotColor,
                                    ambientColor = nonGlassAmbientColor,
                                )
                                .border(
                                    width = 1.dp,
                                    color = nonGlassBorderColor,
                                    shape = miniPlayerShape,
                                )
                        },
                    ).then(
                        Modifier
                            .clip(miniPlayerShape)
                            .offset { IntOffset(0, offsetY.value.roundToInt()) }
                            .clickable(
                                onClick = onClick,
                            ).pointerInput(playerSheetState) {
                                val velocityTracker = VelocityTracker()
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    velocityTracker.resetTracking()
                                    var verticalGesture: Boolean? = null
                                    var expandingSheet = false
                                    var pendingOffsetYTarget: Float? = null
                                    var offsetYFrameScheduled = false
                                    fun scheduleOffsetYSnap(delta: Float) {
                                        val base = pendingOffsetYTarget ?: offsetY.value
                                        val next = base + delta
                                        if (next > 0f) {
                                            pendingOffsetYTarget = next
                                            if (!offsetYFrameScheduled) {
                                                offsetYFrameScheduled = true
                                                coroutineScope.launch {
                                                    withFrameNanos { }
                                                    offsetYFrameScheduled = false
                                                    val target = pendingOffsetYTarget
                                                    pendingOffsetYTarget = null
                                                    if (target != null) {
                                                        offsetY.snapTo(target)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    val drag = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                                        if (verticalGesture == null) {
                                            verticalGesture = abs(overSlop.y) > abs(overSlop.x)
                                        }
                                        if (verticalGesture == true) {
                                            change.consume()
                                            if (playerSheetState != null && (overSlop.y < 0f || playerSheetState.progress > 0f)) {
                                                expandingSheet = true
                                                playerSheetState.isDragging = true
                                                velocityTracker.addPointerInputChange(change)
                                                playerSheetState.dispatchRawDelta(overSlop.y)
                                            } else if ((pendingOffsetYTarget ?: offsetY.value) + overSlop.y > 0f) {
                                                scheduleOffsetYSnap(overSlop.y)
                                            }
                                        }
                                    } ?: return@awaitEachGesture

                                    var completed = false
                                    try {
                                        completed = verticalDrag(drag.id) { change ->
                                            val dy = change.positionChange().y
                                            if (expandingSheet && playerSheetState != null) {
                                                velocityTracker.addPointerInputChange(change)
                                                playerSheetState.dispatchRawDelta(dy)
                                                change.consume()
                                            } else if (playerSheetState != null && dy < 0f && (pendingOffsetYTarget ?: offsetY.value) <= 0f) {
                                                expandingSheet = true
                                                playerSheetState.isDragging = true
                                                velocityTracker.addPointerInputChange(change)
                                                playerSheetState.dispatchRawDelta(dy)
                                                change.consume()
                                            } else if ((pendingOffsetYTarget ?: offsetY.value) + dy > 0f) {
                                                change.consume()
                                                scheduleOffsetYSnap(dy)
                                            }
                                        }
                                    } finally {
                                        pendingOffsetYTarget = null
                                        if (expandingSheet && playerSheetState != null) {
                                            playerSheetState.isDragging = false
                                            if (!completed) {
                                                playerSheetState.resumeAnimation()
                                            }
                                        }
                                    }

                                    if (expandingSheet && playerSheetState != null) {
                                        if (completed) {
                                            val velocity = -velocityTracker.calculateVelocity().y
                                            velocityTracker.resetTracking()
                                            playerSheetState.performFling(velocity, null)
                                        } else {
                                            velocityTracker.resetTracking()
                                        }
                                    } else {
                                        coroutineScope.launch {
                                            val thresholdPx = with(density) { 56.dp.toPx() }
                                            if (completed && offsetY.value > thresholdPx) {
                                                onClose()
                                            }
                                            offsetY.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                    ),
        ) {
            Box(modifier = Modifier.fillMaxHeight()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxSize(),
                ) {
                    Spacer(modifier = Modifier.size(8.dp))

    val swipeModel =
                        remember(
                            effectiveSongEntity,
                            queueData?.data?.listTracks,
                            controllerState.isPreviousAvailable,
                            controllerState.isNextAvailable,
                            playbackSurface.isRemoteControlling,
                            trackEpoch,
                        ) {
                            buildMiniPlayerSwipeModel(
                                currentSong = effectiveSongEntity,
                                queueTracks = if (playbackSurface.isRemoteControlling) emptyList() else queueData?.data?.listTracks.orEmpty(),
                                canSkipPrev = if (playbackSurface.isRemoteControlling) true else controllerState.isPreviousAvailable,
                                canSkipNext = if (playbackSurface.isRemoteControlling) true else controllerState.isNextAvailable,
                                trackEpoch = trackEpoch,
                            )
                        }
                    MiniPlayerSwipeTrackViewport(
                        model = swipeModel,
                        isFlat = isFlat,
                        textColor = textColor,
                        timelineFlow = sharedViewModel.surfaceTimeline,
                        isPlaying = effectiveIsPlaying,
                        onSkipNext = { sharedViewModel.onUIEvent(UIEvent.Next) },
                        onSkipPrev = { sharedViewModel.onUIEvent(UIEvent.SkipToPrevious) },
                        onSettledStateChanged = { settled -> isSwipeSettled = settled },
                        modifier = Modifier.weight(1F).fillMaxHeight(),
                    )
                    // Flat: 40dp in the 56dp pill leaves an even 8dp ring.
                    val controlSize = if (isFlat) 40.dp else 48.dp
                    val playColor = if (isFlat) MaterialTheme.colorScheme.onPrimary else textColor
                    Spacer(modifier = Modifier.width(if (isFlat) 8.dp else 15.dp))
                    // background(shape), not clip: the heart's like-burst draws outside its bounds.
                    Box(
                        modifier =
                            if (isFlat) {
                                Modifier
                                    .size(controlSize)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                            } else {
                                Modifier
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        HeartCheckBox(checked = liked, size = 30, tint = textColor) {
                            sharedViewModel.onUIEvent(UIEvent.ToggleLike)
                        }
                    }
                    Spacer(modifier = Modifier.width(if (isFlat) 8.dp else 15.dp))
                    IconButton(
                        onClick = { sharedViewModel.openConnectSheet() },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        com.maxrave.simpmusic.ui.screen.player.content.OutputGlyphWithPresenceDot(
                            icon = miniActiveOutput.icon(),
                            tint =
                                if (miniActiveOutput.isExternalOrRemote) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    textColor.copy(alpha = 0.85f)
                                },
                            showPresenceDot = miniActiveOutput.hasAvailableConnectPeers,
                            dotColor = MaterialTheme.colorScheme.primary,
                            dotCutoutColor = Color.Black.copy(alpha = 0.45f),
                            iconSize = 20.dp,
                        )
                    }
                    Spacer(modifier = Modifier.width(if (isFlat) 6.dp else 10.dp))
                    Box(
                        modifier =
                            Modifier
                                .size(controlSize)
                                .then(if (isFlat) Modifier.background(MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        Crossfade(targetState = effectiveLoading, label = "") {
                            if (it) {
                                Box(modifier = Modifier.size(controlSize), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = playColor,
                                        strokeWidth = 3.dp,
                                    )
                                }
                            } else {
                                PlayPauseButton(isPlaying = effectiveIsPlaying, modifier = Modifier.size(controlSize), tint = playColor) {
                                    sharedViewModel.onUIEvent(UIEvent.PlayPause)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(if (isFlat) 8.dp else 15.dp))
                }
                // The flat card shows progress as the ring around its artwork instead.
                if (!isFlat) {
                    Box(
                        modifier =
                            Modifier
                                .wrapContentSize(Alignment.Center)
                                .padding(
                                    horizontal = 10.dp,
                                ).align(Alignment.BottomCenter),
                    ) {
                        LeftToRight {
                            MiniPlayerLinearProgress(
                                timelineFlow = sharedViewModel.surfaceTimeline,
                                color = textColor,
                                remoteProgress = if (playbackSurface.isRemoteControlling && playbackSurface.durationMs > 0L) {
                                    (playbackSurface.playheadMs.toFloat() / playbackSurface.durationMs).coerceIn(0f, 1f)
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Desktop bottom bar surface follows the theme (haze over content), so text and controls
        // use the theme foreground token instead of the artwork-luminance colour.
        val textColor = MaterialTheme.colorScheme.onBackground

        // Crossfade cue: a label on the artist line, nothing on the bar itself. The Now Playing
        // screen cycles the track through hues for this, which on a 2dp hairline reads as a
        // rendering fault rather than as a transition.
        // Head of the highlight that travels through the "Crossfading" label, 0..1. Runs
        // unconditionally: putting it behind the crossfade check would restart the animation from
        // zero each time the label appears, so the sweep would jump rather than continue.
        val sweepTransition = rememberInfiniteTransition(label = "miniPlayerCrossfadeSweep")
        val crossfadeSweepState = sweepTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(3200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            label = "miniPlayerSweepHead",
        )
        val progressColor = textColor

        var isSliding by rememberSaveable {
            mutableStateOf(false)
        }
        var showQueueBottomSheet by rememberSaveable {
            mutableStateOf(false)
        }
        // Only the Desktop capsule has a queue button, and App.kt hands that capsule the nav controller.
        if (showQueueBottomSheet && navController != null) {
            QueueBottomSheet(
                onDismiss = {
                    showQueueBottomSheet = false
                },
                navController = navController,
                onNavigateToOtherScreen = { showQueueBottomSheet = false },
            )
        }
        // Apple Music-style floating capsule: transport on the left, the track and its slim
        // progress slider in the middle, the action cluster on the right. Size and placement come
        // from the caller (App.kt), so the capsule keeps a fixed width and floats over content.
        // Without glass it is an opaque theme surface, the Android flat card's colour; a haze blur
        // instead gives a dark smear rather than a floating pill.
        val capsuleShape = RoundedCornerShape(50)
        val density = LocalDensity.current
        val nonGlassBorderColor =
            if (isDarkTheme) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
        val nonGlassSpotColor =
            if (isDarkTheme) Color.Black.copy(alpha = 0.50f) else Color.Black.copy(alpha = 0.12f)
        val nonGlassAmbientColor =
            if (isDarkTheme) Color.Black.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.08f)

        Box(
            modifier
                .then(
                    if (useGlassSurface) {
                        Modifier.liquidGlass(backdrop, layer, luminance, capsuleShape, blurScale = 1.2f)
                    } else {
                        Modifier
                            .sovereignShadow(
                                elevation = 8.dp,
                                shape = capsuleShape,
                                clip = false,
                                spotColor = nonGlassSpotColor,
                                ambientColor = nonGlassAmbientColor,
                            )
                            .border(
                                width = 1.dp,
                                color = nonGlassBorderColor,
                                shape = capsuleShape,
                            )
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, capsuleShape)
                    },
                ).clip(capsuleShape)
                .clickable {
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .fillMaxHeight()
                    // No vertical padding: the progress line is bottom-aligned inside its own 16dp
                    // touch box, so the line already floats 8dp above whatever the bottom edge is.
                    // Padding on top of that pushed it back up against the artwork. Everything else
                    // in this row is centred, so losing the inset costs them nothing.
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // PlayerControlLayout is a fillMaxWidth Row with SpaceEvenly and weight(1f) on every
                // button, so it consumes whatever width it is handed. The old layout kept it in check
                // with Column(width = 600.dp); inside a capsule it must be boxed to a fixed width or
                // it spreads across the whole bar and pushes the other two clusters out of view.
                Box(Modifier.width(200.dp)) {
                    PlayerControlLayout(
                        controllerState,
                        isSmallSize = true,
                        plainPlayPause = true,
                        horizontalPadding = 0.dp,
                        // Follow active MaterialTheme primary so song-artwork dynamic theming
                        // propagates to the desktop/folded MiniPlayer controls as well.
                        activeColor = MaterialTheme.colorScheme.primary,
                        contentColor = textColor,
                    ) {
                        sharedViewModel.onUIEvent(it)
                    }
                }
                VerticalDivider(
                    modifier = Modifier.height(28.dp).padding(horizontal = 14.dp),
                    color = textColor.copy(alpha = 0.2f),
                )
                // The whole track cluster is the hover target, not the progress line itself:
                // pointing anywhere near the title thickens the slider and reveals the
                // timestamps, so a 2dp line never has to be hit precisely. Apple hides the
                // times behind a much smaller hover area and it is the single most complained
                // about part of their Tahoe player.
                val trackInteraction = remember { MutableInteractionSource() }
                val isTrackHovered by trackInteraction.collectIsHoveredAsState()
                // The artwork is carved out of that hover: pointing at it keeps the track shown and
                // offers the full-screen lyrics button instead of swapping to the timestamps.
                val artworkInteraction = remember { MutableInteractionSource() }
                val isArtworkHovered by artworkInteraction.collectIsHoveredAsState()
                val showScrubber = (isTrackHovered && !isArtworkHovered) || isSliding
                // A Box, not a Column: the [artwork -> text] content is centred on the capsule's own
                // vertical axis and the progress line hangs off the bottom edge. Stacking them in a
                // Column instead centres the PAIR, which pushes the content above the axis by half
                // the slider's height. Across the 60dp capsule that lands the ~33dp content at 13-46
                // and the line at 52, clear of the content by ~6dp. The old stacked layout could not
                // fit its 56dp of children in a padded 52dp box at all, and overlapped by 4dp.
                Box(
                    modifier =
                        Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                            .hoverable(trackInteraction),
                ) {
                    // Trim.Both + Alignment.Center: the app font carries most of its slack under
                    // the baseline, so glyphs ride low inside their own line box — the box was
                    // centred all along, the DIGITS were not. This centres and hugs the glyphs.
                    val scrubberDigits =
                        typo().bodySmall.copy(
                            lineHeight = 11.sp,
                            lineHeightStyle =
                                LineHeightStyle(
                                    alignment = LineHeightStyle.Alignment.Center,
                                    trim = LineHeightStyle.Trim.Both,
                                ),
                        )
                    // Hovering swaps the WHOLE content block — artwork included — out for the
                    // timestamps, the way Apple's capsule does. The two cross-fade through alpha
                    // rather than AnimatedVisibility, because an alpha of 0 is still MEASURED: the
                    // content keeps donating its height, so nothing around it reflows as the pointer
                    // arrives, and the swap area needs no hardcoded height.
                    val infoAlpha by animateFloatAsState(
                        targetValue = if (showScrubber) 0f else 1f,
                        animationSpec = tween(200),
                        label = "CapsuleInfoAlpha",
                    )
                    Row(
                        modifier =
                            Modifier
                                .align(Alignment.Center)
                                .graphicsLayer { alpha = infoAlpha },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 32dp, not 40: the artwork is the tallest thing in the content row, so it
                        // sets the floor under the capsule's own height once the progress box is
                        // hung below it. At 40 the shortest capsule that still cleared the line
                        // was 72dp, which read as a slab rather than a floating pill.
                        Box(
                            modifier =
                                Modifier
                                    .size(32.dp)
                                    .clip(ArtworkShape)
                                    .hoverable(artworkInteraction),
                            contentAlignment = Alignment.Center,
                        ) {
                            val artworkHandoff = LocalPlayerArtworkHandoff.current
                            val artworkUrl = effectiveSongEntity?.thumbnails
                            LaunchedEffect(artworkHandoff, artworkUrl) {
                                artworkHandoff?.expect(artworkUrl)
                            }
                            AsyncImage(
                                model =
                                    ImageRequest
                                        .Builder(LocalPlatformContext.current)
                                        .data(artworkUrl)
                                        .diskCachePolicy(CachePolicy.ENABLED)
                                        .apply {
                                            if (artworkUrl != null) {
                                                diskCacheKey(artworkUrl + "BIGGER")
                                            }
                                        }
                                        .crossfade(550)
                                        .build(),
                                onSuccess = {
                                    artworkHandoff?.publish(artworkUrl, it.result.image.toImageBitmap())
                                },
                                placeholder = rememberHolderPainter(),
                                error = rememberHolderPainter(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            // The Apple Music lyrics view's open-in-full button, reachable from the capsule.
                            androidx.compose.animation.AnimatedVisibility(
                                visible = isArtworkHovered,
                                enter = fadeIn(),
                                exit = fadeOut(),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.4f))
                                            .clickable(onClick = onOpenFullscreenLyrics),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.24f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = SimpIcons.OpenInFull,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = (effectiveSongEntity?.title ?: "").toString(),
                                // labelSmall is 14sp — oversized against a 40dp artwork; keep its
                                // weight, drop the size a notch.
                                style = typo().labelSmall.copy(fontSize = 12.sp),
                                color = textColor,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .wrapContentHeight(
                                            align = Alignment.CenterVertically,
                                        ).basicMarquee(
                                            iterations = Int.MAX_VALUE,
                                            animationMode = MarqueeAnimationMode.Immediately,
                                        ).focusable(),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.animation.AnimatedVisibility(visible = effectiveSongEntity?.isExplicit == true) {
                                    ExplicitBadge(
                                        modifier =
                                            Modifier
                                                .size(16.dp)
                                                .padding(end = 4.dp),
                                    )
                                }
                                Text(
                                    text = playbackSurface.activeTargetBanner ?: (effectiveSongEntity?.artistName?.connectArtists() ?: ""),
                                    style = typo().bodySmall,
                                    color = textColor.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    // fill = false so the artist name gives the label room instead
                                    // of claiming the whole row and pushing it out of view.
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                // On the artist line rather than with the timestamps: that row
                                // rides `alpha = 1f - infoAlpha`, so it only exists while the
                                // pointer is over the capsule — a crossfade cue nobody sees
                                // unless they happen to be hovering is no cue at all.
                                MiniPlayerDesktopCrossfadeCue(
                                    timelineFlow = sharedViewModel.timeline,
                                    sweepState = crossfadeSweepState,
                                    textColor = textColor,
                                )
                            }
                        }
                    }
                    MiniPlayerDesktopTimelineLeaf(
                        sharedViewModel = sharedViewModel,
                        loading = effectiveLoading,
                        isSliding = isSliding,
                        onSlidingChange = { isSliding = it },
                        showScrubber = showScrubber,
                        formatState = formatState,
                        textColor = textColor,
                        progressColor = progressColor,
                        infoAlpha = infoAlpha,
                        scrubberDigits = scrubberDigits,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                VerticalDivider(
                    modifier = Modifier.height(28.dp).padding(horizontal = 14.dp),
                    color = textColor.copy(alpha = 0.2f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 40dp cell to sit on the IconButton grid, and size 32 on purpose:
                    // HeartCheckBox pads 4dp per side internally, so 32 yields the same 24dp
                    // glyph the neighbouring icons draw at — 26 left an 18dp heart that read
                    // as extra padding around a smaller icon.
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        HeartCheckBox(checked = controllerState.isLiked, size = 32) {
                            sharedViewModel.onUIEvent(UIEvent.ToggleLike)
                        }
                    }
                    IconButton(
                        onClick = { sharedViewModel.openConnectSheet() },
                    ) {
                        com.maxrave.simpmusic.ui.screen.player.content.OutputGlyphWithPresenceDot(
                            icon = miniActiveOutput.icon(),
                            tint =
                                if (miniActiveOutput.isExternalOrRemote) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    textColor
                                },
                            showPresenceDot = miniActiveOutput.hasAvailableConnectPeers,
                            dotColor = MaterialTheme.colorScheme.primary,
                            dotCutoutColor = Color.Black.copy(alpha = 0.45f),
                            iconSize = 22.dp,
                        )
                    }
                    IconButton(
                        onClick = {
                            showQueueBottomSheet = true
                        },
                    ) {
                        Icon(
                            imageVector = SimpIcons.QueueMusic,
                            tint = textColor,
                            contentDescription = "",
                        )
                    }
                    // Desktop mini player button (JVM only)
                    if (getPlatform() == Platform.Desktop) {
                        IconButton(onClick = { toggleMiniPlayer() }) {
                            Icon(
                                imageVector = SimpIcons.PictureInPictureAlt,
                                tint = textColor,
                                contentDescription = "Mini Player",
                            )
                        }
                    }
                    var isVolumeSliding by rememberSaveable {
                        mutableStateOf(false)
                    }
                    var volumeValue by rememberSaveable {
                        mutableFloatStateOf(0f)
                    }
                    LaunchedEffect(key1 = controllerState, key2 = isVolumeSliding) {
                        if (!isVolumeSliding) {
                            volumeValue = controllerState.volume
                        }
                    }
                    // Remembers the level to come back to when unmuting, so the button restores
                    // what the user was listening at instead of jumping to full volume.
                    // Starting muted leaves nothing to restore, so full volume stays the fallback.
                    var previousVolumeValue by rememberSaveable {
                        mutableFloatStateOf(controllerState.volume.takeIf { it > 0f } ?: 1f)
                    }
                    LaunchedEffect(controllerState.volume) {
                        if (controllerState.volume > 0f) {
                            previousVolumeValue = controllerState.volume
                        }
                    }
                    // Vertical volume popup anchored on the speaker icon, the way a context menu
                    // opens: a Popup draws outside the capsule's bounds, so the capsule keeps its
                    // width instead of expanding sideways as it used to. `hoverable` sits on the
                    // anchor Box AND on the popup body, otherwise the popup closes the moment the
                    // pointer leaves the icon and the slider becomes impossible to reach.
                    val volumeInteraction = remember { MutableInteractionSource() }
                    val isVolumeHovered by volumeInteraction.collectIsHoveredAsState()
                    val popupInteraction = remember { MutableInteractionSource() }
                    val isPopupHovered by popupInteraction.collectIsHoveredAsState()
                    Box(modifier = Modifier.hoverable(volumeInteraction)) {
                        IconButton(
                            onClick = {
                                // Toggle mute/unmute
                                if (controllerState.volume > 0f) {
                                    sharedViewModel.onUIEvent(UIEvent.UpdateVolume(0f))
                                } else {
                                    sharedViewModel.onUIEvent(
                                        UIEvent.UpdateVolume(previousVolumeValue.coerceIn(0.1f, 1f)),
                                    )
                                }
                            },
                        ) {
                            Icon(
                                imageVector =
                                    if (controllerState.volume > 0f) {
                                        SimpIcons.VolumeUp
                                    } else {
                                        SimpIcons.VolumeOff
                                    },
                                tint = textColor,
                                contentDescription = if (controllerState.volume > 0f) "Mute" else "Unmute",
                            )
                        }
                        // Releasing the mouse above the popup — which is what happens when you drag
                        // the thumb to the top — drops the hover and `isVolumeSliding` in the same
                        // frame, so the popup used to vanish right under the user's hand. Hold it
                        // open for a beat instead: moving back in cancels this effect before the
                        // delay elapses, so the popup stays.
                        var isVolumePopupVisible by remember { mutableStateOf(false) }
                        LaunchedEffect(isVolumeHovered, isPopupHovered, isVolumeSliding) {
                            if (isVolumeHovered || isPopupHovered || isVolumeSliding) {
                                isVolumePopupVisible = true
                            } else {
                                delay(400)
                                isVolumePopupVisible = false
                            }
                        }
                        if (isVolumePopupVisible) {
                            Popup(
                                alignment = Alignment.TopCenter,
                                offset = IntOffset(0, with(density) { -(VOLUME_POPUP_HEIGHT + 4.dp).roundToPx() }),
                            ) {
                                Column(
                                    modifier =
                                        Modifier
                                            .hoverable(popupInteraction)
                                            .width(44.dp)
                                            .height(VOLUME_POPUP_HEIGHT)
                                            .clip(RoundedCornerShape(14.dp))
                                            // Theme surface, not `background` — that one animates to the
                                            // artwork's palette colour, which turned the popup olive green
                                            // for one cover and pink for the next.
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f))
                                            .padding(vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = (volumeValue * 100).roundToInt().toString(),
                                        style = typo().bodySmall,
                                        color = textColor.copy(alpha = 0.7f),
                                        maxLines = 1,
                                    )
                                    // Weighted box: whatever height is left after the label and the icon, the slider
                                    // centres inside it. A fixed-height popup used to overflow — 96dp of slider plus
                                    // label, icon, spacing and padding came to 164dp in a 148dp popup, so the icon
                                    // was swallowed and the track sat glued to the bottom edge.
                                    Box(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        LeftToRight {
                                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                                                // A vertical Slider is a horizontal one rotated a quarter
                                                // turn: graphicsLayer rotates the drawing AND the pointer
                                                // input, so drag direction follows the visual.
                                                val sliderState = rememberSliderState(value = volumeValue, trackRange = 0f..1f)
                                                sliderState.value = volumeValue
                                                Slider(
                                                    state = sliderState,
                                                    onValueChangeFinished = {
                                                        isVolumeSliding = false
                                                        sharedViewModel.onUIEvent(
                                                            UIEvent.UpdateVolume(volumeValue.coerceIn(0f, 1f)),
                                                        )
                                                    },
                                                    onValueChange = {
                                                        isVolumeSliding = true
                                                        volumeValue = it
                                                    },
                                                    modifier =
                                                        Modifier
                                                            .graphicsLayer {
                                                                // transformOrigin(0, 0) and place(-width, 0) below are
                                                                // a pair — they only work together. Dropping the origin
                                                                // and centring the rotation leaves the slider drawn
                                                                // outside its own node, where the popup's clip() eats
                                                                // it and nothing shows at all.
                                                                rotationZ = 270f
                                                                transformOrigin = TransformOrigin(0f, 0f)
                                                            }.layout { measurable, constraints ->
                                                                val placeable =
                                                                    measurable.measure(
                                                                        Constraints(
                                                                            minWidth = constraints.minHeight,
                                                                            maxWidth = constraints.maxHeight,
                                                                            minHeight = constraints.minWidth,
                                                                            maxHeight = constraints.maxWidth,
                                                                        ),
                                                                    )
                                                                layout(placeable.height, placeable.width) {
                                                                    placeable.place(-placeable.width, 0)
                                                                }
                                                            }.width(VOLUME_SLIDER_LENGTH),
                                                    track = { sliderState ->
                                                        SliderDefaults.Track(
                                                            modifier =
                                                                Modifier
                                                                    .height(4.dp),
                                                            enabled = true,
                                                            sliderState = sliderState,
                                                            colors =
                                                                SliderDefaults.colors().copy(
                                                                    thumbColor = textColor,
                                                                    activeTrackColor = textColor,
                                                                    inactiveTrackColor = textColor.copy(alpha = 0.3f),
                                                                ),
                                                            thumbTrackGapSize = 0.dp,
                                                            drawTick = { _, _ -> },
                                                            drawStopIndicator = null,
                                                        )
                                                    },
                                                    thumb = {
                                                        // No thumb: it never sat visually centred on the rotated track, and the
                                                        // slider drags the same without one — the active/inactive split marks the level.
                                                        Spacer(Modifier.size(0.dp))
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    Icon(
                                        imageVector =
                                            if (controllerState.volume > 0f) {
                                                SimpIcons.VolumeUp
                                            } else {
                                                SimpIcons.VolumeOff
                                            },
                                        tint = textColor.copy(alpha = 0.7f),
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                    IconButton(onClick = { onClose() }) {
                        Icon(SimpIcons.Close, "", tint = textColor)
                    }
                }
            }
        }
    }
}

private val VOLUME_POPUP_HEIGHT = 180.dp
private val VOLUME_SLIDER_LENGTH = 96.dp

/**
 * The capsule player's progress bar: a real [Slider] so it can be dragged, drawn over a
 * buffered-position indicator. [trackHeight] and [thumbSize] are what make it read as a
 * hairline at rest and as a scrubber on hover — pass `thumbSize = 0.dp` to hide the thumb
 * without losing the drag target, which stays the full 16dp row height either way.
 */
@Composable
private fun CapsuleProgress(
    sliderValue: Float,
    loading: Boolean,
    trackHeight: Dp,
    thumbSize: Dp,
    textColor: Color,
    progressColor: Color,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) = LeftToRight {
    Box(
        modifier = modifier.height(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            // Buffering turns the track into an indeterminate sweep, the same language NowPlaying's
            // scrubber uses. It REPLACES the slider rather than sitting under it: a
            // LinearProgressIndicator underneath was tried here once and removed, because the Slider
            // reserves room for its thumb at both ends while the indicator runs edge to edge, and
            // the two tracks were visibly different lengths. Only one is ever on screen.
            //
            // Nothing here is gated on the platform — CapsuleProgress is only ever built by the
            // Desktop arm of MiniPlayer. The Android arm swaps its play/pause button for a spinner
            // instead, and reads the same `loading` flag to do it.
            Crossfade(targetState = loading, label = "capsuleProgress") { isLoading ->
                // Both branches are boxed to the full height and centred, so the Crossfade's own
                // Box never changes size. Its default alignment is TopStart and it measures to the
                // tallest child currently visible — with a 2dp indicator against a Slider that is
                // taller, the bar pins to the top of the box mid-transition and then drops to the
                // middle when the Slider leaves composition. It reads as the track falling in.
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (isLoading) {
                        LinearProgressIndicator(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(trackHeight)
                                    .clip(RoundedCornerShape(8.dp)),
                            // The capsule's own colours, not NowPlaying's hardcoded greys: this track
                            // sits on liquid glass whose tone follows the artwork behind it.
                            color = progressColor,
                            trackColor = textColor.copy(alpha = 0.25f),
                            strokeCap = StrokeCap.Round,
                        )
                    } else {
                        val sliderState = rememberSliderState(value = sliderValue / 100f)
                        sliderState.value = sliderValue / 100f
                        Slider(
                            // Fraction, not 0..100: SliderState.trackRange is 0f..1f here.
                            state = sliderState,
                            onValueChange = onValueChange,
                            onValueChangeFinished = onValueChangeFinished,
                            modifier = Modifier.fillMaxWidth(),
                            track = { sliderState ->
                                SliderDefaults.Track(
                                    modifier = Modifier.height(trackHeight),
                                    enabled = true,
                                    sliderState = sliderState,
                                    colors =
                                        SliderDefaults.colors().copy(
                                            thumbColor = progressColor,
                                            activeTrackColor = progressColor,
                                            inactiveTrackColor = textColor.copy(alpha = 0.25f),
                                        ),
                                    thumbTrackGapSize = 0.dp,
                                    drawTick = { _, _ -> },
                                    drawStopIndicator = null,
                                )
                            },
                            thumb = {
                                if (thumbSize > 0.dp) {
                                    SliderDefaults.Thumb(
                                        modifier = Modifier.size(thumbSize),
                                        thumbSize = DpSize(thumbSize, thumbSize),
                                        interactionSource = remember { MutableInteractionSource() },
                                        colors =
                                            SliderDefaults.colors().copy(
                                                thumbColor = progressColor,
                                                activeTrackColor = progressColor,
                                                inactiveTrackColor = textColor.copy(alpha = 0.25f),
                                            ),
                                        enabled = true,
                                    )
                                } else {
                                    Spacer(Modifier.size(0.dp))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MiniPlayerWavyProgressRing(
    timelineFlow: kotlinx.coroutines.flow.StateFlow<com.maxrave.domain.data.model.streams.TimeLine>,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val timeline by timelineFlow.collectAsStateWithLifecycle()
    val targetProgress =
        if (timeline.total > 0L && timeline.current >= 0L) {
            timeline.current.toFloat() / timeline.total
        } else {
            0f
        }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
        label = "MiniPlayerWavyProgress",
    )
    val ringStroke = Stroke(width = with(LocalDensity.current) { 3.dp.toPx() }, cap = StrokeCap.Round)
    CircularWavyProgressIndicator(
        progress = { animatedProgress },
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        stroke = ringStroke,
        trackStroke = ringStroke,
        amplitude = { p -> if (p > 0f && isPlaying) 1f else 0f },
    )
}

@Composable
private fun MiniPlayerLinearProgress(
    timelineFlow: kotlinx.coroutines.flow.StateFlow<com.maxrave.domain.data.model.streams.TimeLine>,
    color: Color,
    remoteProgress: Float? = null,
) {
    val timeline by timelineFlow.collectAsStateWithLifecycle()
    val targetProgress =
        remoteProgress ?: if (timeline.total > 0L && timeline.current >= 0L) {
            timeline.current.toFloat() / timeline.total
        } else {
            0f
        }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
        label = "MiniPlayerLinearProgress",
    )
    LinearProgressIndicator(
        progress = { animatedProgress },
        modifier =
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    color = Color.Transparent,
                    shape = RoundedCornerShape(4.dp),
                ),
        color = color,
        trackColor = Color.Transparent,
        strokeCap = StrokeCap.Round,
        drawStopIndicator = {},
    )
}

@Composable
private fun MiniPlayerDesktopCrossfadeCue(
    timelineFlow: kotlinx.coroutines.flow.StateFlow<com.maxrave.domain.data.model.streams.TimeLine>,
    sweepState: androidx.compose.runtime.State<Float>,
    textColor: Color,
) {
    val isCrossfading by remember(timelineFlow) {
        timelineFlow.map { it.isCrossfading }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(timelineFlow.value.isCrossfading)
    AnimatedVisibility(
        visible = isCrossfading,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val shimmerSpan = 140f
        val shimmerHead = sweepState.value * (shimmerSpan * 3f) - shimmerSpan
        Text(
            text = " · " + stringResource(Res.string.crossfading),
            style =
                typo().bodySmall.copy(
                    brush =
                        Brush.horizontalGradient(
                            0f to textColor.copy(alpha = 0.45f),
                            0.5f to Color.White,
                            1f to textColor.copy(alpha = 0.45f),
                            startX = shimmerHead,
                            endX = shimmerHead + shimmerSpan,
                            tileMode = TileMode.Clamp,
                        ),
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MiniPlayerDesktopTimelineLeaf(
    sharedViewModel: SharedViewModel,
    loading: Boolean,
    isSliding: Boolean,
    onSlidingChange: (Boolean) -> Unit,
    showScrubber: Boolean,
    formatState: com.maxrave.domain.data.entities.NewFormatEntity?,
    textColor: Color,
    progressColor: Color,
    infoAlpha: Float,
    scrubberDigits: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
) {
    val timelineState by sharedViewModel.surfaceTimeline.collectAsStateWithLifecycle()
    var sliderValue by rememberSaveable { mutableFloatStateOf(0f) }

    LaunchedEffect(timelineState, isSliding) {
        if (!isSliding) {
            sliderValue =
                if (timelineState.total > 0L) {
                    timelineState.current.toFloat() * 100 / timelineState.total.toFloat()
                } else {
                    0f
                }
        }
    }

    Box(modifier = modifier) {
        Row(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .graphicsLayer { alpha = 1f - infoAlpha },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = timelineState.elapsedLabel(sliderValue / 100f),
                style = scrubberDigits,
                color = textColor.copy(alpha = 0.7f),
                maxLines = 1,
            )
            formatState.toAudioQualityLabel()?.let { quality ->
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = SimpIcons.Headphones,
                        contentDescription = null,
                        tint = textColor.copy(alpha = 0.45f),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = quality,
                        style = scrubberDigits,
                        color = textColor.copy(alpha = 0.45f),
                        maxLines = 1,
                    )
                }
            }
            Text(
                text =
                    if (timelineState.isLive) {
                        stringResource(Res.string.live_badge)
                    } else {
                        "−" +
                            formatDuration(
                                (timelineState.total * (1f - sliderValue / 100f)).roundToLong(),
                            )
                    },
                style = scrubberDigits,
                color = textColor.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
        CapsuleProgress(
            sliderValue = sliderValue,
            loading = loading,
            trackHeight = if (showScrubber) 4.dp else 2.dp,
            thumbSize = 0.dp,
            textColor = textColor,
            progressColor = progressColor,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            onValueChange = {
                onSlidingChange(true)
                sliderValue = it * 100f
            },
            onValueChangeFinished = {
                onSlidingChange(false)
                sharedViewModel.onUIEvent(UIEvent.UpdateProgress(sliderValue))
            },
        )
    }
}
