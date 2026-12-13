package com.maxrave.simpmusic.ui.screen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.size.Precision
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.utils.connectArtists
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.ui.component.ExplicitBadge
import com.maxrave.simpmusic.ui.component.rememberHolderPainter
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerArtworkHandoff
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.domain.data.model.streams.TimeLine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private const val SWIPE_DISTANCE_THRESHOLD_FRACTION = 0.32f
private const val UNKNOWN_NEIGHBOR_THROW_FRACTION = 0.38f
private const val RUBBER_BAND_DAMPING = 0.28f
private const val RUBBER_BAND_MAX_FRACTION = 0.22f
private const val SKIP_SETTLE_TIMEOUT_MS = 180L

@Immutable
data class MiniPlayerTrackSlot(
    val videoId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val isExplicit: Boolean = false,
)

@Immutable
data class MiniPlayerSwipeModel(
    val prev: MiniPlayerTrackSlot?,
    val current: MiniPlayerTrackSlot?,
    val next: MiniPlayerTrackSlot?,
    val canSkipPrev: Boolean,
    val canSkipNext: Boolean,
    val trackEpoch: Long = 0L,
)

internal enum class MiniPlayerSwipeOutcome {
    NEXT,
    PREV,
    SNAP_BACK,
}

private fun Track.toSwipeSlot(): MiniPlayerTrackSlot =
    MiniPlayerTrackSlot(
        videoId = videoId,
        title = title,
        artist = artists?.mapNotNull { it.name }?.connectArtists().orEmpty(),
        artworkUrl = thumbnails?.lastOrNull()?.url,
        isExplicit = isExplicit,
    )

internal fun buildMiniPlayerSwipeModel(
    currentSong: SongEntity?,
    queueTracks: List<Track>,
    canSkipPrev: Boolean,
    canSkipNext: Boolean,
    trackEpoch: Long = 0L,
): MiniPlayerSwipeModel {
    val current =
        currentSong?.let {
            MiniPlayerTrackSlot(
                videoId = it.videoId,
                title = it.title,
                artist = it.artistName?.connectArtists().orEmpty(),
                artworkUrl = it.thumbnails,
                isExplicit = it.isExplicit,
            )
        }
    if (current == null || queueTracks.isEmpty()) {
        return MiniPlayerSwipeModel(
            prev = null,
            current = current,
            next = null,
            canSkipPrev = canSkipPrev,
            canSkipNext = canSkipNext,
            trackEpoch = trackEpoch,
        )
    }
    val idx = queueTracks.indexOfFirst { it.videoId == current.videoId }
    val prevTrack =
        when {
            idx > 0 -> queueTracks[idx - 1]
            idx == 0 && canSkipPrev && queueTracks.size > 1 -> queueTracks.last()
            else -> null
        }
    val nextTrack =
        when {
            idx in 0 until queueTracks.lastIndex -> queueTracks[idx + 1]
            idx == queueTracks.lastIndex && canSkipNext && queueTracks.size > 1 -> queueTracks.first()
            else -> null
        }
    return MiniPlayerSwipeModel(
        prev = prevTrack?.toSwipeSlot(),
        current = current,
        next = nextTrack?.toSwipeSlot(),
        canSkipPrev = canSkipPrev,
        canSkipNext = canSkipNext,
        trackEpoch = trackEpoch,
    )
}

internal fun clampMiniPlayerDragOffset(
    currentOffset: Float,
    dragAmount: Float,
    viewportWidthPx: Float,
    canSkipPrev: Boolean,
    canSkipNext: Boolean,
): Float {
    val width = viewportWidthPx.coerceAtLeast(1f)
    val proposed = currentOffset + dragAmount
    val maxRight = if (canSkipPrev) width else width * RUBBER_BAND_MAX_FRACTION
    val maxLeft = if (canSkipNext) -width else -width * RUBBER_BAND_MAX_FRACTION
    val damped =
        when {
            proposed > 0f && !canSkipPrev -> currentOffset + dragAmount * RUBBER_BAND_DAMPING
            proposed < 0f && !canSkipNext -> currentOffset + dragAmount * RUBBER_BAND_DAMPING
            else -> proposed
        }
    return damped.coerceIn(maxLeft, maxRight)
}

