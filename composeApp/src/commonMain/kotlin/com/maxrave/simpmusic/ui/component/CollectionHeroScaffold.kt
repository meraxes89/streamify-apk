package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.ui.platform.LocalDensity
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.kyant.backdrop.highlight.Highlight
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.simpmusic.data.discography.IndexingProgress
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.streamify.navigation.LocalNavAnimatedVisibilityScope
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.extension.artworkScrimBrush
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.navigation.HeroKey
import com.streamify.navigation.sharedHero
import org.jetbrains.compose.resources.painterResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.baseline_downloaded

@Immutable
data class CollectionHeroState(
    val title: String,
    val subtitle: String? = null,
    val metaText: String = "",
    val artworkUrl: String? = null,
    val artworkCacheKey: String? = null,
    val heroKey: HeroKey? = null,
    val mutedPaletteBg: Color,
    val isDark: Boolean,
    val isPortrait: Boolean,
    val screenHeightDp: Int,
    val isFavorite: Boolean = false,
    val showFavorite: Boolean = true,
    val showShuffle: Boolean = true,
    val showDownload: Boolean = true,
    val downloadState: Int = DownloadState.STATE_NOT_DOWNLOADED,
    val isThisPlaying: Boolean = false,
    val indexingProgress: IndexingProgress? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionHeroHeader(
    state: CollectionHeroState,
    onBack: () -> Unit,
    onSubtitleClick: (() -> Unit)? = null,
    onFavoriteToggle: () -> Unit = {},
    onSearchToggle: () -> Unit = {},
    onMoreClick: () -> Unit = {},
    onPlayClick: () -> Unit = {},
    onShuffleClick: () -> Unit = {},
    onDownloadClick: () -> Unit = {},
    onDownloadedClick: () -> Unit = {},
    onDownloadingClick: () -> Unit = {},
    onImageBitmapReady: (ImageBitmap) -> Unit = {},
    trailingPillExtra: @Composable () -> Unit = {},
) {
    Column(
        modifier = Modifier.background(Color.Transparent),
        horizontalAlignment = Alignment.Start,
    ) {
        if (state.isPortrait) {
            val artworkBackdrop = rememberBackdrop(if (state.isDark) Color.Black else Color.White)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height((state.screenHeightDp / 2).dp),
            ) {
                Box(modifier = Modifier.fillMaxSize().then(if (LocalLiquidGlassEnabled.current && LocalNavAnimatedVisibilityScope.current?.transition?.isRunning != true) Modifier.layerBackdrop(artworkBackdrop) else Modifier)) {
                    BoxWithConstraints {
                        val heroContext = LocalPlatformContext.current
                        val heroDensity = LocalDensity.current
                        val widthPx = with(heroDensity) { maxWidth.roundToPx() }
                        val heightPx = with(heroDensity) { maxHeight.roundToPx() }
                        val heroRequest =
                            remember(state.artworkUrl, state.artworkCacheKey, heroContext, widthPx, heightPx) {
                                buildHeroImageRequest(
                                    context = heroContext,
                                    url = state.artworkUrl,
                                    widthPx = widthPx,
                                    heightPx = heightPx,
                                    placeholderCacheKey = state.artworkCacheKey,
                                )
                            }
                        AsyncImage(
                            model = heroRequest,
                            placeholder = rememberHolderPainter(),
                            error = rememberHolderPainter(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            onSuccess = { onImageBitmapReady(it.result.image.toImageBitmap()) },
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .then(
                                        state.heroKey?.let { Modifier.sharedHero(it) } ?: Modifier,
                                    ),
                        )
                    }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height((state.screenHeightDp * 0.35f).dp)
                                .align(Alignment.BottomCenter)
                                .background(artworkScrimBrush(state.mutedPaletteBg)),
                    )
                    Column(
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .padding(bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = state.title,
                            style = typo().titleLarge,
                            color = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        if (!state.subtitle.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            CompositionLocalProvider(
                                LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                            ) {
                                TextButton(
                                    modifier =
                                        Modifier
                                            .wrapContentHeight()
                                            .defaultMinSize(minHeight = 1.dp, minWidth = 1.dp),
                                    contentPadding = PaddingValues(vertical = 1.dp),
                                    enabled = onSubtitleClick != null,
                                    onClick = { onSubtitleClick?.invoke() },
                                ) {
                                    Text(
                                        text = state.subtitle,
                                        style = typo().titleSmall,
                                        color = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                        if (state.metaText.isNotBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = state.metaText,
                                style = typo().bodyMedium,
                                color = if (state.isDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        state.indexingProgress?.let { progress ->
                            Spacer(modifier = Modifier.height(8.dp))
                            IndexingStatusChip(progress = progress, isDark = state.isDark)
                        }
                    }
                }
                Row(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .windowInsetsPadding(WindowInsets.statusBars),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiquidGlassIconButton(
                        backdrop = artworkBackdrop,
                        imageVector = SimpIcons.ArrowBackIosNew,
                        modifier = Modifier.size(48.dp),
                        onClick = onBack,
                    )
                    Spacer(Modifier.weight(1f))
                    Row(
                        modifier =
                            Modifier
                                .height(48.dp)
                                .liquidGlass(artworkBackdrop, RoundedCornerShape(24.dp)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.showFavorite) {
                            Box(
                                modifier = Modifier.size(48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                HeartCheckBox(
                                    size = 28,
                                    checked = state.isFavorite,
                                    onStateChange = { onFavoriteToggle() },
                                )
                            }
                        }
                        IconButton(onClick = onSearchToggle) {
                            Icon(
                                imageVector = SimpIcons.Search,
                                contentDescription = null,
                                tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(onClick = onMoreClick) {
                            Icon(
                                imageVector = SimpIcons.MoreVert,
                                contentDescription = "More",
                                tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        trailingPillExtra()
                    }
                }
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(),
            ) {
                Column(Modifier.padding(horizontal = 32.dp)) {
                    CollectionActionCluster(
                        state = state,
                        centered = true,
                        onPlayClick = onPlayClick,
                        onShuffleClick = onShuffleClick,
                        onDownloadClick = onDownloadClick,
                        onDownloadedClick = onDownloadedClick,
                        onDownloadingClick = onDownloadingClick,
                    )
                }
            }
        } else {
            val headerBackdrop = rememberBackdrop(state.mutedPaletteBg)
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (LocalLiquidGlassEnabled.current && LocalNavAnimatedVisibilityScope.current?.transition?.isRunning != true) Modifier.layerBackdrop(headerBackdrop) else Modifier)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(horizontal = 32.dp, vertical = 16.dp),
                ) {
                    Spacer(modifier = Modifier.height(48.dp))
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        val heroContext = LocalPlatformContext.current
                        val heroDensity = LocalDensity.current
                        val heroSizePx = with(heroDensity) { 280.dp.roundToPx() }
                        AsyncImage(
                            model =
                                remember(state.artworkUrl, heroContext, heroSizePx) {
                                    buildHeroImageRequest(
                                        context = heroContext,
                                        url = state.artworkUrl,
                                        widthPx = heroSizePx,
                                        heightPx = heroSizePx,
                                    )
                                },
                            placeholder = rememberHolderPainter(),
                            error = rememberHolderPainter(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            onSuccess = { onImageBitmapReady(it.result.image.toImageBitmap()) },
                            modifier =
                                Modifier
                                    .size(280.dp)
                                    .border(
                                        width = 1.dp,
                                        color = if (state.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                                        shape = ArtworkShape,
                                    ).clip(ArtworkShape),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.title,
                                style = typo().headlineSmall,
                                color = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!state.subtitle.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = state.subtitle,
                                    style = typo().titleMedium,
                                    color = seed,
                                    modifier =
                                        Modifier.clickable(enabled = onSubtitleClick != null) {
                                            onSubtitleClick?.invoke()
                                        },
                                )
                            }
                            if (state.metaText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = state.metaText,
                                    style = typo().labelMedium,
                                    color = if (state.isDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            state.indexingProgress?.let { progress ->
                                Spacer(modifier = Modifier.height(10.dp))
                                IndexingStatusChip(progress = progress, isDark = state.isDark)
                            }
                            Spacer(modifier = Modifier.height(20.dp))
                            CollectionActionCluster(
                                state = state,
                                centered = false,
                                onPlayClick = onPlayClick,
                                onShuffleClick = onShuffleClick,
                                onDownloadClick = onDownloadClick,
                                onDownloadedClick = onDownloadedClick,
                                onDownloadingClick = onDownloadingClick,
                            )
                        }
                    }
                }
                Box(Modifier.padding(start = 12.dp)) {
                    LiquidGlassIconButton(
                        backdrop = headerBackdrop,
                        imageVector = SimpIcons.ArrowBackIosNew,
                        shape = RoundedCornerShape(24.dp),
                        highlight = Highlight(width = 1.dp),
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .size(48.dp),
                        onClick = onBack,
                    )
                }
                Row(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(end = 32.dp, top = 16.dp)
                            .height(48.dp)
                            .liquidGlass(headerBackdrop, RoundedCornerShape(24.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.showFavorite) {
                        Box(
                            modifier = Modifier.size(48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            HeartCheckBox(
                                size = 28,
                                checked = state.isFavorite,
                                onStateChange = { onFavoriteToggle() },
                            )
                        }
                    }
                    IconButton(onClick = onSearchToggle) {
                        Icon(
                            imageVector = SimpIcons.Search,
                            contentDescription = null,
                            tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = onMoreClick) {
                        Icon(
                            imageVector = SimpIcons.MoreVert,
                            contentDescription = "More",
                            tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    trailingPillExtra()
                }
            }
        }
    }
}

@Composable
private fun IndexingStatusChip(
    progress: IndexingProgress,
    isDark: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDark) Color.White.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Indexing discography: ${progress.done} / ${progress.total} releases",
                style = typo().labelSmall,
                color = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            val fraction =
                if (progress.total > 0) {
                    (progress.done.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.width(160.dp).height(2.dp),
            )
        }
    }
}

@Composable
private fun CollectionActionCluster(
    state: CollectionHeroState,
    centered: Boolean,
    onPlayClick: () -> Unit,
    onShuffleClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadedClick: () -> Unit,
    onDownloadingClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.showShuffle) {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (state.isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable(onClick = onShuffleClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = SimpIcons.Shuffle,
                    contentDescription = "Shuffle",
                    tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Box(
            modifier =
                Modifier
                    .height(48.dp)
                    .widthIn(min = 110.dp)
                    .clip(CircleShape)
                    .background(if (state.isDark) Color.White else MaterialTheme.colorScheme.primary)
                    .clickable(onClick = onPlayClick)
                    .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isThisPlaying) SimpIcons.Pause else SimpIcons.PlayArrow,
                    contentDescription = null,
                    tint = if (state.isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp).then(if (!state.isThisPlaying) Modifier.offset(x = 1.5.dp) else Modifier),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (state.isThisPlaying) "Pause" else "Play",
                    color = if (state.isDark) Color.Black else MaterialTheme.colorScheme.onPrimary,
                    style = typo().labelLarge,
                )
            }
        }
        if (state.showDownload) {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (state.isDark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Crossfade(targetState = state.downloadState) { dlState ->
                    when (dlState) {
                        DownloadState.STATE_DOWNLOADED -> {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(onClick = onDownloadedClick),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(Res.drawable.baseline_downloaded),
                                    tint = Color(0xFF00A0CB),
                                    contentDescription = "",
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        DownloadState.STATE_DOWNLOADING -> {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(onClick = onDownloadingClick),
                                contentAlignment = Alignment.Center,
                            ) {
                                DownloadingIndicator(modifier = Modifier.size(28.dp))
                            }
                        }

                        else -> {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(onClick = onDownloadClick),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = SimpIcons.DownloadForOffline,
                                    tint = if (state.isDark) Color.White else MaterialTheme.colorScheme.onSurface,
                                    contentDescription = "Download",
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}