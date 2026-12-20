package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.domain.data.model.lyrics.RomanizationDictionaryState
import com.maxrave.domain.data.model.lyrics.RomanizationLanguage
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.LyricsRomanizerRepository
import com.maxrave.simpmusic.data.lyrics.LyricAlignment
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.expect.ui.isSovereignBlurAllowed
import com.maxrave.simpmusic.expect.ui.sovereignBlur
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.math.abs
import kotlin.math.roundToInt

// Panel constants ported from BitChord's PlayerLyrics (#538 P3) unless noted.
private val LYRIC_EASING = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
private const val LYRIC_SETTLE_MS = 400
private const val STAGGER_STEPS = 3
private const val STAGGER_FRACTION = 0.06f
private const val CONTROLS_SCROLL_SLOP_DP = 20
private val GLOW_ROOM = 10.dp
private const val GLOW_ALPHA_MAX = 0.62f
private const val UNSUNG_ALPHA = 0.45f
private val DUET_LANE = 44.dp
private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp
private const val GAP_DOT_COUNT = 3
private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_RUNNING = -1f
private const val BACKING_ALPHA = 0.72f
private const val BACKING_REST_SCALE = 0.94f
private const val BACKING_LEAD_MS = 250L
private const val BACKING_OPEN_MS = 400
private const val BACKING_CLOSE_MS = 450
private val SUB_BACKING_FONT_SIZE = 16.sp
private val SUB_BACKING_LINE_HEIGHT = 21.sp
private const val SUB_LYRIC_ALPHA = 0.85f
private val SUB_LYRIC_TUCK = 6.dp
private const val SUB_LYRIC_OPEN_MS = 460
private const val SUB_LYRIC_CLOSE_MS = 260
private const val BROWSING_RESUME_ON_SCREEN_MS = 600L
private const val BROWSING_RESUME_OFF_SCREEN_MS = 5_000L
private const val BROWSING_ALPHA = 0.8f
private val LINE_FALLOFF_ALPHA = floatArrayOf(1f, 0.8f, 0.7f, 0.58f, 0.46f)
private val LINE_FALLOFF_ALPHA_PHONE = floatArrayOf(1f, 0.74f, 0.6f, 0.48f, 0.4f, 0.34f)
private val LINE_FALLOFF_BLUR = arrayOf(0.dp, 1.dp, 1.dp, 1.7.dp, 2.4.dp)
private val SKELETON_BLOCKS =
    listOf(
        floatArrayOf(0.97f, 0.54f),
        floatArrayOf(0.92f, 0.99f, 0.41f),
        floatArrayOf(0.68f),
        floatArrayOf(0.95f, 0.73f),
        floatArrayOf(0.89f, 0.96f, 0.37f),
    )
private val SKELETON_BAR = 26.dp
private val SKELETON_LEADING = 15.dp
private val SKELETON_BLOCK_GAP = 35.dp
private const val SKELETON_PERIOD_MS = 1_400

// Repeated lyrics palette tokens hoisted to file scope: avoids re-allocating
// the same Color() objects on every recomposition of every line item.
private val DimOriginalColor = Color.LightGray.copy(alpha = 0.35f)
private const val FOOTER_ALPHA = 0.45f

internal data class TimedLineIndex(
    val index: Int,
    val startTimeMs: Long,
)

/**
 * Returns the original line index of the last [TimedLineIndex] whose [TimedLineIndex.startTimeMs]
 * is `<= nowMs`. Assumes the receiver is sorted ascending by [TimedLineIndex.startTimeMs].
 *
 * Rules:
 *  - empty list -> -1
 *  - nowMs strictly before the first start time -> -1
 *  - nowMs after the last start time -> the last entry's original index (sticky last line)
 *
 * Retained for the fullscreen share-lyrics picker, which still indexes the domain sheet.
 */
internal fun List<TimedLineIndex>.activeIndexAt(nowMs: Long): Int {
    if (isEmpty()) return -1
    if (nowMs < first().startTimeMs) return -1
    var lo = 0
    var hi = size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].startTimeMs <= nowMs) {
            ans = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return if (ans >= 0) this[ans].index else -1
}

/** One published scroll handover: rows trail off this single clock (`since`). */
private class ScrollRun(
    val id: Int,
    val delta: Float,
    val durationMs: Int,
) {
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

/**
 * Direction-aware scroll-to-hide/show for host chrome (#538 P3), after
 * BitChord's `rememberPlayerControlsOnScroll`: user-input scrolls bank travel
 * past a 20dp slop — forward hides, backward reveals; direction reversals
 * reset the bank; programmatic lyric following never toggles (source check).
 * Never consumes: the list still scrolls.
 */
@Composable
internal fun rememberLyricsControlsOnScroll(
    enabled: Boolean = true,
    onReveal: () -> Unit,
    onHide: () -> Unit,
): NestedScrollConnection {
    val density = LocalDensity.current
    val slopPx = with(density) { CONTROLS_SCROLL_SLOP_DP.dp.toPx() }
    val revealState = rememberUpdatedState(onReveal)
    val hideState = rememberUpdatedState(onHide)
    return remember(enabled, slopPx) {
        object : NestedScrollConnection {
            private var travel = 0f

            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (enabled && source == NestedScrollSource.UserInput && available.y != 0f) {
                    if (travel != 0f && (travel > 0f) != (available.y > 0f)) travel = 0f
                    travel += available.y
                    if (travel <= -slopPx) {
                        travel = 0f
                        hideState.value()
                    } else if (travel >= slopPx) {
                        travel = 0f
                        revealState.value()
                    }
                }
                return Offset.Zero
            }
        }
    }
}