internal fun miniPlayerSlotKey(slot: MiniPlayerTrackSlot): String = "${slot.videoId}|${slot.artworkUrl.orEmpty()}"

internal fun resolveMiniPlayerSwipeOutcome(
    offsetX: Float,
    velocityX: Float,
    viewportWidthPx: Float,
    flingThresholdPx: Float,
    canSkipPrev: Boolean,
    canSkipNext: Boolean,
): MiniPlayerSwipeOutcome {
    val width = viewportWidthPx.coerceAtLeast(1f)
    val goNext = canSkipNext && (offsetX < -width * SWIPE_DISTANCE_THRESHOLD_FRACTION || velocityX < -flingThresholdPx)
    if (goNext) return MiniPlayerSwipeOutcome.NEXT
    val goPrev = canSkipPrev && (offsetX > width * SWIPE_DISTANCE_THRESHOLD_FRACTION || velocityX > flingThresholdPx)
    if (goPrev) return MiniPlayerSwipeOutcome.PREV
    return MiniPlayerSwipeOutcome.SNAP_BACK
}

/**
 * Displayed-size-safe square pre-decode side for Now Playing artwork (#583): the window's short
 * side minus the artwork's horizontal padding on both sides. Portrait sheet artwork is exactly
 * this wide; landscape panel artwork is narrower, so the pre-decoded bitmap satisfies every
 * style's displayed size. Expanded requests keep their painter-resolved layout size (never
 * shrunk) and accept the cached bitmap under `Precision.INEXACT` validity (cached >= displayed).
 */
internal fun nowPlayingArtworkPrewarmSizePx(
    windowWidthPx: Int,
    windowHeightPx: Int,
    artworkHorizontalPaddingPx: Int,
): Int = (minOf(windowWidthPx, windowHeightPx) - 2 * artworkHorizontalPaddingPx).coerceAtLeast(1)

@Composable
private fun PrewarmCurrentTrackArtwork(
    model: MiniPlayerSwipeModel,
    targetPx: Int,
) {
    val context = LocalPlatformContext.current
    val imageLoader = remember(context) { SingletonImageLoader.get(context) }
    val artworkHandoff = LocalPlayerArtworkHandoff.current
    val artworkUrl = model.current?.artworkUrl

    LaunchedEffect(artworkUrl, targetPx) {
        val url = artworkUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (targetPx <= 0) return@LaunchedEffect
        artworkHandoff?.expect(url)
        val request =
            ImageRequest
                .Builder(context)
                .data(url)
                .size(targetPx, targetPx)
                // Saved explicitly: this execute() path has no AsyncImagePainter to default it to
                // INEXACT, and INEXACT is what lets the memory-cache entry satisfy the expanded
                // request at any displayed size <= the decoded size.
                .precision(Precision.INEXACT)
                .diskCacheKey(url + "BIGGER")
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        val result = imageLoader.execute(request) as? SuccessResult ?: return@LaunchedEffect
        if (artworkHandoff?.url == url) {
            artworkHandoff.publish(url, result.image.toImageBitmap())
        }
    }
}

@Composable
private fun PrewarmMiniPlayerNeighborArtwork(
    model: MiniPlayerSwipeModel,
    artworkSizePx: Int,
) {
    if (artworkSizePx <= 0) return
    val context = LocalPlatformContext.current
    val imageLoader = remember(context) { SingletonImageLoader.get(context) }

    LaunchedEffect(model.prev?.artworkUrl, model.next?.artworkUrl, artworkSizePx) {
        listOfNotNull(model.prev?.artworkUrl, model.next?.artworkUrl)
            .filter { it.isNotBlank() }
            .forEach { url ->
                val request =
                    ImageRequest
                        .Builder(context)
                        .data(url)
                        .size(artworkSizePx, artworkSizePx)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .build()
                imageLoader.enqueue(request)
            }
    }
}

