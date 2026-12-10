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
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.maxrave.simpmusic.ui.component.rememberLyricLayoutDirection
import com.maxrave.simpmusic.ui.component.rememberSweepPlayhead
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.instrumental
import simpmusic.composeapp.generated.resources.lyrics_intro_lines

/**
 * The line being sung, directly over the progress bar. Tapping it opens the Lyrics tab.
 *
 * Word-synced lyrics are lit as they are sung: the line is drawn twice, dim and bright, and the
 * bright copy is clipped to where the singer has got to. Clipping in the draw phase, off a playhead
 * carried forward on the frame clock, is what lets the light travel smoothly INSIDE a word — coloured
 * spans can only change a whole word at a time. Line-synced lyrics light the whole line at once.
 *
 * Before the first sung line starts the slot shows a playful intro line from BitChord's
 * `lyrics_intro_lines` (and "Instrumental" during mid-song breaks) so an intro never leaves a
 * blank gap between the title and the bar.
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
    val timelineState by state.timelineFlow.collectAsStateWithLifecycle()
    val stripKind = resolveLyricStripKind(lyrics?.lines, synced, currentLyricLineIndex)
    val sungLine = (stripKind as? LyricStripKind.Sung)?.line

    val playhead =
        rememberSweepPlayhead(
            rawMs = timelineState.current - state.lyricsOffsetMs,
            running = sungLine != null && richSynced,
            isPlaying = state.controllerState.isPlaying,
        )

    val trackKey = state.screenData.videoId ?: state.screenData.nowPlayingTitle
    val introLines = stringArrayResource(Res.array.lyrics_intro_lines)
    val introLine = remember(trackKey) { introLines.random() }
    val instrumentalLabel = stringResource(Res.string.instrumental)

    AnimatedContent(
        // Keyed on the line itself: the index alone would miss a lyrics swap that lands on the same
        // index, and the text alone would merge two identical lines sung back to back.
        targetState =
            when (stripKind) {
                is LyricStripKind.Sung -> StripContent.Sung(stripKind.line)
                LyricStripKind.Intro -> StripContent.Placeholder(introLine)
                LyricStripKind.Instrumental -> StripContent.Placeholder(instrumentalLabel)
                LyricStripKind.Empty -> null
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
        val lineText =
            when (shown) {
                is StripContent.Sung -> shown.line.displayText()
                is StripContent.Placeholder -> shown.text
                null -> ""
            }
        val lineDirection = rememberLyricLayoutDirection(lineText)
        val chrome = LocalPlayerChrome.current
        CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                // Every branch starts from a one-line Text, which is what keeps the slot the same height.
                when (shown) {
                    is StripContent.Sung -> {
                        val parsed =
                            remember(shown.line, richSynced) {
                                if (richSynced) parseRichSyncWords(shown.line.words, shown.line.startTimeMs, shown.line.endTimeMs) else null
                            }
                        if (parsed != null) {
                            SweptLine(parsed = parsed, playhead = playhead, typography = typography)
                        } else {
                            StripText(text = shown.line.displayText(), typography = typography)
                        }
                    }

                    is StripContent.Placeholder -> {
                        StripText(
                            text = shown.text,
                            typography = typography,
                            color = chromeWhite(0.55f),
                            modifier = Modifier.additiveChrome(chrome),
                        )
                    }

                    null -> StripText(text = "", typography = typography)
                }
            }
        }
    }
}

/** Pure state decision for [AppleMusicLyricStrip]: sung line, pre-vocal intro, mid-song break, or empty. */
internal sealed interface LyricStripKind {
    data class Sung(
        val line: Line,
    ) : LyricStripKind

    data object Intro : LyricStripKind

    data object Instrumental : LyricStripKind

    data object Empty : LyricStripKind
}

internal fun resolveLyricStripKind(
    lines: List<Line>?,
    synced: Boolean,
    currentIndex: Int,
): LyricStripKind {
    if (!synced || lines.isNullOrEmpty()) return LyricStripKind.Empty
    val firstSung = lines.indexOfFirst { it.words.stripRichSyncTimestamps().isNotBlank() }
    val current = lines.getOrNull(currentIndex)
    return when {
        current == null || current.words.stripRichSyncTimestamps().isBlank() ->
            if (firstSung >= 0 && currentIndex < firstSung) LyricStripKind.Intro else LyricStripKind.Instrumental
        else -> LyricStripKind.Sung(current)
    }
}

