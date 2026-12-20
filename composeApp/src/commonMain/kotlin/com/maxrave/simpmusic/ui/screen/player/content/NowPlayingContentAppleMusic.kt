package com.maxrave.simpmusic.ui.screen.player.content

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.maxrave.domain.mediaservice.version.SurfacePriority
import com.maxrave.domain.mediaservice.version.VideoAlignmentMode
import com.maxrave.domain.mediaservice.version.VideoQualityPreference
import com.maxrave.domain.mediaservice.version.VideoSurfaceState

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.size.Precision
import com.kyant.backdrop.highlight.Highlight
import com.maxrave.common.Config.MAIN_PLAYER
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.MediaPlayerView
import com.maxrave.simpmusic.expect.ui.SovereignArtBlurCache
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import com.maxrave.simpmusic.expect.ui.isSovereignBlurAllowed
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.expect.ui.rememberDeviceVolumeController
import com.maxrave.simpmusic.expect.ui.sovereignBlur
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.extension.LeftToRight
import com.maxrave.simpmusic.extension.smoothScrimBrush
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.LyricText
import com.maxrave.simpmusic.ui.component.ExplicitBadge
import com.maxrave.simpmusic.ui.component.LiquidGlassIconButton
import com.maxrave.simpmusic.ui.component.rememberHolderPainter
import com.maxrave.simpmusic.ui.icon.Forward5
import com.maxrave.simpmusic.ui.icon.Fullscreen
import com.maxrave.simpmusic.ui.icon.Replay5
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Subtitles
import com.maxrave.simpmusic.ui.icon.SubtitlesOff
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_COMPACT_ART_CORNER
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_COMPACT_ART_GAP
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_COMPACT_ART_SIZE
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_HEADER_HORIZONTAL_PADDING
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_LYRICS_IDLE_MS
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.APPLE_MUSIC_QUEUE_GLIDE_DP
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicBottomCluster
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicHeaderActions
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicLyricStrip
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicLyricsBody
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicMeshBackdrop
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicMorphGeometry
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicMotionState
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicPanel
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicQueueBody
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.LocalChromeSoftened
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.LocalPlayerChrome
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.additiveChrome
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.chromeWhite
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AudioOutputSheetHost
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicTypography
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.AppleMusicView
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.appleMusicFadeBetween
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.appleMusicGradientColorAt
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.appleMusicGradientStops
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.appleMusicVerticalFadeEdges
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.computeMorphGeometry
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.rememberAppleMusicMeshBackdropState
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.songInfoSlide
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.toPanel
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.toView
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.displayName
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.rememberAppleMusicMesh
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.rememberAppleMusicTypography
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerSheetState
import com.maxrave.simpmusic.ui.screen.player.rememberPlayerArtworkHandoffPainter
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.graphics.api.EffectUniformSlot
import com.streamify.graphics.api.streamifyEffect
import com.streamify.graphics.effect.AmbientGlowEffect
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.back
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The Apple Music Now Playing style: a style-internal dock (Lyrics · [Output | Listen Together] ·
 * Queue) swaps the BODY between three full-screen views instead of scrolling a single column, à la
 * [NowPlayingContentSpotify]/[NowPlayingContentM3Expressive]. MAIN stands on a mesh made of the
 * artwork's own colours; LYRICS and QUEUE on the frosted cover art — see [AppleMusicMainView].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingContentAppleMusic(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
) {
    // Seeded from the view model, not from MAIN: this player lives in a ModalBottomSheet, so
    // dismissing it disposes the tree and rememberSaveable dies with it. rememberSaveable is still
    // the right holder WITHIN a session (it survives rotation without a round trip), the view model
    // just supplies where the user was last.
    val sharedViewModel: SharedViewModel = koinInject()
    val dataStoreManager: DataStoreManager = koinInject()
    val endlessQueueFlow =
        remember(dataStoreManager) {
            dataStoreManager.endlessQueue.map { it == DataStoreManager.TRUE }
        }
    val endlessQueueEnabled by endlessQueueFlow.collectAsStateWithLifecycle(initialValue = false)
    var viewState by rememberSaveable {
        mutableStateOf(
            sharedViewModel.lastPlayerViewTab.value
                ?.let { saved -> AppleMusicView.entries.firstOrNull { it.name == saved } }
                ?: AppleMusicView.MAIN,
        )
    }
    LaunchedEffect(viewState) { sharedViewModel.setLastPlayerViewTab(viewState.name) }

    // Lyrics can disappear mid-session (provider swap gone offline, a track that simply has none)
    // — fall back to MAIN rather than stranding the user on an empty body, matching the dock's own
    // disabled-Lyrics-button gate.
    //
    // The wait is the whole point. Every track change rebuilds NowPlayingScreenData from scratch
    // with lyricsData = null and only THEN fetches (SharedViewModel.kt:342), so "null" is the
    // normal state of every song for as long as the request takes. Reacting to it immediately —
    // which is what this did — threw the user out of the lyrics tab on every single skip, even
    // when the incoming track had lyrics arriving a moment later. Lyrics landing restarts this
    // effect and cancels the wait, so the fallback only ever fires for a track that really has
    // none.
    LaunchedEffect(state.screenData.lyricsData, viewState) {
        if (viewState != AppleMusicView.LYRICS || state.screenData.lyricsData != null) return@LaunchedEffect
        delay(LYRICS_ABSENCE_GRACE_MS)
        viewState = AppleMusicView.MAIN
    }

    // This style has no scroll and no collapsed toolbar (unlike Classic/M3E); park the shared
    // toolbar-visibility flag at false so a style switch mid-session can't leave it stuck shown.
    LaunchedEffect(Unit) {
        actions.onToolbarVisibilityChange(false)
    }

    val targetPaletteColor = state.startColor.targetValue
    val targetSeedColor = if (targetPaletteColor == Color.Black) seed else targetPaletteColor
    val activePillContainer = remember(targetSeedColor) { lerp(targetSeedColor, Color.White, 0.75f) }
    val activePillContent = remember(targetSeedColor) { lerp(targetSeedColor, Color.Black, 0.6f) }
    val seedColorProvider: () -> Color =
        remember(state.startColor) {
            {
                val c = state.startColor.value
                if (c == Color.Black) seed else c
            }
        }

    // Only a Spotify canvas takes the whole page now; Apple Music's animated artwork plays in the
    // artwork's own frame (see AppleMusicMainView), so it neither blacks the page out nor hides the
    // controls.
    val fullscreenCanvas = state.screenData.canvasData?.let { !it.isAnimatedArtwork() } == true
    val videoSurfaceState = state.mediaVersionSwitchState.videoSurfaceState
    val wantsVideoSurface =
        videoSurfaceState is VideoSurfaceState.PreparingVideo ||
            videoSurfaceState is VideoSurfaceState.VideoRendering
    // A letterboxed video backdrop: the one backdrop the PlayerChrome blend stays off over (#558).
    val isVideoBackdrop =
        state.screenData.canvasData == null &&
            (wantsVideoSurface || (state.screenData.isVideo && state.shouldShowVideo))
    val showCanvasBackdrop =
        viewState == AppleMusicView.MAIN &&
            (fullscreenCanvas || isVideoBackdrop)

    val deviceVolumeController = rememberDeviceVolumeController()
    val typography = rememberAppleMusicTypography()
    val localDensity = LocalDensity.current

    // The canvas page is black and every other state is the artwork gradient — but the swap must
    // NOT be instant. viewState flips the moment a tab is tapped, while the Crossfade below still
    // spends 300ms fading MAIN out: a hard swap repaints the page bright underneath a canvas that
    // is still on screen, which is the flicker when leaving MAIN for Queue/Lyrics and again on the
    // way back. Fading the black layer on the SAME 300ms curve keeps the two in step.
    val canvasBackdropAlpha by animateFloatAsState(
        targetValue = if (showCanvasBackdrop && fullscreenCanvas) 1f else 0f,
        animationSpec = tween(300),
        label = "appleMusicCanvasBackdrop",
    )

    // Where the sound leaves by. The player lists its own outputs; while casting, the receiver is
    // the answer instead. Named by the same rule the output sheet uses, so the caption and the
    // ticked row can never disagree.
    val player = koinInject<MediaPlayerHandler>().player
    val audioOutputs by player.audioOutputs.collectAsStateWithLifecycle()
    val audioPipeline by player.audioPipeline.collectAsStateWithLifecycle()
    val activeOutputName = audioOutputs.firstOrNull { it.isActive }?.displayName()
    val outputName = state.activeOutput.label ?: activeOutputName
    var showOutputSheet by rememberSaveable { mutableStateOf(false) }
    val openOutput = { showOutputSheet = true }

    val reduceMotion = LocalReduceMotion.current
    val motionScope = rememberCoroutineScope()
    val motionState = remember { AppleMusicMotionState(initialPanel = viewState.toPanel()) }

    var isScrubbingSeekBar by remember { mutableStateOf(false) }
    var isDraggingVolume by remember { mutableStateOf(false) }
    var lyricsInteractionNonce by remember { mutableIntStateOf(0) }
    var measuredDeckHeightDp by remember { mutableStateOf(260.dp) }
    var measuredDeckHeightPx by remember { mutableStateOf(with(localDensity) { 260.dp.toPx() }) }
    var measuredTitleHeightDp by remember { mutableStateOf(58.dp) }
    var isQueueAtTop by remember { mutableStateOf(true) }
    val flickThresholdPxPerSec = with(localDensity) { QUEUE_FLICK_VELOCITY_DP_PER_SEC.toPx() }
    val isDeckInteracting = isScrubbingSeekBar || isDraggingVolume || showOutputSheet

    // Keep viewState (saved across rotation/process death) and motionState in sync.
    val selectView: (AppleMusicView) -> Unit = { next ->
        viewState = next
        lyricsInteractionNonce++
        motionState.selectPanel(target = next.toPanel(), scope = motionScope, reduceMotion = reduceMotion)
    }
    LaunchedEffect(viewState, reduceMotion) {
        if (motionState.activePanel != viewState.toPanel() && !motionState.isQueueDragging) {
            motionState.selectPanel(target = viewState.toPanel(), scope = motionScope, reduceMotion = reduceMotion)
        }
    }
    LaunchedEffect(motionState.activePanel) {
        val panelView = motionState.activePanel.toView()
        if (viewState != panelView && !motionState.isQueueDragging) {
            viewState = panelView
        }
    }
    LaunchedEffect(motionState.activePanel, motionState.deckRequestedVisible, isDeckInteracting, lyricsInteractionNonce) {
        if (motionState.activePanel == AppleMusicPanel.LYRICS && motionState.deckRequestedVisible && !isDeckInteracting) {
            delay(APPLE_MUSIC_LYRICS_IDLE_MS)
            motionState.setDeckVisible(visible = false, scope = motionScope, reduceMotion = reduceMotion)
        }
    }

    // Backdrop source for the Desktop dismiss button below. The glass layers MUST be a sibling of
    // the button, never its parent: nesting the button inside the source is the render-feedback
    // loop that crashes the RuntimeShader.
    val panelBackdrop = rememberBackdrop(Color.Black)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .then(
                        if (getPlatform() == Platform.Desktop && LocalLiquidGlassEnabled.current) {
                            Modifier.layerBackdrop(panelBackdrop)
                        } else {
                            Modifier
                        },
                    ),
        ) {
            AppleMusicArtworkBackdrop(state = state, actions = actions, seedColorProvider = seedColorProvider)
            // Flat black only for a CANVAS (it fills the screen). A video letterboxes, so a black page
            // turns the bars above and below it into dead black slabs — keep the artwork-tinted
            // gradient there.
            if (canvasBackdropAlpha > 0f) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = canvasBackdropAlpha)))
            }
        }
        // PlayerChrome (#558): secondary text and controls blend into the backdrop via
        // Plus/ColorDodge instead of flat white. Off over a video backdrop; softened over
        // the mesh, which is already lit with the cover's own colours.
        CompositionLocalProvider(
            LocalPlayerChrome provides !isVideoBackdrop,
            LocalChromeSoftened provides (!fullscreenCanvas && !isVideoBackdrop),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val statusBarHeight = with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() }
                val meshPage = !fullscreenCanvas && !isVideoBackdrop
                val topInset = if (meshPage && getPlatform() == Platform.Android) statusBarHeight else 0.dp
                val artworkHeight = minOf(maxWidth, maxHeight * ARTWORK_MAX_HEIGHT_FRACTION)
                val fullArtLeftDp = ((maxWidth - artworkHeight) / 2f).coerceAtLeast(0.dp)
                val compactArtTopDp = statusBarHeight + 20.dp + 12.dp
                val compactArtLeftDp = APPLE_MUSIC_HEADER_HORIZONTAL_PADDING
                val bodyTopDp = compactArtTopDp + APPLE_MUSIC_COMPACT_ART_SIZE + 12.dp
                val usableWidthDp = (maxWidth - APPLE_MUSIC_HEADER_HORIZONTAL_PADDING * 2).coerceAtLeast(1.dp)
                val lyricStripReserveDp = 64.dp
                val titleMainTopDp =
                    (maxHeight - measuredDeckHeightDp - lyricStripReserveDp - 20.dp - measuredTitleHeightDp)
                        .coerceAtLeast(0.dp)
                val morphGeo =
                    with(localDensity) {
                        computeMorphGeometry(
                            usableWidthPx = usableWidthDp.toPx(),
                            artTitleGapPx = 16.dp.toPx(),
                            compactArtSizePx = APPLE_MUSIC_COMPACT_ART_SIZE.toPx(),
                            compactTitleGapPx = APPLE_MUSIC_COMPACT_ART_GAP.toPx(),
                            actionsWidthPx = if (state.isUserLoggedIn) 116.dp.toPx() else 84.dp.toPx(),
                            fullArtSizePx = artworkHeight.toPx(),
                            fullArtTopPx = topInset.toPx(),
                            fullArtLeftPx = fullArtLeftDp.toPx(),
                            compactArtTopPx = compactArtTopDp.toPx(),
                            compactArtLeftPx = compactArtLeftDp.toPx(),
                            titleBlockHeightPx = measuredTitleHeightDp.toPx(),
                            titleMainTopOverridePx = titleMainTopDp.toPx(),
                            minDragTravelPx = 240.dp.toPx(),
                        )
                    }
                val queueGlidePx = with(localDensity) { APPLE_MUSIC_QUEUE_GLIDE_DP.toPx() }
                val latestDragTravelPx by rememberUpdatedState(morphGeo.dragTravelPx)
                val latestIsQueueAtTop by rememberUpdatedState(isQueueAtTop)
                val latestReduceMotion by rememberUpdatedState(reduceMotion)
                val queueDismissNestedScroll =
                    remember(motionState, motionScope, flickThresholdPxPerSec) {
                        object : NestedScrollConnection {
                            override fun onPreScroll(
                                available: Offset,
                                source: NestedScrollSource,
                            ): Offset {
                                if (motionState.isQueueDragging && source == NestedScrollSource.UserInput) {
                                    val next = motionState.queueSlide.value - (available.y / latestDragTravelPx)
                                    motionState.scrubQueueDrag(next, motionScope)
                                    return Offset(0f, available.y)
                                }
                                return Offset.Zero
                            }

                            override fun onPostScroll(
                                consumed: Offset,
                                available: Offset,
                                source: NestedScrollSource,
                            ): Offset {
                                if (
                                    source == NestedScrollSource.UserInput &&
                                    latestIsQueueAtTop &&
                                    available.y > 0f &&
                                    motionState.activePanel == AppleMusicPanel.QUEUE
                                ) {
                                    motionState.beginQueueDrag()
                                    val next = motionState.queueSlide.value - (available.y / latestDragTravelPx)
                                    motionState.scrubQueueDrag(next, motionScope)
                                    return Offset(0f, available.y)
                                }
                                return Offset.Zero
                            }

                            override suspend fun onPreFling(available: Velocity): Velocity {
                                if (motionState.isQueueDragging) {
                                    motionState.settleQueueDrag(
                                        velocityYPxPerSec = available.y,
                                        dragTravelPx = latestDragTravelPx,
                                        flickThresholdPxPerSec = flickThresholdPxPerSec,
                                        startedInQueue = true,
                                        scope = motionScope,
                                        reduceMotion = latestReduceMotion,
                                    )
                                    viewState = motionState.activePanel.toView()
                                    return available
                                }
                                return Velocity.Zero
                            }
                        }
                    }
                val mainQueueDragModifier =
                    if (motionState.activePanel == AppleMusicPanel.MAIN) {
                        Modifier.pointerInput(motionState, motionScope, flickThresholdPxPerSec) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val pointerId = down.id
                                var totalDx = 0f
                                var totalDy = 0f
                                var claimed = false
                                val velocityTracker = VelocityTracker()
                                velocityTracker.addPosition(down.uptimeMillis, down.position)

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) {
                                        if (claimed) {
                                            val vy = velocityTracker.calculateVelocity().y
                                            motionState.settleQueueDrag(
                                                velocityYPxPerSec = vy,
                                                dragTravelPx = latestDragTravelPx,
                                                flickThresholdPxPerSec = flickThresholdPxPerSec,
                                                startedInQueue = false,
                                                scope = motionScope,
                                                reduceMotion = latestReduceMotion,
                                            )
                                            viewState = motionState.activePanel.toView()
                                        }
                                        break
                                    }
                                    val delta = change.position - change.previousPosition
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)

                                    if (!claimed) {
                                        // Only claim upward drags once vertical slop is crossed;
                                        // horizontal swipes pass to HorizontalPager and downward
                                        // swipes pass to the Now Playing sheet dismiss.
                                        if (totalDy < -touchSlop && abs(totalDy) > abs(totalDx) * 1.25f) {
                                            claimed = true
                                            motionState.beginQueueDrag()
                                            val next = motionState.queueSlide.value - (delta.y / latestDragTravelPx)
                                            motionState.scrubQueueDrag(next, motionScope)
                                            change.consume()
                                        } else if (abs(totalDx) > touchSlop || totalDy > touchSlop) {
                                            // Lost disambiguation to pager or sheet dismiss.
                                            break
                                        }
                                    } else {
                                        val next = motionState.queueSlide.value - (delta.y / latestDragTravelPx)
                                        motionState.scrubQueueDrag(next, motionScope)
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                val headerQueueDragModifier =
                    if (motionState.activePanel == AppleMusicPanel.QUEUE) {
                        Modifier.pointerInput(motionState, motionScope, flickThresholdPxPerSec) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val pointerId = down.id
                                var totalDx = 0f
                                var totalDy = 0f
                                var claimed = false
                                val velocityTracker = VelocityTracker()
                                velocityTracker.addPosition(down.uptimeMillis, down.position)

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) {
                                        if (claimed) {
                                            val vy = velocityTracker.calculateVelocity().y
                                            motionState.settleQueueDrag(
                                                velocityYPxPerSec = vy,
                                                dragTravelPx = latestDragTravelPx,
                                                flickThresholdPxPerSec = flickThresholdPxPerSec,
                                                startedInQueue = true,
                                                scope = motionScope,
                                                reduceMotion = latestReduceMotion,
                                            )
                                            viewState = motionState.activePanel.toView()
                                        }
                                        break
                                    }
                                    val delta = change.position - change.previousPosition
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)

                                    if (!claimed) {
                                        if (totalDy > touchSlop && abs(totalDy) > abs(totalDx) * 1.25f) {
                                            claimed = true
                                            motionState.beginQueueDrag()
                                            val next = motionState.queueSlide.value - (delta.y / latestDragTravelPx)
                                            motionState.scrubQueueDrag(next, motionScope)
                                            change.consume()
                                        } else if (abs(totalDx) > touchSlop || totalDy < -touchSlop) {
                                            break
                                        }
                                    } else {
                                        val next = motionState.queueSlide.value - (delta.y / latestDragTravelPx)
                                        motionState.scrubQueueDrag(next, motionScope)
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                val currentActivePanel = motionState.activePanel
                val displayPanel =
                    if (currentActivePanel != AppleMusicPanel.MAIN) currentActivePanel else motionState.lastPanel

                // Layer 1: Constant-height mid-panel slot (Lyrics / Queue body).
                // Never resizes when SlidingPlayerDeck hides/reveals — zero LazyColumn jump.
                if (motionState.shouldMountLyricsBody || motionState.shouldMountQueueBody) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(top = bodyTopDp)
                                .graphicsLayer {
                                    when (displayPanel) {
                                        AppleMusicPanel.QUEUE -> {
                                            alpha = motionState.queueBodyAlpha()
                                            translationY = motionState.queueBodyTranslationYPx(queueGlidePx)
                                        }

                                        AppleMusicPanel.LYRICS -> {
                                            val r = motionState.tapPanelReveal.value
                                            alpha = r
                                            translationY = (1f - r) * queueGlidePx
                                        }

                                        AppleMusicPanel.MAIN -> {
                                            alpha = 0f
                                        }
                                    }
                                },
                    ) {
                        when (displayPanel) {
                            AppleMusicPanel.LYRICS ->
                                if (motionState.shouldMountLyricsBody) {
                                    AppleMusicLyricsBody(
                                        state = state,
                                        actions = actions,
                                        typography = typography,
                                        controlsVisible = motionState.deckRequestedVisible,
                                        onToggleControls = {
                                            motionState.setDeckVisible(
                                                visible = !motionState.deckRequestedVisible,
                                                scope = motionScope,
                                                reduceMotion = reduceMotion,
                                            )
                                            lyricsInteractionNonce++
                                        },
                                        onRevealControls = {
                                            motionState.setDeckVisible(
                                                visible = true,
                                                scope = motionScope,
                                                reduceMotion = reduceMotion,
                                            )
                                            lyricsInteractionNonce++
                                        },
                                        onHideControls = {
                                            motionState.setDeckVisible(
                                                visible = false,
                                                scope = motionScope,
                                                reduceMotion = reduceMotion,
                                            )
                                        },
                                        onControlsInteraction = {
                                            lyricsInteractionNonce++
                                        },
                                        bottomDeckOverlayPadding = measuredDeckHeightDp,
                                        measuredDeckHeightPx = { measuredDeckHeightPx },
                                        deckVisibility = { motionState.deckVisibility.value },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }

                            AppleMusicPanel.QUEUE ->
                                if (motionState.shouldMountQueueBody) {
                                    AppleMusicQueueBody(
                                        state = state,
                                        actions = actions,
                                        typography = typography,
                                        activePillContainer = activePillContainer,
                                        activePillContent = activePillContent,
                                        bottomDeckOverlayPadding = measuredDeckHeightDp + 16.dp,
                                        measuredDeckHeightPx = { measuredDeckHeightPx },
                                        deckVisibility = { motionState.deckVisibility.value },
                                        onHidePlayer = {
                                            motionState.setDeckVisible(
                                                visible = false,
                                                scope = motionScope,
                                                reduceMotion = reduceMotion,
                                            )
                                        },
                                        onRevealPlayer = {
                                            motionState.setDeckVisible(
                                                visible = true,
                                                scope = motionScope,
                                                reduceMotion = reduceMotion,
                                            )
                                        },
                                        onAtTopChanged = { isQueueAtTop = it },
                                        extraNestedScrollConnection = queueDismissNestedScroll,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }

                            AppleMusicPanel.MAIN -> Unit
                        }
                    }
                }

                // Layer 2a: Single Artwork / Video Surface + main-only lyric strip / Best Part pill.
                // Driven strictly in graphicsLayer/offset by motionState.collapseProgress().
                AppleMusicMainView(
                    state = state,
                    actions = actions,
                    typography = typography,
                    viewState = currentActivePanel.toView(),
                    onSelectView = selectView,
                    seedColorProvider = seedColorProvider,
                    activePillContainer = activePillContainer,
                    activePillContent = activePillContent,
                    deviceVolumeController = deviceVolumeController,
                    outputName = outputName,
                    onOpenOutput = openOutput,
                    showBottomCluster = false,
                    showMainTitleRow = false,
                    bottomDeckOverlayPadding = measuredDeckHeightDp,
                    morphProgress = { motionState.collapseProgress() },
                    morphGeometry = morphGeo,
                    modifier = Modifier.fillMaxSize().then(mainQueueDragModifier),
                )

                // Layer 2b: Single Title/Artist + Star/More Row — never unmounted or duplicated.
                // Zero basicMarquee resets, zero cold-frame Rect.Zero pop, dynamic overlap-free scale.
                AppleMusicUnifiedHeaderRow(
                    state = state,
                    actions = actions,
                    typography = typography,
                    artworkPagerState = state.artworkPagerState,
                    geometry = morphGeo,
                    collapseProgress = { motionState.collapseProgress() },
                    onMeasuredHeight = { heightDp ->
                        if (heightDp > 0.dp) measuredTitleHeightDp = heightDp
                    },
                    modifier = Modifier.fillMaxWidth().then(headerQueueDragModifier),
                )

                // Layer 2c: Single pinned overlay SlidingPlayerDeck.
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .onSizeChanged { size ->
                                if (motionState.deckVisibility.value == 1f && size.height > 0) {
                                    measuredDeckHeightPx = size.height.toFloat()
                                    measuredDeckHeightDp = with(localDensity) { size.height.toDp() }
                                }
                            }.offset {
                                if (motionState.deckVisibility.value < 0.05f) IntOffset(0, 100_000) else IntOffset.Zero
                            }.graphicsLayer {
                                val v = motionState.deckVisibility.value
                                translationY = (1f - v) * size.height
                                alpha = v
                            },
                ) {
                    AppleMusicBottomCluster(
                        state = state,
                        actions = actions,
                        typography = typography,
                        viewState = currentActivePanel.toView(),
                        onSelectView = selectView,
                        activePillContainer = activePillContainer,
                        activePillContent = activePillContent,
                        deviceVolumeController = deviceVolumeController,
                        outputName = outputName,
                        onOpenOutput = openOutput,
                        topPadding = if (currentActivePanel == AppleMusicPanel.MAIN) 2.dp else 8.dp,
                        autoplayEnabled = endlessQueueEnabled,
                        queueBadgesVisible = currentActivePanel != AppleMusicPanel.QUEUE,
                        onScrubActiveChanged = { isScrubbingSeekBar = it },
                        onVolumeDraggingChanged = { isDraggingVolume = it },
                    )
                }
            }

            // How the page is dismissed depends on its host container, not the OS.
            //
            // In compact/portrait layouts App.kt mounts Now Playing inside PlayerBottomSheet
            // (LocalPlayerSheetState != null), where a grabber is the native way out and tapping
            // it collapses the sheet. On Desktop and tablet landscape App.kt mounts it inside the
            // right-hand LandscapePlayerPanel (LocalPlayerSheetState == null) with ArrowForwardIos;
            // a vertical grabber there points to a gesture that does not exist.
            // MAIN only: Queue and Lyrics each have their own header, and a floating button over
            // those reads as belonging to the list rather than to the panel.
            if (LocalPlayerSheetState.current == null) {
                if (viewState == AppleMusicView.MAIN) {
                    LiquidGlassIconButton(
                        backdrop = panelBackdrop,
                        imageVector = state.dismissIcon,
                        shape = RoundedCornerShape(24.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                        contentDescription = stringResource(Res.string.back),
                        // Same as AnalyticsScreen's back button: a 48dp circle catches only a short arc
                        // of the default directional sweep and reads as rimless. 1.dp is the smallest
                        // step that stays visible without looking like a plain border.
                        highlight = Highlight(width = 1.dp),
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(top = with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() })
                                .padding(DISMISS_BUTTON_INSET)
                                .size(DISMISS_BUTTON_SIZE),
                        onClick = { actions.onDismiss() },
                    )
                }
            } else {
                // Grabber. It sits ABOVE the Crossfade, not inside a view, so it stays put across a tab
                // switch instead of fading with the body — and so Queue/Lyrics get it too. The shell's
                // ModalBottomSheet passes dragHandle = {} for every style, so nothing above this draws one.
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() })
                            .size(width = 64.dp, height = GRABBER_HEIGHT)
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                            ) { actions.onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(width = 36.dp, height = 5.dp)
                                .clip(RoundedCornerShape(50))
                                .additiveChrome(LocalPlayerChrome.current)
                                .background(
                                    if (LocalPlayerChrome.current) {
                                        chromeWhite(0.70f)
                                    } else {
                                        Color.White.copy(alpha = 0.35f)
                                    },
                                ),
                    )
                }
            }

        }
        // ADR-030 review #18: same host as every other style (its collected
        // values are overridden with this content's snapshots so the sheet
        // reads the exact instances the rest of the page already collected).
        AudioOutputSheetHost(
            showOutputSheet = showOutputSheet,
            castState = state.castState,
            onDismiss = { showOutputSheet = false },
            outputsOverride = audioOutputs,
            audioPipelineOverride = audioPipeline,
            deviceVolumeControllerOverride = deviceVolumeController,
            onSelectOutputOverride = { output -> player.selectAudioOutput(output.id) },
            onRefreshOverride = { player.refreshAudioOutputs() },
        )
    }
}

