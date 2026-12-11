package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.BindSovereignScrollPacing
import com.maxrave.simpmusic.expect.ui.HorizontalScrollBar
import com.maxrave.simpmusic.extension.mouseDragScroll
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.ArtworkPaletteCache
import com.maxrave.simpmusic.ui.theme.LocalAppColors
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.streamify.brain.adapter.localizedBrainShelfTitle
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.SpeedDialItem
import com.streamify.brain.api.SpeedDialKind
import com.streamify.navigation.DestinationSeed
import com.streamify.navigation.LocalStreamifyNavigator
import com.streamify.navigation.StreamifyNavigator
import com.streamify.navigation.navigateGuarded
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.album
import simpmusic.composeapp.generated.resources.artist
import simpmusic.composeapp.generated.resources.playlist
import simpmusic.composeapp.generated.resources.song
import simpmusic.composeapp.generated.resources.speed_dial_jump_back_in
import kotlin.math.abs

/** Slot key the SDUI Home bundle uses to mount the native Speed Dial renderer. */
const val HOME_SPEED_DIAL_SLOT_KEY = "home_speed_dial"

// androidx.window breakpoints, mirrored as plain Ints so the layout math stays pure and testable.
const val SPEED_DIAL_COMPACT_MAX_WIDTH_DP = 600
const val SPEED_DIAL_MEDIUM_MAX_WIDTH_DP = 840
const val SPEED_DIAL_COLUMNS = 3
const val SPEED_DIAL_MAX_ROWS_PER_PAGE = 3

private val SpeedDialRowTileWidthMedium = 152.dp
private val SpeedDialRowTileWidthExpanded = 176.dp
private val SpeedDialCompactGap = 6.dp
private val SpeedDialCompactPageGap = 8.dp
private val SpeedDialRowGap = 8.dp
private val SpeedDialOverlayScrimBrush =
    Brush.verticalGradient(
        0.0f to Color.Transparent,
        0.55f to Color.Transparent,
        0.78f to Color.Black.copy(alpha = 0.45f),
        1.0f to Color.Black.copy(alpha = 0.82f),
    )

enum class SpeedDialLayoutTier {
    HIDDEN,
    COMPACT_1X3,
    COMPACT_2X3,
    COMPACT_3X3_PAGER,
    MEDIUM_ROW,
    EXPANDED_ROW,
}

/**
 * Resolved Speed Dial geometry. Compact snaps to complete 3-column rows (no empty grid holes),
 * pages at three rows and trims the trailing incomplete row; medium/expanded are a single row.
 */
data class SpeedDialLayout(
    val tier: SpeedDialLayoutTier,
    val columns: Int,
    val rowsPerPage: Int,
    val pageCount: Int,
    val visibleCount: Int,
)

fun resolveSpeedDialLayout(
    widthDp: Int,
    itemCount: Int,
): SpeedDialLayout {
    val completeRows = itemCount / SPEED_DIAL_COLUMNS
    if (itemCount < SPEED_DIAL_COLUMNS || completeRows == 0) {
        return SpeedDialLayout(SpeedDialLayoutTier.HIDDEN, SPEED_DIAL_COLUMNS, 0, 0, 0)
    }
    return when {
        widthDp < SPEED_DIAL_COMPACT_MAX_WIDTH_DP -> {
            val rowsOnFirstPage = minOf(SPEED_DIAL_MAX_ROWS_PER_PAGE, completeRows)
            val pageCount = (completeRows + SPEED_DIAL_MAX_ROWS_PER_PAGE - 1) / SPEED_DIAL_MAX_ROWS_PER_PAGE
            val tier =
                when (rowsOnFirstPage) {
                    1 -> SpeedDialLayoutTier.COMPACT_1X3
                    2 -> SpeedDialLayoutTier.COMPACT_2X3
                    else -> SpeedDialLayoutTier.COMPACT_3X3_PAGER
                }
            SpeedDialLayout(tier, SPEED_DIAL_COLUMNS, rowsOnFirstPage, pageCount, completeRows * SPEED_DIAL_COLUMNS)
        }
        widthDp < SPEED_DIAL_MEDIUM_MAX_WIDTH_DP -> {
            SpeedDialLayout(SpeedDialLayoutTier.MEDIUM_ROW, itemCount, 1, 1, itemCount)
        }
        else -> {
            SpeedDialLayout(SpeedDialLayoutTier.EXPANDED_ROW, itemCount, 1, 1, itemCount)
        }
    }
}

