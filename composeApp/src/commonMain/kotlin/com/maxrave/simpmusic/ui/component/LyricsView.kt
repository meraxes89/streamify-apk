package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.core.Animatable
import dev.weft.WeftAtomicWakeChannel
import dev.weft.compose.WeftFrameHub
import dev.weft.compose.WeftIdlePolicy
import dev.weft.compose.rememberWeftFrameHub
import dev.weft.compose.rememberWeftSlotChannel
import dev.weft.compose.text.WeftGlowPalette
import dev.weft.compose.text.WeftPlayheadExtractor
import dev.weft.compose.text.WeftSweepSegments
import dev.weft.compose.text.WeftTextSweepStyle
import dev.weft.compose.text.weftTextSweep
import dev.weft.compose.threshold.WeftDiscreteIntEffect
import dev.weft.compose.threshold.WeftIndexExtractor
import dev.weft.compose.threshold.WeftTieBreak
import dev.weft.compose.threshold.WeftTimestampIndex
import dev.weft.compose.threshold.rememberWeftDiscreteInt
import dev.weft.playhead.WeftPlayheadChannel
import dev.weft.playhead.WeftPlayheadLayout
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.data.model.lyrics.RomanizationDictionaryState
import com.maxrave.domain.data.model.lyrics.RomanizationLanguage
import com.maxrave.domain.repository.LyricsRomanizerRepository
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.expect.ui.isSovereignBlurAllowed
import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps
import org.koin.compose.koinInject
import androidx.navigation.NavController
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.simpmusic.extension.LyricsStagger
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.extension.animateScrollAndAnchorItemTop
import com.maxrave.simpmusic.extension.animateScrollAndCentralizeItem
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import java.text.Bidi
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.min
import kotlin.math.max

private const val TAG = "LyricsView"

// A rich-synced line followed by a silence at least this long gets a row of dots standing in for
// the instrumental, the way Apple Music marks one. Rich sync only: it is the one format that knows
// where a line actually STOPS, so it is the one format that can tell a real pause from a line whose
// end time was never written down.
private const val INTERLUDE_MIN_GAP_MS = 3_000L

// Three dots, each owning an equal third of the silence: the first fills over the first third, and
// the row is full exactly as the next line begins.
private const val INTERLUDE_DOT_COUNT = 3
private const val INTERLUDE_DOT = "\u2022"

// Emphasis maths ported from AMLL (applemusic-like-lyrics),
// packages/core/src/lyric-player/dom/lyric-line.ts -> initEmphasizeAnimation. Kept to its exact
// constants rather than re-derived: the shape of these curves IS the effect.
//
// The key part is the exponent switch. Below the reference duration the strength is CUBED, so a
// half-second word gets almost nothing; above it the strength is a SQUARE ROOT, so a very long
// note grows but flattens out. A linear ramp — which is what a first guess produces — makes every
// ordinary word shimmer and every held note underwhelming, i.e. exactly backwards.
private const val EMP_AMOUNT_REF_MS = 2000f
private const val EMP_BLUR_REF_MS = 3000f
private const val EMP_MIN_DURATION_MS = 1000f
private const val EMP_AMOUNT_GAIN = 0.6f
private const val EMP_BLUR_GAIN = 0.5f
private const val EMP_AMOUNT_CAP = 1.2f
private const val EMP_BLUR_CAP = 0.8f
// AMLL leans on the LAST word of a line — that is where a singer holds, so it earns extra.
private const val EMP_LAST_WORD_AMOUNT = 1.6f
private const val EMP_LAST_WORD_BLUR = 1.5f
// Both are fractions of the font size (AMLL expresses them in `em`), never fixed dp.
private const val EMP_SCALE_EM = 0.1f
private const val EMP_RISE_EM = 0.025f
private const val EMP_GLOW_RADIUS_EM = 0.3f

// The bloom every sung word carries; a held word replaces this with AMLL's larger emphasis glow.
// The flare on the word currently being sung. Bright, because it marks one word out of a line
// rather than washing over the whole sung half.
// The provider caption under the lyrics: quiet enough to sit beneath them, still readable on
// purpose — it is dimmed, never blurred.
// How far the travelling glow reaches, in characters. Below ~1 the light goes out between
// characters; far above it the whole word lifts at once.
private const val FLARE_REACH_CHARS = 3.5f

// How long a word's flare takes to fade in as it becomes the sung one, and to fade out again once
// the playhead has left it. Without this the flare was gated by a hard boolean, so the light died
// at every word boundary and was reborn on the next word — smooth WITHIN a word, broken BETWEEN
// them. Fading the gate makes the outgoing word's last characters still be glowing while the
// incoming word's first ones light up, and the two overlapping reads as one travelling light.
//
// Roughly one sung word long. Much shorter and the hand-over is not visible; much longer and half
// the line glows at once, which is a smear rather than a light.
private const val FLARE_FADE_MS = 2_500

// ...and how long it takes to come UP, which must be its own number. One tween served both
// directions until the release was lengthened for the wake, and that silently made the attack just
// as long: a word starting to be sung took two and a half seconds to reach full brightness, so the
// glow arrived long after the character had finished rising. Neighbouring words sat at different
// points on that slow climb, which is what read as flicker rather than one travelling light.
private const val FLARE_ATTACK_MS = 500

// Distance, in characters, over which the wake behind the playhead falls to about a third of full
// brightness. The decay is EXPONENTIAL, not linear, and that distinction is the whole point: a long
// linear ramp does not make a tail, it makes the whole word evenly bright, because the first
// character of a four-letter word still sits at ninety percent of it. An exponential keeps the
// light concentrated on the character being sung, drops away sharply behind it, and leaves a faint
// glow trailing for a long way — which is what a wake looks like.
private const val FLARE_TAIL_CHARS = 2.5f

// How far the character under the light lifts, as a fraction of the font size — Apple nudges the
// syllable being sung upward, and the eye reads the lift as the light having weight.
//
// Driven by the flare itself rather than by a second animation, so the rise travels with the light
// instead of chasing it. It is a graphicsLayer translation, which happens at DRAW time: the glyph
// moves without the line being measured again, so nothing reflows and no line ever changes height.
// No alpha goes through that layer — alpha below 1 would force an offscreen buffer the size of the
// glyph and slice off the very glow this is meant to accompany.
private const val CHAR_RISE_EM = 0.065f