/**
 * MAIN: the artwork edge to edge at the top — uncropped, at its own proportions — dissolving into
 * a mesh of its own colours, with the title row, the current lyric and the shared cluster hung
 * from the bottom of the page.
 *
 * The artwork is square for a still cover: a full-width square, with everything else below it.
 * Apple Music's animated artwork (3:4 or 1:1) plays in a frame of its own shape, top-aligned, and
 * keeps the controls exactly where the still cover put them — they must not jump when the clip
 * arrives a few seconds into the track — so a tall clip's lower part fades out behind the title.
 *
 * A Spotify canvas (9:16, made to fill a phone) still takes the whole page: the controls float on
 * top of it with a scrim and auto-hide via [NowPlayingContentState.showControlLayout]. A tap re-shows
 * hidden controls; a tap on an already-shown VIDEO (not canvas) enters the fullscreen video route.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppleMusicMainView(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    seedColorProvider: () -> Color,
    activePillContainer: Color,
    activePillContent: Color,
    deviceVolumeController: DeviceVolumeController?,
    outputName: String?,
    onOpenOutput: () -> Unit,
    modifier: Modifier = Modifier,
    showBottomCluster: Boolean = true,
    showMainTitleRow: Boolean = true,
    bottomDeckOverlayPadding: Dp = 0.dp,
    morphProgress: () -> Float = { 0f },
    morphGeometry: AppleMusicMorphGeometry? = null,
) {
    val localDensity = LocalDensity.current
    val isRepeatOne = state.controllerState.repeatState is RepeatState.One

    val canvasData = state.screenData.canvasData
    val animatedArtwork = canvasData?.takeIf { it.isAnimatedArtwork() }
    val fullscreenCanvas = canvasData != null && animatedArtwork == null
    val videoSurfaceState = state.mediaVersionSwitchState.videoSurfaceState
    val wantsVideoSurface =
        videoSurfaceState is VideoSurfaceState.PreparingVideo ||
            videoSurfaceState is VideoSurfaceState.VideoRendering
    val isVideoBackdrop =
        canvasData == null &&
            (wantsVideoSurface || (state.screenData.isVideo && state.shouldShowVideo))

    // Same fade/half-blended-frame fix M3E uses: fast fade-in, relaxed fade-out. Only a fullscreen
    // canvas ever hides the controls — every other artwork sits above them, not behind them.
    val controlsAlpha by animateFloatAsState(
        targetValue = if (!fullscreenCanvas || state.showControlLayout) 1f else 0f,
        animationSpec = tween(durationMillis = if (!fullscreenCanvas || state.showControlLayout) 180 else 500, easing = LinearEasing),
        label = "appleMusicControlsAlpha",
    )

    // Over-video controls, exactly like Classic/M3E: hidden by default, a tap on the video shows
    // them, and they auto-hide again after 3s. Subtitles default on, toggled from that overlay.
    var showVideoOverlay by rememberSaveable { mutableStateOf(false) }
    var showSubtitle by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(showVideoOverlay) {
        if (showVideoOverlay) {
            delay(3000)
            showVideoOverlay = false
        }
    }

    // Height of the controls block, for fitting a video above it and sizing the canvas idle overlay.
    // remember, not rememberSaveable: a measured height must not survive a rotation. Seeded near its
    // real value so the first frame does not lay a video out against a wrong one.
    var bottomContentHeightDp by remember { mutableIntStateOf(430) }

    // What the page's mesh is read from: the cover, or the animated artwork's still once it is up —
    // the page should continue whatever is actually on screen above it.
    var coverBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var clipStill by remember(animatedArtwork?.url) { mutableStateOf<ImageBitmap?>(null) }
    var clipFrameHeight by remember(animatedArtwork?.url) { mutableStateOf(0.dp) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // A full-width square: the cover at its own proportions, nothing cut off either side. Capped
        // for a landscape window, where a full-width square would be taller than the page.
        val artworkHeight = minOf(maxWidth, maxHeight * ARTWORK_MAX_HEIGHT_FRACTION)
        val clipMaxHeight = maxHeight * ANIMATED_ARTWORK_MAX_HEIGHT_FRACTION
        val artworkFade = artworkHeight * ARTWORK_FADE_FRACTION
        val showsClip = animatedArtwork != null && clipStill != null

        // The page itself. A video keeps the frosted cover behind it and a fullscreen canvas the black
        // page; everything else stands on the mesh, hung from where the artwork ends. Crossfade over
        // 360 ms so switching into video mode settles smoothly and unmounts the mesh shader once hidden.
        val wantMesh = !fullscreenCanvas && !isVideoBackdrop
        val reduceMotion = LocalReduceMotion.current
        val meshAlpha by animateFloatAsState(
            targetValue = if (wantMesh) 1f else 0f,
            animationSpec = if (reduceMotion) snap() else tween(360, easing = FastOutSlowInEasing),
            label = "appleMusicMeshAlpha",
        )
        val meshPage = meshAlpha > 0.001f
        val mesh =
            if (meshPage) {
                rememberAppleMusicMesh(
                    artwork = if (showsClip) clipStill else coverBitmap,
                    seed = (animatedArtwork?.url ?: state.screenData.thumbnailURL).hashCode(),
                )
            } else {
                null
            }
        // On Android the artwork starts below the status bar, and its top edge dissolves into its own
        // top band held above it, over a stretch as long as the status bar is tall: the bottom edge's
        // treatment, mirrored. Desktop has no status bar, so there the artwork keeps the panel's top.
        val statusBarHeight = with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() }
        val topInset = if (meshPage && getPlatform() == Platform.Android) statusBarHeight else 0.dp
        val topFade = topInset
        val shownHeight = if (showsClip) clipFrameHeight else artworkHeight
        val meshSeam = topInset + shownHeight
        // Where the held top band hands over to the held bottom row: halfway down the stretch where
        // the artwork is fully opaque, as far from both fades as it can be, so the blur cannot carry
        // one colour into the other's dissolve.
        val topHold =
            if (topInset > 0.dp) topInset + topFade + ((shownHeight - topFade - artworkFade) / 2).coerceAtLeast(0.dp) else 0.dp
        val sharedMeshState = if (meshPage) rememberAppleMusicMeshBackdropState(mesh = mesh) else null
        if (meshPage) {
            AppleMusicMeshBackdrop(
                mesh = mesh,
                seam = meshSeam,
                topHold = topHold,
                sharedState = sharedMeshState,
                modifier = Modifier.graphicsLayer { alpha = meshAlpha * (1f - morphProgress() * 1.4f).coerceIn(0f, 1f) },
            )
        }

        // The band under the status bar and the grabber, darkened (the wash below) so their white
        // glyphs survive a bright top band. Android only — Desktop has neither, and its dismiss button
        // is glass.
        val topBand = if (topInset > 0.dp) statusBarHeight + TOP_BAND_STRIP else 0.dp

        LeftToRight {
            HorizontalPager(
                state = state.artworkPagerState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = morphProgress()
                            val geo = morphGeometry
                            if (geo != null && p > 0f && geo.fullArtSizePx > 1f) {
                                val targetScale = geo.compactArtSizePx / geo.fullArtSizePx
                                val s = 1f + (targetScale - 1f) * p
                                transformOrigin = TransformOrigin(0f, 0f)
                                translationX = (geo.compactArtLeftPx - geo.fullArtLeftPx * s) * p
                                translationY = (geo.compactArtTopPx - geo.fullArtTopPx * s) * p
                                scaleX = s
                                scaleY = s
                            }
                        },
                beyondViewportPageCount = 1,
                userScrollEnabled = !isRepeatOne && state.artworkQueue.isNotEmpty() && viewState == AppleMusicView.MAIN,
                key = { idx ->
                    val vid = state.artworkQueue.getOrNull(idx)?.videoId.orEmpty()
                    "appleMusicArtwork_${vid}_$idx"
                },
            ) { page ->
                AppleMusicArtworkPage(
                    state = state,
                    actions = actions,
                    localDensity = localDensity,
                    page = page,
                    artworkHeight = artworkHeight,
                    clipMaxHeight = clipMaxHeight,
                    topInset = topInset,
                    topFade = topFade,
                    bottomContentHeightDp = bottomContentHeightDp,
                    fullscreenCanvas = fullscreenCanvas,
                    animatedArtwork = animatedArtwork,
                    isVideoBackdrop = isVideoBackdrop,
                    showVideoOverlay = showVideoOverlay,
                    onToggleVideoOverlay = { showVideoOverlay = !showVideoOverlay },
                    showSubtitle = showSubtitle,
                    onToggleSubtitle = { showSubtitle = !showSubtitle },
                    onCoverBitmap = { coverBitmap = it },
                    onClipStill = { still, height ->
                        clipStill = still
                        clipFrameHeight = height
                    },
                    morphProgress = morphProgress,
                )
            }
        }

        // Android plays the animated artwork on a SurfaceView, which no Compose mask or alpha reaches:
        // masked like the cover, the clip still ended in a hard edge across the page. So the page is
        // laid back OVER the clip's lower part instead — the same mesh at the same size and seam, so it
        // matches the page beneath it pixel for pixel — faded in over the stretch the cover dissolves
        // over, ending at the clip's bottom edge.
        if (meshPage && animatedArtwork != null && clipFrameHeight > 0.dp) {
            AppleMusicMeshBackdrop(
                mesh = mesh,
                seam = meshSeam,
                topHold = topHold,
                sharedState = sharedMeshState,
                modifier =
                    Modifier.appleMusicFadeBetween(
                        transparentAt = topInset + clipFrameHeight - artworkFade,
                        opaqueAt = topInset + clipFrameHeight,
                    ),
            )
            // And over its top edge, the dissolve the cover gets from its mask, for the same reason.
            if (topInset > 0.dp) {
                AppleMusicMeshBackdrop(
                    mesh = mesh,
                    seam = meshSeam,
                    topHold = topHold,
                    sharedState = sharedMeshState,
                    modifier = Modifier.appleMusicFadeBetween(transparentAt = topInset + topFade, opaqueAt = topInset),
                )
            }
        }

        // The wash under the status bar: as dark as the sleeve's own top band is bright, 16%–65%,
        // so a dark cover is left almost untouched and a bright one still carries white icons.
        if (topBand > 0.dp) {
            val topWashAlpha by animateFloatAsState(
                targetValue = TOP_WASH_MIN_ALPHA + (TOP_WASH_MAX_ALPHA - TOP_WASH_MIN_ALPHA) * (mesh?.topLuminance ?: 1f),
                animationSpec = tween(TOP_WASH_FADE_MS),
                label = "appleMusicTopWash",
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(topBand)
                        .drawBehind {
                            drawRect(brush = TOP_WASH_UNIT_BRUSH, alpha = topWashAlpha)
                        },
            )
        }

        // Top scrim, fullscreen CANVAS ONLY: a canvas replaces the whole page, so the status bar and
        // grabber would otherwise float on raw picture; a video letterboxes and the strip around it
        // is still the artwork gradient. Rides controlsAlpha — a scrim is an accessory of the
        // controls, and left painted after they auto-hid it covered most of the canvas for nothing.
        if (fullscreenCanvas && controlsAlpha > 0f) {
            val topCanvasScrim = remember {
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.55f),
                    1f to Color.Transparent,
                )
            }
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .alpha(controlsAlpha)
                        .fillMaxWidth()
                        .fillMaxHeight(0.22f)
                        .background(topCanvasScrim),
            )
        }

        // Owner's spec, verbatim: a BLACK→TRANSPARENT gradient under the title row + cluster
        // while a canvas plays — solid black at the very bottom, fading out upward.
        // Height is a FRACTION of this Box, never a dp computed from screenInfo: a zero/stale
        // hDP silently collapsed this scrim to nothing, which is why it kept "not existing".
        if (fullscreenCanvas && controlsAlpha > 0f) {
            val bottomCanvasScrim = remember {
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.22f to Color.Black.copy(alpha = 0.45f),
                    0.50f to Color.Black.copy(alpha = 0.82f),
                    1f to Color.Black.copy(alpha = 0.97f),
                )
            }
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .alpha(controlsAlpha)
                        .fillMaxWidth()
                        // Tall enough that the controls fill its lower 60%, so the title always sits
                        // at the same depth in it. A fixed 60% of the page left the title in the
                        // faint top of the ramp once the lyric strip and the action row made the
                        // controls taller.
                        .fillMaxHeight(((bottomContentHeightDp.dp / 0.6f) / maxHeight.coerceAtLeast(1.dp)).coerceIn(0.6f, 1f))
                        .background(bottomCanvasScrim),
            )
        }

        // Box, not Column: the real content and the idle overlay below must OVERLAP (Z-stack),
        // not lay out one after another — matches NowPlayingContentM3Expressive's exact structure
        // for this same canvas-unfocused-overlay pattern.
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
        ) {
            // Hung from the bottom of the page. Whatever height is left above it and below the
            // artwork is the mesh continuing the artwork's own colours.
            Column(
                modifier =
                    Modifier
                        .alpha(controlsAlpha)
                        .graphicsLayer { alpha = (1f - morphProgress() * 2.5f).coerceIn(0f, 1f) }
                        .onGloballyPositioned { coords ->
                            bottomContentHeightDp =
                                with(localDensity) { coords.size.height.toDp().value.toInt() }
                        },
            ) {
                if (showMainTitleRow) {
                    AppleMusicMainTitleRow(
                        state = state,
                        actions = actions,
                        typography = typography,
                        artworkPagerState = state.artworkPagerState,
                    )
                } else {
                    Spacer(modifier = Modifier.height(58.dp))
                }
                Spacer(modifier = Modifier.height(20.dp))
                AppleMusicLyricStrip(
                    state = state,
                    typography = typography,
                    onClick = { onSelectView(AppleMusicView.LYRICS) },
                )

                // Best Part pill: under the lyric strip, above the bottom cluster,
                // only while the best part is still ahead. See BestPartPill.
                BestPartPill(state = state, actions = actions)
                if (showBottomCluster) {
                    AppleMusicBottomCluster(
                        state = state,
                        actions = actions,
                        typography = typography,
                        viewState = viewState,
                        onSelectView = onSelectView,
                        activePillContainer = activePillContainer,
                        activePillContent = activePillContent,
                        deviceVolumeController = deviceVolumeController,
                        outputName = outputName,
                        onOpenOutput = onOpenOutput,
                        // The lyric sits right on the progress bar: it is read with the bar, not the title.
                        topPadding = 2.dp,
                    )
                } else {
                    Spacer(modifier = Modifier.height(bottomDeckOverlayPadding))
                }
            }
            // Idle overlay — replaces the (now invisible) title row + cluster while a fullscreen
            // canvas has auto-hidden them, mirroring M3E's canvas-unfocused overlay verbatim.
            if (fullscreenCanvas) {
                AnimatedVisibility(
                    visible = !state.showControlLayout,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(bottomContentHeightDp.dp)
                                .clickable(
                                    onClick = { actions.onToggleControls() },
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() },
                                ),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        // The page's OWN colour, not black. This scrim is what the artwork fades
                        // INTO, so it has to be the same tone the page is painted with below it —
                        // appleMusicGradientColorAt(seed, 1f), i.e. the thumbnail's colour darkened,
                        // exactly like the bottom stop of backdropBrush. Fading to black instead
                        // laid a dark slab over a tinted page and left a visible seam where the two
                        // met, which read as "black smudge into transparent".
                        //
                        // Fully opaque at the bottom for the same reason: at 0.85 the artwork still
                        // showed through the last few pixels and tinted the seam a different colour
                        // than the page continuing beneath it.
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .drawBehind {
                                        val pageScrimColor = appleMusicGradientColorAt(seedColorProvider(), 1f)
                                        drawRect(
                                            brush =
                                                smoothScrimBrush(
                                                    from = pageScrimColor.copy(alpha = 0f),
                                                    to = pageScrimColor,
                                                ),
                                        )
                                    },
                        )
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        bottom =
                                            with(localDensity) {
                                                WindowInsets.systemBars.getBottom(localDensity).toDp()
                                            } + 16.dp,
                                    ),
                        ) {
                            val currentLyricLineIndex by state.currentLyricLineIndexFlow.collectAsStateWithLifecycle()
                            AnimatedVisibility(
                                visible = currentLyricLineIndex > -1,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically(),
                            ) {
                                val lineText =
                                    state.screenData.lyricsData
                                        ?.lyrics
                                        ?.lines
                                        ?.getOrNull(currentLyricLineIndex)
                                        ?.words
                                        ?.stripRichSyncTimestamps()
                                if (!lineText.isNullOrBlank()) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        LyricText(
                                            text = lineText,
                                            style = typography.idleLyric,
                                            maxLines = 1,
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 20.dp, vertical = 2.dp)
                                                    .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                                                    .focusable(),
                                        )
                                        val translatedLineText =
                                            state.screenData.lyricsData
                                                ?.translatedLyrics
                                                ?.first
                                                ?.lines
                                                ?.getOrNull(currentLyricLineIndex)
                                                ?.words
                                                ?.stripRichSyncTimestamps()
                                        if (!translatedLineText.isNullOrBlank()) {
                                            LyricText(
                                                text = translatedLineText,
                                                alignmentText = lineText,
                                                style = typography.idleTranslated,
                                                maxLines = 1,
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 20.dp, vertical = 2.dp)
                                                        .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                                                        .focusable(),
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            // The DEFAULT style shows its full NowPlayingTrackInfoRow here — 55dp thumbnail
                            // and the ⊕ / ☆ / ⋯ actions. This is that row, not a stripped-down copy of it.
                            // It types with the COMPACT slots, not the main ones: this is a track header
                            // floating over a canvas, the same job the Lyrics/Queue header does.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                            ) {
                                AsyncImage(
                                    model =
                                        ImageRequest
                                            .Builder(LocalPlatformContext.current)
                                            .data(state.screenData.thumbnailURL)
                                            .diskCachePolicy(CachePolicy.ENABLED)
                                            .diskCacheKey(state.screenData.thumbnailURL)
                                            .crossfade(300)
                                            .build(),
                                    placeholder = rememberHolderPainter(),
                                    error = rememberHolderPainter(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(55.dp).clip(ArtworkShape),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = state.screenData.nowPlayingTitle,
                                        style = typography.compactTitle,
                                        maxLines = 1,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                                                .focusable(),
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = state.screenData.artistName,
                                        style = typography.compactArtist,
                                        maxLines = 1,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                                                .focusable(),
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                AppleMusicHeaderActions(state = state, actions = actions)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The frosted cover art behind the page, with the artwork-derived gradient washed over it. Shared
 * with the fullscreen lyrics landscape layout. Emits straight into the caller's Box — in both
 * places that Box is the glass backdrop source, and anything stacked after this call (the canvas
 * black layer here) must keep drawing on top of it.
 */
