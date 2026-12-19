@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.ui.component.DraggableItem
import com.maxrave.simpmusic.ui.component.SongFullWidthItems
import com.maxrave.simpmusic.ui.component.rememberDragDropState
import com.maxrave.simpmusic.ui.icon.Info
import com.maxrave.simpmusic.ui.icon.PlaylistAdd
import com.maxrave.simpmusic.ui.icon.Repeat
import com.maxrave.simpmusic.ui.icon.RepeatOne
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.continue_playing
import simpmusic.composeapp.generated.resources.endless_queue
import simpmusic.composeapp.generated.resources.now_playing
import simpmusic.composeapp.generated.resources.radio_mix

/**
 * The QUEUE body: compact header, [Info][PlaylistAdd][Shuffle][Repeat] pills, a "Continue
 * Playing" section (with the endless-queue switch) and the upcoming tracks — the OLD queue
 * sheet's own [SongFullWidthItems] rows with its long-press-drag reorder and its per-item ⋯
 * sheet (the full song sheet plus move up/down/to play next and delete), matching
 * [com.maxrave.simpmusic.ui.component.QueueBottomSheet] exactly.
 * Ends in the same fixed bottom cluster as MAIN/LYRICS.
 */
@Composable
internal fun AppleMusicQueueView(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    activePillContainer: Color,
    activePillContent: Color,
    deviceVolumeController: DeviceVolumeController?,
    outputName: String?,
    onOpenOutput: () -> Unit,
    modifier: Modifier = Modifier,
    showBottomCluster: Boolean = true,
    bottomDeckOverlayPadding: Dp = 0.dp,
    onHidePlayer: () -> Unit = {},
    onRevealPlayer: () -> Unit = {},
    onAtTopChanged: (Boolean) -> Unit = {},
    extraNestedScrollConnection: NestedScrollConnection? = null,
    dataStoreManager: DataStoreManager = koinInject(),
    musicServiceHandler: MediaPlayerHandler = koinInject(),
) {
    val localDensity = LocalDensity.current

    Column(modifier = modifier.fillMaxSize()) {
        // statusBars + 20dp, not a bare status-bar offset: the grabber that
        // NowPlayingContentAppleMusic draws above the view Crossfade floats over this column, and
        // without the extra room the header's title slides underneath it.
        Spacer(
            modifier =
                Modifier.height(
                    with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() } + 20.dp,
                ),
        )
        AppleMusicCompactHeader(state = state, actions = actions, typography = typography)

        AppleMusicQueueBody(
            state = state,
            actions = actions,
            typography = typography,
            activePillContainer = activePillContainer,
            activePillContent = activePillContent,
            bottomDeckOverlayPadding = bottomDeckOverlayPadding,
            onHidePlayer = onHidePlayer,
            onRevealPlayer = onRevealPlayer,
            onAtTopChanged = onAtTopChanged,
            extraNestedScrollConnection = extraNestedScrollConnection,
            dataStoreManager = dataStoreManager,
            musicServiceHandler = musicServiceHandler,
            modifier = Modifier.weight(1f),
        )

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
            )
        }
    }
}

/**
 * Pure queue body (pills + Continue Playing header + LazyColumn) with no compact header and no
 * bottom cluster, consumed directly by `NowPlayingContentAppleMusic`'s Unified Chrome Shell.
 */