@Composable
fun MiniPlayerSwipeTrackViewport(
    model: MiniPlayerSwipeModel,
    isFlat: Boolean,
    textColor: Color,
    timelineFlow: StateFlow<TimeLine>,
    isPlaying: Boolean,
    onSkipNext: () -> Unit,
    onSkipPrev: () -> Unit,
    onSettledStateChanged: (isSettled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    var viewportWidthPx by remember { mutableFloatStateOf(0f) }
    var isGesturingOrSettling by remember { mutableStateOf(false) }

    val latestModel by rememberUpdatedState(model)
    val latestOnSkipNext by rememberUpdatedState(onSkipNext)
    val latestOnSkipPrev by rememberUpdatedState(onSkipPrev)

    LaunchedEffect(isGesturingOrSettling) {
        onSettledStateChanged(!isGesturingOrSettling)
    }

    var pendingCommitEpoch by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(model.trackEpoch, model.current?.videoId) {
        if (pendingCommitEpoch != null && model.trackEpoch != pendingCommitEpoch) {
            offsetX.snapTo(0f)
            pendingCommitEpoch = null
            isGesturingOrSettling = false
        }
    }

    val flingThresholdPx = with(density) { 450.dp.toPx() }
    val artworkSizePx = with(density) { (if (isFlat) 26.dp else 40.dp).roundToPx() }
    PrewarmMiniPlayerNeighborArtwork(model, artworkSizePx)
    val windowSize = LocalWindowInfo.current.containerSize
    val artworkPaddingPx = with(density) { 20.dp.roundToPx() }
    PrewarmCurrentTrackArtwork(
        model,
        nowPlayingArtworkPrewarmSizePx(windowSize.width, windowSize.height, artworkPaddingPx),
    )

    Box(
        modifier =
            modifier
                .clipToBounds()
                .onSizeChanged { viewportWidthPx = it.width.toFloat() }
                .pointerInput(model.canSkipPrev, model.canSkipNext) {
                    val velocityTracker = VelocityTracker()
                    var pendingSnapOffset: Float? = null
                    var dragFrameScheduled = false
                    detectHorizontalDragGestures(
                        onDragStart = {
                            velocityTracker.resetTracking()
                            pendingSnapOffset = null
                            isGesturingOrSettling = true
                            val pending = pendingCommitEpoch
                            pendingCommitEpoch = null
                            val w = viewportWidthPx.coerceAtLeast(1f)
                            if (pending != null && abs(offsetX.value) > w * 0.5f) {
                                if (offsetX.value < 0f) latestOnSkipNext() else latestOnSkipPrev()
                            }
                            scope.launch { offsetX.stop() }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val curModel = latestModel
                            val clamped =
                                clampMiniPlayerDragOffset(
                                    currentOffset = pendingSnapOffset ?: offsetX.value,
                                    dragAmount = dragAmount,
                                    viewportWidthPx = viewportWidthPx,
                                    canSkipPrev = curModel.canSkipPrev,
                                    canSkipNext = curModel.canSkipNext,
                                )
                            pendingSnapOffset = clamped
                            if (!dragFrameScheduled) {
                                dragFrameScheduled = true
                                scope.launch {
                                    withFrameNanos { }
                                    dragFrameScheduled = false
                                    val target = pendingSnapOffset
                                    pendingSnapOffset = null
                                    if (target != null) {
                                        offsetX.snapTo(target)
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            pendingSnapOffset = null
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec =
                                        spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                )
                                isGesturingOrSettling = false
                            }
                        },
                        onDragEnd = {
                            val resolvedOffset = pendingSnapOffset ?: offsetX.value
                            pendingSnapOffset = null
                            val curModel = latestModel
                            val vx = velocityTracker.calculateVelocity().x
                            val w = viewportWidthPx.coerceAtLeast(1f)
                            val outcome =
                                resolveMiniPlayerSwipeOutcome(
                                    offsetX = resolvedOffset,
                                    velocityX = vx,
                                    viewportWidthPx = w,
                                    flingThresholdPx = flingThresholdPx,
                                    canSkipPrev = curModel.canSkipPrev,
                                    canSkipNext = curModel.canSkipNext,
                                )

                            scope.launch {
                                when (outcome) {
                                    MiniPlayerSwipeOutcome.NEXT -> {
                                        val commitEpoch = curModel.trackEpoch
                                        pendingCommitEpoch = commitEpoch
                                        val target =
                                            if (curModel.next != null) {
                                                -w
                                            } else {
                                                -w * UNKNOWN_NEIGHBOR_THROW_FRACTION
                                            }
                                        offsetX.animateTo(
                                            targetValue = target,
                                            initialVelocity = vx.coerceAtMost(0f),
                                            animationSpec =
                                                spring(
                                                    dampingRatio = 0.88f,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                        )
                                        latestOnSkipNext()
                                        if (latestModel.trackEpoch == commitEpoch) {
                                            withTimeoutOrNull(SKIP_SETTLE_TIMEOUT_MS) {
                                                snapshotFlow { latestModel.trackEpoch }.first { it != commitEpoch }
                                            }
                                        }
                                        offsetX.snapTo(0f)
                                        pendingCommitEpoch = null
                                        isGesturingOrSettling = false
                                    }

                                    MiniPlayerSwipeOutcome.PREV -> {
                                        val commitEpoch = curModel.trackEpoch
                                        pendingCommitEpoch = commitEpoch
                                        val target =
                                            if (curModel.prev != null) {
                                                w
                                            } else {
                                                w * UNKNOWN_NEIGHBOR_THROW_FRACTION
                                            }
                                        offsetX.animateTo(
                                            targetValue = target,
                                            initialVelocity = vx.coerceAtLeast(0f),
                                            animationSpec =
                                                spring(
                                                    dampingRatio = 0.88f,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                        )
                                        latestOnSkipPrev()
                                        if (latestModel.trackEpoch == commitEpoch) {
                                            withTimeoutOrNull(SKIP_SETTLE_TIMEOUT_MS) {
                                                snapshotFlow { latestModel.trackEpoch }.first { it != commitEpoch }
                                            }
                                        }
                                        offsetX.snapTo(0f)
                                        pendingCommitEpoch = null
                                        isGesturingOrSettling = false
                                    }

                                    MiniPlayerSwipeOutcome.SNAP_BACK -> {
                                        offsetX.animateTo(
                                            targetValue = 0f,
                                            initialVelocity = vx,
                                            animationSpec =
                                                spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                        )
                                        isGesturingOrSettling = false
                                    }
                                }
                            }
                        },
                    )
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        val composePrev by remember { derivedStateOf { offsetX.value > 0f } }
        val composeNext by remember { derivedStateOf { offsetX.value < 0f } }
        if (composePrev) {
            model.prev?.let { prevSlot ->
                key(miniPlayerSlotKey(prevSlot)) {
                    MiniPlayerTrackSlotRow(
                        slot = prevSlot,
                        isFlat = isFlat,
                        textColor = textColor,
                        artworkSizePx = artworkSizePx,
                        enableMarquee = false,
                        timelineFlow = null,
                        isPlaying = false,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    translationX = offsetX.value - viewportWidthPx
                                    alpha = if (offsetX.value > 1f) 1f else 0f
                                },
                    )
                }
            }
        }

        model.current?.let { currentSlot ->
            key(miniPlayerSlotKey(currentSlot)) {
                MiniPlayerTrackSlotRow(
                    slot = currentSlot,
                    isFlat = isFlat,
                    textColor = textColor,
                    artworkSizePx = artworkSizePx,
                    isCurrent = true,
                    enableMarquee = !isGesturingOrSettling,
                    timelineFlow = timelineFlow,
                    isPlaying = isPlaying,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                translationX = offsetX.value
                                // Fade-throw fallback when neighbor metadata is absent so it never flashes blank.
                                val missingNext = offsetX.value < 0f && model.next == null && model.canSkipNext
                                val missingPrev = offsetX.value > 0f && model.prev == null && model.canSkipPrev
                                alpha =
                                    if (missingNext || missingPrev) {
                                        val denom = (viewportWidthPx * UNKNOWN_NEIGHBOR_THROW_FRACTION).coerceAtLeast(1f)
                                        (1f - (abs(offsetX.value) / denom)).coerceIn(0f, 1f)
                                    } else {
                                        1f
                                    }
                            },
                )
            }
        }

        if (composeNext) {
            model.next?.let { nextSlot ->
                key(miniPlayerSlotKey(nextSlot)) {
                    MiniPlayerTrackSlotRow(
                        slot = nextSlot,
                        isFlat = isFlat,
                        textColor = textColor,
                        artworkSizePx = artworkSizePx,
                        enableMarquee = false,
                        timelineFlow = null,
                        isPlaying = false,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    translationX = offsetX.value + viewportWidthPx
                                    alpha = if (offsetX.value < -1f) 1f else 0f
                                },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiniPlayerTrackSlotRow(
    slot: MiniPlayerTrackSlot,
    isFlat: Boolean,
    textColor: Color,
    artworkSizePx: Int,
    enableMarquee: Boolean,
    timelineFlow: StateFlow<TimeLine>?,
    isPlaying: Boolean,
    isCurrent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    // Only the settled current slot feeds the handoff (#583): prev/next slots compose transiently
    // during a swipe and must not clobber the active track's expected artwork. The slot bitmap is
    // the fast placeholder source; the displayed-size pre-decode publish overwrites it when ready.
    val artworkHandoff = LocalPlayerArtworkHandoff.current.takeIf { isCurrent }
    LaunchedEffect(artworkHandoff, slot.artworkUrl) {
        artworkHandoff?.expect(slot.artworkUrl)
    }
    val imageRequest =
        remember(slot.artworkUrl, artworkSizePx) {
            ImageRequest
                .Builder(context)
                .data(slot.artworkUrl)
                .apply {
                    if (artworkSizePx > 0) {
                        size(artworkSizePx, artworkSizePx)
                    }
                }
                .crossfade(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxHeight(),
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .align(Alignment.CenterVertically),
            contentAlignment = Alignment.Center,
        ) {
            if (isFlat && timelineFlow != null) {
                MiniPlayerWavyProgressRing(
                    timelineFlow = timelineFlow,
                    isPlaying = isPlaying,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            AsyncImage(
                model = imageRequest,
                onSuccess = {
                    artworkHandoff?.publish(slot.artworkUrl, it.result.image.toImageBitmap())
                },
                placeholder = rememberHolderPainter(),
                error = rememberHolderPainter(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .size(if (isFlat) 26.dp else 40.dp)
                        .clip(if (isFlat) CircleShape else ArtworkShape),
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            Modifier
                .weight(1F)
                .wrapContentHeight()
                .align(Alignment.CenterVertically),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = slot.title,
                style = if (isFlat) typo().titleSmall else typo().labelSmall,
                color = textColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(align = Alignment.CenterVertically)
                        .then(
                            if (enableMarquee) {
                                Modifier.basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    animationMode = MarqueeAnimationMode.Immediately,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .focusable(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (slot.isExplicit) {
                    ExplicitBadge(
                        modifier =
                            Modifier
                                .size(20.dp)
                                .padding(end = 4.dp),
                    )
                }
                Text(
                    text = slot.artist,
                    style = if (isFlat) typo().bodySmall.copy(fontSize = 10.sp) else typo().bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isFlat) MaterialTheme.colorScheme.onSurfaceVariant else textColor,
                    modifier =
                        Modifier
                            .weight(1f)
                            .wrapContentHeight(align = Alignment.CenterVertically)
                            .then(
                                if (enableMarquee) {
                                    Modifier.basicMarquee(
                                        iterations = Int.MAX_VALUE,
                                        animationMode = MarqueeAnimationMode.Immediately,
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .focusable(),
                )
            }
        }
    }
}