@Composable
internal fun BoxScope.AppleMusicArtworkBackdrop(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    seedColorProvider: () -> Color,
) {
    // The artwork bitmap feeds BOTH the frosted backdrop below and the palette every colour on
    // this page is derived from. The only thing that ever supplied it is the AsyncImage inside the
    // artwork pager, which lives in MAIN — and the Crossfade composes exactly one body, so on
    // QUEUE or LYRICS that pager does not exist. Changing track there fed nothing, and the page
    // fell back to a flat gradient.
    //
    // The loader below sits OUTSIDE the Crossfade so it covers every body, and it is an AsyncImage
    // rather than an imperative ImageLoader.execute(): the pager's AsyncImage demonstrably loads
    // this exact url while the execute() call did not, so this uses the path already proven to
    // work rather than a second one that has to be kept working.
    var backdropUrl by remember(state.screenData.thumbnailURL) { mutableStateOf(state.screenData.thumbnailURL) }

    // Apple frosts the COVER ART into the page background — the colour and the soft blotches
    // of the artwork stay visible through it. A flat tinted gradient, which is what this used
    // to be, gets the hue right and loses everything else: the page reads as a solid colour
    // swatch rather than as the record it belongs to.
    //
    // Loaded straight from the url by AsyncImage rather than through the screen state's
    // decoded bitmap. The background IS an image, so there is no reason to route it through a
    // bitmap someone else has to remember to fill in — which is exactly what broke: the only
    // thing feeding that bitmap was the artwork pager inside MAIN, so on QUEUE or LYRICS a
    // track change left it null and the page fell back to a bare gradient.
    //
    // The palette still needs a bitmap, and it comes off this same load. One source, so the
    // frosted art and the tint over it cannot end up belonging to different songs.
    //
    // The heavy blur radius is safe because the whole style is gated behind Android 12 for
    // exactly this reason (isLyricsBlurSupported), and Crop + fillMaxSize means the artwork is
    // scaled far past its own resolution — at this blur that costs nothing visually.
    if (!backdropUrl.isNullOrBlank()) {
        val context = LocalPlatformContext.current
        val containerSize = LocalWindowInfo.current.containerSize
        val backdropRequest = remember(backdropUrl, context, containerSize.width, containerSize.height) {
            ImageRequest
                .Builder(context)
                .data(backdropUrl)
                .apply {
                    if (containerSize.width > 0 && containerSize.height > 0) {
                        size(containerSize.width, containerSize.height)
                    }
                }
                .diskCacheKey(backdropUrl)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .build()
        }
        // API 26-30 has no live RenderEffect blur (documented Modifier.blur no-op), so the
        // pre-blurred cache path is unconditional there; on API 31+ it stays beta-gated and
        // the sharp 0.25x copy below carries the live blur instead (#538 P2).
        if (LocalSovereignGraphicsBeta.current || !isLiveRenderEffectBlurSupported()) {
            var blurredArtwork by remember { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(backdropUrl, backdropRequest) {
                val url = backdropUrl ?: return@LaunchedEffect
                when (val result = SingletonImageLoader.get(context).execute(backdropRequest)) {
                    is SuccessResult -> {
                        val bmp = result.image.toImageBitmap()
                        actions.onArtworkBitmap(bmp)
                        blurredArtwork = SovereignArtBlurCache.getOrBlur(url, bmp)
                    }
                    else -> {
                        val fallback = url.replace("maxresdefault", "hqdefault")
                        if (fallback != url) backdropUrl = fallback
                    }
                }
            }
            Crossfade(
                targetState = blurredArtwork,
                animationSpec = tween(durationMillis = 450),
                label = "SovereignArtBlurCrossfade",
                modifier = Modifier.fillMaxSize(),
            ) { bmp ->
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 4f
                            scaleY = 4f
                            transformOrigin = TransformOrigin(0f, 0f)
                        },
            ) {
                AsyncImage(
                    model = backdropRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = { actions.onArtworkBitmap(it.result.image.toImageBitmap()) },
                    // Same fallback the artwork pager carries: maxresdefault is missing for plenty of
                    // videos, and without this the page would simply stay black.
                    onError = {
                        val fallback = backdropUrl?.replace("maxresdefault", "hqdefault")
                        if (fallback != null && fallback != backdropUrl) backdropUrl = fallback
                    },
                    modifier =
                        Modifier
                            .fillMaxSize(0.25f)
                            .sovereignBlur(BACKDROP_BLUR_RADIUS * 0.25f, BlurredEdgeTreatment.Unbounded),
                )
            }
        }
    }
    // The tint still rides on top, but as a translucent wash rather than the whole background:
    // it keeps the vertical darkening that makes the controls readable at the bottom, while the
    // frosted artwork shows through it.
    // Tier 3/4 falls back to the multi-stop vertical backdropBrush rather than a flat single color.
    if (LocalSovereignGraphicsBeta.current && isSovereignBlurAllowed()) {
        val uniforms = remember(seedColorProvider) {
            listOf(
                EffectUniformSlot.Color4("topColor") { appleMusicGradientColorAt(seedColorProvider(), 0f) },
                EffectUniformSlot.Color4("bottomColor") { appleMusicGradientColorAt(seedColorProvider(), 1f) },
                EffectUniformSlot.Float1("alphaScale") { BACKDROP_TINT_ALPHA },
            )
        }
        val targetSeed = seedColorProvider()
        val fallbackColor = remember(targetSeed) { appleMusicGradientColorAt(targetSeed, 0.48f).copy(alpha = BACKDROP_TINT_ALPHA) }
        Box(
            modifier = Modifier.fillMaxSize().streamifyEffect(
                effectId = AmbientGlowEffect.ID,
                fallbackColor = fallbackColor,
                uniforms = uniforms,
            ),
        )
    } else {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val (top, mid, bottom) = appleMusicGradientStops(seedColorProvider())
                        drawRect(
                            brush =
                                Brush.verticalGradient(
                                    0f to top,
                                    0.48f to mid,
                                    1f to bottom,
                                ),
                            alpha = BACKDROP_TINT_ALPHA,
                        )
                    },
        )
    }
}

