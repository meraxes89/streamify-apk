@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.maxrave.simpmusic.ui.screen.home.wrapped

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.kmpalette.loader.rememberNetworkLoader
import com.kmpalette.rememberDominantColorState
import com.materialkolor.PaletteStyle
import com.materialkolor.rememberDynamicColorScheme
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.saveImageToDevice
import com.maxrave.simpmusic.expect.shareImage
import com.maxrave.simpmusic.expect.ui.rememberSaveImagePermission
import com.maxrave.simpmusic.expect.ui.toPngByteArray
import com.maxrave.simpmusic.extension.LeftToRight
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.capture.CaptureController
import com.maxrave.simpmusic.ui.component.capture.capturable
import com.maxrave.simpmusic.ui.component.capture.rememberCaptureController
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.VolumeOff
import com.maxrave.simpmusic.ui.icon.VolumeUp
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedArtistMixCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedBiggestDayCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedClockCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedDecadesCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedMinutesCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedOpeningCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedPatternsCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedShareCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedTopAlbumsCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedTopArtistsCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedTopTracksCard
import com.maxrave.simpmusic.ui.screen.home.wrapped.cards.WrappedTypeCard
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.viewModel.WrappedCard
import com.maxrave.simpmusic.viewModel.WrappedUiState
import com.maxrave.simpmusic.viewModel.WrappedViewModel
import com.maxrave.simpmusic.viewModel.WrappedYear
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.wrapped.WrappedSeasonStore
import com.streamify.wrapped.audio.WrappedSoundtrackEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.http.Url
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.mp.KoinPlatform
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.share_lyrics_permission_denied
import simpmusic.composeapp.generated.resources.share_lyrics_save_failed
import simpmusic.composeapp.generated.resources.share_lyrics_saved
import simpmusic.composeapp.generated.resources.share_lyrics_saved_desktop
import simpmusic.composeapp.generated.resources.share_lyrics_share_failed
import simpmusic.composeapp.generated.resources.wrapped
import simpmusic.composeapp.generated.resources.wrapped_share
import simpmusic.composeapp.generated.resources.wrapped_year
import kotlin.math.hypot
import kotlin.random.Random

internal const val WRAPPED_CHAPTER_MILLIS = 10_000L

/** Square stage height computed per-page so story cards center on tall screens and scroll on short ones. */
internal val LocalWrappedStage = compositionLocalOf { 300.dp }

internal fun computeWrappedStageHeightDp(
    maxHeightDp: Float,
    topInsetDp: Float,
    bottomInsetDp: Float,
): Float = (maxHeightDp - topInsetDp - bottomInsetDp - 360f).coerceIn(220f, 440f)

/**
 * Returns `-1` for the leading 30% tap zone (previous), `+1` for the trailing 70% tap zone (next),
 * respecting RTL layout direction.
 */
internal fun resolveWrappedTapAction(
    tapX: Float,
    width: Float,
    isRtl: Boolean,
): Int {
    if (width <= 0f) return 1
    val goBack = if (isRtl) tapX > width * 0.7f else tapX < width * 0.3f
    return if (goBack) -1 else 1
}

internal fun computeWrappedAdvanceDurationMillis(
    remainingFraction: Float,
    reading: Boolean,
    chapterMillis: Long = WRAPPED_CHAPTER_MILLIS,
): Long {
    val base = (remainingFraction.coerceIn(0f, 1f) * chapterMillis).toLong()
    return if (reading) base * 4L else base
}

/**
 * SimpMusic Wrapped: Metrolist-style expressive story & responsive tablet/desktop report shell.
 */
@Composable
fun WrappedScreen(
    navController: NavController,
    wrappedViewModel: WrappedViewModel = koinViewModel(),
) {
    val state by wrappedViewModel.uiState.collectAsStateWithLifecycle()
    val title = stringResource(Res.string.wrapped)

    WrappedTheme(
        artworkUrl = (state as? WrappedUiState.Ready)?.wrapped?.topTracks?.firstOrNull()?.song?.thumbnails,
    ) {
        MaterialExpressiveTheme(
            colorScheme = MaterialTheme.colorScheme,
            motionScheme = MotionScheme.expressive(),
            typography = wrappedTypography(),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().semantics { paneTitle = title },
                color = MaterialTheme.colorScheme.background,
            ) {
                when (val current = state) {
                    is WrappedUiState.Loading ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ContainedLoadingIndicator()
                        }

                    is WrappedUiState.NotEnoughData ->
                        WrappedNotEnoughDataScreen(
                            state = current,
                            onBack = { navController.navigateUp() },
                        )

                    is WrappedUiState.Ready ->
                        WrappedReel(
                            wrapped = current.wrapped,
                            onClose = { navController.navigateUp() },
                        )
                }
            }
        }
    }
}