// What the strip is showing: a line being sung, or an intro / instrumental note.
private sealed interface StripContent {
    data class Sung(
        val line: Line,
    ) : StripContent

    data class Placeholder(
        val text: String,
    ) : StripContent
}

@Composable
private fun StripText(
    text: String,
    typography: AppleMusicTypography,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val baseStyle =
        if (color != Color.Unspecified) {
            typography.lyricStrip.copy(color = color, textDirection = TextDirection.ContentOrLtr)
        } else {
            typography.lyricStrip.copy(textDirection = TextDirection.ContentOrLtr)
        }
    Text(
        text = text,
        style = baseStyle,
        maxLines = 1,
        softWrap = false,
        modifier = modifier.basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately),
    )
}

@Composable
private fun SweptLine(
    parsed: ParsedRichSyncLine,
    playhead: State<Long>,
    typography: AppleMusicTypography,
) {
    // The words joined the way the line is shown, with each word's character range kept, so the
    // playhead can be turned into an x position on the laid-out text.
    val text = remember(parsed) { parsed.words.joinToString(" ") { it.text } }
    val ranges =
        remember(parsed) {
            var start = 0
            parsed.words.map { word ->
                val range = start until start + word.text.length
                start += word.text.length + 1
                range
            }
        }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    // The marquee sits on the Box, not on each Text, so the dim and bright copies scroll as one and
    // the sweep stays over the word it belongs to.
    Box(modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, animationMode = MarqueeAnimationMode.Immediately)) {
        Text(
            text = text,
            style = typography.lyricStrip.copy(color = UNSUNG, textDirection = TextDirection.ContentOrLtr),
            maxLines = 1,
            softWrap = false,
            onTextLayout = { layout = it },
        )
        Text(
            text = text,
            style = typography.lyricStrip.copy(textDirection = TextDirection.ContentOrLtr),
            maxLines = 1,
            softWrap = false,
            modifier =
                Modifier.drawWithContent {
                    val measured = layout ?: return@drawWithContent
                    val sweepX = sweepX(parsed, ranges, measured, playhead.value) ?: return@drawWithContent
                    if (measured.getParagraphDirection(0) == ResolvedTextDirection.Rtl) {
                        clipRect(left = sweepX) { this@drawWithContent.drawContent() }
                    } else {
                        clipRect(right = sweepX) { this@drawWithContent.drawContent() }
                    }
                },
        )
    }
}

// Where the light has got to: every word already sung, plus the part of the current one its own
// duration says has gone by. A word runs until the next one starts; the last runs to the line's end.
private fun sweepX(
    parsed: ParsedRichSyncLine,
    ranges: List<IntRange>,
    layout: TextLayoutResult,
    positionMs: Long,
): Float? {
    val words = parsed.words
    val current = words.indexOfLast { it.startTimeMs <= positionMs }
    if (current < 0) return null
    val range = ranges[current]
    val startMs = words[current].startTimeMs
    val endMs =
        words.getOrNull(current + 1)?.startTimeMs
            ?: parsed.lineEndTimeMs.takeIf { it != Long.MAX_VALUE && it > startMs }
            ?: (startMs + LAST_WORD_FALLBACK_MS)
    val progress = ((positionMs - startMs).toFloat() / (endMs - startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
    val lastIndex = (layout.layoutInput.text.length).coerceAtLeast(1)
    val left = layout.getHorizontalPosition(range.first.coerceIn(0, lastIndex), usePrimaryDirection = true)
    val right = layout.getHorizontalPosition((range.last + 1).coerceIn(0, lastIndex), usePrimaryDirection = true)
    return left + (right - left) * progress
}

private fun Line.displayText(): String = words.stripRichSyncTimestamps()

// The unsung part of a word-synced line: present enough to read ahead, clearly not lit yet.
private val UNSUNG = Color.White.copy(alpha = 0.45f)

// Line change: long enough to read as travel, short enough that fast lines do not queue.
private const val LINE_CHANGE_MS = 340

// A line's end time is often absent; the last word is then given this long to light.
private const val LAST_WORD_FALLBACK_MS = 600L
