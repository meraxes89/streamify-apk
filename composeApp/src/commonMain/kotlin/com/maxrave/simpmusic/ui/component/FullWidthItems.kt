package com.maxrave.simpmusic.ui.component

import com.maxrave.simpmusic.utils.normalizeArtworkUrl
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PlaylistEntity
import com.maxrave.domain.data.entities.PodcastsEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.type.ArtistType
import com.maxrave.domain.data.type.PlaylistType
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.connectArtists
import com.maxrave.domain.utils.isLive
import com.maxrave.domain.utils.toListName
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.DragHandle
import com.maxrave.simpmusic.ui.component.menu.captureHeldOrigin
import com.maxrave.simpmusic.ui.component.menu.leftOutOfHeldPicture
import com.maxrave.simpmusic.ui.component.menu.menuAnchor
import com.maxrave.simpmusic.ui.component.menu.rememberMenuHoldCapture
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.icon.PushPin
import com.maxrave.simpmusic.ui.icon.QueueMusic
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.SkipNext
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.LocalIsDarkTheme
import com.maxrave.simpmusic.ui.theme.seed
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.add_song_to_playlist
import simpmusic.composeapp.generated.resources.add_to_queue
import simpmusic.composeapp.generated.resources.album
import simpmusic.composeapp.generated.resources.artists
import simpmusic.composeapp.generated.resources.downloaded
import simpmusic.composeapp.generated.resources.more
import simpmusic.composeapp.generated.resources.more_for_item
import simpmusic.composeapp.generated.resources.pinned
import simpmusic.composeapp.generated.resources.play_next
import simpmusic.composeapp.generated.resources.playing
import simpmusic.composeapp.generated.resources.playlist
import simpmusic.composeapp.generated.resources.podcasts
import simpmusic.composeapp.generated.resources.radio
import simpmusic.composeapp.generated.resources.you
import kotlin.math.roundToInt