/**
 * Mixed-kind shortcut shelf: square artwork tiles in a dense 3-column pager on phones and a
 * single snapping row on tablets/desktop. Artwork is decoded at the exact tile pixel size.
 */
@Composable
fun SpeedDialBrainShelf(
    shelf: HomeShelf.SpeedDialShelf,
    hasStagedRefresh: Boolean,
    navController: NavController,
    viewModel: HomeViewModel,
    modifier: Modifier = Modifier,
) {
    val windowClass = LocalAppWindowSizeClass.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val widthDp = maxWidth.value.toInt()
        val layout =
            remember(widthDp, shelf.items.size) {
                resolveSpeedDialLayout(widthDp, shelf.items.size)
            }
        if (layout.tier == SpeedDialLayoutTier.HIDDEN) return@BoxWithConstraints

        val navigator = LocalStreamifyNavigator.current
        val onOpen: (SpeedDialItem) -> Unit =
            remember(navController, viewModel, navigator) {
                { item -> openSpeedDialItem(item, navController, viewModel, navigator) }
            }
        val onVisible: (List<String>) -> Unit =
            remember(shelf.id, viewModel) {
                { keys -> if (keys.isNotEmpty()) viewModel.onViewportLockedSlots(shelf.id, keys) }
            }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = localizedBrainShelfTitle(shelf.id, shelf.title),
                        style = typo().headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(Res.string.speed_dial_jump_back_in),
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hasStagedRefresh) {
                    StagedRefreshBadge(onApply = { viewModel.onApplyStagedRefresh() })
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val visibleItems = remember(shelf.items, layout) { shelf.items.take(layout.visibleCount) }
            if (layout.tier == SpeedDialLayoutTier.MEDIUM_ROW || layout.tier == SpeedDialLayoutTier.EXPANDED_ROW) {
                val tileWidth =
                    when (windowClass) {
                        AppWindowSizeClass.Expanded -> SpeedDialRowTileWidthExpanded
                        else -> SpeedDialRowTileWidthMedium
                    }
                SpeedDialRow(
                    items = visibleItems,
                    tileWidth = tileWidth,
                    onOpen = onOpen,
                    onVisible = onVisible,
                )
            } else {
                SpeedDialCompactGrid(
                    items = visibleItems,
                    layout = layout,
                    onOpen = onOpen,
                    onVisible = onVisible,
                )
            }
        }
    }
}

