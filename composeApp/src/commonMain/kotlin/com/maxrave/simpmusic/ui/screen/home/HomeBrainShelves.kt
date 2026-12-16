package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.animation.AnimatedVisibility
import com.maxrave.simpmusic.utils.resolveQuickPicksGridMetrics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.maxrave.simpmusic.ui.theme.ArtworkPaletteCache
import com.streamify.navigation.DestinationSeed
import com.streamify.navigation.HeroKeys
import com.streamify.navigation.LocalStreamifyNavigator
import com.streamify.navigation.navigateGuarded
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Precision
import com.maxrave.common.CHART_SUPPORTED_COUNTRY
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ResultPlaylist
import com.maxrave.domain.data.model.home.chart.ItemArtist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.BindSovereignScrollPacing
import com.maxrave.simpmusic.expect.ui.HorizontalScrollBar
import com.maxrave.simpmusic.extension.mouseDragScroll
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.DropdownButton
import com.maxrave.simpmusic.ui.component.HomeDiscoverSection
import com.maxrave.simpmusic.ui.component.HomeItem
import com.maxrave.simpmusic.ui.component.HomeItemContentPlaylist
import com.maxrave.simpmusic.ui.component.ItemArtistChart
import com.maxrave.simpmusic.ui.component.MoodMomentAndGenreHomeItem
import com.maxrave.simpmusic.ui.component.NowPlayingBottomSheet
import com.maxrave.simpmusic.ui.component.QuickPicksItem
import com.maxrave.simpmusic.ui.component.SectionHeaderButton
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.Sensors
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.home.MoodDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.maxrave.simpmusic.ui.theme.LocalAppColors
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.streamify.brain.adapter.formatBrainScore
import com.streamify.brain.adapter.localizedBrainShelfTitle
import com.streamify.brain.adapter.localizedMicroVibeShelfTitle
import com.streamify.brain.adapter.localizedDisplayLabel
import com.streamify.brain.adapter.toDomainContent
import com.streamify.brain.adapter.toDomainHomeItem
import com.streamify.brain.adapter.toDomainTrack
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.RankedArtistItem
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.brain_apply_new_picks
import simpmusic.composeapp.generated.resources.brain_close
import simpmusic.composeapp.generated.resources.brain_debug_pool_origins
import simpmusic.composeapp.generated.resources.brain_debug_reason
import simpmusic.composeapp.generated.resources.brain_debug_total_score
import simpmusic.composeapp.generated.resources.brain_new_picks_ready
import simpmusic.composeapp.generated.resources.brain_shelf_new_releases
import simpmusic.composeapp.generated.resources.let_s_start_with_a_radio
import simpmusic.composeapp.generated.resources.liked_songs_count
import simpmusic.composeapp.generated.resources.play_all
import kotlin.math.abs

private val BrainLandscapeGridItemMaxWidth = 400.dp

/**
 * Parent-level debounced impression tracker driven by [LazyGridState.layoutInfo] rather than
 * per-item layout coordinate queries.
 */