/**
 * This is the song item in the playlist or other places.
 *
 * Multi-selection is opt-in per screen: pass [onLongClick] to let a long press start it, then
 * drive [selectionMode] and [isSelected] from the screen's
 * [com.maxrave.simpmusic.ui.component.selection.SongSelectionState].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongFullWidthItems(
    track: Track? = null,
    index: Int? = null,
    songEntity: SongEntity? = null,
    isPlaying: Boolean,
    shouldShowDragHandle: Boolean = false,
    onMoreClickListener: ((videoId: String) -> Unit)? = null,
    onClickListener: ((videoId: String) -> Unit)? = null,
    onAddToQueue: ((videoId: String) -> Unit)? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongClick: ((videoId: String) -> Unit)? = null,
    onSelectToggle: ((videoId: String) -> Unit)? = null,
    modifier: Modifier,
    rightView: @Composable (() -> Unit)? = null,
    forceDark: Boolean = LocalIsDarkTheme.current,
    downloadedIds: Set<String>? = null,
    extraCustomActions: List<CustomAccessibilityAction> = emptyList(),
    addedBy: com.maxrave.simpmusic.viewModel.AddedByUi? = null,
    onAddedByClick: (() -> Unit)? = null,
) {
    val contentColor = if (forceDark) Color.White else MaterialTheme.colorScheme.onSurface
    val subtitleColor = if (forceDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant
    val maxOffset = 360f
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val videoId = songEntity?.videoId ?: track?.videoId ?: ""
    val storedSong: SongEntity? =
        if (songEntity == null && downloadedIds == null && videoId.isNotEmpty()) {
            val songRepository: SongRepository = koinInject<SongRepository>()
            val songFlow =
                remember(videoId, songRepository) {
                    songRepository.getSongAsFlow(videoId)
                }
            songFlow.collectAsStateWithLifecycle(initialValue = null).value
        } else {
            null
        }
    val downloadState =
        when {
            downloadedIds != null ->
                if (videoId in downloadedIds) DownloadState.STATE_DOWNLOADED else DownloadState.STATE_NOT_DOWNLOADED
            songEntity != null -> songEntity.downloadState
            else -> storedSong?.downloadState ?: DownloadState.STATE_NOT_DOWNLOADED
        }
    // The list's own model says what its source said; the stored row adds what playback learned
    // since, which is the only way a queue row is marked — the queue response shows no LIVE chip.
    val isLive = track?.isLive == true || songEntity?.isLive == true || storedSong?.isLive == true
    val offsetX = remember { Animatable(initialValue = 0f) }
    val shouldShowAddToQueue by remember { derivedStateOf { offsetX.value >= maxOffset / 2 } }

    Box(
        modifier =
        modifier,
    ) {
        Crossfade(
            targetState = shouldShowAddToQueue,
            modifier = Modifier.matchParentSize(),
        ) { showAddToQueue ->
            if (showAddToQueue) {
                // Where Add to queue is blocked the swipe plays the song next instead
                // (SharedViewModel.addListToQueue), so the icon shows what will happen.
                val playsNext = rememberAddToQueueBlock() != null
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .aspectRatio(1f)
                            .padding(start = 15.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        tint = contentColor,
                        imageVector = if (playsNext) SimpIcons.SkipNext else SimpIcons.QueueMusic,
                        contentDescription =
                            stringResource(if (playsNext) Res.string.play_next else Res.string.add_to_queue),
                    )
                }
            }
        }
        val itemVideoId = track?.videoId ?: songEntity?.videoId ?: ""
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressScale by animateFloatAsState(
            targetValue = if (isPressed) 0.98f else 1f,
            animationSpec = spring(dampingRatio = 0.75f, stiffness = 600f),
            label = "songRowPressScale",
        )
        val rememberedOnClick =
            remember(itemVideoId, selectionMode, onSelectToggle, onClickListener) {
                {
                    if (selectionMode) {
                        onSelectToggle?.invoke(itemVideoId)
                    } else {
                        onClickListener?.invoke(itemVideoId)
                    }
                    Unit
                }
            }
        val holdCapture = rememberMenuHoldCapture(cornerRadiusDp = 12f)
        val rememberedOnLongClick: (() -> Unit)? =
            remember(itemVideoId, onLongClick, onMoreClickListener, selectionMode, holdCapture) {
                when {
                    onLongClick != null -> {
                        {
                            if (!selectionMode) holdCapture.capture()
                            onLongClick(itemVideoId)
                        }
                    }
                    !selectionMode && onMoreClickListener != null && itemVideoId.isNotBlank() -> {
                        {
                            holdCapture.capture()
                            onMoreClickListener(itemVideoId)
                        }
                    }
                    else -> null
                }
            }
        val songTitle = track?.title ?: songEntity?.title ?: ""
        val queueBlock = if (!isPlaying && onAddToQueue != null && !selectionMode) rememberAddToQueueBlock() else null
        val addToQueueLabel =
            if (!isPlaying && onAddToQueue != null && !selectionMode) {
                stringResource(
                    if (queueBlock != null) {
                        Res.string.play_next
                    } else {
                        Res.string.add_to_queue
                    },
                )
            } else {
                null
            }
        val playingLabel = stringResource(Res.string.playing)
        val downloadedLabel = stringResource(Res.string.downloaded)
        val rowStateDescription: String? =
            remember(isPlaying, downloadState, playingLabel, downloadedLabel) {
                buildSongRowStateDescription(
                    isPlaying = isPlaying,
                    isDownloaded = downloadState == DownloadState.STATE_DOWNLOADED,
                    playingLabel = playingLabel,
                    downloadedLabel = downloadedLabel,
                )
            }
        Box(
            modifier =
                modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .captureHeldOrigin(holdCapture)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    }
                    .background(
                        if (isSelected) seed.copy(alpha = 0.18f) else Color.Transparent,
                    ).semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (selectionMode) {
                            selected = isSelected
                        }
                        if (rowStateDescription != null) {
                            stateDescription = rowStateDescription
                        }
                        val actions =
                            buildList {
                                if (addToQueueLabel != null && onAddToQueue != null) {
                                    add(
                                        CustomAccessibilityAction(label = addToQueueLabel) {
                                            onAddToQueue(itemVideoId)
                                            true
                                        },
                                    )
                                }
                                addAll(extraCustomActions)
                            }
                        if (actions.isNotEmpty()) {
                            customActions = actions
                        }
                    }.combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = rememberedOnClick,
                        onLongClick = rememberedOnLongClick,
                    ).animateContentSize()
                    // Keyed on selectionMode so the swipe detector is torn down when selection
                    // starts — keyed on Unit it would keep running with the stale flag captured.
                    .pointerInput(selectionMode) {
                        if (!isPlaying && onAddToQueue != null && !selectionMode) {
                            detectHorizontalDragGestures(
                                onHorizontalDrag = { change, dragAmount ->
                                    if (offsetX.value + dragAmount > 0) {
                                        change.consume()
                                        coroutineScope.launch {
                                            offsetX.snapTo(
                                                (offsetX.value + dragAmount).coerceAtMost(maxOffset),
                                            )
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (offsetX.value == maxOffset) {
                                        onAddToQueue(
                                            track?.videoId ?: songEntity?.videoId ?: "",
                                        )
                                    }
                                    coroutineScope.launch {
                                        offsetX.animateTo(0f)
                                    }
                                },
                            )
                        }
                    },
        ) {
            Row(
                Modifier
                    .padding(vertical = 6.dp, horizontal = 15.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.width(8.dp))
                AnimatedVisibility(
                    visible = selectionMode,
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkHorizontally(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier =
                                Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) seed else Color.Transparent)
                                    .border(
                                        width = 1.5.dp,
                                        color = if (isSelected) seed else contentColor.copy(alpha = 0.6f),
                                        shape = CircleShape,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = SimpIcons.Check,
                                    contentDescription = null,
                                    tint = Color.Black,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                }
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (index == null) {
                        val thumb = normalizeArtworkUrl(track?.thumbnails?.lastOrNull()?.url ?: songEntity?.thumbnails)
                        val context = LocalPlatformContext.current
                        val thumbPx = with(density) { 48.dp.roundToPx().coerceAtLeast(1) }
                        val imageRequest =
                            remember(thumb, thumbPx, context) {
                                ImageRequest
                                    .Builder(context)
                                    .data(thumb)
                                    .size(thumbPx, thumbPx)
                                    .precision(Precision.INEXACT)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .diskCacheKey(thumb)
                                    .crossfade(150)
                                    .build()
                            }
                        AsyncImage(
                            model = imageRequest,
                            placeholder = rememberHolderPainter(),
                            error = rememberHolderPainter(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .border(
                                        width = 1.dp,
                                        color = if (LocalIsDarkTheme.current) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                                        shape = ArtworkShape,
                                    )
                                    .clip(ArtworkShape),
                        )
                        androidx.compose.animation.AnimatedVisibility(
                            visible = isPlaying,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .clip(ArtworkShape)
                                        .background(Color.Black.copy(alpha = 0.55f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                AudioPlayingIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    } else {
                        Crossfade(isPlaying) { playing ->
                            if (playing) {
                                AudioPlayingIndicator(
                                    modifier = Modifier.size(22.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Text(
                                    text = (index + 1).toString(),
                                    color = contentColor,
                                    style = typo().titleMedium,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(start = 12.dp, end = 10.dp)
                        .align(Alignment.CenterVertically),
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    Text(
                        text = track?.title ?: songEntity?.title ?: "",
                        style = typo().titleSmall,
                        maxLines = 1,
                        color = if (isPlaying) MaterialTheme.colorScheme.primary else contentColor,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .wrapContentHeight(align = Alignment.CenterVertically)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    animationMode = MarqueeAnimationMode.Immediately,
                                ),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AnimatedVisibility(
                            visible =
                                if (songEntity != null || track != null) {
                                    downloadState == DownloadState.STATE_DOWNLOADED
                                } else {
                                    false
                                },
                        ) {
                            Row {
                                Icon(
                                    imageVector = SimpIcons.DownloadForOffline,
                                    tint = contentColor,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp).padding(2.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                        }
                        AnimatedVisibility(
                            visible =
                                songEntity?.isExplicit
                                    ?: (track?.isExplicit ?: false),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ExplicitBadge(
                                    modifier = Modifier.size(20.dp).padding(1.dp),
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                            }
                        }
                        // Ahead of the artist, as on Home's cards.
                        if (isLive) LiveBadge(modifier = Modifier.padding(end = 6.dp))
                        val artistText =
                            remember(track?.artists, songEntity?.artistName) {
                                (
                                    track?.artists?.toListName()?.connectArtists()
                                        ?: songEntity?.artistName?.connectArtists()
                                ) ?: ""
                            }
                        Text(
                            text = artistText,
                            style = typo().bodySmall,
                            maxLines = 1,
                            color = subtitleColor,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .wrapContentHeight(align = Alignment.CenterVertically)
                                    .basicMarquee(
                                        iterations = Int.MAX_VALUE,
                                        animationMode = MarqueeAnimationMode.Immediately,
                                    ).semantics { },
                        )
                    }
                    if (addedBy != null) {
                        AddedByTrackByline(
                            addedBy = addedBy,
                            onClick = onAddedByClick,
                        )
                    }
                }
                if (rightView != null) {
                    rightView()
                }
                // Hidden while selecting: the per-item menu moves up to the selection app bar,
                // so one tap cannot mean both "act on this song" and "pick this song".
                if (onMoreClickListener != null && !selectionMode) {
                    RippleIconButton(
                        imageVector = SimpIcons.MoreVert,
                        modifier = Modifier.leftOutOfHeldPicture().menuAnchor(),
                        fillMaxSize = false,
                        tint = contentColor,
                        contentDescription =
                            stringResource(
                                Res.string.more_for_item,
                                songTitle,
                            ),
                    ) {
                        if (itemVideoId.isNotBlank()) onMoreClickListener.invoke(itemVideoId)
                    }
                }
                AnimatedVisibility(
                    shouldShowDragHandle,
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkHorizontally(),
                ) {
                    Icon(
                        SimpIcons.DragHandle,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun SuggestItems(
    track: Track,
    isPlaying: Boolean,
    onClickListener: (() -> Unit)? = null,
    onAddClickListener: (() -> Unit)? = null,
    forceDark: Boolean = LocalIsDarkTheme.current,
) {
    val contentColor = if (forceDark) Color.White else MaterialTheme.colorScheme.onSurface
    val subtitleColor = if (forceDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier =
            Modifier
                .semantics(mergeDescendants = true) { role = Role.Button }
                .clickable(role = Role.Button) {
                    if (onClickListener != null) {
                        onClickListener()
                    }
                }.animateContentSize(),
    ) {
        Row(
            Modifier
                .padding(vertical = 6.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                val thumb = normalizeArtworkUrl(track.thumbnails?.lastOrNull()?.url)
                val context = LocalPlatformContext.current
                val thumbPx = with(LocalDensity.current) { 40.dp.roundToPx().coerceAtLeast(1) }
                val imageRequest =
                    remember(thumb, thumbPx, context) {
                        ImageRequest
                            .Builder(context)
                            .data(thumb)
                            .size(thumbPx, thumbPx)
                            .precision(Precision.INEXACT)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .diskCacheKey(thumb)
                            .crossfade(150)
                            .build()
                    }
                AsyncImage(
                    model = imageRequest,
                    placeholder = rememberHolderPainter(),
                    error = rememberHolderPainter(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .clip(ArtworkShape),
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = isPlaying,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(ArtworkShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AudioPlayingIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 10.dp)
                    .align(Alignment.CenterVertically),
            ) {
                Text(
                    text = track.title,
                    style = typo().titleSmall,
                    maxLines = 1,
                    color = if (isPlaying) MaterialTheme.colorScheme.primary else contentColor,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).semantics { },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.isLive) LiveBadge(modifier = Modifier.padding(end = 6.dp))
                    Text(
                        text =
                            (
                                track.artists?.toListName()?.connectArtists()
                            ) ?: "",
                        style = typo().bodySmall,
                        maxLines = 1,
                        color = subtitleColor,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .wrapContentHeight(align = Alignment.CenterVertically)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    animationMode = MarqueeAnimationMode.Immediately,
                                ),
                    )
                }
            }
            RippleIconButton(
                imageVector = SimpIcons.Add,
                fillMaxSize = false,
                contentDescription =
                    stringResource(
                        Res.string.add_song_to_playlist,
                        track.title,
                    ),
                onClick =
                    onAddClickListener ?: {
                    },
            )
        }
    }
}

@Composable
fun PlaylistFullWidthItems(
    data: PlaylistType,
    onClickListener: (() -> Unit)? = null,
    rightView: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    forceDark: Boolean = LocalIsDarkTheme.current,
) {
    val contentColor = if (forceDark) Color.White else MaterialTheme.colorScheme.onSurface
    val subtitleColor = if (forceDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant
    val pinnedLabel = stringResource(Res.string.pinned)
    Box(
        modifier =
            modifier
                .semantics(mergeDescendants = true) { role = Role.Button }
                .clickable(role = Role.Button) {
                    onClickListener?.invoke()
                }.animateContentSize(),
    ) {
        var title = ""
        var thumb = ""
        var firstSubtitle = ""
        var secondSubtitle = ""
        var thirdRowSubtitle: String? = null

        var shouldPin = false

        firstSubtitle =
            when (data.playlistType()) {
                PlaylistType.Type.YOUTUBE_PLAYLIST -> stringResource(Res.string.playlist)
                PlaylistType.Type.RADIO -> stringResource(Res.string.radio)
                PlaylistType.Type.LOCAL -> stringResource(Res.string.playlist)
                PlaylistType.Type.ALBUM -> stringResource(Res.string.album)
                PlaylistType.Type.PODCAST -> stringResource(Res.string.podcasts)
            }
        when (data) {
            is AlbumEntity -> {
                title = data.title
                thumb = data.thumbnails ?: ""
                secondSubtitle = data.artistName?.connectArtists() ?: ""
                thirdRowSubtitle = data.year
            }

            is PlaylistEntity -> {
                title = data.title
                thumb = data.thumbnails
                secondSubtitle = data.author ?: ""
                if (data.description == "PIN") { // LIKED MUSIC
                    shouldPin = true
                }
            }

            is LocalPlaylistEntity -> {
                title = data.title
                thumb = data.thumbnail ?: ""
                secondSubtitle = stringResource(Res.string.you)
            }

            is PlaylistsResult -> {
                title = data.title
                thumb = data.thumbnails.lastOrNull()?.url ?: ""
                secondSubtitle = data.author
            }

            is AlbumsResult -> {
                title = data.title
                thumb = data.thumbnails.lastOrNull()?.url ?: ""
                secondSubtitle = data.artists.toListName().connectArtists()
                thirdRowSubtitle = data.year
            }

            is PodcastsEntity -> {
                title = data.title
                thumb = data.thumbnail ?: ""
                secondSubtitle = data.authorName
                thirdRowSubtitle = data.description
            }
        }
        Row(
            Modifier
                .padding(vertical = 10.dp, horizontal = 15.dp)
                .fillMaxWidth()
                .then(
                    if (shouldPin) {
                        Modifier.semantics { stateDescription = pinnedLabel }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(modifier = Modifier.width(8.dp))
            val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx().coerceAtLeast(1) }
            Box(modifier = Modifier.size(48.dp)) {
                if (data is LocalPlaylistEntity) {
                    val artSpec = LocalPlaylistArtMap.current[data.id]
                    PlaylistArtwork(
                        playlist = data,
                        resolvedThumbnails = artSpec?.resolvedThumbnails,
                        targetSizePx = thumbPx,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val context = LocalPlatformContext.current
                    val imageRequest =
                        remember(thumb, thumbPx, context) {
                            ImageRequest
                                .Builder(context)
                                .data(thumb)
                                .size(thumbPx, thumbPx)
                                .precision(Precision.INEXACT)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .diskCacheKey(thumb)
                                .crossfade(150)
                                .build()
                        }
                    AsyncImage(
                        model = imageRequest,
                        placeholder = rememberHolderPainter(),
                        error = rememberHolderPainter(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(ArtworkShape),
                    )
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 10.dp)
                    .align(Alignment.CenterVertically),
            ) {
                Text(
                    text = title,
                    style = typo().titleSmall,
                    maxLines = 1,
                    color = contentColor,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).semantics { },
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (shouldPin) {
                        Image(
                            imageVector = SimpIcons.PushPin,
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(if (forceDark) Color.Cyan else MaterialTheme.colorScheme.primary),
                            modifier =
                                Modifier
                                    .rotate(30f)
                                    .size(16.dp),
                        )
                    }
                    Text(
                        text = "$firstSubtitle ${if (secondSubtitle.isNotEmpty()) " • $secondSubtitle" else ""}",
                        style = typo().bodySmall,
                        maxLines = 1,
                        color = subtitleColor,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .wrapContentHeight(align = Alignment.CenterVertically)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    animationMode = MarqueeAnimationMode.Immediately,
                                ),
                    )
                }

                if (thirdRowSubtitle != null) {
                    Text(
                        text = thirdRowSubtitle,
                        style = typo().bodySmall,
                        maxLines = 1,
                        color = subtitleColor,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .wrapContentHeight(align = Alignment.CenterVertically)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    animationMode = MarqueeAnimationMode.Immediately,
                                ),
                    )
                }
            }
            if (rightView != null) {
                rightView()
            }
        }
    }
}

@Composable
fun ArtistFullWidthItems(
    data: ArtistType,
    onClickListener: (() -> Unit)? = null,
    rightView: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    forceDark: Boolean = LocalIsDarkTheme.current,
) {
    val contentColor = if (forceDark) Color.White else MaterialTheme.colorScheme.onSurface
    val subtitleColor = if (forceDark) Color(0xC4FFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant
    val (name: String, thumbnails: String?) =
        when (data) {
            is ArtistEntity -> Pair(data.name, data.thumbnails)
            is ArtistsResult -> Pair(data.artist, data.thumbnails.lastOrNull()?.url)
            else -> Pair("", null)
        }
    Box(
        modifier
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clickable(role = Role.Button) {
                onClickListener?.invoke()
            },
    ) {
        Row(
            Modifier
                .padding(vertical = 10.dp, horizontal = 15.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(modifier = Modifier.width(8.dp))
            val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx().coerceAtLeast(1) }
            val context = LocalPlatformContext.current
            val imageRequest =
                remember(thumbnails, thumbPx, context) {
                    ImageRequest
                        .Builder(context)
                        .data(thumbnails)
                        .size(thumbPx, thumbPx)
                        .precision(Precision.INEXACT)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .diskCacheKey(thumbnails)
                        .crossfade(150)
                        .build()
                }
            Box(modifier = Modifier.size(48.dp)) {
                AsyncImage(
                    model = imageRequest,
                    placeholder = rememberHolderPainter(),
                    error = rememberHolderPainter(),
                    contentDescription = null,
                    contentScale = ContentScale.FillHeight,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 10.dp)
                    .align(Alignment.CenterVertically),
            ) {
                Text(
                    text = name,
                    style = typo().titleSmall,
                    maxLines = 1,
                    color = contentColor,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).semantics { },
                )

                Text(
                    text = stringResource(Res.string.artists),
                    style = typo().bodySmall,
                    maxLines = 1,
                    color = subtitleColor,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                            ).semantics { },
                )
            }
            if (rightView != null) {
                rightView()
            }
        }
    }
}

internal fun buildSongRowStateDescription(
    isPlaying: Boolean,
    isDownloaded: Boolean,
    playingLabel: String,
    downloadedLabel: String,
): String? =
    buildList {
        if (isPlaying) add(playingLabel)
        if (isDownloaded) add(downloadedLabel)
    }.takeIf { it.isNotEmpty() }?.joinToString(", ")