@Composable
fun LyricsView(
    lyricsData: NowPlayingScreenData.LyricsData?,
    timeLine: StateFlow<TimeLine>,
    onLineClick: (Float) -> Unit,
    isPlaying: Boolean = true,
    modifier: Modifier = Modifier,
    showScrollShadows: Boolean = false,
    backgroundColor: Color = Color(0xFF242424),
    // Optional trailing slot rendered as the LAST list item, so a caller's caption scrolls with
    // the lyrics instead of sitting anchored below them.
    footerContent: (@Composable () -> Unit)? = null,
    // True while a fetch for this sheet is still in flight (host-derived:
    // lyricsData == null && !lyricsNotFound). Shows the shimmer skeleton
    // instead of the unavailable text. #538 P3.
    looking: Boolean = false,
    // Host chrome hide/reveal wiring (#538 P3). Null leaves scrolling inert.
    controlsScrollConnection: NestedScrollConnection? = null,
    // Host anchor choice, BitChord's `centerFocus` (#551): true holds the sung line
    // mid-panel (half a viewport of top padding); false — the phone player's full-page
    // lyrics — anchors the first lines at the top. The Apple renderer always anchors
    // near the top regardless, so this only moves the Classic renderer.
    centerFocus: Boolean = false,
    dataStoreManager: DataStoreManager = koinInject(),
    romanizer: LyricsRomanizerRepository = koinInject(),
) {
    // Retained params: hosts still pass them; the retired renderer read
    // neither, and the swept panel does not either.
    @Suppress("UNUSED_EXPRESSION")
    showScrollShadows
    @Suppress("UNUSED_EXPRESSION")
    backgroundColor

    val lines =
        remember(lyricsData) {
            lyricsData?.lyricLines ?: lyricsData?.lyrics?.toLyricLines(trackDurationMs = null) ?: emptyList()
        }
    val reduceMotion = LocalReduceMotion.current

    // The listener's audio-delay correction, applied to raw reports at the
    // collector below rather than to lyric rows: rows are cached in Room and
    // shared with the community database, so a local correction must never
    // be written into them. SUBTRACTED: at player position P the ear hears
    // P - offset; early in a track this goes negative, read as "no line yet".
    val lyricsOffsetMs by dataStoreManager.lyricsOffsetMs.collectAsStateWithLifecycle(0)
    val autoBluetoothDelayMs by com.streamify.lyrics.slyr.BluetoothLatencyTracker.dynamicDelayMs
        .collectAsStateWithLifecycle()
    val effectiveLyricsOffsetMs = lyricsOffsetMs + autoBluetoothDelayMs

    // One panel clock (#538 P3): raw reports land in a state holder from a
    // collector (no composition read, so this body never recomposes per
    // player tick); the steered playhead publishes per frame and is read
    // only in derived state and draw phases below.
    val rawReports = remember { mutableLongStateOf(0L) }
    LaunchedEffect(timeLine, effectiveLyricsOffsetMs) {
        timeLine.collect { rawReports.longValue = (it.current - effectiveLyricsOffsetMs).coerceAtLeast(0L) }
    }
    val clock: State<Long> = rememberSweepPlayheadState(rawReports, running = true, isPlaying = isPlaying)

    // Read here rather than taken as a parameter: all call sites want the
    // user's one choice, so making each thread it through would duplicate the
    // lookup. Still re-checked against the blur gates: a DataStore restored
    // from backup can hold APPLE_MUSIC on a device/tier that cannot draw it,
    // and the Classic rendering is the honest fallback there.
    val lyricsStyle by dataStoreManager.lyricsStyle.collectAsStateWithLifecycle(DataStoreManager.LYRICS_STYLE_CLASSIC)
    val appleStyle =
        lyricsStyle == DataStoreManager.LYRICS_STYLE_APPLE_MUSIC &&
            isLyricsBlurSupported() &&
            isSovereignBlurAllowed()

    // Romanization: fetched per line below; the Japanese dictionary pack is
    // ensured here so a restored selection works without opening Settings.
    val romanizationStored by dataStoreManager.romanizationLanguages.collectAsStateWithLifecycle("")
    val romanizationLanguages =
        remember(romanizationStored) { RomanizationLanguage.parse(romanizationStored) }
    LaunchedEffect(romanizationLanguages, lyricsData?.lyrics) {
        if (RomanizationLanguage.JAPANESE in romanizationLanguages) romanizer.ensureJapaneseDictionary()
    }
    val japaneseDictionaryState by romanizer.japaneseDictionaryState.collectAsStateWithLifecycle()
    val japaneseDictionaryReady by remember {
        derivedStateOf { japaneseDictionaryState == RomanizationDictionaryState.READY }
    }

    val isSynced = remember(lines) { lines.any { it.timeMs > 0L } }
    val duet = remember(lines) { lines.any { it.alignment == LyricAlignment.End } }

    // Lit rows / scroll anchor / pre-beat lead — all derived off the frame
    // clock, so this body recomposes only when the lead line changes.
    val activeRows by
        remember(lines, isSynced) {
            derivedStateOf {
                if (!isSynced) emptyList() else activeLyricRows(lines, clock.value)
            }
        }
    val scrollLine by
        remember(lines, isSynced) {
            derivedStateOf { activeRows.firstOrNull() ?: -1 }
        }
    val leadLine by
        remember(lines, isSynced) {
            derivedStateOf {
                if (!isSynced) {
                    -1
                } else {
                    val now = clock.value
                    activeLyricRows(lines, now + scrollLead(lines, now)).firstOrNull() ?: -1
                }
            }
        }
    val focusLine = if (leadLine >= 0) leadLine else scrollLine
    val centered = centerFocus && isSynced && !appleStyle

    // Romanization & translation sub-lines: precomputed per track and revealed
    // through a panel-wide SubLyricsReveal clock so rows open downward out of
    // their lead line (BitChord PlayerLyrics parity).
    val romanizedByIndex =
        remember(lines, romanizationLanguages, japaneseDictionaryReady) {
            if (romanizationLanguages.isEmpty()) {
                null
            } else {
                lines
                    .map { line ->
                        if (line.isGap) null else romanizer.romanize(line.text, romanizationLanguages)
                    }.takeIf { list -> list.any { it != null } }
            }
        }
    val translatedByIndex =
        remember(lines, lyricsData?.translatedLyrics?.first) {
            buildTranslatedByLineIndex(
                lines = lines,
                translated = lyricsData?.translatedLyrics?.first,
                synced = isSynced,
            ).takeIf { list -> list.any { it != null } }
        }
    val translatedBackingByIndex =
        remember(lines, lyricsData?.translatedLyrics?.first, isSynced) {
            buildTranslatedBackingByLineIndex(
                lines = lines,
                translated = lyricsData?.translatedLyrics?.first,
                synced = isSynced,
            ).takeIf { list -> list.any { it != null } }
        }
    val romanizedReveal = rememberSubLyricsReveal(romanizedByIndex, lines, reduceMotion)
    val translatedReveal = rememberSubLyricsReveal(translatedByIndex, lines, reduceMotion)
    val translatedBackingReveal = rememberSubLyricsReveal(translatedBackingByIndex, lines, reduceMotion)

    val listState = rememberLazyListState()
    val exposedRowPx =
        with(LocalDensity.current) {
            AppleMusicLyricLineHeight.toPx() + AppleMusicLyricGap.toPx()
        }

    // Browsing suspension (#538 P3): a user drag stops the follow-scroll; it
    // resumes 600ms after scrolling stops if the focus line is back on
    // screen, else after 5s. Paused, browsing persists indefinitely.
    var browsingByDrag by remember { mutableStateOf(false) }
    val browsing = browsingByDrag
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) browsingByDrag = true
        }
    }
    val currentFocusLine by rememberUpdatedState(focusLine)
    val activeOnScreen by
        remember(listState) {
            derivedStateOf {
                listState.layoutInfo.visibleItemsInfo.any { it.index == currentFocusLine }
            }
        }
    val scrollInProgress = listState.isScrollInProgress
    LaunchedEffect(browsingByDrag, activeOnScreen, scrollInProgress, isPlaying) {
        if (isPlaying && browsingByDrag && activeOnScreen && !scrollInProgress) {
            kotlinx.coroutines.delay(BROWSING_RESUME_ON_SCREEN_MS)
            browsingByDrag = false
        }
    }
    LaunchedEffect(browsingByDrag, scrollInProgress, isPlaying) {
        if (isPlaying && browsingByDrag && !scrollInProgress) {
            kotlinx.coroutines.delay(BROWSING_RESUME_OFF_SCREEN_MS)
            browsingByDrag = false
        }
    }

    // Scroll handover clock: one shared `since` every row trails off.
    var run by remember(lines) { mutableStateOf(ScrollRun(0, 0f, LYRIC_SETTLE_MS)) }
    val since = remember(lines) { mutableFloatStateOf(0f) }
    var placed by remember(lines) { mutableStateOf(false) }
    val scrollAnim =
        remember(run.id) {
            androidx.compose.animation.core
                .Animatable(0f)
        }
    LaunchedEffect(run.id) {
        val current = run
        if (current.id == 0) return@LaunchedEffect
        scrollAnim.snapTo(0f)
        scrollAnim.animateTo(
            targetValue = current.spanMs,
            animationSpec = tween(durationMillis = current.spanMs.toInt(), easing = LinearEasing),
        ) {
            since.floatValue = value
        }
    }

    // Follow-scroll (#538 P3): travel to the focus (lead) line ahead of its
    // downbeat. Visible handovers publish a ScrollRun and animate by the
    // lead span; off-screen targets jump, then settle when centered.
    LaunchedEffect(lines, focusLine, browsing, isSynced, centered) {
        if (!isSynced || browsing || focusLine < 0) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo }.first {
            it.viewportSize.height > 0 && (!centered || it.beforeContentPadding > 0)
        }
        val layout = listState.layoutInfo

        fun focusOffsetPx(sizePx: Int): Float =
            when {
                centered -> (layout.viewportStartOffset + layout.viewportEndOffset) / 2f - sizePx / 2f
                // Apple anchors NEAR the top: one physical row of the previous
                // line stays visible above the sung line (the pre-P3 rule).
                appleStyle -> exposedRowPx
                else -> 0f
            }
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == focusLine }
        if (!placed) {
            listState.scrollToItem(focusLine, -focusOffsetPx(0).toInt())
            if (centered) {
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                if (item != null) {
                    listState.scrollToItem(focusLine, -focusOffsetPx(item.size).toInt())
                }
            }
            placed = true
            return@LaunchedEffect
        }
        if (visible != null) {
            val span = scrollLead(lines, clock.value).toInt()
            val distance = visible.offset - focusOffsetPx(visible.size)
            if (distance != 0f) {
                run = ScrollRun(run.id + 1, distance, span)
                listState.animateScrollBy(distance, tween(durationMillis = span, easing = LYRIC_EASING))
            }
        } else {
            listState.animateScrollToItem(focusLine, -focusOffsetPx(0).toInt())
            if (centered) {
                snapshotFlow { listState.layoutInfo }.first { info ->
                    info.visibleItemsInfo.any { it.index == focusLine }
                }
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                if (item != null) {
                    listState.animateScrollBy(
                        item.offset - focusOffsetPx(item.size),
                        tween(durationMillis = LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                    )
                }
            }
        }
    }

    if (lines.isEmpty()) {
        Box(modifier = modifier.fillMaxSize()) {
            if (looking) {
                LyricsSkeleton(modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    // Literal on purpose: Res.string.unavailable does not
                    // resolve in this file on Desktop/Wasm/Android codegen
                    // CI (verified across three rounds; it compiles in
                    // FullscreenLyricsContent on main). The key stays in
                    // strings.xml for a follow-up proper fix.
                    text = "Unavailable",
                    style = typo().bodyMedium,
                    color = Color.White,
                    modifier = Modifier.align(androidx.compose.ui.Alignment.Center),
                )
            }
        }
        return
    }

    fun seekTo(timeMs: Long) {
        val total = timeLine.value.total
        onLineClick(if (total > 0L) (timeMs.toFloat() * 100f / total).coerceIn(0f, 100f) else 0f)
    }

    // Glow runs on every API tier now: live blur on 31+, pre-blurred bitmap below (#538 P4).
    val glowing = appleStyle && !reduceMotion
    val pendingAlpha = if (appleStyle) 0.6f else DimOriginalColor.alpha

    BoxWithConstraints(modifier = modifier) {
        val viewportHeight = maxHeight
        // Anchor room: Apple keeps the sung line at the top even for the last
        // line; centered Classic needs half a viewport above the first line. Non-centered
        // Classic gets BitChord's 40.dp - GLOW_ROOM (10.dp) = 30.dp breath; the Apple
        // renderer insets its own lines, so it keeps zero.
        val topPadding =
            if (centered) {
                viewportHeight * 0.5f
            } else if (appleStyle) {
                0.dp
            } else {
                30.dp
            }
        val bottomPadding =
            when {
                appleStyle -> viewportHeight * 0.72f
                // BitChord parity (#551): the 0.8-viewport runway below the last line is
                // unconditional there; without it a top-anchored list strands its final
                // lines at the foot of the panel.
                else -> viewportHeight * 0.8f
            }
        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(
                        if (controlsScrollConnection != null) {
                            Modifier.nestedScroll(controlsScrollConnection)
                        } else {
                            Modifier
                        },
                    ),
            contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
        ) {
            itemsIndexed(lines) { index, line ->
                val offset = if (scrollLine < 0) index else index - scrollLine
                val distance = abs(offset)
                val isActive = isSynced && index in activeRows
                val falloff = if (centered) LINE_FALLOFF_ALPHA else LINE_FALLOFF_ALPHA_PHONE
                val step = distance.coerceAtMost(falloff.lastIndex)
                val blurStep = distance.coerceAtMost(LINE_FALLOFF_BLUR.lastIndex)

                val lineAlpha by
                    animateFloatAsState(
                        targetValue =
                            when {
                                !isSynced -> 0.95f
                                isActive -> 1f
                                browsing -> BROWSING_ALPHA
                                else -> falloff[step]
                            },
                        animationSpec = tween(durationMillis = 400, easing = LYRIC_EASING),
                        label = "lyricAlpha",
                    )
                // Depth-of-field blur is an Apple-style treatment in Streamify
                // (Classic never blurred); alpha falloff applies everywhere.
                val blurDp by
                    animateDpAsState(
                        targetValue =
                            if (appleStyle && isSynced && !reduceMotion && !browsing && !isActive) {
                                LINE_FALLOFF_BLUR[blurStep]
                            } else {
                                0.dp
                            },
                        animationSpec = tween(durationMillis = 400, easing = LYRIC_EASING),
                        label = "lyricBlur",
                    )
                val glowAlpha by
                    animateFloatAsState(
                        targetValue = if (isActive && glowing) GLOW_ALPHA_MAX else 0f,
                        animationSpec = tween(420),
                        label = "lyricGlow",
                    )

                val metrics = if (appleStyle) LyricLayoutMetrics.AppleMusic else LyricLayoutMetrics.Classic
                val alignEnd = duet && line.alignment == LyricAlignment.End
                val (laneStartPad, laneEndPad) = duetLanePadding(duet, line.alignment, metrics.duetLaneInset)
                val gutter = if (appleStyle) AppleMusicLyricPaddingX else 12.dp
                val rowVerticalPad = if (appleStyle) AppleMusicLyricGap else 12.dp

                val rowInteraction = remember { MutableInteractionSource() }
                val pressed by rowInteraction.collectIsPressedAsState()
                val rowScale by
                    animateFloatAsState(
                        targetValue =
                            if (pressed) {
                                0.96f
                            } else if (isActive) {
                                1f
                            } else {
                                0.98f
                            },
                        animationSpec = tween(durationMillis = if (pressed) 120 else 400, easing = LYRIC_EASING),
                        label = "lyricRowScale",
                    )

                val currentRun = run

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                // Pressed panel behind the whole wrapper, painted not clipped:
                                // clip() would slice the blur/glow spill at the box edge.
                                .background(
                                    color =
                                        if (appleStyle && pressed) {
                                            AppleMusicLyricPressedBackground
                                        } else {
                                            Color.Transparent
                                        },
                                    shape = RoundedCornerShape(if (appleStyle) AppleMusicLyricCornerRadius else 10.dp),
                                ).graphicsLayer {
                                    scaleX = rowScale
                                    scaleY = rowScale
                                    transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0.5f)
                                    alpha = lineAlpha
                                    translationY = staggerTranslationY(index, focusLine, currentRun, since.floatValue)
                                }.sovereignBlur(blurDp, androidx.compose.ui.draw.BlurredEdgeTreatment.Unbounded)
                                .clickable(
                                    interactionSource = rowInteraction,
                                    indication = null,
                                    enabled = isSynced,
                                ) {
                                    seekTo(line.timeMs)
                                }.padding(start = gutter + laneStartPad, end = gutter + laneEndPad)
                                .padding(vertical = rowVerticalPad),
                    ) {
                        if (line.isGap) {
                            if (isSynced) {
                                GapRow(
                                    line = line,
                                    untilMs = lines.getOrNull(index + 1)?.timeMs ?: line.endMs,
                                    clock = clock,
                                    isActive = isActive,
                                    alpha = lineAlpha,
                                    blur = blurDp,
                                    onClick = { seekTo(line.timeMs) },
                                )
                            } else {
                                Box(modifier = Modifier.height(14.dp))
                            }
                        } else {
                            val leadStyle =
                                if (appleStyle) {
                                    typo().headlineLarge.copy(
                                        fontSize = AppleMusicLyricFontSize,
                                        lineHeight = AppleMusicLyricLineHeight,
                                    )
                                } else {
                                    typo().headlineLarge
                                }
                            PanelVoice(
                                line = line,
                                clock = clock,
                                style = leadStyle,
                                isActive = isActive,
                                sung = offset < 0,
                                synced = isSynced,
                                browsing = browsing,
                                glowAlpha = glowAlpha,
                                glowRoom = metrics.glowRoom,
                                dofBlur = blurDp,
                                alignEnd = alignEnd,
                                laneLocked = duet,
                                rise = true,
                                pendingAlpha = pendingAlpha,
                            )
                            val subStyle =
                                if (appleStyle) {
                                    leadStyle.copy(
                                        fontSize = metrics.subFontSize,
                                        lineHeight = metrics.subLineHeight,
                                        fontWeight = FontWeight.Bold,
                                    )
                                } else {
                                    typo().bodyMedium.copy(
                                        fontSize = metrics.subFontSize,
                                        lineHeight = metrics.subLineHeight,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            val romanizedWords =
                                romanizedReveal.lines?.getOrNull(index)?.takeIf { it.differsFrom(line.text) }
                            if (romanizedWords != null) {
                                LyricVoiceSlot(
                                    metrics = metrics,
                                    modifier =
                                        Modifier
                                            .revealBelow(romanizedReveal.progress)
                                            .offset(y = -metrics.subTuck)
                                            .graphicsLayer { alpha = SUB_LYRIC_ALPHA },
                                ) {
                                    PanelVoice(
                                        line = line.asSubLyricLine(romanizedWords),
                                        clock = clock,
                                        style = subStyle,
                                        isActive = isActive,
                                        sung = offset < 0,
                                        synced = isSynced,
                                        browsing = browsing,
                                        glowAlpha = 0f,
                                        glowRoom = 0.dp,
                                        dofBlur = blurDp,
                                        alignEnd = alignEnd,
                                        laneLocked = true,
                                        rise = false,
                                        pendingAlpha = pendingAlpha,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            val translatedWords =
                                translatedReveal.lines?.getOrNull(index)?.takeIf { it.differsFrom(line.text) }
                            if (translatedWords != null) {
                                LyricVoiceSlot(
                                    metrics = metrics,
                                    modifier =
                                        Modifier
                                            .revealBelow(translatedReveal.progress)
                                            .offset(y = -metrics.subTuck)
                                            .graphicsLayer { alpha = SUB_LYRIC_ALPHA },
                                ) {
                                    PanelVoice(
                                        line = line.asSubLyricLine(translatedWords),
                                        clock = clock,
                                        style = subStyle,
                                        isActive = isActive,
                                        sung = offset < 0,
                                        synced = isSynced,
                                        browsing = browsing,
                                        glowAlpha = 0f,
                                        glowRoom = 0.dp,
                                        dofBlur = blurDp,
                                        alignEnd = alignEnd,
                                        laneLocked = true,
                                        rise = false,
                                        pendingAlpha = pendingAlpha,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            line.background?.let { backing ->
                                val cleanBacking = backing.displayLine
                                val subBackingText =
                                    translatedBackingReveal.lines
                                        ?.getOrNull(index)
                                        ?.takeIf { it.differsFrom(cleanBacking.text) }
                                BackingVoice(
                                    backing = backing,
                                    subBackingText = subBackingText,
                                    subRevealProgress = translatedBackingReveal.progress,
                                    subStyle = subStyle,
                                    metrics = metrics,
                                    clock = clock,
                                    baseStyle = leadStyle,
                                    alignEnd = alignEnd,
                                    laneLocked = duet,
                                    synced = isSynced,
                                    isActive = isActive,
                                    browsing = browsing,
                                    sung = offset < 0,
                                    pendingAlpha = pendingAlpha,
                                    index = index,
                                    focusLine = focusLine,
                                    runDurationMs = currentRun.durationMs,
                                    reduceMotion = reduceMotion,
                                    dofBlur = blurDp,
                                )
                            }
                        }
                    }
                }
            }
            footerContent?.let { footer ->
                item {
                    val footerIndex = lines.size
                    Box(
                        modifier =
                            Modifier
                                .graphicsLayer {
                                    translationY = staggerTranslationY(footerIndex, focusLine, run, since.floatValue)
                                }.padding(horizontal = if (appleStyle) AppleMusicLyricPaddingX else 12.dp)
                                .alpha(if (appleStyle) FOOTER_ALPHA else 1f),
                    ) {
                        footer()
                    }
                }
            }
        }
    }
}

/**
 * Panel-wide reveal state for sub-lyrics (translation/romanization), ported from BitChord's
 * `SubLyricsReveal`: one `Animatable` drives every visible row's `revealBelow` layout/draw
 * without per-row animation overhead or recomposition.
 */
private class SubLyricsReveal(
    val progress: State<Float>,
    lines: State<List<String?>?>,
) {
    val lines: List<String?>? by lines
}

@Composable
private fun rememberSubLyricsReveal(
    target: List<String?>?,
    trackKey: Any?,
    reduceMotion: Boolean,
): SubLyricsReveal {
    val shown = remember(trackKey) { mutableStateOf(target) }
    val progress = remember(trackKey) { Animatable(if (target != null) 1f else 0f) }
    LaunchedEffect(target, trackKey, reduceMotion) {
        if (reduceMotion) {
            shown.value = target
            progress.snapTo(if (target != null) 1f else 0f)
            return@LaunchedEffect
        }
        if (shown.value != null && shown.value !== target && progress.value > 0f) {
            progress.animateTo(0f, tween(SUB_LYRIC_CLOSE_MS, easing = FastOutSlowInEasing))
        }
        if (target != null) {
            shown.value = target
            progress.animateTo(1f, tween(SUB_LYRIC_OPEN_MS, easing = LYRIC_EASING))
        } else {
            shown.value = null
        }
    }
    return remember(trackKey) { SubLyricsReveal(progress.asState(), shown) }
}

/**
 * Opens downward out of the lead line: height grows `0 -> placeable.height` while the words
 * slide down from behind the original (`-0.6 * height`) and fade in (`open^2`).
 */
private fun Modifier.revealBelow(progress: State<Float>): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val open = progress.value
        val height = (placeable.height * open).roundToInt().coerceAtLeast(0)
        layout(placeable.width, height) {
            placeable.placeWithLayer(0, 0) {
                translationY = -placeable.height * (1f - open) * 0.6f
                alpha = open * open
            }
        }
    }

/**
 * One voice of a lyric row: the sweep for word-synced lines, whole-line
 * lighting otherwise. The dim tail animates toward full white once sung
 * past; the lit copy is clipped to the sweep inside [SweptLyricLine].
 */
@Composable
private fun PanelVoice(
    line: LyricLine,
    clock: State<Long>,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    browsing: Boolean,
    glowAlpha: Float,
    glowRoom: Dp,
    dofBlur: Dp = 0.dp,
    alignEnd: Boolean,
    laneLocked: Boolean,
    rise: Boolean,
    pendingAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val voice = voiceStyle(style, line.text, alignEnd, laneLocked)
    if (line.isWordSynced && !browsing) {
        val tail by
            animateFloatAsState(
                targetValue = if (sung) 1f else pendingAlpha,
                label = "lyricTail",
            )
        SweptLyricLine(
            line = line,
            clock = clock,
            style = voice,
            dimAlpha = tail,
            modifier = modifier,
            glowAlpha = glowAlpha,
            glowRoom = glowRoom,
            dofBlur = dofBlur,
            feather = isActive,
            rise = rise,
            alignEnd = alignEnd,
            laneLocked = laneLocked,
        )
    } else {
        val lit by
            animateFloatAsState(
                targetValue = if (!synced || sung || isActive) 1f else pendingAlpha,
                label = "lyricLit",
            )
        // API 26-30 depth of field (#538 P4): same pre-blurred crossfade as
        // the swept branch; the row's live blur is a no-op there. The Text
        // style colour stays constant (full white) so the cached paint is
        // never transparent; both fades ride graphicsLayer alpha (draw).
        val liveBlur = isLiveRenderEffectBlurSupported()
        val wantsDof = dofBlur > 0.dp && !liveBlur
        val density = LocalDensity.current
        var plainLayout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
        var plainBitmap by remember(line) { mutableStateOf<ImageBitmap?>(null) }
        var plainRadiusPx by remember(line) { mutableIntStateOf(0) }
        LaunchedEffect(plainLayout, wantsDof, dofBlur) {
            val measured = plainLayout ?: return@LaunchedEffect
            if (wantsDof) {
                val radius = bitmapBlurRadiusPx(with(density) { dofBlur.toPx() })
                plainRadiusPx = radius
                plainBitmap = LyricsLineBlurCache.getOrBlurText(measured, radius)
            }
            // !wantsDof retains the bitmap: cross fades it out, then clears.
        }
        val cross by
            animateFloatAsState(
                targetValue = if (wantsDof && plainBitmap != null) 1f else 0f,
                animationSpec = tween(300),
                label = "plainDofCross",
            )
        LaunchedEffect(cross) {
            if (cross == 0f) {
                plainBitmap = null
                plainRadiusPx = 0
            }
        }
        Box(modifier = modifier) {
            Text(
                text = line.text,
                style = voice.copy(color = Color.White),
                overflow = TextOverflow.Clip,
                onTextLayout = { plainLayout = it },
                modifier = Modifier.graphicsLayer { alpha = lit * (1f - cross) },
            )
            val bmp = plainBitmap
            val measured = plainLayout
            if (bmp != null && measured != null) {
                val padDp = with(density) { (plainRadiusPx / 0.25f).toDp() }
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier =
                        Modifier
                            .offset(x = -padDp, y = -padDp)
                            .size(
                                with(density) { measured.size.width.toDp() } + padDp * 2,
                                with(density) { measured.size.height.toDp() } + padDp * 2,
                            ).graphicsLayer { alpha = lit * cross },
                )
            }
        }
    }
}

/**
 * Scales this style's font size and line height by [factor], leaving unspecified units
 * unspecified: arithmetic on an unspecified text unit throws, and the app typography sets
 * font sizes without line heights (#555).
 */
internal fun TextStyle.scaledFontUnits(factor: Float): TextStyle =
    copy(
        fontSize = if (fontSize.isSpecified) fontSize * factor else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * factor else lineHeight,
    )

/**
 * Shared layout metrics keeping lead, sub-lead, backing, and sub-backing aligned
 * on the same horizontal edges and glow headroom across both lyric renderers.
 */
@Immutable
private data class LyricLayoutMetrics(
    val glowRoom: Dp,
    val subTuck: Dp,
    val duetLaneInset: Dp,
    val subFontSize: androidx.compose.ui.unit.TextUnit,
    val subLineHeight: androidx.compose.ui.unit.TextUnit,
) {
    companion object {
        val AppleMusic =
            LyricLayoutMetrics(
                glowRoom = GLOW_ROOM,
                subTuck = SUB_LYRIC_TUCK,
                duetLaneInset = DUET_LANE,
                subFontSize = AppleMusicSubLineFontSize,
                subLineHeight = AppleMusicSubLineHeight,
            )
        val Classic =
            LyricLayoutMetrics(
                glowRoom = 0.dp,
                subTuck = 0.dp,
                duetLaneInset = DUET_LANE,
                subFontSize = AppleMusicSubLineFontSize,
                subLineHeight = AppleMusicSubLineHeight,
            )
    }
}

@Composable
private fun LyricVoiceSlot(
    metrics: LyricLayoutMetrics,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    start = metrics.glowRoom,
                    end = metrics.glowRoom,
                    bottom = metrics.glowRoom,
                ),
        content = content,
    )
}