@Composable
internal fun AppleMusicQueueBody(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    activePillContainer: Color,
    activePillContent: Color,
    modifier: Modifier = Modifier,
    bottomDeckOverlayPadding: Dp = 0.dp,
    measuredDeckHeightPx: () -> Float = { 0f },
    deckVisibility: () -> Float = { 1f },
    onHidePlayer: () -> Unit = {},
    onRevealPlayer: () -> Unit = {},
    onAtTopChanged: (Boolean) -> Unit = {},
    extraNestedScrollConnection: NestedScrollConnection? = null,
    dataStoreManager: DataStoreManager = koinInject(),
    musicServiceHandler: MediaPlayerHandler = koinInject(),
) {
    val localDensity = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    val offset = state.currentOrderIndex + 1
    val upcoming =
        remember(state.artworkQueue, state.currentOrderIndex) {
            if (state.currentOrderIndex < 0) emptyList() else state.artworkQueue.withIndex().drop(offset)
        }
    val rowKeys =
        remember(state.artworkQueue) {
            val seen = HashMap<String, Int>(state.artworkQueue.size)
            state.artworkQueue.map { track ->
                val occurrence = seen.getOrElse(track.videoId) { 0 }
                seen[track.videoId] = occurrence + 1
                "${track.videoId}#$occurrence"
            }
        }

    Column(modifier = modifier.fillMaxSize()) {
        AppleMusicQueuePillsRow(
            state = state,
            actions = actions,
            activePillContainer = activePillContainer,
            activePillContent = activePillContent,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
        )
        AppleMusicContinuePlayingHeader(
            state = state,
            dataStoreManager = dataStoreManager,
            typography = typography,
            activePillContainer = activePillContainer,
            activePillContent = activePillContent,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        val lazyListState = rememberLazyListState()
        val isAtTop by remember(lazyListState) {
            derivedStateOf {
                lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0
            }
        }
        val latestOnAtTopChanged by rememberUpdatedState(onAtTopChanged)
        LaunchedEffect(isAtTop) {
            latestOnAtTopChanged(isAtTop)
        }
        val scrollHysteresisPx = with(localDensity) { QUEUE_DECK_SCROLL_HYSTERESIS_DP.toPx() }
        val latestOnHidePlayer by rememberUpdatedState(onHidePlayer)
        val latestOnRevealPlayer by rememberUpdatedState(onRevealPlayer)
        val queueDeckScrollConnection =
            remember(lazyListState, scrollHysteresisPx) {
                var scrollAccumPx = 0f
                object : NestedScrollConnection {
                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (source == NestedScrollSource.UserInput) {
                            if (lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0) {
                                scrollAccumPx = 0f
                                latestOnRevealPlayer()
                            } else if (consumed.y != 0f) {
                                if ((consumed.y < 0f && scrollAccumPx > 0f) || (consumed.y > 0f && scrollAccumPx < 0f)) {
                                    scrollAccumPx = 0f
                                }
                                scrollAccumPx += consumed.y
                                if (scrollAccumPx <= -scrollHysteresisPx) {
                                    scrollAccumPx = 0f
                                    latestOnHidePlayer()
                                } else if (scrollAccumPx >= scrollHysteresisPx) {
                                    scrollAccumPx = 0f
                                    latestOnRevealPlayer()
                                }
                            }
                        }
                        return Offset.Zero
                    }
                }
            }
        val currentOffset by rememberUpdatedState(offset)
        val dragDropState =
            rememberDragDropState(lazyListState) { from, to ->
                actions.onMoveQueueItem(from + currentOffset, to + currentOffset)
            }

        LaunchedEffect(state.currentOrderIndex) {
            if (state.currentOrderIndex >= 0) {
                lazyListState.animateScrollToItem(0)
            }
        }

        val loadMoreState by remember {
            derivedStateOf { musicServiceHandler.queueData.value?.queueState ?: QueueData.StateSource.STATE_CREATED }
        }
        val shouldLoadMore by remember {
            derivedStateOf {
                val layoutInfo = lazyListState.layoutInfo
                val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                lastVisibleItem.index >= layoutInfo.totalItemsCount - 3 && layoutInfo.totalItemsCount > 0
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { shouldLoadMore }
                .collect { if (it && loadMoreState == QueueData.StateSource.STATE_INITIALIZED) musicServiceHandler.loadMore() }
        }
        var overscrollJob by remember { mutableStateOf<Job?>(null) }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .then(
                        if (extraNestedScrollConnection != null) {
                            Modifier.nestedScroll(extraNestedScrollConnection)
                        } else {
                            Modifier
                        },
                    ).nestedScroll(queueDeckScrollConnection)
                    .appleMusicDeckAwareFadeMask(
                        topFadeDp = QUEUE_TOP_FADE,
                        baseBottomFadeDp = QUEUE_BOTTOM_FADE,
                        measuredDeckHeightPx = measuredDeckHeightPx,
                        deckVisibility = deckVisibility,
                    ),
        ) {
            LazyColumn(
                state = lazyListState,
                contentPadding = PaddingValues(top = QUEUE_TOP_FADE, bottom = QUEUE_BOTTOM_FADE + bottomDeckOverlayPadding),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDrag = { change, dragOffset ->
                                    change.consume()
                                    dragDropState.onDrag(offset = dragOffset)
                                    if (overscrollJob?.isActive == true) {
                                        return@detectDragGesturesAfterLongPress
                                    }
                                    dragDropState
                                        .checkForOverScroll()
                                        .takeIf { it != 0f }
                                        ?.let { delta ->
                                            overscrollJob =
                                                coroutineScope.launch {
                                                    dragDropState.state.animateScrollBy(
                                                        delta * 1.3f,
                                                        tween(easing = FastOutLinearInEasing),
                                                    )
                                                }
                                        } ?: run { overscrollJob?.cancel() }
                                },
                                onDragStart = { dragStartOffset -> dragDropState.onDragStart(dragStartOffset) },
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
                    upcoming,
                    // Absolute index in the key: `upcoming` is a sublist, so a bare local index
                    // shifts on every track change and invalidates every row.
                    key = { _, item -> rowKeys.getOrElse(item.index) { item.value.videoId } },
                ) { localIndex, item ->
                    val track = item.value
                    // The queue-wide index this row actually has. Everything the PLAYER is told
                    // uses this; only the drag gesture below uses localIndex, because that one is
                    // genuinely about position within the visible list.
                    val queueIndex = item.index
                    DraggableItem(
                        dragDropState = dragDropState,
                        index = localIndex,
                        modifier = Modifier,
                    ) { _ ->
                        // Owner's call: the OLD queue sheet's row component, verbatim — no bespoke
                        // row. Long-press-drag reorders (list-level gesture above); ⋯ opens the
                        // full song sheet with the queue's own rows, hosted by the player screen.
                        SongFullWidthItems(
                            track = track,
                            isPlaying = false,
                            modifier = Modifier.fillMaxWidth(),
                            onClickListener = { videoId ->
                                if (videoId == track.videoId) actions.onSeekToQueueIndex(queueIndex)
                            },
                            onMoreClickListener = {
                                actions.onQueueItemMore(queueIndex, track)
                            },
                        )
                    }
                }
            }
            VerticalScrollBar(
                scrollState = lazyListState,
                modifier = Modifier.padding(top = QUEUE_TOP_FADE, bottom = QUEUE_BOTTOM_FADE + bottomDeckOverlayPadding),
            )
        }
    }
}