// How long one character takes to travel from its resting line to the top, once the light has
// touched it. Deliberately longer than a character is sung for: the lift is NOT finished before the
// next character starts its own, so at any instant a stretch of the line is caught at different
// heights and the whole thing reads as a wave rolling behind the singing.
//
// This is why the lift cannot be computed from the word's progress. That number stops advancing the
// moment the word is done, so a word sung in less than this would freeze its characters half-risen.
// Each character needs a clock of its own, started when the light arrives and left to finish on its
// own time.
private const val FOOTER_ALPHA = 0.45f

// Repeated lyrics palette tokens hoisted to file scope: avoids re-allocating
// the same Color() objects on every recomposition of every line item.
private val DimOriginalColor = Color.LightGray.copy(alpha = 0.35f)
private val DimTranslatedColor = Color(0xFF97971A).copy(alpha = 0.3f)

// A pronunciation guide sits BETWEEN the original and its translation in meaning, so it does the
// same visually: neutral grey rather than the translation's yellow, dimmer than the original it
// belongs to. Two values because the sung line lifts everything on it.
private val DimRomanizedCurrentColor = Color.White.copy(alpha = 0.7f)
private val DimRomanizedColor = Color.LightGray.copy(alpha = 0.3f)
private val DimRichPendingColor = Color.LightGray.copy(alpha = 0.6f)

/**
 * The sheet's lines as they are RENDERED, plus the indices of the dots lines that were inserted
 * into them.
 *
 * One list, one index space. The sung line, the blur distance, the scroll target and the
 * translation lookup are all line INDICES, so a display-only list running alongside the real one
 * would leave four call sites quietly disagreeing about which line is which.
 */
private data class DisplayLines(
    val lines: List<Line>,
    val interludeIndices: Set<Int>,
)

/**
 * Inserts a dots line into every silence of at least [INTERLUDE_MIN_GAP_MS] between two lines.
 *
 * The inserted line is an ordinary rich-synced [Line] carrying three dots, one timestamp each,
 * dividing the silence into equal thirds. Written as real markup rather than handled by a special
 * case in the renderer: it then goes through the same parser, the same wipe and the same layout as
 * a sung line, which is the only way its dots land on the same baseline and left edge as the words
 * above them.
 *
 * Rich sync only. It is the one format that records where a line STOPS, so it is the one format
 * that can tell a real pause from a line whose end was simply never written down.
 */
private fun buildDisplayLines(
    lines: List<Line>?,
    syncType: String?,
): DisplayLines {
    val source = lines.orEmpty()
    if (syncType != "RICH_SYNCED" || source.size < 2) return DisplayLines(source, emptySet())

    val out = ArrayList<Line>(source.size)
    val inserted = mutableSetOf<Int>()
    source.forEachIndexed { index, line ->
        out += line
        val nextStartMs = source.getOrNull(index + 1)?.startTimeMs?.toLongOrNull() ?: return@forEachIndexed
        // The rule, literally: once the line's LAST WORD has been lit for INTERLUDE_MIN_GAP_MS and
        // the next line still has not begun, the dots take over from there.
        //
        // Measured from where that word STARTS, not where it ends, and the dots begin three seconds
        // later rather than at the end of the line. Both of those matter for the same reason: the
        // dots become the sung line the moment they start, so starting them any earlier drags the
        // sheet away from a word the listener is still watching light up. For those three seconds
        // the last lyric stays the sung line, which is what it still is.
        val lastWordStartMs =
            parseRichSyncWords(line.words, line.startTimeMs, line.endTimeMs)
                ?.words
                ?.lastOrNull()
                ?.startTimeMs
                ?: return@forEachIndexed
        val dotsStartMs = lastWordStartMs + INTERLUDE_MIN_GAP_MS
        if (nextStartMs <= dotsStartMs) return@forEachIndexed
        val interlude = interludeLine(dotsStartMs, nextStartMs) ?: return@forEachIndexed
        inserted += out.size
        out += interlude
    }
    return DisplayLines(out, inserted)
}

/** Null when a timestamp will not fit the `MM:SS.cc` shape the rich-sync parser reads. */
private fun interludeLine(
    startMs: Long,
    endMs: Long,
): Line? {
    val stepMs = (endMs - startMs) / INTERLUDE_DOT_COUNT
    val words =
        buildString {
            repeat(INTERLUDE_DOT_COUNT) { dot ->
                append(richSyncTimestamp(startMs + stepMs * dot) ?: return null)
                append(INTERLUDE_DOT)
            }
        }
    return Line(
        startTimeMs = startMs.toString(),
        endTimeMs = endMs.toString(),
        syllables = null,
        words = words,
    )
}

private fun richSyncTimestamp(ms: Long): String? {
    val centis = ms / 10
    val minutes = centis / 6000
    // The parser's regex reads exactly two digits of minutes, so anything past 99:59 has no
    // spelling here. Only reachable on a track over an hour and a half long.
    if (minutes > 99) return null
    return "<${twoDigits(minutes)}:${twoDigits((centis / 100) % 60)}.${twoDigits(centis % 100)}>"
}

private fun twoDigits(value: Long): String = if (value < 10) "0$value" else value.toString()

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
 */
