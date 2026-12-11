package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.maxrave.simpmusic.ui.component.SweptLyricLine
import com.maxrave.simpmusic.ui.component.rememberLyricLayoutDirection
import com.maxrave.simpmusic.ui.screen.player.content.skipWhenCollapsed
import com.maxrave.simpmusic.ui.component.rememberSweepPlayheadState
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.Instrumental
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.instrumental
import simpmusic.composeapp.generated.resources.lyrics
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
 * Row anatomy is BitChord's `CurrentLyricLine` kang: an instrumental glyph appears dynamically
 * through intro/break/unsynced states, the text slot hugs its content (`weight(1f, fill = false)`),
 * and a disclosure chevron trails the text — so the chevron shifts with lyric length and glides as
 * the slot width animates. Each sung line also carries BitChord's remaining-time fade: it leaves
 * already faded (see [lyricStripLineAlpha]) while the arriving line slides in at full strength.
 * Long lines ellipsize in the strip (no marquee).
 *
 * Source parity: when the ladder's render lines are present the strip resolves
 * from them (backing vocals are nested inside their lead there, so they can
 * never become strip-current — BitChord leaves the answering vocal off the
 * strip entirely; the panel draws it). Domain lines are the fallback for
 * cached sheets, where backing was flattened at map time and can still surface.
 *
 * Always one line tall, empty or not, so the controls below it never move when a line ends or a
 * track has no synced lyrics at all (blank slot, no glyph, no chevron).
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
    // State-fed raw playhead (#587): the strip root never reads the 50ms timeline directly; the
    // sweep engine observes this derived state from its snapshot/frame contexts only.
    val timelineState =
        remember(state.timelineFlow, state.isSheetCollapsed) {
            state.timelineFlow.skipWhenCollapsed(state.isSheetCollapsed)
        }.collectAsStateWithLifecycle(initialValue = state.timelineFlow.value)
    val rawMsState =
        remember(timelineState, state.lyricsOffsetMs) {
            derivedStateOf { timelineState.value.current - state.lyricsOffsetMs }
        }
    val domainKind = resolveLyricStripKind(lyrics?.lines, synced, currentLyricLineIndex)
    val sungLine = (domainKind as? LyricStripKind.Sung)?.line
    val renderLines = state.screenData.lyricsData?.lyricLines

    // Runs for any sung line, not only word-synced ones: line-synced lines read
    // the same playhead for their remaining-time fade in the draw phase, and
    // the render-model path derives its lead index from it.
    val playhead =
        rememberSweepPlayheadState(
            rawState = rawMsState,
            running = sungLine != null || renderLines?.any { it.timeMs > 0L } == true,
            isPlaying = state.controllerState.isPlaying,
            // Parked while the sheet is collapsed (#587): the engine holds position and resumes
            // from the live report on expand, so the sweep never ticks hidden surfaces.
            active = !state.isSheetCollapsed,
        )

    // Render-model parity path: leads only, backing nested away. Derived so
    // per-frame playhead ticks only recompose the strip when the lead changes.
    // Read into a plain local: smart casts do not apply to delegated properties.
    val stripKindState = remember(renderLines, domainKind) {
        derivedStateOf {
            if (renderLines != null) {
                resolveRenderLyricStripKind(renderLines, playhead.value) ?: domainKind
            } else {
                domainKind
            }
        }
    }
    val stripKind = stripKindState.value

    val trackKey = state.videoId ?: state.screenData.nowPlayingTitle
    val introLines = stringArrayResource(Res.array.lyrics_intro_lines)
    val introLine = remember(trackKey) { introLines.random() }
    val instrumentalLabel = stringResource(Res.string.instrumental)
    val lyricsLabel = stringResource(Res.string.lyrics)
    val chrome = LocalPlayerChrome.current

    val stripText =
        when (stripKind) {
            is LyricStripKind.Sung -> stripKind.line.displayText()
            is LyricStripKind.RenderSung -> stripKind.line.text
            LyricStripKind.Intro -> introLine
            LyricStripKind.Instrumental -> instrumentalLabel
            LyricStripKind.Unsynced -> lyricsLabel
            LyricStripKind.Empty -> ""
        }
    val stripDirection = rememberLyricLayoutDirection(stripText)
    val stripRtl = stripDirection == LayoutDirection.Rtl

    CompositionLocalProvider(LocalLayoutDirection provides stripDirection) {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clickable(
                        enabled = stripKind !is LyricStripKind.Empty,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    ).padding(horizontal = 20.dp, vertical = 4.dp),
            // No explicit arrangement: the provider's LayoutDirection already
            // mirrors the row (Start = right in RTL); forcing End under an RTL
            // provider would pin RTL lines to the left edge instead.
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (stripKind is LyricStripKind.Intro || stripKind is LyricStripKind.Instrumental || stripKind is LyricStripKind.Unsynced) {
                Icon(
                    imageVector = SimpIcons.Instrumental,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            AnimatedContent(
                // Keyed on the line itself: the index alone would miss a lyrics swap that lands on the same
                // index, and the text alone would merge two identical lines sung back to back.
                targetState =
                    when (stripKind) {
                        is LyricStripKind.Sung -> StripContent.Sung(stripKind.line)
                        is LyricStripKind.RenderSung ->
                            StripContent.RenderSung(
                                line = stripKind.line,
                                index = stripKind.index,
                                // Captured now (provider-stated end first, then the
                                // next lead's start) so the exiting line's fade keeps
                                // its own window across a track/lyrics swap instead
                                // of re-deriving it from the new track's lines.
                                endMs =
                                    stripKind.line.sungUntilMs
                                        ?: renderLines?.getOrNull(stripKind.index + 1)?.timeMs
                                        ?: (stripKind.line.timeMs + 4_000L),
                            )
                        LyricStripKind.Intro -> StripContent.Placeholder(introLine)
                        LyricStripKind.Instrumental -> StripContent.Placeholder(instrumentalLabel)
                        LyricStripKind.Unsynced -> StripContent.Placeholder(lyricsLabel, dimmed = false)
                        LyricStripKind.Empty -> null
                    },
                transitionSpec = {
                    // The arriving line is not faded in: each line's own remaining-time fade
                    // (below) has already taken the old line down, so the new one slides
                    // straight up at full strength. Width animates so the trailing chevron
                    // glides instead of jumping between lines of different lengths.
                    val enter =
                        slideInVertically(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) { (it * 0.35f).toInt() }
                    val exit =
                        fadeOut(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) +
                            slideOutVertically(tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing)) { -(it * 0.35f).toInt() }
                    (enter togetherWith exit).using(
                        SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ -> tween(LINE_CHANGE_MS, easing = FastOutSlowInEasing) },
                        ),
                    )
                },
                label = "appleMusicLyricStrip",
                modifier = Modifier.weight(1f, fill = false),
            ) { shown ->
                when (shown) {
                    is StripContent.Sung -> {
                        val parsed =
                            remember(shown.line, richSynced) {
                                if (richSynced) parseRichSyncWords(shown.line.words, shown.line.startTimeMs, shown.line.endTimeMs) else null
                            }
                        val startMs = shown.line.startTimeMs.toLongOrNull() ?: 0L
                        val endMs =
                            parsed?.lineEndTimeMs?.takeIf { it != Long.MAX_VALUE && it > startMs }
                                ?: shown.line.endTimeMs.toLongOrNull()?.takeIf { it > startMs }
                                ?: (startMs + 4_000L)
                        val fading =
                            Modifier.graphicsLayer {
                                alpha = lyricStripLineAlpha(startMs, endMs, playhead.value)
                            }
                        if (parsed != null) {
                            Box(modifier = fading) {
                                SweptLine(parsed = parsed, playhead = playhead, typography = typography)
                            }
                        } else {
                            StripText(text = shown.line.displayText(), typography = typography, modifier = fading)
                        }
                    }

                    is StripContent.RenderSung -> {
                        // Lead only: the answering vocal nested in `background` is
                        // panel-only (BitChord strip policy) and never drawn here.
                        val startMs = shown.line.timeMs
                        val fading =
                            Modifier.graphicsLayer {
                                alpha = lyricStripLineAlpha(startMs, shown.endMs, playhead.value)
                            }
                        if (shown.line.isWordSynced) {
                            Box(modifier = fading) {
                                SweptLyricLine(
                                    line = shown.line,
                                    clock = playhead,
                                    style = typography.lyricStrip,
                                    dimAlpha = UNSUNG_ALPHA_STRIP,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    feather = true,
                                    rise = false,
                                )
                            }
                        } else {
                            StripText(text = shown.line.text, typography = typography, modifier = fading)
                        }
                    }

                    is StripContent.Placeholder -> {
                        if (shown.dimmed) {
                            StripText(
                                text = shown.text,
                                typography = typography,
                                color = chromeWhite(0.55f),
                                modifier = Modifier.additiveChrome(chrome),
                            )
                        } else {
                            StripText(text = shown.text, typography = typography)
                        }
                    }

                    null -> StripText(text = "", typography = typography)
                }
            }
            if (stripKind !is LyricStripKind.Empty) {
                Spacer(Modifier.width(6.dp))
                // Disclosure hint: this strip opens the full lyrics screen. It trails the
                // hug-content text slot, so it shifts with lyric length (mirrored in RTL).
                Icon(
                    imageVector = SimpIcons.ArrowForwardIos,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.5f),
                    modifier =
                        Modifier.size(14.dp).graphicsLayer {
                            if (stripRtl) scaleX = -1f
                        },
                )
            }
        }
    }
}

