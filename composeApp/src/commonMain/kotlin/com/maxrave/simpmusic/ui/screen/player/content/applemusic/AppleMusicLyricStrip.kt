package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import dev.weft.compose.WeftIdlePolicy
import dev.weft.compose.text.WeftPlayheadExtractor
import dev.weft.compose.text.WeftSweepSegments
import dev.weft.compose.text.WeftTextSweepStyle
import dev.weft.compose.text.weftTextSweep
import dev.weft.playhead.WeftPlayheadChannel
import dev.weft.playhead.WeftPlayheadLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.maxrave.simpmusic.ui.component.rememberLyricLayoutDirection
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps

/**
 * The line being sung, directly over the progress bar. Tapping it opens the Lyrics tab.
 *
 * Word-synced lyrics are lit as they are sung: the line is drawn twice, dim and bright, and the
 * bright copy is clipped to where the singer has got to. Clipping in the draw phase, off a playhead
 * carried forward on the frame clock, is what lets the light travel smoothly INSIDE a word — coloured
 * spans can only change a whole word at a time. Line-synced lyrics light the whole line at once.
 *
 * Before the first line starts the slot holds three dots rather than nothing, so an intro does not
 * leave a gap between the title and the bar.
 *
 * Always one line tall, empty or not, so the controls below it never move when a line ends or a
 * track has no synced lyrics.
 */
@Composable
internal fun AppleMusicLyricStrip(
    state: NowPlayingContentState,
    typography: AppleMusicTypography,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lyrics = state.screenData.lyricsData?.lyrics
    val syncType = lyrics?.syncType
    val synced = lyrics?.lines != null && syncType != null && syncType != "UNSYNCED"
    val richSynced = synced && syncType == "RICH_SYNCED"
    val currentLyricLineIndex by state.currentLyricLineIndexFlow.collectAsStateWithLifecycle()
    // The index is -1 only until the first line starts: once a line has been reached it is held
    // until the next one, and the last is held to the end of the track.
    val line = if (synced) lyrics.lines?.getOrNull(currentLyricLineIndex) else null

    AnimatedContent(
        // Keyed on the line itself: the index alone would miss a lyrics swap that lands on the same
        // index, and the text alone would merge two identical lines sung back to back.
        targetState =
            when {
                line != null -> StripContent.Sung(line)
                synced -> StripContent.Waiting
                else -> null
            },
        transitionSpec = {
            // The new line rises into place as the old one rises away, a third of a line each way —
            // the direction lyrics travel in the Lyrics tab, so the two read as the same motion.
            val enter =
                fadeIn(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) { (it * 0.35f).toInt() }
            val exit =
                fadeOut(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) { -(it * 0.35f).toInt() }
            (enter togetherWith exit).using(SizeTransform(clip = false))
        },
        label = "appleMusicLyricStrip",
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(
                    enabled = synced,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ),
    ) { shown ->
        val lineText = (shown as? StripContent.Sung)?.line?.displayText().orEmpty()
        val lineDirection = rememberLyricLayoutDirection(lineText)
        CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                // Every branch starts from a one-line Text, which is what keeps the slot the same height.
                when (shown) {
                    is StripContent.Sung -> {
                        val parsed =
                            remember(shown.line, richSynced) {
                                if (richSynced) parseRichSyncWords(shown.line.words, shown.line.startTimeMs, shown.line.endTimeMs) else null
                            }
                        if (parsed != null && state.playheadChannel != null) {
                            SweptLine(
                                parsed = parsed,
                                playheadChannel = state.playheadChannel,
                                lyricsOffsetMs = state.lyricsOffsetMs,
                                typography = typography,
                            )
                        } else {
                            StripText(text = shown.line.displayText(), typography = typography)
                        }
                    }

                    StripContent.Waiting -> {
                        StripText(text = "", typography = typography)
                        WaitingDots()
                    }

                    null -> StripText(text = "", typography = typography)
                }
            }
        }
    }
}

// What the strip is showing: a line being sung, or the wait before the first one.
private sealed interface StripContent {
    data class Sung(
        val line: Line,
    ) : StripContent

    data object Waiting : StripContent
}

@Composable
private fun StripText(
    text: String,
    typography: AppleMusicTypography,
) {
    Text(
        text = text,
        style = typography.lyricStrip.copy(textDirection = TextDirection.ContentOrLtr),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately),
    )
}