@Composable
private fun TrackGridImpressions(
    gridState: LazyGridState,
    shelfId: String,
    items: List<RankedTrackItem>,
    viewModel: HomeViewModel,
) {
    LaunchedEffect(gridState, shelfId, items) {
        coroutineScope {
            val pendingJobs = mutableMapOf<TrackKey, Job>()
            val impressed = mutableSetOf<TrackKey>()
            val latestFractions = mutableMapOf<TrackKey, Float>()

            snapshotFlow {
                val info = gridState.layoutInfo
                val vpStart = info.viewportStartOffset
                val vpEnd = info.viewportEndOffset
                info.visibleItemsInfo.mapNotNull { itemInfo ->
                    val idx = itemInfo.index
                    val ranked = items.getOrNull(idx) ?: return@mapNotNull null
                    val itemStart = itemInfo.offset.x
                    val itemEnd = itemStart + itemInfo.size.width
                    val visibleWidth = (minOf(itemEnd, vpEnd) - maxOf(itemStart, vpStart)).coerceAtLeast(0)
                    val fraction = if (itemInfo.size.width > 0) visibleWidth.toFloat() / itemInfo.size.width else 0f
                    if (fraction >= 0.5f) Triple(idx, ranked, fraction) else null
                }
            }.collect { visibleList ->
                val visibleKeys = visibleList.mapTo(mutableSetOf()) { it.second.candidate.trackKey }
                val cancelledKeys = pendingJobs.keys.filter { it !in visibleKeys }
                for (key in cancelledKeys) {
                    pendingJobs.remove(key)?.cancel()
                    latestFractions.remove(key)
                }
                for ((idx, ranked, fraction) in visibleList) {
                    val key = ranked.candidate.trackKey
                    latestFractions[key] = fraction
                    if (key !in impressed && key !in pendingJobs) {
                        pendingJobs[key] = launch {
                            val startMark = kotlin.time.TimeSource.Monotonic.markNow()
                            delay(600L)
                            val elapsedMs = startMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(600L)
                            impressed += key
                            pendingJobs.remove(key)
                            viewModel.onTrackImpression(
                                trackKey = key,
                                artistIds = ranked.candidate.artistIds,
                                shelfId = shelfId,
                                slotIndex = idx,
                                visibleFraction = latestFractions[key] ?: fraction,
                                dwellMs = elapsedMs,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HomeBrainShelfRow(
    shelf: HomeShelf,
    hasStagedRefresh: Boolean,
    showDebugScores: Boolean,
    regionChart: String?,
    navController: NavController,
    viewModel: HomeViewModel,
    onSelectMoodParams: (String?) -> Unit,
) {
    when (shelf) {
        is HomeShelf.QuickPicksShelf -> QuickPicksBrainShelf(
            shelf = shelf,
            hasStagedRefresh = hasStagedRefresh,
            showDebugScores = showDebugScores,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.ArtistCarouselShelf -> ArtistCarouselBrainShelf(
            shelf = shelf,
            navController = navController,
        )

        is HomeShelf.MixGridShelf -> MixGridBrainShelf(
            shelf = shelf,
            navController = navController,
            onSelectMoodParams = onSelectMoodParams,
        )

        is HomeShelf.ChartShelf -> ChartBrainShelf(
            shelf = shelf,
            regionChart = regionChart ?: shelf.regionCode,
            showDebugScores = showDebugScores,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.PlaylistShelf -> PlaylistBrainShelf(
            shelf = shelf,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.NewReleasesShelf -> NewReleasesBrainShelf(
            shelf = shelf,
            showDebugScores = showDebugScores,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.MicroVibeShelf -> RankedTrackCarouselBrainShelf(
            shelfId = shelf.id,
            title = localizedMicroVibeShelfTitle(shelf.seedTitle, shelf.title),
            items = shelf.items,
            showDebugScores = showDebugScores,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.JumpBackInShelf -> RankedTrackCarouselBrainShelf(
            shelfId = shelf.id,
            title = shelf.title,
            items = shelf.items,
            showDebugScores = showDebugScores,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.SpeedDialShelf -> SpeedDialBrainShelf(
            shelf = shelf,
            hasStagedRefresh = hasStagedRefresh,
            navController = navController,
            viewModel = viewModel,
        )

        is HomeShelf.YtmPassthroughShelf -> {
            val mapped = remember(shelf) { shelf.toDomainHomeItem() }
            if (mapped.isSongCardShelf()) {
                HomeDiscoverSection(
                    data = mapped,
                    navController = navController,
                    homeViewModel = viewModel,
                )
            } else {
                HomeItem(
                    navController = navController,
                    data = mapped,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuickPicksBrainShelf(
    shelf: HomeShelf.QuickPicksShelf,
    hasStagedRefresh: Boolean,
    showDebugScores: Boolean,
    navController: NavController,
    viewModel: HomeViewModel,
) {
    val gridState = rememberLazyGridState()
    BindSovereignScrollPacing(gridState)
    val snapperFlingBehavior = rememberSnapFlingBehavior(
        SnapLayoutInfoProvider(lazyGridState = gridState, snapPosition = SnapPosition.Start),
    )
    val isCompactWindow = LocalAppWindowSizeClass.current.isCompact
    var sheetTrack by remember { mutableStateOf<Track?>(null) }
    var debugInspectItem by remember { mutableStateOf<RankedTrackItem?>(null) }

    if (sheetTrack != null) {
        NowPlayingBottomSheet(
            onDismiss = { sheetTrack = null },
            song = sheetTrack?.toSongEntity(),
            navController = navController,
        )
    }

    debugInspectItem?.let { item ->
        ScoreBreakdownDialog(
            item = item,
            onDismiss = { debugInspectItem = null },
        )
    }

    LaunchedEffect(gridState, shelf.items) {
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo
                .mapNotNull { info -> shelf.items.getOrNull(info.index)?.candidate?.trackKey }
        }
            .distinctUntilChanged()
            .collect { visibleKeys ->
                if (visibleKeys.isNotEmpty()) {
                    viewModel.onViewportLocked(shelf.id, visibleKeys)
                }
            }
    }

    val compact = getPlatform() == Platform.Android
    val shelfTitle = localizedBrainShelfTitle(shelf.id, shelf.title)
    val reduceMotion = LocalReduceMotion.current
    TrackGridImpressions(gridState = gridState, shelfId = shelf.id, items = shelf.items, viewModel = viewModel)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthDp = maxWidth
        Column(
            Modifier.padding(vertical = if (compact) 0.dp else 8.dp),
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.Sensors,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = shelf.framingKey?.localizedDisplayLabel()
                            ?: shelf.subtitleReason?.localizedDisplayLabel()
                            ?: stringResource(Res.string.let_s_start_with_a_radio),
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = shelfTitle,
                    style = typo().headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = if (compact) 0.dp else 4.dp)
                        .semantics { heading() },
                )
            }

            if (reduceMotion) {
                if (hasStagedRefresh) {
                    StagedRefreshBadge(onApply = { viewModel.onApplyStagedRefresh() })
                }
            } else {
                AnimatedVisibility(visible = hasStagedRefresh) {
                    StagedRefreshBadge(onApply = { viewModel.onApplyStagedRefresh() })
                }
            }

            if (shelf.items.isNotEmpty()) {
                SectionHeaderButton(
                    text = stringResource(Res.string.play_all),
                    onClick = { viewModel.playBrainTracks(shelf.items, startIndex = 0, playlistName = shelfTitle) },
                )
            }
        }

        val itemWidth = if (isCompactWindow) {
            (widthDp * 0.84f).coerceIn(220.dp, 320.dp)
        } else {
            minOf(widthDp.takeIf { it > 0.dp } ?: BrainLandscapeGridItemMaxWidth, BrainLandscapeGridItemMaxWidth + 30.dp)
        }
        val qpMetrics =
            remember(widthDp, compact, showDebugScores) {
                resolveQuickPicksGridMetrics(
                    containerWidthDp = widthDp.value,
                    isCompactPlatform = compact,
                    showDebugScores = showDebugScores,
                )
            }

        LazyHorizontalGrid(
            rows = GridCells.Fixed(4),
            verticalArrangement = Arrangement.spacedBy(qpMetrics.rowSpacingDp.dp),
            modifier = Modifier
                .height(qpMetrics.gridHeightDp.dp)
                .mouseDragScroll(gridState, snapperFlingBehavior),
            state = gridState,
            flingBehavior = snapperFlingBehavior,
        ) {
            itemsIndexed(
                items = shelf.items,
                key = { _, item -> "qp_brain_${item.candidate.trackKey.value}" },
                contentType = { _, _ -> "brain_quick_picks_item" },
            ) { idx, ranked ->
                val content = remember(ranked) { ranked.toDomainContent() }
                Column(
                    modifier = Modifier.width(itemWidth),
                ) {
                    QuickPicksItem(
                        onClick = {
                            viewModel.playBrainTracks(
                                items = shelf.items,
                                startIndex = idx,
                                playlistName = shelfTitle,
                                startRadioFromSingle = true,
                            )
                        },
                        onLongClick = {
                            sheetTrack = ranked.toDomainTrack()
                        },
                        data = content,
                        widthDp = itemWidth,
                        thumbSize = qpMetrics.thumbSizeDp.dp,
                    )
                    if (showDebugScores) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .padding(start = 64.dp, end = 10.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .semantics(mergeDescendants = true) { role = Role.Button }
                                .clickable { debugInspectItem = ranked },
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "${ranked.reason.localizedDisplayLabel()} · ${formatBrainScore(ranked.score)}",
                                    style = typo().bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        HorizontalScrollBar(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            scrollState = gridState,
            flingBehavior = snapperFlingBehavior,
        )
        }
    }
}

@Composable
internal fun StagedRefreshBadge(onApply: () -> Unit) {
    val applyLabel = stringResource(Res.string.brain_apply_new_picks)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(end = 8.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(50))
            .semantics(mergeDescendants = true) {
                role = Role.Button
                liveRegion = LiveRegionMode.Polite
            }
            .clickable(onClickLabel = applyLabel, onClick = onApply),
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Icon(
                    imageVector = SimpIcons.Refresh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(Res.string.brain_new_picks_ready),
                    style = typo().bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
fun ArtistCarouselBrainShelf(
    shelf: HomeShelf.ArtistCarouselShelf,
    navController: NavController,
) {
    val navigator = LocalStreamifyNavigator.current
    val listState = rememberLazyListState()
    BindSovereignScrollPacing(listState)
    val flingBehavior = rememberSnapFlingBehavior(SnapLayoutInfoProvider(lazyListState = listState))
    val isCompact = LocalAppWindowSizeClass.current.isCompact
    val avatarSize = if (isCompact) 92.dp else 108.dp

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = localizedBrainShelfTitle(shelf.id, shelf.title),
            style = typo().headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .semantics { heading() },
        )
        LazyRow(
            state = listState,
            flingBehavior = flingBehavior,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .mouseDragScroll(listState, flingBehavior),
        ) {
            items(
                items = shelf.artists,
                key = { it.artist.artistId.value },
                contentType = { _ -> "brain_artist_item" },
            ) { item ->
                ArtistCircleBrainCard(
                    item = item,
                    avatarSize = avatarSize,
                    onClick = {
                        navController.navigateGuarded(
                            navigator,
                            ArtistDestination(channelId = item.artist.artistId.value),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun ArtistCircleBrainCard(
    item: RankedArtistItem,
    avatarSize: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val artist = item.artist
    var imageFailed by remember(artist.thumbnailUrl) { mutableStateOf(false) }
    val accentPalette = LocalAppColors.current.brainAccentPalette
    val fallbackColor = remember(artist.artistId.value, accentPalette) {
        accentPalette[abs(artist.artistId.value.hashCode()) % accentPalette.size]
    }
    val initials = remember(artist.name) {
        artist.name.trim().split(" ").filter { it.isNotEmpty() }.take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifEmpty { "♪" }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(avatarSize + 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(avatarSize)
                .clip(CircleShape)
                .background(fallbackColor.copy(alpha = 0.24f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), CircleShape),
        ) {
            if (!artist.thumbnailUrl.isNullOrBlank() && !imageFailed) {
                val context = LocalPlatformContext.current
                val avatarPx = with(LocalDensity.current) { avatarSize.roundToPx() }
                val artistRequest =
                    remember(artist.thumbnailUrl, avatarPx, context) {
                        ImageRequest
                            .Builder(context)
                            .data(artist.thumbnailUrl)
                            .apply {
                                if (avatarPx > 0) {
                                    size(avatarPx, avatarPx)
                                    precision(Precision.INEXACT)
                                }
                            }
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCacheKey(artist.thumbnailUrl)
                            .memoryCacheKey(artist.thumbnailUrl)
                            .build()
                    }
                AsyncImage(
                    model = artistRequest,
                    contentDescription = artist.name,
                    contentScale = ContentScale.Crop,
                    onError = { imageFailed = true },
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                )
            } else {
                Text(
                    text = initials,
                    style = typo().titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = artist.name,
            style = typo().titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = item.reason.localizedDisplayLabel(),
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun MixGridBrainShelf(
    shelf: HomeShelf.MixGridShelf,
    navController: NavController,
    onSelectMoodParams: (String?) -> Unit,
) {
    val navigator = LocalStreamifyNavigator.current
    val listState = rememberLazyListState()
    BindSovereignScrollPacing(listState)
    val flingBehavior = rememberSnapFlingBehavior(SnapLayoutInfoProvider(lazyListState = listState))
    val accentPalette = LocalAppColors.current.brainAccentPalette

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = localizedBrainShelfTitle(shelf.id, shelf.title),
            style = typo().headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .semantics { heading() },
        )
        LazyRow(
            state = listState,
            flingBehavior = flingBehavior,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .mouseDragScroll(listState, flingBehavior),
        ) {
            itemsIndexed(
                items = shelf.mixes,
                key = { _, item -> "mix_${item.mix.id}" },
                contentType = { _, _ -> "brain_mix_item" },
            ) { idx, item ->
                val stripe = accentPalette[idx % accentPalette.size].toArgb().toLong()
                MoodMomentAndGenreHomeItem(
                    title = item.mix.title,
                    stripeColor = stripe,
                    onClick = {
                        val params = item.mix.browseParams
                        if (!params.isNullOrBlank()) {
                            navController.navigateGuarded(
                                navigator,
                                MoodDestination(params = params),
                                seed = DestinationSeed(
                                    entityId = params,
                                    title = item.mix.title,
                                    dominantColorArgb = stripe.toInt(),
                                ),
                            )
                        } else {
                            onSelectMoodParams(null)
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChartBrainShelf(
    shelf: HomeShelf.ChartShelf,
    regionChart: String,
    showDebugScores: Boolean,
    navController: NavController,
    viewModel: HomeViewModel,
) {
    val navigator = LocalStreamifyNavigator.current
    var sheetTrack by remember { mutableStateOf<Track?>(null) }
    var debugInspectItem by remember { mutableStateOf<RankedTrackItem?>(null) }
    val isPortrait = LocalAppWindowSizeClass.current.isCompact

    if (sheetTrack != null) {
        NowPlayingBottomSheet(
            onDismiss = { sheetTrack = null },
            song = sheetTrack?.toSongEntity(),
            navController = navController,
        )
    }

    debugInspectItem?.let { item ->
        ScoreBreakdownDialog(item = item, onDismiss = { debugInspectItem = null })
    }

    val chartShelfTitle = localizedBrainShelfTitle(shelf.id, shelf.title)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gridWidthDp = maxWidth
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = chartShelfTitle,
                style = typo().headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            if (shelf.tracks.isNotEmpty()) {
                SectionHeaderButton(
                    text = stringResource(Res.string.play_all),
                    onClick = { viewModel.playBrainTracks(shelf.tracks, startIndex = 0, playlistName = chartShelfTitle) },
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        val selectedIdx = CHART_SUPPORTED_COUNTRY.items.indexOf(regionChart).takeIf { it >= 0 } ?: 1
        DropdownButton(
            items = CHART_SUPPORTED_COUNTRY.itemsData.toList(),
            defaultSelected = CHART_SUPPORTED_COUNTRY.itemsData[selectedIdx],
        ) { selectedLabel ->
            val targetIdx = CHART_SUPPORTED_COUNTRY.itemsData.indexOf(selectedLabel)
            if (targetIdx in CHART_SUPPORTED_COUNTRY.items.indices) {
                viewModel.exploreChart(CHART_SUPPORTED_COUNTRY.items[targetIdx])
            }
        }

        if (shelf.tracks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            val trackGridState = rememberLazyGridState()
            BindSovereignScrollPacing(trackGridState)
            TrackGridImpressions(gridState = trackGridState, shelfId = shelf.id, items = shelf.tracks, viewModel = viewModel)
            val trackFling = rememberSnapFlingBehavior(
                SnapLayoutInfoProvider(lazyGridState = trackGridState, snapPosition = SnapPosition.Start),
            )
            val itemWidth = if (isPortrait) {
                (gridWidthDp * 0.84f).coerceIn(220.dp, 320.dp)
            } else {
                minOf(gridWidthDp.takeIf { it > 0.dp } ?: BrainLandscapeGridItemMaxWidth, BrainLandscapeGridItemMaxWidth)
            }
            LazyHorizontalGrid(
                rows = GridCells.Adaptive(minSize = 64.dp),
                state = trackGridState,
                flingBehavior = trackFling,
                modifier = Modifier
                    .height(216.dp)
                    .mouseDragScroll(trackGridState, trackFling),
            ) {
                itemsIndexed(
                    items = shelf.tracks,
                    key = { _, t -> "chart_trk_${t.candidate.trackKey.value}" },
                    contentType = { _, _ -> "brain_chart_track_item" },
                ) { idx, ranked ->
                    Column(
                        modifier = Modifier.width(itemWidth),
                    ) {
                        val chartContent = remember(ranked) { ranked.toDomainContent() }
                        QuickPicksItem(
                            onClick = {
                                viewModel.playBrainTracks(shelf.tracks, startIndex = idx, playlistName = chartShelfTitle)
                            },
                            onLongClick = { sheetTrack = ranked.toDomainTrack() },
                            data = chartContent,
                            widthDp = itemWidth,
                        )
                        if (showDebugScores) {
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier
                                    .padding(start = 64.dp)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics(mergeDescendants = true) { role = Role.Button }
                                    .clickable { debugInspectItem = ranked },
                            ) {
                                Text(
                                    text = "${ranked.reason.localizedDisplayLabel()} · ${formatBrainScore(ranked.score)}",
                                    style = typo().bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (shelf.playlists.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            val plListState = rememberLazyListState()
            BindSovereignScrollPacing(plListState)
            val plFling = rememberSnapFlingBehavior(SnapLayoutInfoProvider(lazyListState = plListState))
            LazyRow(
                state = plListState,
                flingBehavior = plFling,
                modifier = Modifier.mouseDragScroll(plListState, plFling),
            ) {
                itemsIndexed(
                    items = shelf.playlists,
                    key = { _, pl -> "chart_pl_${pl.playlist.playlistId.value}" },
                    contentType = { _, _ -> "brain_chart_playlist_item" },
                ) { _, item ->
                    val pl = item.playlist
                    val asResult = remember(pl) {
                        ResultPlaylist(
                            id = pl.playlistId.value,
                            author = shelf.regionCode,
                            thumbnails = pl.thumbnailUrl?.let { listOf(Thumbnail(544, it, 544)) } ?: emptyList(),
                            title = pl.title,
                        )
                    }
                    val chartHeroKey = HeroKeys.of(origin = "playlist", id = pl.playlistId.value, mount = "home_chart")
                    HomeItemContentPlaylist(
                        onClick = {
                            navController.navigateGuarded(
                                navigator,
                                PlaylistDestination(
                                    playlistId = pl.playlistId.value,
                                    isYourYouTubePlaylist = false,
                                ),
                                seed = DestinationSeed(
                                    entityId = pl.playlistId.value,
                                    title = pl.title,
                                    subtitle = shelf.regionCode,
                                    artworkUrl = pl.thumbnailUrl,
                                    artworkCacheKey = pl.thumbnailUrl,
                                    dominantColorArgb = ArtworkPaletteCache.shared.peek(pl.thumbnailUrl)?.dominantColor?.toArgb(),
                                    heroKey = chartHeroKey,
                                ),
                            )
                        },
                        data = asResult,
                        heroKey = chartHeroKey,
                    )
                }
            }
        }

        if (shelf.artists.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            val artGridState = rememberLazyGridState()
            BindSovereignScrollPacing(artGridState)
            val artFling = rememberSnapFlingBehavior(
                SnapLayoutInfoProvider(lazyGridState = artGridState, snapPosition = SnapPosition.Start),
            )
            LazyHorizontalGrid(
                rows = GridCells.Adaptive(minSize = 72.dp),
                state = artGridState,
                flingBehavior = artFling,
                modifier = Modifier
                    .height(220.dp)
                    .mouseDragScroll(artGridState, artFling),
            ) {
                itemsIndexed(
                    items = shelf.artists,
                    key = { _, a -> "chart_art_${a.artist.artistId.value}" },
                    contentType = { _, _ -> "brain_chart_artist_item" },
                ) { idx, ranked ->
                    val a = ranked.artist
                    val itemArtist = remember(a, idx) {
                        ItemArtist(
                            browseId = a.artistId.value,
                            rank = (idx + 1).toString(),
                            subscribers = "",
                            thumbnails = a.thumbnailUrl?.let { listOf(Thumbnail(240, it, 240)) } ?: emptyList(),
                            title = a.name,
                            trend = "",
                        )
                    }
                    ItemArtistChart(
                        onClick = {
                            navController.navigateGuarded(navigator, ArtistDestination(channelId = a.artistId.value))
                        },
                        data = itemArtist,
                        widthDp = if (isPortrait) gridWidthDp.takeIf { it > 0.dp } ?: 320.dp else minOf(gridWidthDp.takeIf { it > 0.dp } ?: BrainLandscapeGridItemMaxWidth, BrainLandscapeGridItemMaxWidth),
                    )
                }
            }
        }
        }
    }
}

@Composable
fun PlaylistBrainShelf(
    shelf: HomeShelf.PlaylistShelf,
    navController: NavController,
    viewModel: HomeViewModel,
) {
    val navigator = LocalStreamifyNavigator.current
    val listState = rememberLazyListState()
    BindSovereignScrollPacing(listState)
    val flingBehavior = rememberSnapFlingBehavior(SnapLayoutInfoProvider(lazyListState = listState))

    val playlistShelfTitle = localizedBrainShelfTitle(shelf.id, shelf.title)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = playlistShelfTitle,
                style = typo().headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics { heading() },
            )
            if (shelf.highlightTracks.isNotEmpty()) {
                SectionHeaderButton(
                    text = stringResource(Res.string.play_all),
                    onClick = { viewModel.playBrainTracks(shelf.highlightTracks, startIndex = 0, playlistName = playlistShelfTitle) },
                )
            }
        }

        LazyRow(
            state = listState,
            flingBehavior = flingBehavior,
            modifier = Modifier
                .fillMaxWidth()
                .mouseDragScroll(listState, flingBehavior),
        ) {
            itemsIndexed(
                items = shelf.playlists,
                key = { _, item -> "local_pl_${item.playlist.playlistId.value}" },
                contentType = { _, _ -> "brain_local_playlist_item" },
            ) { _, item ->
                val pl = item.playlist
                val trackCountLabel = pluralStringResource(Res.plurals.liked_songs_count, pl.trackCount, pl.trackCount)
                val asResult = remember(pl, trackCountLabel) {
                    ResultPlaylist(
                        id = pl.playlistId.value,
                        author = trackCountLabel,
                        thumbnails = pl.thumbnailUrl?.let { listOf(Thumbnail(544, it, 544)) } ?: emptyList(),
                        title = pl.title,
                    )
                }
                val shelfHeroKey = HeroKeys.of(origin = "playlist", id = pl.playlistId.value, mount = "home_playlist_${shelf.id}")
                HomeItemContentPlaylist(
                    onClick = {
                        val numericId = pl.playlistId.value.toLongOrNull()
                        if (numericId != null) {
                            navController.navigateGuarded(navigator, LocalPlaylistDestination(id = numericId))
                        } else {
                            navController.navigateGuarded(
                                navigator,
                                PlaylistDestination(
                                    playlistId = pl.playlistId.value,
                                    isYourYouTubePlaylist = false,
                                ),
                                seed = DestinationSeed(
                                    entityId = pl.playlistId.value,
                                    title = pl.title,
                                    subtitle = trackCountLabel,
                                    artworkUrl = pl.thumbnailUrl,
                                    artworkCacheKey = pl.thumbnailUrl,
                                    dominantColorArgb = ArtworkPaletteCache.shared.peek(pl.thumbnailUrl)?.dominantColor?.toArgb(),
                                    heroKey = shelfHeroKey,
                                ),
                            )
                        }
                    },
                    data = asResult,
                    heroKey = shelfHeroKey,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NewReleasesBrainShelf(
    shelf: HomeShelf.NewReleasesShelf,
    showDebugScores: Boolean,
    navController: NavController,
    viewModel: HomeViewModel,
) {
    RankedTrackCarouselBrainShelf(
        shelfId = shelf.id,
        title = shelf.title.ifBlank { stringResource(Res.string.brain_shelf_new_releases) },
        items = shelf.items,
        showDebugScores = showDebugScores,
        navController = navController,
        viewModel = viewModel,
    )
}

@Composable
fun RankedTrackCarouselBrainShelf(
    shelfId: String,
    title: String,
    items: List<RankedTrackItem>,
    showDebugScores: Boolean,
    navController: NavController,
    viewModel: HomeViewModel,
) {
    var sheetTrack by remember { mutableStateOf<Track?>(null) }
    var debugInspectItem by remember { mutableStateOf<RankedTrackItem?>(null) }
    val isPortrait = LocalAppWindowSizeClass.current.isCompact

    if (sheetTrack != null) {
        NowPlayingBottomSheet(
            onDismiss = { sheetTrack = null },
            song = sheetTrack?.toSongEntity(),
            navController = navController,
        )
    }

    debugInspectItem?.let { item ->
        ScoreBreakdownDialog(item = item, onDismiss = { debugInspectItem = null })
    }

    val newReleasesTitle = localizedBrainShelfTitle(shelfId, title)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gridWidthDp = maxWidth
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = newReleasesTitle,
                style = typo().headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            SectionHeaderButton(
                text = stringResource(Res.string.play_all),
                onClick = { viewModel.playBrainTracks(items, startIndex = 0, playlistName = newReleasesTitle) },
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        val trackGridState = rememberLazyGridState()
        BindSovereignScrollPacing(trackGridState)
        TrackGridImpressions(gridState = trackGridState, shelfId = shelfId, items = items, viewModel = viewModel)
        val trackFling = rememberSnapFlingBehavior(
            SnapLayoutInfoProvider(lazyGridState = trackGridState, snapPosition = SnapPosition.Start),
        )
        val itemWidth = if (isPortrait) {
            (gridWidthDp * 0.84f).coerceIn(220.dp, 320.dp)
        } else {
            minOf(gridWidthDp.takeIf { it > 0.dp } ?: BrainLandscapeGridItemMaxWidth, BrainLandscapeGridItemMaxWidth)
        }
        LazyHorizontalGrid(
            rows = GridCells.Adaptive(minSize = 64.dp),
            state = trackGridState,
            flingBehavior = trackFling,
            modifier = Modifier
                .height(216.dp)
                .mouseDragScroll(trackGridState, trackFling),
        ) {
            itemsIndexed(
                items = items,
                key = { _, t -> "${shelfId}_trk_${t.candidate.trackKey.value}" },
                contentType = { _, _ -> "brain_new_release_item" },
            ) { idx, ranked ->
                val content = remember(ranked) { ranked.toDomainContent() }
                Column(
                    modifier = Modifier.width(itemWidth),
                ) {
                    QuickPicksItem(
                        onClick = {
                            viewModel.playBrainTracks(items, startIndex = idx, playlistName = newReleasesTitle)
                        },
                        onLongClick = { sheetTrack = ranked.toDomainTrack() },
                        data = content,
                        widthDp = itemWidth,
                    )
                    if (showDebugScores) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .padding(start = 64.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) { role = Role.Button }
                                .clickable { debugInspectItem = ranked },
                        ) {
                            Text(
                                text = "${ranked.reason.localizedDisplayLabel()} · ${formatBrainScore(ranked.score)}",
                                style = typo().bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
fun ScoreBreakdownDialog(
    item: RankedTrackItem,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(Res.string.brain_close), style = typo().labelSmall)
            }
        },
        title = {
            Text(
                text = item.candidate.title,
                style = typo().titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(Res.string.brain_debug_reason, item.reason.localizedDisplayLabel()),
                    style = typo().bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(
                        Res.string.brain_debug_pool_origins,
                        item.candidate.sourcePool.name,
                        item.originTags.joinToString { it.name },
                    ),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        Res.string.brain_debug_total_score,
                        formatBrainScore(item.score),
                        formatBrainScore(item.breakdown.fatigueMultiplier),
                    ),
                    style = typo().bodyMedium.copy(fontWeight = FontWeight.Bold),
                )
                Spacer(modifier = Modifier.height(4.dp))
                item.breakdown.components.entries
                    .sortedByDescending { abs(it.value) }
                    .forEach { (feature, weightVal) ->
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = feature, style = typo().bodySmall)
                            Text(
                                text = formatBrainScore(weightVal),
                                style = typo().bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
            }
        },
    )
}