/** [SimpIcons.Info] [SimpIcons.PlaylistAdd] [SimpIcons.Shuffle] [SimpIcons.Repeat] — exactly, per the corrected spec. */
@Composable
private fun AppleMusicQueuePillsRow(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    activePillContainer: Color,
    activePillContent: Color,
    modifier: Modifier = Modifier,
) {
    val repeatState = state.controllerState.repeatState
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppleMusicQueuePill(
            icon = SimpIcons.Info,
            active = false,
            activeContainer = activePillContainer,
            activeContent = activePillContent,
            onClick = { actions.onShowInfo() },
            modifier = Modifier.weight(1f),
        )
        AppleMusicQueuePill(
            icon = SimpIcons.PlaylistAdd,
            active = false,
            activeContainer = activePillContainer,
            activeContent = activePillContent,
            onClick = { actions.onShowAddToPlaylist() },
            modifier = Modifier.weight(1f),
        )
        AppleMusicQueuePill(
            icon = SimpIcons.Shuffle,
            active = state.controllerState.isShuffle,
            activeContainer = activePillContainer,
            activeContent = activePillContent,
            onClick = { actions.onUIEvent(UIEvent.Shuffle) },
            modifier = Modifier.weight(1f),
        )
        AppleMusicQueuePill(
            icon = if (repeatState is RepeatState.One) SimpIcons.RepeatOne else SimpIcons.Repeat,
            active = repeatState !is RepeatState.None,
            activeContainer = activePillContainer,
            activeContent = activePillContent,
            onClick = { actions.onUIEvent(UIEvent.Repeat) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AppleMusicQueuePill(
    icon: ImageVector,
    active: Boolean,
    activeContainer: Color,
    activeContent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val containerColor by animateColorAsState(
        targetValue = if (active) activeContainer else AppleMusicPillInactive,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 180, easing = FastOutSlowInEasing),
        label = "appleMusicQueuePillContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (active) activeContent else Color.White,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 180, easing = FastOutSlowInEasing),
        label = "appleMusicQueuePillContent",
    )
    Box(
        modifier =
            modifier
                // Gentler than the default 1.35×: a pill is 83dp wide with only a 10dp gap, so
                // the full inflate would visibly overlap its neighbour on every tap.
                .appleMusicPressInflate(pressedScale = 1.08f)
                .height(40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(containerColor)
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = "",
            tint = contentColor,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun AppleMusicContinuePlayingHeader(
    state: NowPlayingContentState,
    dataStoreManager: DataStoreManager,
    typography: AppleMusicTypography,
    activePillContainer: Color,
    activePillContent: Color,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val reduceMotion = LocalReduceMotion.current
    // remember the mapped flow: a bare .map in composition builds a new Flow every recomposition
    // (FlowOperatorInvokedInComposition, promoted to an error here).
    val endlessQueueFlow =
        remember(dataStoreManager) {
            dataStoreManager.endlessQueue.map { it == DataStoreManager.TRUE }
        }
    val endlessQueueEnabled by endlessQueueFlow.collectAsStateWithLifecycle(initialValue = false)
    val baseHeading = stringResource(if (state.screenData.isRadioQueue) Res.string.radio_mix else Res.string.now_playing)
    val headingText =
        buildString {
            append(baseHeading)
            when (state.controllerState.repeatState) {
                is RepeatState.One -> append(" · Repeat One")
                is RepeatState.All -> append(" · Repeat All")
                else -> Unit
            }
            if (state.controllerState.isShuffle) append(" · Shuffle")
        }
    val source = state.screenData.playlistName
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        QueueHeadingLayout(
            modifier = Modifier.fillMaxWidth(),
            reduceAnimation = reduceMotion,
            textEndGap = 12.dp,
            actions = { _ ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(Res.string.endless_queue),
                        style = typography.queueSectionSubtitle,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Switch(
                        checked = endlessQueueEnabled,
                        onCheckedChange = { checked ->
                            coroutineScope.launch { dataStoreManager.setEndlessQueue(checked) }
                        },
                        colors =
                            SwitchDefaults.colors(
                                checkedTrackColor = activePillContainer,
                                checkedThumbColor = activePillContent,
                                checkedBorderColor = Color.Transparent,
                                uncheckedTrackColor = Color.Transparent,
                                uncheckedBorderColor = Color.White.copy(alpha = 0.45f),
                                uncheckedThumbColor = Color.White.copy(alpha = 0.75f),
                            ),
                        modifier = Modifier.appleMusicPressInflate(pressedScale = 1.08f),
                    )
                }
            },
            text = { widths ->
                Column {
                    QueueHeadingText(
                        text = headingText,
                        width = widths,
                        style = typography.queueSectionSubtitle,
                        color = typography.queueSectionSubtitle.color,
                        reduceAnimation = reduceMotion,
                    )
                    if (source.isNotBlank()) {
                        Box(modifier = Modifier.queueSectionPresence(visible = true, reduceAnimation = reduceMotion)) {
                            Text(
                                text = source,
                                style = typography.queueSectionHeader,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
        )
    }
}

// The fade at each edge of the queue list, and the content padding that matches it — declared
// once so the two can never drift apart.
private val QUEUE_TOP_FADE = 24.dp
private val QUEUE_BOTTOM_FADE = 48.dp
private val QUEUE_DECK_SCROLL_HYSTERESIS_DP = 24.dp