// Three dots in a row, centred on the line's height by the Box around them.
@Composable
private fun WaitingDots() {
    Row(horizontalArrangement = Arrangement.spacedBy(WAITING_DOT_GAP)) {
        repeat(3) {
            Box(modifier = Modifier.size(WAITING_DOT_SIZE).clip(CircleShape).background(UNSUNG))
        }
    }
}

@Composable
private fun SweptLine(
    parsed: ParsedRichSyncLine,
    playheadChannel: WeftPlayheadChannel,
    lyricsOffsetMs: Long,
    typography: AppleMusicTypography,
) {
    val text = remember(parsed) { parsed.words.joinToString(" ") { it.text } }
    val segments =
        remember(parsed) {
            val words = parsed.words
            val n = words.size
            val startChars = IntArray(n)
            val endChars = IntArray(n)
            val startMs = LongArray(n)
            val endMs = LongArray(n)
            var cursor = 0
            for (i in 0 until n) {
                val w = words[i]
                startChars[i] = cursor
                endChars[i] = cursor + w.text.length
                cursor += w.text.length + 1
                startMs[i] = w.startTimeMs
                endMs[i] =
                    words.getOrNull(i + 1)?.startTimeMs
                        ?: parsed.lineEndTimeMs.takeIf { it != Long.MAX_VALUE && it > w.startTimeMs }
                        ?: (w.startTimeMs + LAST_WORD_FALLBACK_MS)
            }
            WeftSweepSegments(startChars, endChars, startMs, endMs)
        }
    val reader = remember(playheadChannel) { playheadChannel.createReader() }
    DisposableEffect(reader) {
        onDispose { (reader as? AutoCloseable)?.close() }
    }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val baseStyle = typography.lyricStrip.copy(textDirection = TextDirection.ContentOrLtr)
    val sweepStyle =
        remember(baseStyle, density) {
            WeftTextSweepStyle(
                unsungColor = UNSUNG,
                sungColor = baseStyle.color.takeIf { it != Color.Unspecified } ?: Color.White,
                verticalClipPadPx = with(density) { 4.dp.toPx() },
                featherWidthPx = with(density) { 8.dp.toPx() },
            )
        }
    var latestOffsetMs = lyricsOffsetMs
    val playheadExtractor =
        remember {
            WeftPlayheadExtractor { _, ints, out ->
                val posLo = ints.get(0).toLong() and 0xFFFF_FFFFL
                val posHi = ints.get(1).toLong() shl 32
                val rawPosMs = posLo or posHi
                val flags = ints.get(5)
                val speed = Float.fromBits(ints.get(4))
                out.positionMs = (rawPosMs - latestOffsetMs).coerceAtLeast(0L)
                out.playbackRate = if (WeftPlayheadLayout.isPlaying(flags)) speed else 0f
            }
        }
    val layoutResult =
        remember(text, baseStyle) {
            textMeasurer.measure(
                text = AnnotatedString(text),
                style = baseStyle,
                maxLines = 1,
                softWrap = false,
                constraints = Constraints(),
            )
        }
    Box(modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)) {
        Spacer(
            modifier =
                Modifier
                    .size(
                        width = with(density) { layoutResult.size.width.toDp() },
                        height = with(density) { layoutResult.size.height.toDp() },
                    ).weftTextSweep(
                        reader = reader,
                        layoutResult = layoutResult,
                        segments = segments,
                        style = sweepStyle,
                        idlePolicy = WeftIdlePolicy.AutoPark(idleFrames = 12, wakeChannel = playheadChannel),
                        extractPlayhead = playheadExtractor,
                    ),
        )
    }
}

private fun Line.displayText(): String = words.stripRichSyncTimestamps()

// The unsung part of a word-synced line: present enough to read ahead, clearly not lit yet.
private val UNSUNG = Color.White.copy(alpha = 0.45f)

private val WAITING_DOT_SIZE = 5.dp
private val WAITING_DOT_GAP = 4.dp

// Line change: long enough to read as travel, short enough that fast lines do not queue.
private const val LINE_CHANGE_MS = 340

// A line's end time is often absent; the last word is then given this long to light.
private const val LAST_WORD_FALLBACK_MS = 600L