/**
 * Single persistent Title/Artist + Star/More row shared across MAIN, LYRICS, and QUEUE.
 *
 * Moves strictly in placement/draw phases via [collapseProgress] so `basicMarquee` never resets,
 * taps/ripples on Star & More never drop, and narrow phones (320–360 dp) never overlap.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppleMusicUnifiedHeaderRow(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    artworkPagerState: PagerState,
    geometry: AppleMusicMorphGeometry,
    collapseProgress: () -> Float,
    onMeasuredHeight: (Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val localDensity = LocalDensity.current
    Row(
        modifier =
            modifier
                .offset {
                    val p = collapseProgress()
                    val y = geometry.titleMainTopPx + (geometry.titleCompactTopPx - geometry.titleMainTopPx) * p
                    IntOffset(x = 0, y = y.roundToInt())
                }.onSizeChanged { size ->
                    if (size.height > 0) {
                        onMeasuredHeight(with(localDensity) { size.height.toDp() })
                    }
                }.padding(horizontal = APPLE_MUSIC_HEADER_HORIZONTAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .additiveChrome(LocalPlayerChrome.current)
                    .graphicsLayer {
                        val p = collapseProgress()
                        val s = 1f + (geometry.compactTextScale - 1f) * p
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        translationX = geometry.titleCompactShiftXPx * p
                        scaleX = s
                        scaleY = s
                    }.songInfoSlide(artworkPagerState),
        ) {
            Text(
                text = state.screenData.nowPlayingTitle,
                style = typography.mainTitle,
                maxLines = 1,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                        .focusable(),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.screenData.isExplicit) {
                    ExplicitBadge(modifier = Modifier.size(20.dp).padding(end = 4.dp))
                }
                Text(
                    text = state.screenData.artistName,
                    style = typography.mainArtist.copy(color = chromeWhite(0.55f)),
                    maxLines = 1,
                    modifier =
                        Modifier
                            .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                            .focusable()
                            .clickable { actions.onNavigateToArtist() },
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        AppleMusicHeaderActions(state = state, actions = actions)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppleMusicMainTitleRow(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    artworkPagerState: PagerState,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .additiveChrome(LocalPlayerChrome.current)
                    .songInfoSlide(artworkPagerState),
        ) {
            Text(
                text = state.screenData.nowPlayingTitle,
                style = typography.mainTitle,
                maxLines = 1,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                        .focusable(),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.screenData.isExplicit) {
                    ExplicitBadge(modifier = Modifier.size(20.dp).padding(end = 4.dp))
                }
                Text(
                    text = state.screenData.artistName,
                    style = typography.mainArtist.copy(color = chromeWhite(0.55f)),
                    maxLines = 1,
                    modifier =
                        Modifier
                            .basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)
                            .focusable()
                            .clickable { actions.onNavigateToArtist() },
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        AppleMusicHeaderActions(state = state, actions = actions)
    }
}

/**
 * One pager page. Current page: the cover stays composed (alpha 0 under a fullscreen canvas/video,
 * or once an animated artwork has faded in over it) so [NowPlayingContentActions.onArtworkBitmap]
 * keeps feeding the palette — otherwise the page colours would go stale on the next track if it
 * also opens on a canvas. Adjacent pages: a static thumbnail in the same full-width square. Either
 * sits [topInset] down the page, its first [topFade] dissolving into the top band held above it.
 */