@Composable
private fun WrappedTheme(
    artworkUrl: String?,
    content: @Composable () -> Unit,
) {
    val loader = rememberNetworkLoader(HttpClient(CIO))
    val dominant = rememberDominantColorState(loader = loader, defaultColor = seed)
    LaunchedEffect(artworkUrl) {
        val url = artworkUrl ?: return@LaunchedEffect
        runCatching { dominant.updateFrom(Url(url)) }
    }
    val animatedSeed by animateColorAsState(
        targetValue = dominant.color,
        animationSpec = tween(durationMillis = 800),
    )
    val colorScheme =
        rememberDynamicColorScheme(
            seedColor = animatedSeed,
            isDark = true,
            isAmoled = false,
            style = PaletteStyle.Vibrant,
        )
    MaterialExpressiveTheme(colorScheme = colorScheme, content = content)
}

@OptIn(FlowPreview::class)
@Composable
private fun WrappedReel(
    wrapped: WrappedYear,
    onClose: () -> Unit,
) {
    val cards = remember(wrapped) { wrapped.cards }
    val palettes = cards.indices.map { wrappedPalette(it) }
    val pagerState = rememberPagerState(pageCount = { cards.size })
    val scope = rememberCoroutineScope()
    val motionEnabled = wrappedMotionEnabled()
    val isExpanded = LocalAppWindowSizeClass.current.isExpanded

    val soundtrack = remember { KoinPlatform.getKoin().getOrNull<WrappedSoundtrackEngine>() }
    val seasonStore =
        remember {
            KoinPlatform.getKoin().getOrNull<BrainSegmentWriter>()?.let { WrappedSeasonStore(it) }
        }
    val isMuted by (soundtrack?.isMuted ?: remember { MutableStateFlow(false) })
        .collectAsStateWithLifecycle()

    DisposableEffect(soundtrack) {
        if (soundtrack != null) {
            scope.launch { soundtrack.enterWrappedSession() }
        }
        onDispose {
            if (soundtrack != null) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                    soundtrack.exitWrappedSession()
                }
            }
        }
    }

    val captureController = rememberCaptureController()
    var busy by remember { mutableStateOf(false) }
    val share = rememberWrappedShare(wrapped, captureController) { busy = it }

    if (isExpanded) {
        val cues =
            remember(wrapped, cards) {
                val plan = wrapped.snapshot?.soundtrackPlan.orEmpty()
                cards.mapNotNull { plan[it.name] }
            }
        LaunchedEffect(soundtrack, cues) {
            if (soundtrack != null && cues.isNotEmpty()) {
                soundtrack.startDesktopExcerptCycle(cues)
            }
        }
        LaunchedEffect(seasonStore, wrapped.year) {
            seasonStore?.retireYear(wrapped.year)
        }
        WrappedDesktopReport(
            wrapped = wrapped,
            cards = cards,
            palettes = palettes,
            motionEnabled = motionEnabled,
            isMuted = isMuted,
            onToggleMute = { soundtrack?.setMuted(!isMuted) },
            captureController = captureController,
            onSave = share.onSave,
            onShare = share.onShare,
            onClose = onClose,
        )
        return
    }

    val settledPage = pagerState.settledPage.coerceIn(0, cards.lastIndex)
    val activePalette = palettes[settledPage]
    WrappedStatusBarAppearance(lightBackground = activePalette.background.luminance() > 0.5f)

    LaunchedEffect(settledPage, cards.lastIndex) {
        if (settledPage == cards.lastIndex) {
            seasonStore?.retireYear(wrapped.year)
        }
    }

    LaunchedEffect(soundtrack, wrapped, cards) {
        if (soundtrack == null) return@LaunchedEffect
        val plan = wrapped.snapshot?.soundtrackPlan.orEmpty()
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .debounce(180L)
            .collectLatest { settled ->
                val chapter = cards.getOrNull(settled) ?: return@collectLatest
                val cue = plan[chapter.name]
                if (cue != null) {
                    soundtrack.playChapterCue(cue)
                }
                val nextChapter = cards.getOrNull(settled + 1)
                soundtrack.prefetchNextCue(nextChapter?.let { plan[it.name] })
            }
    }

    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    fun moveTo(target: Int) {
        when {
            target < 0 -> Unit
            target >= cards.size -> onClose()
            else ->
                scope.launch {
                    if (motionEnabled) {
                        pagerState.animateScrollToPage(target, animationSpec = spatialSpec)
                    } else {
                        pagerState.scrollToPage(target)
                    }
                }
        }
    }

    val progress = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    val scrollStates = remember(cards.size) { List(cards.size) { ScrollState(0) } }
    val activeScroll = scrollStates[settledPage]
    val scrolling = activeScroll.isScrollInProgress
    val reading = activeScroll.value > 0

    LaunchedEffect(settledPage) { progress.snapTo(0f) }
    LaunchedEffect(settledPage, motionEnabled, held, scrolling, pagerState.isScrollInProgress, reading, cards.size) {
        if (!motionEnabled || (held && !scrolling) || pagerState.isScrollInProgress) return@LaunchedEffect
        val remaining = 1f - progress.value
        val duration = computeWrappedAdvanceDurationMillis(remaining, reading)
        if (duration > 0L) {
            progress.animateTo(1f, tween(durationMillis = duration.toInt(), easing = LinearEasing))
        }
        if (settledPage < cards.lastIndex) {
            moveTo(settledPage + 1)
        }
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val direction = LocalLayoutDirection.current

    Box(Modifier.fillMaxSize()) {
        WrappedBackdrop(
            palettes = palettes,
            position = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
            motionEnabled = motionEnabled,
            modifier = Modifier.matchParentSize(),
        )

        LeftToRight {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { cards[it].name },
                verticalAlignment = Alignment.Top,
                flingBehavior =
                    PagerDefaults.flingBehavior(
                        state = pagerState,
                        snapAnimationSpec = if (motionEnabled) spatialSpec else snap(),
                    ),
            ) { page ->
                val scroll = scrollStates[page]
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    BoxWithConstraints(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(cards.size, direction, scroll, pagerState, motionEnabled) {
                                val touchSlop = viewConfiguration.touchSlop
                                val longPressMs = viewConfiguration.longPressTimeoutMillis
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val consumedAtDown = down.isConsumed
                                    val scrollingAtDown = scroll.isScrollInProgress || pagerState.isScrollInProgress
                                    held = true
                                    try {
                                        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                                        if (consumedAtDown || scrollingAtDown || scroll.isScrollInProgress || pagerState.isScrollInProgress) {
                                            return@awaitEachGesture
                                        }
                                        if (up.id != down.id || !up.changedToUpIgnoreConsumed()) return@awaitEachGesture
                                        val heldMs = up.uptimeMillis - down.uptimeMillis
                                        val distance = hypot(up.position.x - down.position.x, up.position.y - down.position.y)
                                        if (heldMs >= longPressMs || distance > touchSlop) return@awaitEachGesture
                                        val step =
                                            resolveWrappedTapAction(
                                                tapX = down.position.x,
                                                width = size.width.toFloat(),
                                                isRtl = direction == LayoutDirection.Rtl,
                                            )
                                        moveTo(pagerState.currentPage + step)
                                    } finally {
                                        held = false
                                    }
                                }
                            },
                    ) {
                        val stageDp =
                            computeWrappedStageHeightDp(
                                maxHeightDp = maxHeight.value,
                                topInsetDp = topInset.value,
                                bottomInsetDp = bottomInset.value,
                            ).dp
                        CompositionLocalProvider(LocalWrappedStage provides stageDp) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Column(
                                    modifier =
                                        Modifier
                                            .widthIn(max = 560.dp)
                                            .fillMaxWidth()
                                            .verticalScroll(scroll)
                                            .heightIn(min = maxHeight)
                                            .padding(
                                                start = 20.dp,
                                                top = topInset + 68.dp,
                                                end = 20.dp,
                                                bottom = bottomInset + 24.dp,
                                            ),
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    WrappedCardSlot(
                                        card = cards[page],
                                        wrapped = wrapped,
                                        captureController = captureController,
                                        onSave = share.onSave,
                                        onShare = share.onShare,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = (maxHeight - topInset - bottomInset - 92.dp).coerceAtLeast(320.dp)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = topInset + 8.dp, start = 12.dp, end = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = SimpIcons.ArrowBackIosNew,
                        contentDescription = null,
                        tint = activePalette.ink,
                    )
                }
                WrappedChapterRail(
                    count = cards.size,
                    current = settledPage,
                    progress = { progress.value },
                    ink = activePalette.ink,
                    onSelect = ::moveTo,
                    modifier = Modifier.weight(1f),
                )
                if (soundtrack != null) {
                    WrappedSoundtrackButton(
                        isMuted = isMuted,
                        ink = activePalette.ink,
                        onToggle = { soundtrack.setMuted(!isMuted) },
                    )
                }
                IconButton(
                    onClick = share.onShare,
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = SimpIcons.Share,
                        contentDescription = stringResource(Res.string.wrapped_share),
                        tint = activePalette.ink,
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedChapterRail(
    count: Int,
    current: Int,
    progress: () -> Float,
    ink: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val direction = LocalLayoutDirection.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Tab) { onSelect(index) }
                        .semantics { contentDescription = "${index + 1} / $count" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(
                        color = ink.copy(alpha = 0.28f),
                        cornerRadius = corner,
                    )
                    val fraction =
                        when {
                            index < current -> 1f
                            index == current -> progress().coerceIn(0f, 1f)
                            else -> 0f
                        }
                    if (fraction > 0f) {
                        val fillWidth = size.width * fraction
                        val left = if (direction == LayoutDirection.Rtl) size.width - fillWidth else 0f
                        drawRoundRect(
                            color = ink,
                            topLeft = Offset(left, 0f),
                            size = Size(fillWidth, size.height),
                            cornerRadius = corner,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WrappedSoundtrackButton(
    isMuted: Boolean,
    ink: Color,
    onToggle: () -> Unit,
) {
    FilledIconToggleButton(
        checked = !isMuted,
        onCheckedChange = { onToggle() },
        shapes = IconButtonDefaults.toggleableShapes(),
        colors =
            IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = ink.copy(alpha = 0.14f),
                contentColor = ink,
                checkedContainerColor = ink.copy(alpha = 0.22f),
                checkedContentColor = ink,
            ),
    ) {
        Icon(
            imageVector = if (isMuted) SimpIcons.VolumeOff else SimpIcons.VolumeUp,
            contentDescription = null,
        )
    }
}

@Composable
private fun WrappedCardSlot(
    card: WrappedCard,
    wrapped: WrappedYear,
    captureController: CaptureController,
    onSave: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isShareCard = card == WrappedCard.SHARE
    val capture = Modifier.capturable(captureController)
    val slot = modifier.then(if (isShareCard) Modifier else capture)

    when (card) {
        WrappedCard.OPENING -> WrappedOpeningCard(wrapped = wrapped, modifier = slot)
        WrappedCard.MINUTES -> WrappedMinutesCard(wrapped = wrapped, modifier = slot)
        WrappedCard.TOP_TRACKS -> WrappedTopTracksCard(wrapped = wrapped, modifier = slot)
        WrappedCard.PATTERNS -> WrappedPatternsCard(wrapped = wrapped, modifier = slot)
        WrappedCard.TOP_ARTISTS -> WrappedTopArtistsCard(wrapped = wrapped, modifier = slot)
        WrappedCard.ARTIST_MIX -> WrappedArtistMixCard(wrapped = wrapped, modifier = slot)
        WrappedCard.TOP_ALBUMS -> WrappedTopAlbumsCard(wrapped = wrapped, modifier = slot)
        WrappedCard.CLOCK -> WrappedClockCard(wrapped = wrapped, modifier = slot)
        WrappedCard.BIGGEST_DAY -> WrappedBiggestDayCard(wrapped = wrapped, modifier = slot)
        WrappedCard.TYPE -> WrappedTypeCard(wrapped = wrapped, modifier = slot)
        WrappedCard.DECADES -> WrappedDecadesCard(wrapped = wrapped, modifier = slot)
        WrappedCard.SHARE ->
            WrappedShareCard(
                wrapped = wrapped,
                onSave = onSave,
                onShare = onShare,
                modifier = slot,
                posterModifier = capture,
            )
    }
}

private class WrappedShareActions(
    val onSave: () -> Unit,
    val onShare: () -> Unit,
)

@Composable
private fun rememberWrappedShare(
    wrapped: WrappedYear,
    captureController: CaptureController,
    onBusy: (Boolean) -> Unit,
): WrappedShareActions {
    val scope = rememberCoroutineScope()

    val savedMessage =
        stringResource(
            if (getPlatform() == Platform.Desktop) Res.string.share_lyrics_saved_desktop else Res.string.share_lyrics_saved,
        )
    val saveFailedMessage = stringResource(Res.string.share_lyrics_save_failed)
    val shareFailedMessage = stringResource(Res.string.share_lyrics_share_failed)
    val permissionDeniedMessage = stringResource(Res.string.share_lyrics_permission_denied)
    val chooserTitle = stringResource(Res.string.wrapped_year, wrapped.year.toString())

    val fileName =
        remember(wrapped.year) {
            "SimpMusic_Wrapped_${wrapped.year}_${Random.nextInt(100_000, 999_999)}.png"
        }

    val savePermission =
        rememberSaveImagePermission { granted ->
            if (!granted) {
                showToast(permissionDeniedMessage, ToastGravity.Bottom)
                onBusy(false)
                return@rememberSaveImagePermission
            }
            scope.launch {
                val bytes = captureController.captureAsync().await().toPngByteArray()
                val ok = bytes != null && saveImageToDevice(bytes, fileName)
                showToast(if (ok) savedMessage else saveFailedMessage, ToastGravity.Bottom)
                onBusy(false)
            }
        }

    return remember(savePermission, fileName, chooserTitle, shareFailedMessage) {
        WrappedShareActions(
            onSave = {
                onBusy(true)
                savePermission.requestIfNeeded()
            },
            onShare = {
                onBusy(true)
                scope.launch {
                    val bytes = captureController.captureAsync().await().toPngByteArray()
                    val ok = bytes != null && shareImage(bytes, fileName, chooserTitle)
                    if (!ok) showToast(shareFailedMessage, ToastGravity.Bottom)
                    onBusy(false)
                }
            },
        )
    }
}

/**
 * Responsive Tablet / Desktop editorial grid report without dead mobile footer padding or
 * clipped max-height cards.
 */
@Composable
private fun WrappedDesktopReport(
    wrapped: WrappedYear,
    cards: List<WrappedCard>,
    palettes: List<WrappedPalette>,
    motionEnabled: Boolean,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    captureController: CaptureController,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.Escape -> {
                            onClose()
                            true
                        }
                        Key.M -> {
                            onToggleMute()
                            true
                        }
                        Key.S -> {
                            onShare()
                            true
                        }
                        else -> false
                    }
                },
    ) {
        Row(
            modifier =
                Modifier
                    .widthIn(max = 1200.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(SimpIcons.ArrowBackIosNew, contentDescription = null)
            }
            Text(
                text = stringResource(Res.string.wrapped_year, wrapped.year.toString()),
                style = wrappedTitleStyle(),
                modifier = Modifier.weight(1f),
            )
            wrapped.snapshot?.coverage?.compactBadgeText?.takeIf { it.isNotBlank() }?.let { badge ->
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            IconButton(onClick = onToggleMute) {
                Icon(
                    imageVector = if (isMuted) SimpIcons.VolumeOff else SimpIcons.VolumeUp,
                    contentDescription = null,
                )
            }
            FilledTonalButton(onClick = onShare) {
                Icon(SimpIcons.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.wrapped_share))
            }
            IconButton(onClick = onClose) {
                Icon(SimpIcons.Close, contentDescription = null)
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(400.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.widthIn(max = 1200.dp).fillMaxSize().align(Alignment.CenterHorizontally),
        ) {
            itemsIndexed(
                items = cards,
                key = { _, card -> card.name },
            ) { index, card ->
                val palette = palettes[index]
                val cardScroll = rememberScrollState()
                Surface(
                    shape = RoundedCornerShape(32.dp),
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 480.dp),
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        WrappedBackdrop(
                            palettes = listOf(palette),
                            position = { 0f },
                            motionEnabled = motionEnabled,
                            modifier = Modifier.matchParentSize(),
                        )
                        CompositionLocalProvider(LocalWrappedStage provides 300.dp) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 480.dp, max = 680.dp)
                                        .verticalScroll(cardScroll)
                                        .padding(24.dp),
                            ) {
                                WrappedCardSlot(
                                    card = card,
                                    wrapped = wrapped,
                                    captureController = captureController,
                                    onSave = onSave,
                                    onShare = onShare,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 432.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