internal fun List<TimedLineIndex>.activeIndexAt(nowMs: Long): Int {
    if (isEmpty()) return -1
    if (nowMs < first().startTimeMs) return -1
    // Binary search for the last item whose startTimeMs <= nowMs.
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

/**
 * Builds a [Map] from each ORIGINAL line index to its closest synced translated `words`
 * within [thresholdMs]. Two-pointer over both sorted lists; on ties an earlier translated
 * line (smaller startTimeMs in the sorted list) wins for determinism.
 *
 * Lines with invalid `startTimeMs` on either side are skipped.
 */
private fun buildSyncedTranslatedWordsByLineIndex(
    originalLines: List<com.maxrave.domain.data.model.metadata.Line>,
    translatedLines: List<com.maxrave.domain.data.model.metadata.Line>,
    thresholdMs: Long = 1000L,
): Map<Int, String> {
    if (originalLines.isEmpty() || translatedLines.isEmpty()) return emptyMap()

    // Sort translated entries by start time. We keep the original list order as a
    // tie-breaker via stable sort: the FIRST translated line in the SORTED list wins
    // when the time delta is equal.
    val sortedTranslated =
        translatedLines
            .mapNotNull { line ->
                val ts = line.startTimeMs.toLongOrNull() ?: return@mapNotNull null
                ts to line.words
            }.sortedBy { it.first }

    if (sortedTranslated.isEmpty()) return emptyMap()

    // Original lines paired with their parsed timestamp + original index, sorted by time.
    data class OriginalEntry(val index: Int, val ts: Long)

    val sortedOriginal =
        originalLines
            .mapIndexedNotNull { index, line ->
                val ts = line.startTimeMs.toLongOrNull() ?: return@mapIndexedNotNull null
                OriginalEntry(index, ts)
            }.sortedBy { it.ts }

    if (sortedOriginal.isEmpty()) return emptyMap()

    val result = HashMap<Int, String>(sortedOriginal.size)
    var j = 0
    for (orig in sortedOriginal) {
        // Advance j so that sortedTranslated[j] is the first translated entry with ts >= orig.ts,
        // or the last entry if everything is smaller.
        while (j + 1 < sortedTranslated.size && sortedTranslated[j + 1].first <= orig.ts) {
            j++
        }
        // Candidate window: j and j+1 (the next one), pick whichever is closer.
        val candA = sortedTranslated[j]
        val diffA = abs(candA.first - orig.ts)
        var bestTs = candA.first
        var bestWords = candA.second
        var bestDiff = diffA
        if (j + 1 < sortedTranslated.size) {
            val candB = sortedTranslated[j + 1]
            val diffB = abs(candB.first - orig.ts)
            // Tie-break: prefer earlier (smaller startTimeMs) translated line.
            if (diffB < bestDiff) {
                bestTs = candB.first
                bestWords = candB.second
                bestDiff = diffB
            }
        }
        if (bestDiff < thresholdMs) {
            result[orig.index] = bestWords
            // Suppress unused warning while keeping the chosen ts visible for future tweaks.
            @Suppress("UNUSED_VARIABLE")
            val _bt = bestTs
        }
    }
    return result
}

@Composable
fun LyricsView(
    lyricsData: NowPlayingScreenData.LyricsData,
    timeLine: StateFlow<TimeLine>,
    onLineClick: (Float) -> Unit,
    modifier: Modifier = Modifier,
    showScrollShadows: Boolean = false,
    backgroundColor: Color = Color(0xFF242424),
    // Optional trailing slot rendered as the LAST list item, so a caller's caption scrolls with
    // the lyrics instead of sitting anchored below them. Null by default: every existing caller
    // renders exactly as before.
    footerContent: (@Composable () -> Unit)? = null,
    dataStoreManager: DataStoreManager = koinInject(),
    romanizer: LyricsRomanizerRepository = koinInject(),
    playheadChannel: WeftPlayheadChannel? = null,
) {
    val listState = rememberLazyListState()
    // AMLL drops blur to zero while the user is scrolling by hand (resolveBlurLevel:
    // `if (this.scrollState.isTouchScrolled || isFocused) return 0`) — you are reading ahead at
    // that moment, and out-of-focus text is not readable. Dragged, not isScrollInProgress: the
    // latter is also true for the player's own animated scroll, which must stay blurred.
    val isDragging by listState.interactionSource.collectIsDraggedAsState()

    // The listener's audio-delay correction, applied HERE rather than to the lyric rows: the rows
    // are cached in Room and shared with the community lyrics database, so a local correction must
    // never be written into them. Reading it at this end also means a change lands on the next
    // frame instead of the next track.
    //
    // SUBTRACTED. Bluetooth buffers, so at player position P the ear is hearing P - offset; that
    // earlier moment is the one the sheet must light up for. Early in a track this can go negative,
    // which the `now <= 0L` guard below already reads as "no line yet" — correct, since in heard
    // time the song has not reached its first line.
    val lyricsOffsetMs by dataStoreManager.lyricsOffsetMs.collectAsStateWithLifecycle(0)
    val autoBluetoothDelayMs by com.streamify.lyrics.slyr.BluetoothLatencyTracker.dynamicDelayMs.collectAsStateWithLifecycle()
    val effectiveLyricsOffsetMs = lyricsOffsetMs + autoBluetoothDelayMs

    // Read here rather than taken as a parameter: all four call sites (the fullscreen sheet and
    // the three player styles) want the user's one choice, so making them each thread it through
    // would be four copies of the same lookup. Re-checked against isLyricsBlurSupported() even
    // though Settings hides the option below Android 12 — a DataStore restored from a backup, or
    // carried to another device, can still hold APPLE_MUSIC on a phone that cannot draw it.
    val lyricsStyle by dataStoreManager.lyricsStyle.collectAsStateWithLifecycle(DataStoreManager.LYRICS_STYLE_CLASSIC)
    val appleStyle = lyricsStyle == DataStoreManager.LYRICS_STYLE_APPLE_MUSIC &&
        isLyricsBlurSupported() &&
        isSovereignBlurAllowed()

    // Read here for the same reason the style is: all four call sites want the user's one choice,
    // so threading it through each of them would be four copies of the same lookup. The stored
    // value is a comma-separated list of enum names; parsing it per RECOMPOSITION would rebuild the
    // set on every frame of the sung-line animation, hence the remember on the raw string.
    val romanizationStored by dataStoreManager.romanizationLanguages.collectAsStateWithLifecycle("")
    val romanizationLanguages =
        remember(romanizationStored) { RomanizationLanguage.parse(romanizationStored) }
    // Lyrics on screen with Japanese selected is when the dictionary pack is needed, so a missing
    // one is fetched from here: after a reinstall that restored a backup the selection is back but
    // the pack is not, and before this only the settings dialog ever started a download. Keyed on
    // the lyrics too, so a failed attempt is tried again on a later song (the repository spaces
    // those retries out).
    LaunchedEffect(romanizationLanguages, lyricsData.lyrics) {
        if (RomanizationLanguage.JAPANESE in romanizationLanguages) romanizer.ensureJapaneseDictionary()
    }
    // A Japanese line read before the pack is on disk comes back null, and the remember on each
    // line would keep that null for as long as the line stays on screen. Keyed on this, the
    // visible lines are read again the moment the pack lands — usually with these lyrics open,
    // since the effect above is what started the download. Derived, so the other state changes
    // (downloading, failed) do not touch the lines at all.
    val japaneseDictionaryState by romanizer.japaneseDictionaryState.collectAsStateWithLifecycle()
    val japaneseDictionaryReady by remember {
        derivedStateOf { japaneseDictionaryState == RomanizationDictionaryState.READY }
    }

    // One text row plus the padding that separates two lyric items — the exact amount of the
    // previous line that stays on screen above the sung one.
    val exposedRowPx =
        with(LocalDensity.current) {
            AppleMusicLyricLineHeight.toPx() + AppleMusicLyricGap.toPx()
        }

    // The lines this sheet actually renders: the sheet's own, plus a dots line inserted into every
    // long silence. Everything below counts indices against THIS list — the sung line, the blur
    // distance, the scroll target and the translation lookup — so the dots line is a line like any
    // other rather than something drawn on top of one.
    val displayLines =
        remember(lyricsData.lyrics.lines, lyricsData.lyrics.syncType) {
            buildDisplayLines(lyricsData.lyrics.lines, lyricsData.lyrics.syncType)
        }

    val timedLineIndexes =
        remember(displayLines) {
            val timed =
                displayLines.lines
                    .mapIndexedNotNull { index, line ->
                        line.startTimeMs.toLongOrNull()?.let { TimedLineIndex(index, it) }
                    }
            // An unsynced sheet still carries a startTimeMs on every line — the literal "0", on all
            // 307 unsynced rows of the author's own library. Those parse perfectly well, so this
            // list came out full of zeros and [activeIndexAt], asked for "the last line at or before
            // now", answered with the LAST LINE OF THE SONG from the first second onward. Every
            // other line then sat at a huge distance from it and blurred to maximum: the whole
            // sheet unreadable, with the one sharp line parked off the bottom of the screen.
            //
            // Tested on the timestamps rather than on syncType because it is the timestamps the
            // search actually reads: one distinct value cannot order anything, whatever the sheet
            // calls itself. With the list empty, currentLineIndex stays -1, and the renderer's
            // no-active-line branch dims every line uniformly and blurs none of them.
            if (timed.distinctBy { it.startTimeMs }.size <= 1) {
                emptyList()
            } else {
                timed.sortedBy { it.startTimeMs }
            }
        }

    val playheadReader =
        remember(playheadChannel) {
            playheadChannel?.createReader()
        }
    DisposableEffect(playheadReader) {
        onDispose { (playheadReader as? AutoCloseable)?.close() }
    }
    val playheadHub =
        if (playheadReader != null && playheadChannel != null) {
            rememberWeftFrameHub(
                reader = playheadReader,
                idlePolicy = WeftIdlePolicy.AutoPark(idleFrames = 12, wakeChannel = playheadChannel),
            )
        } else {
            null
        }

    val timestampIndex =
        remember(timedLineIndexes) {
            if (timedLineIndexes.isEmpty()) {
                null
            } else {
                WeftTimestampIndex(
                    lineStartsMs = LongArray(timedLineIndexes.size) { timedLineIndexes[it].startTimeMs },
                    tieBreak = WeftTieBreak.LAST,
                )
            }
        }
    var latestOffsetMs = effectiveLyricsOffsetMs
    var hintPos = WeftTimestampIndex.NO_INDEX
    val indexExtractor =
        remember(timestampIndex, timedLineIndexes) {
            hintPos = WeftTimestampIndex.NO_INDEX
            WeftIndexExtractor { _, ints, _, _ ->
                if (timestampIndex == null) return@WeftIndexExtractor WeftTimestampIndex.NO_INDEX
                val posLo = ints.get(0).toLong() and 0xFFFF_FFFFL
                val posHi = ints.get(1).toLong() shl 32
                val now = (posLo or posHi) - latestOffsetMs
                if (now <= 0L) return@WeftIndexExtractor WeftTimestampIndex.NO_INDEX
                hintPos = timestampIndex.resolve(now, hintPos)
                if (hintPos >= 0) timedLineIndexes[hintPos].index else WeftTimestampIndex.NO_INDEX
            }
        }

    val currentLineIndex: Int =
        if (playheadHub != null) {
            val discreteIndex by rememberWeftDiscreteInt(
                hub = playheadHub,
                extractor = indexExtractor,
            )
            discreteIndex
        } else {
            val legacyNow by timeLine.collectAsStateWithLifecycle()
            remember(timedLineIndexes, legacyNow.current, effectiveLyricsOffsetMs) {
                val now = legacyNow.current - effectiveLyricsOffsetMs
                if (now <= 0L) -1 else timedLineIndexes.activeIndexAt(now)
            }
        }

    // Read off the SAME list the blur fix built, not off syncType: it is the timestamps that decide
    // whether a line can ever be "the sung one", and [timedLineIndexes] is already empty exactly
    // when they cannot order anything. Every line then renders as the current line — white, fully
    // opaque, unblurred — because a sheet with no sung line has no line to contrast one against.
    // Distinct from a SYNCED sheet's pre-roll, where currentLineIndex is also -1 but a sung line is
    // on its way and PRE_ROLL_LINE_ALPHA deliberately keeps the page dimmer than it.
    val allLinesCurrent = timedLineIndexes.isEmpty()

    val syncedTranslatedWordsByLineIndex =
        remember(
            displayLines,
            lyricsData.translatedLyrics?.first?.lines,
        ) {
            buildSyncedTranslatedWordsByLineIndex(
                originalLines = displayLines.lines,
                translatedLines = lyricsData.translatedLyrics?.first?.lines.orEmpty(),
                thresholdMs = 1000L,
            )
        }
    // The Apple Music handover: rows set off one behind another instead of as one block. Per sheet,
    // so a new song's first line counts as the next line rather than as a jump.
    val stagger = remember(displayLines) { LyricsStagger() }
    val synthesizedRichLines =
        remember(displayLines, lyricsData.lyrics.syncType, timeLine.value.total) {
            if (lyricsData.lyrics.syncType == "LINE_SYNCED") {
                LyricsUiMapper.synthesizeLineSyncedSheet(
                    lines = displayLines.lines,
                    trackDurationMs = timeLine.value.total.takeIf { it > 0L },
                )
            } else {
                emptyList()
            }
        }

    val isSyncedSheet = lyricsData.lyrics.syncType == "LINE_SYNCED" || lyricsData.lyrics.syncType == "RICH_SYNCED"
    if (playheadHub != null && isSyncedSheet) {
        WeftDiscreteIntEffect(
            hub = playheadHub,
            extractor = indexExtractor,
        ) { newLineIndex ->
            if (newLineIndex > -1) {
                if (appleStyle) {
                    listState.animateScrollAndAnchorItemTop(newLineIndex, -exposedRowPx, stagger)
                } else {
                    listState.animateScrollAndCentralizeItem(newLineIndex)
                }
            }
        }
    } else {
        LaunchedEffect(currentLineIndex, lyricsData.lyrics.syncType, appleStyle, stagger) {
            if (currentLineIndex > -1 && isSyncedSheet) {
                if (appleStyle) {
                    listState.animateScrollAndAnchorItemTop(currentLineIndex, -exposedRowPx, stagger)
                } else {
                    listState.animateScrollAndCentralizeItem(currentLineIndex)
                }
            }
        }
    }

    val focusFontPx = with(LocalDensity.current) { AppleMusicLyricFontSize.toPx() }
    val blurCache = rememberAppleMusicBlurCache(maxRadiusPx = focusFontPx * 0.45f)
    val focusChannel = rememberWeftSlotChannel(slotBytes = 16, maxReaders = 1)
    val focusReader = remember(focusChannel) { focusChannel.createReader() }
    DisposableEffect(focusReader) {
        onDispose { (focusReader as? AutoCloseable)?.close() }
    }
    val focusWake = remember { WeftAtomicWakeChannel() }
    val focusHub =
        rememberWeftFrameHub(
            reader = focusReader,
            enabled = appleStyle,
            idlePolicy = WeftIdlePolicy.AutoPark(idleFrames = 12, wakeChannel = focusWake),
        )
    val focusLineAnim = remember { Animatable(currentLineIndex.coerceAtLeast(0).toFloat()) }
    val blurEnableAnim = remember { Animatable(if (!isDragging) 1f else 0f) }
    LaunchedEffect(appleStyle, currentLineIndex, isDragging) {
        if (!appleStyle) return@LaunchedEffect
        val targetLine = if (currentLineIndex >= 0) currentLineIndex.toFloat() else 0f
        val targetBlur = if (!isDragging) 1f else 0f
        launch { focusLineAnim.animateTo(targetLine, tween(400)) }
        launch { blurEnableAnim.animateTo(targetBlur, tween(400)) }
    }
    LaunchedEffect(focusChannel, appleStyle, currentLineIndex) {
        if (!appleStyle) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            focusLineAnim.value to blurEnableAnim.value
        }.collect { (lineVal, blurVal) ->
            val wSlot = focusChannel.acquireWriteSlot()
            val floats = focusChannel.floatView(wSlot)
            floats.put(0, lineVal)
            floats.put(1, if (currentLineIndex >= 0) 1f else 0f)
            floats.put(2, blurVal)
            focusChannel.publishAndNext(payloadBytes = 16)
            focusWake.wakeIfParked()
        }
    }

    BoxWithConstraints(modifier = modifier) {
        // Apple keeps the sung line at the TOP even when it is the last line of the song — which
        // is only possible if there is empty space below it to scroll into. Without this tail the
        // list simply runs out of content and the closing lines pile up against the bottom edge,
        // so the final third of every song reads bottom-anchored instead of top-anchored.
        val tailPadding = if (appleStyle) maxHeight * 0.72f else 0.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = tailPadding),
        ) {
            items(displayLines.lines.size) { index ->
                val line = displayLines.lines.getOrNull(index)
                // A dots line stands for silence, so it has nothing to translate or romanize. Worth
                // saying out loud for the translation: that map matches by TIME, and the silence
                // begins close enough to the line before it that it would otherwise pick up that
                // line's translation and print it under the dots.
                val isInterlude = index in displayLines.interludeIndices
                // Translated lyrics: synced -> precomputed map by line index, unsynced -> by index.
                val translatedWords =
                    when {
                        isInterlude -> null
                        lyricsData.lyrics.syncType == "LINE_SYNCED" || lyricsData.lyrics.syncType == "RICH_SYNCED" ->
                            syncedTranslatedWordsByLineIndex[index]
                        else ->
                            lyricsData.translatedLyrics
                                ?.first
                                ?.lines
                                ?.getOrNull(index)
                                ?.words
                    }

                line?.words?.let { words ->
                    // Signed distance from the line being sung. The shell is the only place that
                    // knows it, and it is the ONLY extra input the Apple Music renderer needs —
                    // which is why the split lives here and not inside the line items.
                    val distanceFromCurrent = if (currentLineIndex < 0) 0 else index - currentLineIndex

                    // Romanization is its OWN row, between the original and the translation, so the
                    // reader can follow the original script and still know how to pronounce it.
                    //
                    // Being a separate row is also what makes rich sync painless: the original
                    // keeps its <mm:ss.xx> markers untouched and goes on lighting up word by word,
                    // while this row is plain static text. It only has to have the markers STRIPPED
                    // before romanizing, or the timestamps themselves would be transliterated.
                    val romanizedWords =
                        if (isInterlude || romanizationLanguages.isEmpty()) {
                            null
                        } else {
                            remember(words, romanizationLanguages, japaneseDictionaryReady) {
                                val source =
                                    if (lyricsData.lyrics.syncType == "RICH_SYNCED") words.stripRichSyncTimestamps() else words
                                romanizer.romanize(source, romanizationLanguages)
                            }
                        }

                    val renderLine: @Composable () -> Unit = {
                        val synthesizedLine =
                            if (lyricsData.lyrics.syncType == "LINE_SYNCED") {
                                synthesizedRichLines.getOrNull(index)
                            } else {
                                null
                            }
                        when {
                            // Rich sync (native ground-truth) OR synthesized word-level richsync for LINE_SYNCED
                            lyricsData.lyrics.syncType == "RICH_SYNCED" || synthesizedLine != null -> {
                                val isSynthesized = synthesizedLine != null
                                val parsedLine =
                                    synthesizedLine ?: remember(words, line.startTimeMs, line.endTimeMs) {
                                        parseRichSyncWords(words, line.startTimeMs, line.endTimeMs)
                                    }

                                if (parsedLine != null) {
                                    // Reused verbatim by BOTH styles: word-by-word highlighting is
                                    // already what Apple does with a rich-synced line, so there is
                                    // nothing to re-implement — only the focus treatment differs,
                                    // and that is applied by the wrapper below.
                                    RichSyncLyricsLineItem(
                                        parsedLine = parsedLine,
                                        translatedWords = translatedWords,
                                        romanizedWords = romanizedWords,
                                        playheadHub = playheadHub,
                                        effectiveLyricsOffsetMs = effectiveLyricsOffsetMs.toLong(),
                                        isCurrent = index == currentLineIndex,
                                        customFontSize = if (appleStyle) AppleMusicLyricFontSize else null,
                                        glow = if (appleStyle && index == currentLineIndex) AppleMusicActiveLineGlow else null,
                                        pendingColorOverride = if (appleStyle) AppleMusicPendingWordColor else null,
                                        translatedColorOverride = if (appleStyle) AppleMusicTranslatedColor else null,
                                        translatedStyleOverride =
                                            if (appleStyle) {
                                                typo().bodyMedium.copy(
                                                    fontSize = AppleMusicSubLineFontSize,
                                                    lineHeight = AppleMusicSubLineHeight,
                                                )
                                            } else {
                                                null
                                            },
                                        customPadding = if (appleStyle) AppleMusicLyricGap else 12.dp,
                                        wrappedLineSpacing = if (appleStyle) AppleMusicWrappedLineSpacing else 0.dp,
                                        isSynthesizedTiming = isSynthesized,
                                        // Apple takes its click from the wrapper Column below, which
                                        // covers the translation too; a click here as well would put
                                        // a second, smaller target on top of it.
                                        modifier =
                                            if (appleStyle) {
                                                Modifier
                                            } else {
                                                Modifier.clickable {
                                                    onLineClick(line.startTimeMs.toFloat() * 100 / timeLine.value.total)
                                                }
                                            },
                                    )
                                } else if (appleStyle) {
                                    // Parsing failed — fall back to a plain line, but still the
                                    // Apple-shaped one, or a single unparsable line would render
                                    // at a different size than every line around it.
                                    AppleMusicLyricsLineItem(
                                        originalWords = words,
                                        translatedWords = translatedWords,
                                        // Same clause as the line-synced branch below, and it has to
                                        // be here too: [allLinesCurrent] already lifts this line's
                                        // opacity to full through appleMusicLyricFocus, so without it
                                        // the line would come out fully opaque in grey ink.
                                        isCurrent = index == currentLineIndex || allLinesCurrent,
                                        romanizedWords = romanizedWords,
                                    )
                                } else {
                                    // Fallback to regular line item if parsing fails
                                    LyricsLineItem(
                                        originalWords = words,
                                        translatedWords = translatedWords,
                                        isBold = index <= currentLineIndex,
                                        isCurrent = index == currentLineIndex,
                                        romanizedWords = romanizedWords,
                                        modifier =
                                            Modifier
                                                .clickable {
                                                    onLineClick(line.startTimeMs.toFloat() * 100 / timeLine.value.total)
                                                },
                                    )
                                }
                            }

                            // Line sync or unsynced
                            appleStyle -> {
                                AppleMusicLyricsLineItem(
                                    originalWords = words,
                                    translatedWords = translatedWords,
                                    romanizedWords = romanizedWords,
                                    // Strictly the sung line — NOT Classic's `|| syncType != LINE_SYNCED`.
                                    // That clause keys off syncType, which lit every line of a
                                    // LINE_SYNCED sheet too and put two lit lines on screen at once.
                                    // [allLinesCurrent] is the narrow version: it fires only when the
                                    // timestamps genuinely cannot order anything, i.e. an unsynced
                                    // sheet, where every line being current is the wanted result.
                                    isCurrent = index == currentLineIndex || allLinesCurrent,
                                )
                            }

                            // Line sync or unsynced: use existing LyricsLineItem
                            else -> {
                                LyricsLineItem(
                                    originalWords = words,
                                    translatedWords = translatedWords,
                                    romanizedWords = romanizedWords,
                                    isBold = index <= currentLineIndex || lyricsData.lyrics.syncType != "LINE_SYNCED",
                                    isCurrent = index == currentLineIndex || lyricsData.lyrics.syncType != "LINE_SYNCED",
                                    modifier =
                                        Modifier
                                            .clickable(enabled = lyricsData.lyrics.syncType == "LINE_SYNCED") {
                                                onLineClick(line.startTimeMs.toFloat() * 100 / timeLine.value.total)
                                            },
                                )
                            }
                        }
                    }

                    if (appleStyle) {
                        // The whole wrapper is the tap target — original line AND translation — the
                        // way AMLL's .lyricLineWrapper is, rather than each Text separately. The
                        // press shows as a tinted rounded panel; indication is null because a
                        // ripple centred on the finger reads as a button, and these are lyrics.
                        val lineInteraction = remember { MutableInteractionSource() }
                        val linePressed by lineInteraction.collectIsPressedAsState()
                        Column(
                            modifier =
                                Modifier
                                    // Trails the list while a handover runs (LyricsStagger). A
                                    // translation only — no clip — so the blur and the glow below
                                    // still spill past the line's own box.
                                    .graphicsLayer { translationY = stagger.lagPx(index) }
                                    // background(colour, shape), NOT clip(shape) + background().
                                    // clip() cuts everything that leaves this line's box — which is
                                    // exactly what blur and glow are supposed to do. It sliced the
                                    // blur off square at the left edge and erased the bloom around
                                    // the sung line entirely. background() with a shape paints the
                                    // rounded press panel without clipping any of the content.
                                    .background(
                                        color = if (linePressed) AppleMusicLyricPressedBackground else Color.Transparent,
                                        shape = RoundedCornerShape(AppleMusicLyricCornerRadius),
                                    ).clickable(
                                        interactionSource = lineInteraction,
                                        indication = null,
                                        enabled = lyricsData.lyrics.syncType == "LINE_SYNCED" ||
                                            lyricsData.lyrics.syncType == "RICH_SYNCED",
                                    ) {
                                        onLineClick(line.startTimeMs.toFloat() * 100 / timeLine.value.total)
                                    },
                        ) {
                            // Blur spans the FULL width; the gutter is applied inside it. Ordered
                            // the other way — gutter outside, blur around the text — the blurred
                            // box begins exactly where the glyphs begin, so there is no margin for
                            // the softened edge to spill into and it comes out sliced flat down the
                            // left. This is the same problem AMLL solves with `margin: -1em;
                            // padding: 1em`, which widens the painted area without moving the
                            // layout; Compose has no negative padding, so the equivalent is to blur
                            // the wide box and inset the content within it.
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .weftAppleMusicLyricFocus(
                                            hub = focusHub,
                                            blurCache = blurCache,
                                            index = index,
                                            fontSizePx = focusFontPx,
                                            allLinesCurrent = allLinesCurrent,
                                        ),
                            ) {
                                Box(modifier = Modifier.padding(horizontal = AppleMusicLyricPaddingX)) {
                                    renderLine()
                                }
                            }
                        }
                    } else {
                        renderLine()
                    }
                }
            }
            footerContent?.let { footer ->
                item {
                    if (appleStyle) {
                        // Same gutter as the lyrics, and dimmed — but NOT blurred. Blur means
                        // "further away in the song"; the caption is not part of the song at all,
                        // it is a note about where the words came from. Blurring it made it look
                        // like a lyric line the reader had lost, and it is meant to stay legible
                        // when someone actually goes looking for it.
                        Box(
                            modifier =
                                Modifier
                                    // The row after the last line: it trails with the lines, or
                                    // the lines would run into it while they catch up.
                                    .graphicsLayer { translationY = stagger.lagPx(displayLines.lines.size) }
                                    .padding(horizontal = AppleMusicLyricPaddingX)
                                    .alpha(FOOTER_ALPHA),
                        ) {
                            footer()
                        }
                    } else {
                        footer()
                    }
                }
            }
        }
    }
}