@Composable
private fun AppleMusicArtworkPage(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    localDensity: Density,
    page: Int,
    artworkHeight: Dp,
    clipMaxHeight: Dp,
    topInset: Dp,
    topFade: Dp,
    bottomContentHeightDp: Int,
    fullscreenCanvas: Boolean,
    animatedArtwork: NowPlayingScreenData.CanvasData?,
    isVideoBackdrop: Boolean,
    showVideoOverlay: Boolean,
    onToggleVideoOverlay: () -> Unit,
    showSubtitle: Boolean,
    onToggleSubtitle: () -> Unit,
    onCoverBitmap: (ImageBitmap) -> Unit,
    onClipStill: (ImageBitmap?, Dp) -> Unit,
    morphProgress: () -> Float = { 0f },
) {
    val pageTrack = state.artworkQueue.getOrNull(page)
    val isCurrentPage = page == state.currentOrderIndex
    val pageShowsFullscreen = isCurrentPage && (fullscreenCanvas || isVideoBackdrop)
    val pageShowsClip = isCurrentPage && animatedArtwork != null
    // How much of the artwork dissolves into the page: 42% of the frame, on a smoothstep curve
    // (appleMusicVerticalFadeEdges), so there is no line where the fade starts.
    val artworkFade = artworkHeight * ARTWORK_FADE_FRACTION

    // The animated artwork fades in over the cover once its still is up, rather than cutting in.
    var clipReady by remember(animatedArtwork?.url) { mutableStateOf(false) }
    val clipAlpha by animateFloatAsState(
        targetValue = if (pageShowsClip && clipReady) 1f else 0f,
        animationSpec = tween(ARTWORK_FADE_IN_MS),
        label = "appleMusicAnimatedArtworkIn",
    )

    // Pause-shrink (#538 P1, after BitChord's artScale): the sleeve eases to
    // 0.86 while paused and back to 1.0 on play, read only inside the cover's
    // graphicsLayer. Current page only — adjacent pager pages never shrink,
    // and pages presenting the clip/fullscreen overlays keep 1.0 so those
    // sibling layers stay registered with the cover underneath.
    val reduceMotion = LocalReduceMotion.current
    val artScale by
        animateFloatAsState(
            targetValue =
                if (isCurrentPage && !pageShowsClip && !pageShowsFullscreen && !state.controllerState.isPlaying) {
                    0.86f
                } else {
                    1f
                },
            animationSpec =
                if (reduceMotion) {
                    snap()
                } else {
                    spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)
                },
            label = "appleMusicArtScale",
        )

    Box(modifier = Modifier.fillMaxSize()) {
        if (isCurrentPage) {
            var artworkUrl by remember(state.screenData.thumbnailURL) { mutableStateOf(state.screenData.thumbnailURL) }
            val context = LocalPlatformContext.current
            val containerSize = LocalWindowInfo.current.containerSize
            val coverRequest =
                remember(artworkUrl, context, containerSize.width, containerSize.height) {
                    ImageRequest
                        .Builder(context)
                        .data(artworkUrl)
                        .apply {
                            if (containerSize.width > 0 && containerSize.height > 0) {
                                size(containerSize.width, containerSize.height)
                            }
                        }
                        .diskCachePolicy(CachePolicy.ENABLED)
                        // BIGGER alignment (#583): one shared disk entry with the mini-player
                        // displayed-size pre-decode (previously this style's bare-URL key missed it).
                        .diskCacheKey(artworkUrl?.let { it + "BIGGER" })
                        // Saved explicitly (#583): INEXACT lets the pre-decode satisfy this request.
                        .precision(Precision.INEXACT)
                        .crossfade(550)
                        .build()
                }
            val coverAlpha = if (pageShowsFullscreen) 0f else 1f - clipAlpha
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = topInset)
                        .fillMaxWidth()
                        .height(artworkHeight)
                        .graphicsLayer {
                            val p = morphProgress()
                            val restingScale = if (p > 0.01f) 1f else artScale
                            scaleX = restingScale
                            scaleY = restingScale
                            if (p > 0f) {
                                shape = RoundedCornerShape((APPLE_MUSIC_COMPACT_ART_CORNER.value * p / restingScale.coerceAtLeast(0.01f)).dp)
                                clip = true
                            }
                        },
            ) {
                AsyncImage(
                    model = coverRequest,
                    contentDescription = "",
                    onSuccess = {
                        val bitmap = it.result.image.toImageBitmap()
                        actions.onArtworkBitmap(bitmap)
                        onCoverBitmap(bitmap)
                    },
                    onError = {
                        val fallback = artworkUrl?.replace("maxresdefault", "hqdefault")
                        if (fallback != null && fallback != artworkUrl) artworkUrl = fallback
                    },
                    contentScale = ContentScale.Crop,
                    placeholder = rememberPlayerArtworkHandoffPainter(artworkUrl) ?: rememberHolderPainter(),
                    error = rememberHolderPainter(),
                    // The artwork DISSOLVES (alpha mask) instead of being covered by a colour
                    // overlay: that overlay had to land on exactly the page's colour at that Y,
                    // and any drift drew a hard horizontal line across the screen. Masking lets
                    // the real background show through — nothing left to match.
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .alpha(coverAlpha)
                            .appleMusicVerticalFadeEdges(topFade = topFade, bottomFade = artworkFade),
                )
            }
            if (pageShowsClip && animatedArtwork != null) {
                // No band blur: the frame starts below the status bar, and AppleMusicMainView lays the
                // page over its top edge as it does over its bottom.
                AnimatedArtworkFrame(
                    canvas = animatedArtwork,
                    heightLimit = clipMaxHeight,
                    topBandSolid = 0.dp,
                    topBand = 0.dp,
                    topInset = topInset,
                    alpha = clipAlpha,
                    onStill = { still, height ->
                        clipReady = true
                        onClipStill(still, height)
                    },
                )
            }
            if (pageShowsFullscreen) {
                if (isVideoBackdrop) {
                    // Centre the video in the region ABOVE the controls (top → cluster), not in
                    // the whole screen: screen-centred, half of a 16:9 video sat behind the
                    // control cluster and its subtitles landed on the dock.
                    // The frame takes the video's own shape, fitted into that region, but never
                    // starts above the top chrome — status bar + grabber in the bottom sheet, or
                    // the glass dismiss button in the side panel (Desktop and tablet landscape) —
                    // plus a gap: a tall video would otherwise run into them and put the fullscreen
                    // button under the status bar.
                    val topChrome =
                        with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() } +
                            (if (LocalPlayerSheetState.current == null) DISMISS_BUTTON_INSET + DISMISS_BUTTON_SIZE else GRABBER_HEIGHT) +
                            VIDEO_FRAME_TOP_GAP
                    BoxWithConstraints(
                        modifier =
                            Modifier
                                .align(Alignment.TopCenter)
                                // The page's own height minus the controls, not a window-based
                                // measure: the Desktop side panel is shorter than the window by its
                                // shell padding, which pushed a tall frame down into the gap above
                                // the title.
                                .fillMaxSize()
                                .padding(bottom = bottomContentHeightDp.dp)
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() },
                                ) { onToggleVideoOverlay() },
                    ) {
                        val ratio = state.videoAspectRatio
                        val frameHeight =
                            minOf(maxWidth / ratio, (maxHeight - topChrome - VIDEO_FRAME_BOTTOM_GAP).coerceAtLeast(0.dp))
                        val frameWidth = frameHeight * ratio
                        val frameTop = maxOf((maxHeight - frameHeight) / 2, topChrome)
                        // THE VIDEO FRAME. Everything over-video — the surface, the subtitle and
                        // the whole control overlay — is anchored to THIS box, so the fullscreen
                        // button sits on the video's own top-right corner and the subtitle button
                        // on its bottom-right, instead of being flung to the corners of the much
                        // taller zone (fullscreen ended up under the status bar, subtitles far
                        // below the picture).
                        val reduceMotion = LocalReduceMotion.current
                        val videoRevealAlpha by animateFloatAsState(
                            targetValue = if (isVideoBackdrop) 1f else 0f,
                            animationSpec = if (reduceMotion) snap() else tween(360, easing = FastOutSlowInEasing),
                            label = "appleMusicVideoRevealAlpha",
                        )
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = frameTop)
                                    .size(width = frameWidth, height = frameHeight)
                                    // A vertical video stands clear of the screen edges, so it is rounded
                                    // like a card; wide ones run edge to edge and stay square.
                                    .then(if (ratio < 1f) Modifier.clip(ArtworkShape) else Modifier)
                                    .graphicsLayer {
                                        alpha = videoRevealAlpha * (1f - morphProgress() * 2f).coerceIn(0f, 1f)
                                    },
                        ) {
                            val surfaceState = state.mediaVersionSwitchState.videoSurfaceState
                            val showShutter = surfaceState is VideoSurfaceState.PreparingVideo && surfaceState.showShutter
                            TimelineMediaPlayerViewWithSubtitle(
                                timelineFlow = state.timelineFlow,
                                isSheetCollapsed = state.isSheetCollapsed,
                                playerName = MAIN_PLAYER,
                                // fillMaxWidth, never fillMaxSize: a free height lets the surface's
                                // own aspect ratio apply, which is what stops it being stretched.
                                modifier = Modifier.fillMaxWidth().align(Alignment.Center),
                                shouldShowSubtitle = showSubtitle,
                                shouldPip = false,
                                shouldScaleDownSubtitle = true,
                                lyricsData = state.screenData.lyricsData?.lyrics,
                                translatedLyricsData = state.screenData.lyricsData?.translatedLyrics?.first,
                                isInPipMode = state.isInPipMode,
                                mainTextStyle = typo().bodyLarge,
                                translatedTextStyle = typo().bodyMedium,
                                useTextureView = true,
                                onFirstFrame = actions.onVideoFirstFrameRendered,
                                surfacePriority = SurfacePriority.INLINE,
                                showVideoShutter = showShutter,
                                useCompanionVideoEngine = true,
                            )

                            AnimatedVisibility(
                                visible = showShutter,
                                enter = if (reduceMotion) fadeIn(snap()) else fadeIn(tween(180, easing = FastOutSlowInEasing)),
                                exit = if (reduceMotion) fadeOut(snap()) else fadeOut(tween(280, easing = FastOutSlowInEasing)),
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            alpha = if (morphProgress() < 0.5f) 1f else 0f
                                        },
                            ) {
                                VideoLoadingBackdrop(modifier = Modifier.fillMaxSize())
                            }

                            // Honest disclosure pill when cross-source audio (e.g. Hi-Fi) diverges from OMV cut.
                            val alignmentState = (surfaceState as? VideoSurfaceState.VideoRendering)?.alignment
                            val isDivergentMaster = alignmentState?.mode == VideoAlignmentMode.CROSS_SOURCE_DIVERGENT
                            val isAudioSynced = state.mediaVersionSwitchState.isAudioSyncOverrideActive
                            var showAlignmentPill by remember(state.videoId, isDivergentMaster) {
                                mutableStateOf(isDivergentMaster)
                            }
                            LaunchedEffect(state.videoId, isDivergentMaster, isAudioSynced) {
                                if (isDivergentMaster && !isAudioSynced) {
                                    showAlignmentPill = true
                                    delay(6_000L)
                                    showAlignmentPill = false
                                } else {
                                    showAlignmentPill = false
                                }
                            }
                            AnimatedVisibility(
                                visible = showAlignmentPill,
                                enter = fadeIn(tween(180)),
                                exit = fadeOut(tween(240)),
                                modifier =
                                    Modifier
                                        .align(Alignment.TopStart)
                                        .padding(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier =
                                        Modifier
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.72f))
                                            .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                ) {
                                    Text(
                                        text = "Hi-Fi audio \u2022 Video cut differs",
                                        style = typo().labelSmall,
                                        color = Color.White,
                                    )
                                    Text(
                                        text = "Sync Audio",
                                        style = typo().labelSmall,
                                        color = Color.Black,
                                        modifier =
                                            Modifier
                                                .clip(CircleShape)
                                                .background(Color.White)
                                                .clickable {
                                                    actions.onSyncAudioToVideo()
                                                    showAlignmentPill = false
                                                }
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }

                            // Classic/M3E's over-video controls, ported: quality picker, fullscreen, ±5s, subtitles.
                            // A tap on the video toggles them; they auto-hide after 3s.
                            // Rendered INSIDE the video zone and drawn after the tap-catcher below,
                            // so its buttons are the topmost target — otherwise the catcher swallows
                            // every tap and the buttons look dead.
                            var qualityMenuExpanded by remember { mutableStateOf(false) }
                            val qualityState = state.videoQualityState
                            Crossfade(targetState = showVideoOverlay, label = "appleMusicVideoOverlay") { shown ->
                                if (shown) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .background(Color.Black.copy(alpha = 0.28f)),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                                        ) {
                                            if (qualityState.availableHeights.size >= 2) {
                                                val qualityLabel =
                                                    when (val pref = qualityState.preference) {
                                                        VideoQualityPreference.Auto -> {
                                                            val activeHeight = qualityState.activeVariant?.height
                                                            if (activeHeight != null) "${activeHeight}p" else "Auto"
                                                        }

                                                        is VideoQualityPreference.Fixed -> {
                                                            "${pref.maxHeight}p"
                                                        }
                                                    }
                                                Box {
                                                    Text(
                                                        text = qualityLabel,
                                                        style = typo().labelSmall,
                                                        color = Color.White,
                                                        modifier =
                                                            Modifier
                                                                .clip(CircleShape)
                                                                .background(Color.Black.copy(alpha = 0.56f))
                                                                .clickable { qualityMenuExpanded = true }
                                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                                    )
                                                    DropdownMenu(
                                                        expanded = qualityMenuExpanded,
                                                        onDismissRequest = { qualityMenuExpanded = false },
                                                    ) {
                                                        val autoLabel =
                                                            if (qualityState.isMeteredAutoCapActive) "Auto (480p)" else "Auto (1080p)"
                                                        DropdownMenuItem(
                                                            text = { Text(autoLabel) },
                                                            onClick = {
                                                                actions.onSelectVideoQuality(VideoQualityPreference.Auto)
                                                                qualityMenuExpanded = false
                                                            },
                                                        )
                                                        qualityState.availableHeights.forEach { height ->
                                                            DropdownMenuItem(
                                                                text = { Text("${height}p") },
                                                                onClick = {
                                                                    actions.onSelectVideoQuality(VideoQualityPreference.Fixed(height))
                                                                    qualityMenuExpanded = false
                                                                },
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            IconButton(
                                                onClick = { actions.onEnterFullscreenVideo() },
                                            ) {
                                                Icon(imageVector = SimpIcons.Fullscreen, contentDescription = "", tint = Color.White)
                                            }
                                        }
                                        LeftToRight {
                                            Row(
                                                modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceEvenly,
                                            ) {
                                                IconButton(
                                                    onClick = { actions.onUIEvent(UIEvent.Backward) },
                                                    modifier = Modifier.size(48.dp).clip(CircleShape),
                                                ) {
                                                    Icon(
                                                        imageVector = SimpIcons.Replay5,
                                                        contentDescription = "",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(36.dp).alpha(0.8f),
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { actions.onUIEvent(UIEvent.Forward) },
                                                    modifier = Modifier.size(48.dp).clip(CircleShape),
                                                ) {
                                                    Icon(
                                                        imageVector = SimpIcons.Forward5,
                                                        contentDescription = "",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(36.dp).alpha(0.8f),
                                                    )
                                                }
                                            }
                                        }
                                        if (state.screenData.lyricsData != null) {
                                            IconButton(
                                                onClick = { onToggleSubtitle() },
                                                modifier = Modifier.align(Alignment.BottomEnd),
                                            ) {
                                                Icon(
                                                    imageVector = if (showSubtitle) SimpIcons.SubtitlesOff else SimpIcons.Subtitles,
                                                    contentDescription = "",
                                                    tint = Color.White,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Crossfade(targetState = state.screenData.canvasData?.isVideo, label = "appleMusicCanvasKind") { isVideo ->
                        if (isVideo == true) {
                            state.screenData.canvasData?.url?.let { url ->
                                // cropToBounds, NOT the default style's fill-height-and-overflow
                                // modifiers. Those drive MediaPlayerView's legacy path, which sizes
                                // the surface from a `widthPx` seeded to the SCREEN width and only
                                // corrects it once onVideoSizeChanged reports the real aspect ratio.
                                // For a 9:16 canvas the true width is far wider than the screen, so
                                // the first frame renders fitted and the next one jumps to cropped —
                                // the sideways flash when returning from the Lyrics tab, where the
                                // Crossfade had disposed this whole subtree and every remember with
                                // it. The crop path takes its size from Media3's own
                                // presentationState instead, so there is no wrong guess to correct,
                                // and it holds a shutter over the surface until the first frame is
                                // actually ready.
                                MediaPlayerView(
                                    url = url,
                                    cropToBounds = true,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        } else if (isVideo == false) {
                            AsyncImage(
                                model =
                                    ImageRequest
                                        .Builder(LocalPlatformContext.current)
                                        .data(state.screenData.canvasData?.url)
                                        .diskCachePolicy(CachePolicy.ENABLED)
                                        .diskCacheKey(state.screenData.canvasData?.url)
                                        .crossfade(550)
                                        .build(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                // Canvas only: a full-size tap-catcher toggles the player's controls. The VIDEO
                // case must NOT have one — it would sit above the over-video overlay and swallow
                // every tap meant for fullscreen/±5s/subtitles (its tap is handled by the video
                // zone Box instead).
                if (!isVideoBackdrop) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() },
                                ) { actions.onToggleControls() },
                    )
                }
            }
        } else if (pageTrack != null) {
            val staticThumb = pageTrack.thumbnails?.maxByOrNull { it.width * it.height }?.url
            val thumbRequest =
                ImageRequest
                    .Builder(LocalPlatformContext.current)
                    .data(staticThumb)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .diskCacheKey(staticThumb)
                    .crossfade(300)
                    .build()
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = topInset)
                        .fillMaxWidth()
                        .height(artworkHeight),
            ) {
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = pageTrack.title,
                    contentScale = ContentScale.Crop,
                    placeholder = rememberHolderPainter(),
                    error = rememberHolderPainter(),
                    // Faded like the current page's, or its top edge would turn sharp mid-swipe.
                    modifier = Modifier.fillMaxSize().appleMusicVerticalFadeEdges(topFade = topFade, bottomFade = artworkFade),
                )
            }
        }
    }
}

/**
 * Apple Music's animated artwork played this style's way, for the Classic and Material 3 Expressive
 * styles to lay over their own page: the clip edge to edge at the top, dissolving into a mesh of its
 * own colours, with the band under the style's top bar (which ends at [topChrome]) blurred and
 * darkened so the bar's white glyphs survive a bright sleeve. Fills its parent, the style's first
 * screen, and fades into [pageColor] at the bottom so scrolling past the fold shows no seam.
 *
 * Nothing shows until the clip's still is up: the style's own page stays in view until then, and
 * this page fades in over it instead of jumping from a square cover to a full-width one. [cover]
 * seeds the mesh until the still has been read.
 */
@Composable
internal fun AppleMusicAnimatedArtworkPage(
    canvas: NowPlayingScreenData.CanvasData,
    cover: ImageBitmap?,
    topChrome: Dp,
    pageColor: Color,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val statusBarHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    var clipStill by remember(canvas.url) { mutableStateOf<ImageBitmap?>(null) }
    var clipFrameHeight by remember(canvas.url) { mutableStateOf(0.dp) }
    val mesh = rememberAppleMusicMesh(artwork = clipStill ?: cover, seed = canvas.url.hashCode())
    val pageAlpha by animateFloatAsState(
        targetValue = if (clipFrameHeight > 0.dp && mesh != null) 1f else 0f,
        animationSpec = tween(ARTWORK_FADE_IN_MS),
        label = "animatedArtworkPageIn",
    )
    BoxWithConstraints(modifier = modifier.fillMaxSize().alpha(pageAlpha)) {
        val artworkFade = minOf(maxWidth, maxHeight * ARTWORK_MAX_HEIGHT_FRACTION) * ARTWORK_FADE_FRACTION
        val topBand = topChrome + TOP_BAND_STRIP
        AppleMusicMeshBackdrop(mesh = mesh, seam = clipFrameHeight)
        AnimatedArtworkFrame(
            canvas = canvas,
            heightLimit = maxHeight * ANIMATED_ARTWORK_MAX_HEIGHT_FRACTION,
            topBandSolid = statusBarHeight,
            topBand = topBand,
            alpha = 1f,
            topEdge = mesh?.topEdge,
            onStill = { still, height ->
                clipStill = still
                clipFrameHeight = height
            },
        )
        // The page laid back over the clip's lower part, as in AppleMusicMainView: a mask never
        // reaches the video surface.
        if (clipFrameHeight > 0.dp) {
            AppleMusicMeshBackdrop(
                mesh = mesh,
                seam = clipFrameHeight,
                modifier = Modifier.appleMusicFadeBetween(transparentAt = clipFrameHeight - artworkFade, opaqueAt = clipFrameHeight),
            )
        }
        // The wash under the top bar, held through the status bar and eased out by the band's end:
        // the bar's title sits inside it, so it cannot fall off as fast as the grabber's does.
        val washAlpha by animateFloatAsState(
            targetValue = TOP_WASH_MIN_ALPHA + (TOP_WASH_MAX_ALPHA - TOP_WASH_MIN_ALPHA) * (mesh?.topLuminance ?: 1f),
            animationSpec = tween(TOP_WASH_FADE_MS),
            label = "animatedArtworkTopWash",
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(topBand)
                    .background(
                        smoothScrimBrush(
                            from = Color.Black.copy(alpha = washAlpha),
                            to = Color.Black.copy(alpha = 0f),
                            startFraction = statusBarHeight / topBand,
                        ),
                    ),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(
                        smoothScrimBrush(
                            from = pageColor.copy(alpha = 0f),
                            to = pageColor,
                            startFraction = PAGE_COLOR_FADE_START,
                        ),
                    ),
        )
    }
}

/**
 * Apple Music's animated artwork in a frame of its own shape, full width and top-aligned, so none
 * of it is cropped. The clip's still sits under it: it sizes the frame (its proportions ARE the
 * clip's) and shows while the clip loads, so the frame never opens as a black box. [onStill] hands
 * the still and the frame's height back for the page's mesh, and for the copy of the page that
 * AppleMusicMainView lays over the frame's lower part — the frame itself carries no fade mask,
 * because a mask never reaches the video surface.
 */
@Composable
private fun BoxScope.AnimatedArtworkFrame(
    canvas: NowPlayingScreenData.CanvasData,
    heightLimit: Dp,
    topBandSolid: Dp,
    topBand: Dp,
    alpha: Float,
    onStill: (ImageBitmap?, Dp) -> Unit,
    topInset: Dp = 0.dp,
    topEdge: ImageBitmap? = null,
) {
    BoxWithConstraints(modifier = Modifier.align(Alignment.TopCenter).padding(top = topInset).fillMaxWidth()) {
        var aspect by remember(canvas.url) { mutableFloatStateOf(DEFAULT_ANIMATED_ARTWORK_ASPECT) }
        val frameWidth = maxWidth
        val frameHeight = (frameWidth / aspect).coerceAtMost(heightLimit)
        // No still to wait for (an older cached row): show the frame straight away.
        LaunchedEffect(canvas.url, canvas.thumbUrl) {
            if (canvas.thumbUrl == null) onStill(null, frameHeight)
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(frameHeight)
                    .alpha(alpha),
        ) {
            val stillRequest =
                canvas.thumbUrl?.let { still ->
                    ImageRequest
                        .Builder(LocalPlatformContext.current)
                        .data(still)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .diskCacheKey(still)
                        .build()
                }
            stillRequest?.let { request ->
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = {
                        val image = it.result.image
                        if (image.width > 0 && image.height > 0) aspect = image.width.toFloat() / image.height
                        onStill(image.toImageBitmap(), (frameWidth / aspect).coerceAtMost(heightLimit))
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // The frame already has the clip's own shape, so "crop to bounds" crops nothing; it is
            // the path that sizes the surface from Media3's own presentation state (see the canvas
            // note in AppleMusicArtworkPage) and keeps a shutter up until the first frame is ready.
            MediaPlayerView(
                url = canvas.url,
                cropToBounds = true,
                modifier = Modifier.fillMaxSize(),
            )
            // Nothing can blur the video surface itself, so its band is the still's, blurred: at 32dp
            // it is a wash of the clip's colours, which barely move in the strip under the status bar.
            stillRequest?.let { TopBandBlur(model = it, solidTo = topBandSolid, fadeTo = topBand, topEdge = topEdge) }
        }
    }
}

/**
 * The band under the status bar and the grabber, blurred: a sharp, busy sleeve there fights their
 * glyphs. A Modifier.blur copy of the picture, solid down to [solidTo] and gone by [fadeTo] — the
 * artist page's technique. Below Android 12 live blur is a no-op, so there the band draws the
 * mesh [topEdge] when the caller has one, else the still pre-blurred through
 * [SovereignArtBlurCache] (#538 P2) — never the sharp copy. Nothing when [fadeTo] is zero.
 */
@Composable
private fun TopBandBlur(
    model: Any?,
    solidTo: Dp,
    fadeTo: Dp,
    modifier: Modifier = Modifier,
    topEdge: ImageBitmap? = null,
) {
    if (fadeTo <= 0.dp) return
    if (!isLiveRenderEffectBlurSupported()) {
        TopBandPreBlurred(model = model, solidTo = solidTo, fadeTo = fadeTo, topEdge = topEdge, modifier = modifier)
        return
    }
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 4f
                    scaleY = 4f
                    transformOrigin = TransformOrigin(0f, 0f)
                },
    ) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier
                    .fillMaxSize(0.25f)
                    .appleMusicFadeBetween(transparentAt = fadeTo * 0.25f, opaqueAt = solidTo * 0.25f)
                    .sovereignBlur(TOP_BAND_BLUR * 0.25f),
        )
    }
}

/**
 * API 26–30 band: no live blur exists, so paint a pre-blurred still instead. Prefers the
 * caller's mesh top edge (one blurred row stretched over the strip, zero extra decode);
 * without one, executes the still request once through [SovereignArtBlurCache]. The sharp
 * copy shows only while that decode is in flight (or for non-request models).
 */
@Composable
private fun TopBandPreBlurred(
    model: Any?,
    solidTo: Dp,
    fadeTo: Dp,
    topEdge: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    val fade =
        Modifier.appleMusicFadeBetween(transparentAt = fadeTo, opaqueAt = solidTo)
    if (topEdge != null) {
        Image(
            bitmap = topEdge,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize().then(fade),
        )
        return
    }
    val context = LocalPlatformContext.current
    val cacheKey = (model as? ImageRequest)?.data as? String
    var blurred by remember(cacheKey) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(cacheKey) {
        val request = model as? ImageRequest ?: return@LaunchedEffect
        val key = cacheKey ?: return@LaunchedEffect
        val result = SingletonImageLoader.get(context).execute(request)
        if (result is SuccessResult) {
            blurred = SovereignArtBlurCache.getOrBlur("topband:$key", result.image.toImageBitmap())
        }
    }
    val bmp = blurred
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize().then(fade),
        )
    } else {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize().then(fade),
        )
    }
}