/** Pure state decision for [AppleMusicLyricStrip]: sung line, pre-vocal intro, mid-song break, unsynced, or empty. */
internal sealed interface LyricStripKind {
    data class Sung(
        val line: Line,
    ) : LyricStripKind

    /** Ladder render-model lead (parity path); [index] is its lead-list position, for fade end lookup. */
    data class RenderSung(
        val line: LyricLine,
        val index: Int,
    ) : LyricStripKind

    data object Intro : LyricStripKind

    data object Instrumental : LyricStripKind

    /** Lyrics exist but carry no timing: the strip offers to open them instead of sitting blank. */
    data object Unsynced : LyricStripKind

    data object Empty : LyricStripKind
}

internal fun resolveLyricStripKind(
    lines: List<Line>?,
    synced: Boolean,
    currentIndex: Int,
): LyricStripKind {
    if (lines.isNullOrEmpty()) return LyricStripKind.Empty
    if (!synced) return LyricStripKind.Unsynced
    val firstSung = lines.indexOfFirst { it.words.stripRichSyncTimestamps().isNotBlank() }
    val current = lines.getOrNull(currentIndex)
    return when {
        current == null || current.words.stripRichSyncTimestamps().isBlank() ->
            if (firstSung >= 0 && currentIndex < firstSung) LyricStripKind.Intro else LyricStripKind.Instrumental
        else -> LyricStripKind.Sung(current)
    }
}