@Composable
fun LyricsLineItem(
    originalWords: String,
    translatedWords: String?,
    isBold: Boolean,
    isCurrent: Boolean = false,
    // Between the original and the translation, never in place of either: the point is to read the
    // original script AND know how to say it. Null when romanization is off for this language.
    romanizedWords: String? = null,
    modifier: Modifier = Modifier,
) {
    // Both halves live INSIDE the Crossfade. They did not before: the large one was in here and the
    // small one sat outside behind a plain `if`, so the small one was removed the instant the state
    // flipped while the large one was still fading in — the line appeared to blink out and come
    // back. Overlapped, one fades down as the other fades up.
    //
    // What this does NOT fix, and cannot: the two halves are different FONT SIZES, so they wrap
    // differently, and a Crossfade composes both during the transition — the box takes the taller
    // of the two the moment the transition starts. Re-wrapping is a measurement, and a crossfade
    // only touches opacity.
    Crossfade(targetState = isBold) { bold ->
        Column(
            modifier = modifier,
        ) {
            Spacer(modifier = Modifier.height(12.dp))
            LyricText(
                text = originalWords,
                modifier = Modifier.fillMaxWidth(),
                style = if (bold) typo().headlineLarge else typo().headlineMedium,
                color = if (bold && isCurrent) Color.White else DimOriginalColor,
            )
            if (romanizedWords != null) {
                LyricText(
                    text = romanizedWords,
                    alignmentText = originalWords,
                    modifier = Modifier.fillMaxWidth(),
                    style = typo().bodyMedium,
                    // Neither the original's white nor the translation's yellow: a reading is a
                    // third KIND of thing, and giving it the translation's colour would read as
                    // two translations stacked.
                    color = if (bold && isCurrent) DimRomanizedCurrentColor else DimRomanizedColor,
                )
            }
            if (translatedWords != null) {
                LyricText(
                    text = translatedWords,
                    alignmentText = originalWords,
                    modifier = Modifier.fillMaxWidth(),
                    style = typo().bodyMedium,
                    color = if (bold && isCurrent) Color.Yellow else DimTranslatedColor,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
fun RichSyncLyricsLineItem(
    parsedLine: ParsedRichSyncLine,
    translatedWords: String?,
    // Static text under a line that lights up word by word. Keeping it out of the FlowRow above is
    // deliberate: the wipe is driven by per-word timings this row does not have and must not fake.
    romanizedWords: String? = null,
    playheadHub: WeftFrameHub? = null,
    effectiveLyricsOffsetMs: Long = 0L,
    isCurrent: Boolean,
    customFontSize: TextUnit? = null,
    customPadding: Dp = 12.dp,
    // Null for the Classic renderer, so nothing about it changes. The Apple Music style passes a
    // bloom here for the line being sung — applied per WORD rather than per line, because in a
    // rich-synced line only the words already sung are lit.
    glow: Shadow? = null,
    pendingColorOverride: Color? = null,
    // Same deal: null keeps Classic's yellow (and its dimmed variant) exactly as it was. Apple
    // renders translations in white, and this is a SHARED composable — hardcoding white here
    // would repaint the Classic style too.
    translatedColorOverride: Color? = null,
    // Null / 1f keep Classic's bodyMedium at full opacity. Apple Music passes AMLL's sub-line
    // ratios (0.5em, 1.5em leading, 0.3 opacity) — again as parameters, because this composable is
    // shared and hardcoding them would resize Classic's translations too.
    translatedStyleOverride: TextStyle? = null,
    wrappedLineSpacing: Dp = 0.dp,
    isSynthesizedTiming: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val originalWords = remember(parsedLine.words) { parsedLine.words.joinToString(" ") { it.text } }
    val lineDirection = rememberLyricLayoutDirection(originalWords)
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val segments =
        remember(parsedLine) {
            val words = parsedLine.words
            val n = words.size
            val startChars = IntArray(n)
            val endChars = IntArray(n)
            val startMs = LongArray(n)
            val endMs = LongArray(n)
            var cursor = 0
            for (i in 0 until n) {
                val wt = words[i]
                startChars[i] = cursor
                endChars[i] = cursor + wt.text.length
                cursor += wt.text.length + 1
                startMs[i] = wt.startTimeMs
                endMs[i] =
                    if (i < n - 1) {
                        words[i + 1].startTimeMs
                    } else if (parsedLine.lineEndTimeMs != Long.MAX_VALUE && parsedLine.lineEndTimeMs > wt.startTimeMs) {
                        parsedLine.lineEndTimeMs
                    } else {
                        wt.startTimeMs + 500L
                    }
            }
            WeftSweepSegments(startChars, endChars, startMs, endMs)
        }

    val baseTextStyle =
        if (customFontSize != null) {
            typo().headlineMedium.copy(
                fontSize = customFontSize,
                lineHeight = with(density) { (customFontSize.toDp() * 1.2f + wrappedLineSpacing).toSp() },
            )
        } else {
            typo().headlineLarge
        }
    val alignedTextStyle =
        baseTextStyle.copy(
            textAlign = if (lineDirection == LayoutDirection.Rtl) TextAlign.End else TextAlign.Start,
            textDirection = TextDirection.ContentOrLtr,
        )
    val unsungColor = pendingColorOverride ?: DimRichPendingColor
    val verticalClipPadPx = with(density) { 8.dp.toPx() }
    val sweepFeatherPx = with(density) { 10.dp.toPx() }
    val glowPalette =
        remember(glow, verticalClipPadPx) {
            if (glow != null) {
                WeftGlowPalette(
                    glowColor = glow.color,
                    blurRadiusPx = verticalClipPadPx,
                    maxAlpha = 0.95f,
                )
            } else {
                null
            }
        }
    val sweepStyle =
        remember(unsungColor, glowPalette, isSynthesizedTiming, verticalClipPadPx, sweepFeatherPx) {
            WeftTextSweepStyle(
                unsungColor = unsungColor,
                sungColor = Color.White,
                glowPalette = glowPalette,
                enableWordLift = glowPalette != null && !isSynthesizedTiming,
                maxLiftPx = with(density) { -3.5.dp.toPx() },
                maxScale = 1.045f,
                verticalClipPadPx = verticalClipPadPx,
                featherWidthPx = sweepFeatherPx,
            )
        }
    var latestOffsetMs = effectiveLyricsOffsetMs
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

    Column(
        modifier = modifier,
    ) {
        Spacer(modifier = Modifier.height(customPadding))

        CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
            if (isCurrent && playheadHub != null && parsedLine.words.isNotEmpty()) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val maxWidthPx = constraints.maxWidth
                    val layoutResult =
                        remember(originalWords, alignedTextStyle, maxWidthPx) {
                            textMeasurer.measure(
                                text = AnnotatedString(originalWords),
                                style = alignedTextStyle,
                                constraints = Constraints(maxWidth = maxWidthPx),
                            )
                        }
                    Spacer(
                        modifier =
                            Modifier
                                .size(
                                    width = with(density) { layoutResult.size.width.toDp() },
                                    height = with(density) { layoutResult.size.height.toDp() },
                                ).weftTextSweep(
                                    hub = playheadHub,
                                    layoutResult = layoutResult,
                                    segments = segments,
                                    style = sweepStyle,
                                    extractPlayhead = playheadExtractor,
                                ),
                    )
                }
            } else {
                LyricText(
                    text = originalWords,
                    modifier = Modifier.fillMaxWidth(),
                    style = alignedTextStyle,
                    color = if (isCurrent) Color.White else unsungColor,
                )
            }
        }

        if (romanizedWords != null) {
            LyricText(
                text = romanizedWords,
                alignmentText = originalWords,
                modifier = Modifier.fillMaxWidth(),
                style = translatedStyleOverride ?: typo().bodyMedium,
                color = if (isCurrent) DimRomanizedCurrentColor else DimRomanizedColor,
            )
        }

        // Translated lyrics (line-level, no word sync)
        if (translatedWords != null) {
            LyricText(
                text = translatedWords,
                alignmentText = originalWords,
                modifier = Modifier.fillMaxWidth(),
                style = translatedStyleOverride ?: typo().bodyMedium,
                color = translatedColorOverride ?: if (isCurrent) Color.Yellow else DimTranslatedColor,
            )
        }

        Spacer(modifier = Modifier.height(customPadding))
    }
}

/**
 * Returns `true` when [this] word contains characters that require whole-word shaping (combining
 * marks such as Devanagari matras/virama, Indic/Brahmic scripts with connected headlines or
 * conjuncts, format joiners like ZWJ/ZWNJ, or surrogate pairs). Splitting these into isolated
 * `Text` nodes breaks glyph attachment and produces `U+25CC` dotted circles and visible gaps.
 */
internal fun String.needsWholeWordShaping(): Boolean =
    any { ch ->
        val code = ch.code
        ch.isHighSurrogate() ||
            ch.isLowSurrogate() ||
            code in 0x0900..0x0DFF || // Indic (Devanagari..Sinhala)
            code in 0x0E00..0x0E7F || // Thai
            code in 0x0F00..0x109F || // Tibetan, Myanmar
            code in 0x1780..0x17FF || // Khmer
            code in 0xA8E0..0xA8FF || // Devanagari Extended
            when (ch.category) {
                CharCategory.NON_SPACING_MARK,
                CharCategory.COMBINING_SPACING_MARK,
                CharCategory.ENCLOSING_MARK,
                CharCategory.FORMAT,
                -> true
                else -> false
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