// The status-bar gradient: alpha × (1 − p)^1.5, dark right at the top and falling off fast, drawn
// at 24 stops so no step shows. Cached as a unit-alpha brush and drawn with drawRect(..., alpha).
private val TOP_BAND_STRIP = 32.dp
private const val TOP_WASH_STEPS = 24

private val TOP_WASH_UNIT_BRUSH: Brush =
    Brush.verticalGradient(
        colorStops =
            Array(TOP_WASH_STEPS + 1) { i ->
                val p = i / TOP_WASH_STEPS.toFloat()
                p to Color.Black.copy(alpha = (1f - p).pow(1.5f))
            },
    )
private const val TOP_WASH_MIN_ALPHA = 0.16f
private const val TOP_WASH_MAX_ALPHA = 0.65f
private const val TOP_WASH_FADE_MS = 900
private val TOP_BAND_BLUR = 32.dp

// Radius of the frosted cover art behind the page. Large enough that no detail of the artwork
// survives as a shape — what is left is its colour and its broad light and dark areas, which is
// precisely what Apple's background is.
private val BACKDROP_BLUR_RADIUS = 80.dp

// Height of the Android grabber's tap target, right under the status bar. A tall video frame
// starts below it, so the frame's fullscreen button lands on neither the grabber nor the status bar.
private val GRABBER_HEIGHT = 28.dp