@Composable
private fun SpeedDialCompactGrid(
    items: List<SpeedDialItem>,
    layout: SpeedDialLayout,
    onOpen: (SpeedDialItem) -> Unit,
    onVisible: (List<String>) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { layout.pageCount })
    LaunchedEffect(pagerState, items, layout) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                val start = page * layout.rowsPerPage * SPEED_DIAL_COLUMNS
                if (start in items.indices) {
                    onVisible(items.drop(start).take(layout.rowsPerPage * SPEED_DIAL_COLUMNS).map { it.slotKey })
                }
            }
    }

    Column {
        BoxWithConstraints {
            val gap = SpeedDialCompactGap
            val tileSize = ((maxWidth - gap * (SPEED_DIAL_COLUMNS - 1)) / SPEED_DIAL_COLUMNS).coerceAtLeast(1.dp)
            val pageHeight = tileSize * layout.rowsPerPage + gap * (layout.rowsPerPage - 1).coerceAtLeast(0)
            HorizontalPager(
                state = pagerState,
                pageSpacing = SpeedDialCompactPageGap,
                modifier = Modifier.fillMaxWidth().height(pageHeight),
            ) { page ->
                val pageItems =
                    items
                        .drop(page * layout.rowsPerPage * SPEED_DIAL_COLUMNS)
                        .take(layout.rowsPerPage * SPEED_DIAL_COLUMNS)
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    pageItems.chunked(SPEED_DIAL_COLUMNS).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            row.forEach { item ->
                                SpeedDialOverlayTile(
                                    item = item,
                                    tileSize = tileSize,
                                    onOpen = onOpen,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (layout.pageCount > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 8.dp),
            ) {
                repeat(layout.pageCount) { index ->
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index == pagerState.currentPage) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                    },
                                ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedDialRow(
    items: List<SpeedDialItem>,
    tileWidth: Dp,
    onOpen: (SpeedDialItem) -> Unit,
    onVisible: (List<String>) -> Unit,
) {
    val listState = rememberLazyListState()
    BindSovereignScrollPacing(listState)
    val flingBehavior = rememberSnapFlingBehavior(SnapLayoutInfoProvider(lazyListState = listState))
    LaunchedEffect(listState, items) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { info -> items.getOrNull(info.index)?.slotKey }
        }.distinctUntilChanged()
            .collect { keys -> if (keys.isNotEmpty()) onVisible(keys) }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        LazyRow(
            state = listState,
            flingBehavior = flingBehavior,
            horizontalArrangement = Arrangement.spacedBy(SpeedDialRowGap),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .mouseDragScroll(listState, flingBehavior),
        ) {
            itemsIndexed(items = items, key = { _, item -> item.slotKey }, contentType = { _, _ -> "speed_dial_item" }) { _, item ->
                SpeedDialBelowTile(item = item, tileWidth = tileWidth, onOpen = onOpen)
            }
        }
        if (getPlatform() == Platform.Desktop) {
            HorizontalScrollBar(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                scrollState = listState,
                flingBehavior = flingBehavior,
            )
        }
    }
}

@Composable
private fun SpeedDialOverlayTile(
    item: SpeedDialItem,
    tileSize: Dp,
    onOpen: (SpeedDialItem) -> Unit,
) {
    val shape = if (item.kind == SpeedDialKind.ARTIST) CircleShape else RoundedCornerShape(12.dp)
    val tilePx = with(LocalDensity.current) { tileSize.roundToPx() }
    Box(
        modifier =
            Modifier
                .size(tileSize)
                .clip(shape)
                .speedDialPress(onOpen = { onOpen(item) })
                .semantics { contentDescription = item.title },
    ) {
        SpeedDialArtwork(item = item, sizePx = tilePx, modifier = Modifier.fillMaxSize())
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(SpeedDialOverlayScrimBrush),
        )
        Text(
            text = item.title,
            style = typo().bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
        )
    }
}

@Composable
private fun SpeedDialBelowTile(
    item: SpeedDialItem,
    tileWidth: Dp,
    onOpen: (SpeedDialItem) -> Unit,
) {
    val shape = if (item.kind == SpeedDialKind.ARTIST) CircleShape else RoundedCornerShape(12.dp)
    val tilePx = with(LocalDensity.current) { tileWidth.roundToPx() }
    Column(modifier = Modifier.width(tileWidth)) {
        Box(
            modifier =
                Modifier
                    .size(tileWidth)
                    .clip(shape)
                    .speedDialPress(onOpen = { onOpen(item) })
                    .semantics { contentDescription = item.title },
        ) {
            SpeedDialArtwork(item = item, sizePx = tilePx, modifier = Modifier.fillMaxSize())
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.title,
            style = typo().titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = item.subtitle ?: speedDialKindLabel(item.kind),
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun speedDialKindLabel(kind: SpeedDialKind): String =
    stringResource(
        when (kind) {
            SpeedDialKind.ALBUM -> Res.string.album
            SpeedDialKind.PLAYLIST -> Res.string.playlist
            SpeedDialKind.ARTIST -> Res.string.artist
            SpeedDialKind.TRACK -> Res.string.song
        },
    )

@Composable
private fun SpeedDialArtwork(
    item: SpeedDialItem,
    sizePx: Int,
    modifier: Modifier = Modifier,
) {
    val url = item.thumbnailUrl?.takeIf { it.isNotBlank() }
    var imageFailed by remember(url) { mutableStateOf(false) }
    if (url != null && !imageFailed && sizePx > 0) {
        val context = LocalPlatformContext.current
        val isArtist = item.kind == SpeedDialKind.ARTIST
        val request =
            remember(url, sizePx, isArtist, context) {
                ImageRequest
                    .Builder(context)
                    .data(url)
                    .size(sizePx, sizePx)
                    .apply {
                        // Match ArtistCircleBrainCard: use INEXACT precision on artist avatars/photos
                        // so Coil caps large decodes without upscaling or over-cropping.
                        if (isArtist) {
                            precision(Precision.INEXACT)
                        }
                    }
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCacheKey(url)
                    .memoryCacheKey(url)
                    .crossfade(150)
                    .build()
            }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { imageFailed = true },
            modifier = modifier,
        )
    } else {
        SpeedDialMonogram(item = item, modifier = modifier)
    }
}

@Composable
private fun SpeedDialMonogram(
    item: SpeedDialItem,
    modifier: Modifier = Modifier,
) {
    val palette = LocalAppColors.current.brainAccentPalette
    val base =
        remember(item.id, palette) {
            palette[abs(item.id.hashCode()) % palette.size]
        }
    val initials =
        remember(item.title) {
            item.title
                .trim()
                .split(" ")
                .filter { it.isNotEmpty() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifEmpty { "♪" }
        }
    Box(
        modifier =
            modifier.background(
                Brush.linearGradient(
                    listOf(base.copy(alpha = 0.85f), base.copy(alpha = 0.45f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            style = typo().headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )
    }
}

@Composable
private fun Modifier.speedDialPress(onOpen: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduceMotion = LocalReduceMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduceMotion) 0.96f else 1f,
        label = "speedDialPress",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }.clickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onOpen,
        )
}

private fun openSpeedDialItem(
    item: SpeedDialItem,
    navController: NavController,
    viewModel: HomeViewModel,
    navigator: StreamifyNavigator?,
) {
    when (item.kind) {
        SpeedDialKind.ALBUM -> {
            navController.navigateGuarded(
                navigator,
                AlbumDestination(browseId = item.id),
                seed =
                    DestinationSeed(
                        entityId = item.id,
                        title = item.title,
                        subtitle = item.subtitle,
                        artworkUrl = item.thumbnailUrl,
                        artworkCacheKey = item.thumbnailUrl,
                        dominantColorArgb =
                            ArtworkPaletteCache.shared
                                .peek(item.thumbnailUrl)
                                ?.dominantColor
                                ?.toArgb(),
                    ),
            )
        }

        SpeedDialKind.PLAYLIST -> {
            val numericId = item.id.toLongOrNull()
            if (numericId != null) {
                navController.navigateGuarded(navigator, LocalPlaylistDestination(id = numericId))
            } else {
                navController.navigateGuarded(
                    navigator,
                    PlaylistDestination(playlistId = item.id, isYourYouTubePlaylist = false),
                    seed =
                        DestinationSeed(
                            entityId = item.id,
                            title = item.title,
                            subtitle = item.subtitle,
                            artworkUrl = item.thumbnailUrl,
                            artworkCacheKey = item.thumbnailUrl,
                            dominantColorArgb =
                                ArtworkPaletteCache.shared
                                    .peek(item.thumbnailUrl)
                                    ?.dominantColor
                                    ?.toArgb(),
                        ),
                )
            }
        }

        SpeedDialKind.ARTIST -> {
            navController.navigateGuarded(navigator, ArtistDestination(channelId = item.id))
        }

        SpeedDialKind.TRACK -> {
            item.seedTrack?.let { track ->
                viewModel.playBrainTracks(
                    items = listOf(track),
                    startIndex = 0,
                    playlistName = item.title,
                    startRadioFromSingle = true,
                )
            }
        }
    }
}