/**
 * The answering vocal under its lead: smaller, a shade behind, opening ahead
 * of its first word and folding away after — see BitChord's backing reveal,
 * including optional translated sub-backing voice underneath.
 */
@Composable
private fun BackingVoice(
    backing: LyricLine,
    subBackingText: String?,
    subRevealProgress: State<Float>,
    subStyle: TextStyle,
    metrics: LyricLayoutMetrics,
    clock: State<Long>,
    baseStyle: TextStyle,
    alignEnd: Boolean,
    laneLocked: Boolean,
    synced: Boolean,
    isActive: Boolean,
    browsing: Boolean,
    sung: Boolean,
    pendingAlpha: Float,
    index: Int,
    focusLine: Int,
    runDurationMs: Int,
    reduceMotion: Boolean,
    dofBlur: Dp = 0.dp,
) {
    val clean = backing.displayLine
    val due by
        remember(clean, clock) {
            derivedStateOf {
                val now = clock.value
                now >= clean.timeMs - BACKING_LEAD_MS && now < clean.endMs
            }
        }
    val backingSung by
        remember(clean, clock) {
            derivedStateOf { clock.value >= clean.endMs }
        }
    val backingActive by
        remember(clean, clock) {
            derivedStateOf { clock.value in clean.animatesFromMs..clean.animatesUntilMs }
        }
    val wanted =
        !synced ||
            if (clean.isWordSynced) due else (isActive || index == focusLine)
    val openState: State<Float> =
        animateFloatAsState(
            targetValue = if (wanted) 1f else 0f,
            animationSpec =
                when {
                    reduceMotion -> {
                        snap()
                    }
                    wanted -> {
                        tween(durationMillis = BACKING_OPEN_MS, easing = LYRIC_EASING)
                    }
                    else -> {
                        tween(
                            BACKING_CLOSE_MS,
                            delayMillis = if (index < focusLine) runDurationMs else 0,
                            easing = FastOutSlowInEasing,
                        )
                    }
                },
            label = "backingOpen",
        )
    val backingStyle = baseStyle.scaledFontUnits(0.676f)
    Column(
        modifier =
            Modifier.revealBacking(
                progressProvider = { openState.value },
                alignEnd = alignEnd,
            ),
    ) {
        LyricVoiceSlot(
            metrics = metrics,
            modifier = Modifier.graphicsLayer { alpha = BACKING_ALPHA },
        ) {
            PanelVoice(
                line = clean,
                clock = clock,
                style = backingStyle,
                isActive = backingActive,
                sung = backingSung,
                synced = synced,
                browsing = browsing,
                glowAlpha = 0f,
                glowRoom = 0.dp,
                dofBlur = dofBlur,
                alignEnd = alignEnd,
                laneLocked = laneLocked,
                rise = false,
                pendingAlpha = UNSUNG_ALPHA,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (subBackingText != null) {
            LyricVoiceSlot(
                metrics = metrics,
                modifier =
                    Modifier
                        .revealBelow(subRevealProgress)
                        .offset(y = -metrics.subTuck)
                        .graphicsLayer { alpha = BACKING_ALPHA * SUB_LYRIC_ALPHA },
            ) {
                PanelVoice(
                    line = clean.asSubLyricLine(subBackingText),
                    clock = clock,
                    style =
                        subStyle.copy(
                            fontSize = SUB_BACKING_FONT_SIZE,
                            lineHeight = SUB_BACKING_LINE_HEIGHT,
                        ),
                    isActive = isActive,
                    sung = sung,
                    synced = synced,
                    browsing = browsing,
                    glowAlpha = 0f,
                    glowRoom = 0.dp,
                    dofBlur = dofBlur,
                    alignEnd = alignEnd,
                    laneLocked = laneLocked,
                    rise = false,
                    pendingAlpha = pendingAlpha,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Folds [progressProvider] (0..1) into height, downward slide, scale, and alpha
 * strictly in layout/layer phases so open/close causes zero recompositions.
 */
private fun Modifier.revealBacking(
    progressProvider: () -> Float,
    alignEnd: Boolean,
): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val open = progressProvider().coerceIn(0f, 1f)
        val height = (placeable.height * open).roundToInt().coerceAtLeast(0)
        if (height == 0 && open <= 0.001f) {
            layout(placeable.width, 0) {}
        } else {
            layout(placeable.width, height) {
                placeable.placeWithLayer(0, 0) {
                    transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0f)
                    val scale = BACKING_REST_SCALE + (1f - BACKING_REST_SCALE) * open
                    scaleX = scale
                    scaleY = scale
                    alpha = (open * 1.6f).coerceAtMost(1f)
                    translationY = -(1f - open) * (placeable.height * 0.18f)
                }
            }
        }
    }

/**
 * Instrumental dots row (#538 P3): three dots filling over the silence, one
 * third each, swelling open while the break plays. Height, scale and alpha
 * all ride the swell so a passing break leaves no hole in the list.
 */
@Composable
private fun GapRow(
    line: LyricLine,
    untilMs: Long,
    clock: State<Long>,
    isActive: Boolean,
    alpha: Float,
    blur: Dp,
    onClick: () -> Unit,
) {
    val gapFill by
        remember(line, untilMs, clock) {
            derivedStateOf {
                val now = clock.value
                when {
                    now <= line.timeMs -> 0f
                    now >= untilMs -> 1f
                    else -> GAP_RUNNING
                }
            }
        }
    val swell by
        animateFloatAsState(
            targetValue = if (isActive) 1f else 0f,
            animationSpec = tween(durationMillis = if (isActive) 400 else 350, easing = LYRIC_EASING),
            label = "gapSwell",
        )
    Box(
        modifier =
            Modifier
                .height((GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell)
                .clipToBounds(),
    ) {
        Box(
            modifier =
                Modifier
                    .sovereignBlur(blur, androidx.compose.ui.draw.BlurredEdgeTreatment.Unbounded)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
                    .padding(GLOW_ROOM)
                    .size(
                        width = GAP_DOT_SIZE * GAP_DOT_COUNT + GAP_DOT_GAP * (GAP_DOT_COUNT - 1),
                        height = GAP_DOT_SIZE,
                    ).graphicsLayer {
                        val scale = 0.76f + 0.24f * swell
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        this.alpha = alpha * swell
                    }.drawBehind {
                        val through =
                            if (gapFill == GAP_RUNNING) {
                                val span = (untilMs - line.timeMs).coerceAtLeast(1L)
                                ((clock.value - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
                            } else {
                                gapFill
                            }
                        val radius = GAP_DOT_SIZE.toPx() / 2f
                        for (dot in 0 until GAP_DOT_COUNT) {
                            val lit = (through * GAP_DOT_COUNT - dot).coerceIn(0f, 1f)
                            drawCircle(
                                color = Color.White.copy(alpha = 0.25f + 0.75f * lit),
                                radius = radius,
                                center =
                                    Offset(
                                        x = radius + dot * (GAP_DOT_SIZE.toPx() + GAP_DOT_GAP.toPx()),
                                        y = size.height / 2f,
                                    ),
                            )
                        }
                    },
        )
    }
}

/**
 * Loading shimmer (#538 P3, after BitChord's `LyricsSkeleton`): gradient bars
 * sweeping in the draw phase — zero recompositions per frame. Static under
 * reduced motion.
 */
@Composable
internal fun LyricsSkeleton(modifier: Modifier = Modifier) {
    val reduceMotion = LocalReduceMotion.current
    val sweep =
        remember {
            androidx.compose.animation.core
                .Animatable(0f)
        }
    LaunchedEffect(reduceMotion) {
        if (reduceMotion) {
            sweep.snapTo(0.4f)
        } else {
            while (true) {
                sweep.snapTo(0f)
                sweep.animateTo(1f, tween(SKELETON_PERIOD_MS, easing = LinearEasing))
            }
        }
    }

    BoxWithConstraints(modifier = modifier.padding(top = 40.dp)) {
        val columnWidth = maxWidth
        Column(
            verticalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(SKELETON_BLOCK_GAP),
        ) {
            for (block in SKELETON_BLOCKS) {
                Column(
                    verticalArrangement =
                        androidx.compose.foundation.layout.Arrangement
                            .spacedBy(SKELETON_LEADING),
                ) {
                    for (fraction in block) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth(fraction)
                                    .height(SKELETON_BAR)
                                    .clip(RoundedCornerShape(4.dp))
                                    .drawBehind {
                                        val full = columnWidth.toPx()
                                        val band = full * 0.45f
                                        val startX = -band + sweep.value * (full + band * 2f)
                                        drawRect(
                                            brush =
                                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                                    0f to Color.White.copy(alpha = 0.10f),
                                                    1f to Color.White.copy(alpha = 0.26f),
                                                    2f to Color.White.copy(alpha = 0.10f),
                                                    startX = startX,
                                                    endX = startX + band,
                                                ),
                                        )
                                    },
                        )
                    }
                }
            }
        }
    }
}

/** Per-row stagger lag off the shared handover clock, in draw-phase pixels. */
private fun staggerTranslationY(
    index: Int,
    focusLine: Int,
    run: ScrollRun,
    elapsedMs: Float,
): Float {
    val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
    val delay = behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
    if (delay <= 0f) return 0f
    val duration = run.durationMs.toFloat()
    if (duration <= 0f) return 0f
    val nowPhase = LYRIC_EASING.transform((elapsedMs / duration).coerceIn(0f, 1f))
    val lagPhase = LYRIC_EASING.transform(((elapsedMs - delay) / duration).coerceIn(0f, 1f))
    return run.delta * (nowPhase - lagPhase)
}

/**
 * Aligned translation texts for the render [lines]: nearest translated stamp
 * within 1000ms when synced, by index when not. Gaps never receive one.
 */
private fun buildTranslatedByLineIndex(
    lines: List<LyricLine>,
    translated: Lyrics?,
    synced: Boolean,
): List<String?> {
    val translatedLines = translated?.lines.orEmpty()
    if (translatedLines.isEmpty()) return List(lines.size) { null }
    if (!synced) {
        return lines.mapIndexed { index, _ ->
            translatedLines.getOrNull(index)?.words?.stripRichSyncTimestamps()
        }
    }
    val sorted =
        translatedLines
            .mapNotNull { line ->
                val ts = line.startTimeMs.toLongOrNull() ?: return@mapNotNull null
                ts to line.words.stripRichSyncTimestamps()
            }.sortedBy { it.first }
    if (sorted.isEmpty()) return List(lines.size) { null }
    return lines.map { line ->
        if (line.isGap) {
            null
        } else {
            var bestText: String? = null
            var bestDiff = Long.MAX_VALUE
            for ((ts, words) in sorted) {
                val diff = abs(ts - line.timeMs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestText = words
                }
            }
            if (bestDiff < 1000L) bestText else null
        }
    }
}

/**
 * Aligned translation texts for backing vocals (`line.background`) whose timestamps differ
 * from the lead line's timestamp, so separate translated backing lines render underneath.
 */
private fun buildTranslatedBackingByLineIndex(
    lines: List<LyricLine>,
    translated: Lyrics?,
    synced: Boolean,
): List<String?> {
    if (!synced) return List(lines.size) { null }
    val translatedLines = translated?.lines.orEmpty()
    if (translatedLines.isEmpty()) return List(lines.size) { null }
    val sorted =
        translatedLines
            .mapNotNull { line ->
                val ts = line.startTimeMs.toLongOrNull() ?: return@mapNotNull null
                ts to line.words.stripRichSyncTimestamps()
            }.sortedBy { it.first }
    if (sorted.isEmpty()) return List(lines.size) { null }
    return lines.map { line ->
        val backing = line.background
        if (backing == null || backing.timeMs == line.timeMs) {
            null
        } else {
            var bestText: String? = null
            var bestDiff = Long.MAX_VALUE
            for ((ts, words) in sorted) {
                val diff = abs(ts - backing.timeMs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestText = words
                }
            }
            if (bestDiff < 1000L) bestText else null
        }
    }
}

/**
 * Android's host for [FullscreenLyricsContent]: the page as a full-height bottom sheet. Desktop
 * hosts the same content in a full-window Popup instead (NowPlayingScreenContent).
 */
@ExperimentalMaterial3Api
@ExperimentalFoundationApi
@Composable
fun FullscreenLyricsSheet(
    sharedViewModel: SharedViewModel,
    navController: NavController,
    color: Color = Color(0xFF242424),
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    nowPlayingStyle: String,
    onDismiss: () -> Unit,
) {
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        )
    val coroutineScope = rememberCoroutineScope()
    // ModalBottomSheet caps its width at 640dp by default, which would squeeze the two-column
    // landscape layout into a centred strip on a phone turned sideways. Portrait keeps the default.
    val screenInfo = getScreenSizeInfo()
    val isLandscape = screenInfo.wDP > screenInfo.hDP

    ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
        },
        containerColor = Color.Black,
        contentColor = Color.Transparent,
        dragHandle = {},
        scrimColor = Color.Black.copy(alpha = .5f),
        sheetMaxWidth = if (isLandscape) Dp.Unspecified else BottomSheetDefaults.SheetMaxWidth,
        sheetState = sheetState,
        modifier =
            Modifier
                .fillMaxHeight(),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RectangleShape,
    ) {
        FullscreenLyricsContent(
            sharedViewModel = sharedViewModel,
            navController = navController,
            color = color,
            state = state,
            actions = actions,
            nowPlayingStyle = nowPlayingStyle,
            // A dismiss the page asks for itself slides the sheet away before it leaves
            // composition, instead of cutting it off mid-screen.
            onDismiss = {
                coroutineScope.launch {
                    sheetState.hide()
                    onDismiss()
                }
            },
        )
    }
}