/**
 * Strip kind from ladder render lines (parity path), or null when there are
 * none worth resolving (caller falls back to the domain picker). Leads only:
 * a line's [LyricLine.background] is nested inside it and can never become
 * strip-current, and a lead gap resolves Instrumental even while its backing
 * vocal is sounding — BitChord's strip policy. [nowMs] is the steered
 * playhead, so the lead index tracks the frame clock like BitChord's strip.
 */
internal fun resolveRenderLyricStripKind(
    lines: List<LyricLine>?,
    nowMs: Long,
): LyricStripKind? {
    if (lines.isNullOrEmpty()) return null
    if (lines.none { it.timeMs > 0L }) return LyricStripKind.Unsynced
    val index = lines.indexOfLast { it.timeMs <= nowMs }
    val current = lines.getOrNull(index)
    val firstSung = lines.indexOfFirst { !it.isGap }
    return when {
        current == null || current.isGap ->
            if (firstSung >= 0 && index < firstSung) LyricStripKind.Intro else LyricStripKind.Instrumental
        else -> LyricStripKind.RenderSung(current, index)
    }
}

/**
 * BitChord strip fade: the line leaving the strip fades over the last fraction
 * of its own duration (clamped), the arriving line starts at full strength.
 * [LYRIC_STRIP_FULL_ALPHA] at and before the fade window, 0 once the next line
 * is due. Pure so the window math is pinned by test.
 */
internal fun lyricStripLineAlpha(
    startMs: Long,
    endMs: Long,
    nowMs: Long,
): Float {
    val fade = ((endMs - startMs).toFloat() * LYRIC_FADE_FRACTION).coerceIn(LYRIC_FADE_MIN_MS, LYRIC_FADE_MAX_MS)
    val remaining = (endMs - nowMs).toFloat()
    return LYRIC_STRIP_FULL_ALPHA * (remaining / fade).coerceIn(0f, 1f)
}

// What the strip is showing: a line being sung, or an intro / instrumental / unsynced note.
private sealed interface StripContent {
    data class Sung(
        val line: Line,
    ) : StripContent

    data class RenderSung(
        val line: LyricLine,
        val index: Int,
        /** Fade end captured at target creation (see the targetState branch). */
        val endMs: Long,
    ) : StripContent

    data class Placeholder(
        val text: String,
        /** Intro/instrumental copy dims under bumper; the unsynced label stays full-strength. */
        val dimmed: Boolean = true,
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
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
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
    Box {
        Text(
            text = text,
            style = typography.lyricStrip.copy(color = UNSUNG, textDirection = TextDirection.ContentOrLtr),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout = it },
        )
        Text(
            text = text,
            style = typography.lyricStrip.copy(textDirection = TextDirection.ContentOrLtr),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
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
// BitChord's strip value (UNSUNG_ALPHA_STRIP); the full panel keeps its own dimming.
private const val UNSUNG_ALPHA_STRIP = 0.55f

private val UNSUNG = Color.White.copy(alpha = UNSUNG_ALPHA_STRIP)

// Line change: long enough to read as travel, short enough that fast lines do not queue.
private const val LINE_CHANGE_MS = 340

// A line's end time is often absent; the last word is then given this long to light.
private const val LAST_WORD_FALLBACK_MS = 600L

// Remaining-time fade window (BitChord LYRIC_FADE_*): fraction of the line's own
// duration, clamped, at the strip's full-strength alpha.
private const val LYRIC_FADE_FRACTION = 0.28f
private const val LYRIC_FADE_MIN_MS = 160f
private const val LYRIC_FADE_MAX_MS = 700f
private const val LYRIC_STRIP_FULL_ALPHA = 0.78f