// Desktop's glass dismiss button in the panel's top-left corner, which stands in for the grabber
// there — a tall video frame starts below it for the same reason.
private val DISMISS_BUTTON_INSET = 12.dp
private val DISMISS_BUTTON_SIZE = 48.dp

// Breathing room between that top chrome and a tall video frame.
private val VIDEO_FRAME_TOP_GAP = 16.dp

// The same room between a tall video frame and the title below it, which it otherwise touches.
private val VIDEO_FRAME_BOTTOM_GAP = 16.dp

// How much of the artwork-derived gradient sits over the frosted art. Enough to darken the page
// towards the bottom so the transport stays readable; not so much that it hides the art again.
private const val BACKDROP_TINT_ALPHA = 0.62f

// The bottom share of the artwork that dissolves into the page.
private const val ARTWORK_FADE_FRACTION = 0.42f

// A full-width square cover fits a portrait page with room to spare; only a landscape window is
// short enough for this cap to bite.
private const val ARTWORK_MAX_HEIGHT_FRACTION = 0.62f

// A 3:4 animated artwork runs under the title row by design; this only stops a landscape window
// from turning it into the whole page.
private const val ANIMATED_ARTWORK_MAX_HEIGHT_FRACTION = 0.75f

// Apple's tall motion artwork (motionDetailTall), which the artwork source prefers — the frame's
// shape until the clip's still says otherwise.
private const val DEFAULT_ANIMATED_ARTWORK_ASPECT = 3f / 4f

// How long an animated artwork takes to replace the cover once it is ready.
private const val ARTWORK_FADE_IN_MS = 420

// Where, down the first screen, the animated artwork's page starts fading into the page below the
// fold — late enough that the mesh still reaches the controls at the bottom of the screen.
private const val PAGE_COLOR_FADE_START = 0.92f

// How long the LYRICS tab waits for a track's lyrics before deciding the track has none. Long
// enough to cover a normal fetch on a normal connection, short enough that a song with no lyrics
// does not leave the user staring at an empty page. Not a fixed budget for the request itself:
// lyrics arriving at any point cancel the wait outright.
private const val LYRICS_ABSENCE_GRACE_MS = 2_500L

// Velocity threshold matching the Unified Chrome Shell settle law (600 dp/s).
private val QUEUE_FLICK_VELOCITY_DP_PER_SEC = 600.dp

/** First-frame loading shutter rendered inside the inline video viewport (ADR-040). */
@Composable
private fun VideoLoadingBackdrop(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            color = Color.White,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(36.dp),
        )
    }
}
