package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.maxrave.simpmusic.data.lyrics.LyricAlignment
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.data.lyrics.LyricWord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pure panel derivations (#538 P3): scroll lead, active rows, line phase. */
class LyricsPanelLogicTest {
    private fun line(
        timeMs: Long,
        endMs: Long? = null,
        text: String = "la",
    ) = LyricLine(
        timeMs = timeMs,
        text = text,
        sungUntilMs = endMs,
    )

    @Test
    fun scrollLeadBeforeFirstLineIsMinimum() {
        val lines = listOf(line(10_000, 11_000), line(20_000, 21_000))
        assertEquals(350L, scrollLead(lines, 0L))
        assertEquals(350L, scrollLead(lines, 9_999L))
    }

    @Test
    fun scrollLeadClampsGapToRange() {
        // Gap of 9000ms clamps to max; gap of 100ms clamps to min.
        val sparse = listOf(line(0L, 1_000L), line(10_000L, 11_000L))
        assertEquals(500L, scrollLead(sparse, 500L))
        val tight = listOf(line(0L, 1_900L), line(2_000L, 3_000L))
        assertEquals(350L, scrollLead(tight, 500L))
        // Mid gap passes through.
        val mid = listOf(line(0L, 1_000L), line(1_425L, 2_000L))
        assertEquals(425L, scrollLead(mid, 500L))
    }

    @Test
    fun scrollLeadOnLastLineIsMinimum() {
        val lines = listOf(line(0L, 1_000L), line(2_000L, 3_000L))
        assertEquals(350L, scrollLead(lines, 2_500L))
    }

    @Test
    fun activeRowsEmptyBeforeFirstLine() {
        val lines = listOf(line(5_000, 6_000))
        assertTrue(activeLyricRows(lines, 0L).isEmpty())
        assertTrue(activeLyricRows(emptyList(), 100L).isEmpty())
    }

    @Test
    fun activeRowsLatestAlwaysIncludedEvenPastItsEnd() {
        // Latest survives past its own end until the next line stamps in.
        val lines = listOf(line(0L, 1_000L), line(5_000L, 6_000L))
        assertEquals(listOf(0), activeLyricRows(lines, 4_999L))
        assertEquals(listOf(1), activeLyricRows(lines, 6_000L))
        assertEquals(listOf(1), activeLyricRows(lines, 60_000L))
    }

    @Test
    fun activeRowsIncludeOverlappingUnfinishedLine() {
        // Line 0 (sungUntil 8000) overlaps line 1's start: both lit at 3000.
        val lines = listOf(line(0L, 8_000L), line(2_000L, 3_000L))
        assertEquals(listOf(0, 1), activeLyricRows(lines, 3_000L))
        // Once line 0's known end passes, only the latest remains.
        assertEquals(listOf(1), activeLyricRows(lines, 9_000L))
    }

    @Test
    fun activeRowsExcludeGapsAndUnknownEndOverlaps() {
        val gap = LyricLine(timeMs = 1_000L, text = "")
        val unknownEnd = line(0L, null)
        val known = line(2_000L, 3_000L)
        val lines = listOf(unknownEnd, gap, known)
        // At 2500: gap (index 1) never lit as overlap; line 0 has no known end.
        assertEquals(listOf(2), activeLyricRows(lines, 2_500L))
        // But the gap IS the latest between 1000 and 2000, so it is included then.
        assertEquals(listOf(1), activeLyricRows(lines, 1_500L))
    }

    @Test
    fun phaseBoundariesFollowAnimateWindow() {
        val word = LyricWord(startMs = 1_100L, endMs = 2_000L, text = "golden")
        val once = LyricLine(timeMs = 1_000L, text = "golden hour", words = listOf(word))
        // animatesFrom = min(timeMs, first word start) = 1000.
        assertEquals(PHASE_BEFORE, lyricLinePhase(once, 999L))
        assertEquals(PHASE_MOVING, lyricLinePhase(once, 1_000L))
        assertEquals(PHASE_MOVING, lyricLinePhase(once, 2_000L))
        // animatesUntil >= last word end + 700ms settled tail.
        assertEquals(PHASE_MOVING, lyricLinePhase(once, 2_699L))
        assertEquals(PHASE_AFTER, lyricLinePhase(once, 2_701L))
    }

    @Test
    fun rtlDetectionFollowsMajorityWithPresentationShortCircuit() {
        assertTrue(isRtlText("مرحبا بالعالم"))
        assertTrue(isRtlText("שלום עולם"))
        assertTrue(!isRtlText("hello world"))
        assertTrue(!isRtlText("hello مرحبا"))
        assertTrue(isRtlText("abcיִ")) // Hebrew presentation form short-circuits
        assertTrue(!isRtlText(""))
    }

    @Test
    fun scaledFontUnitsLeavesUnspecifiedLineHeightUnspecified() {
        // #555: the app typography sets fontSize only, so headlineLarge.lineHeight is
        // Unspecified; scaling it must not throw "Cannot perform operation for Unspecified type".
        val scaled = TextStyle(fontSize = 23.sp).scaledFontUnits(0.676f)

        assertEquals(23.sp * 0.676f, scaled.fontSize)
        assertEquals(TextUnit.Unspecified, scaled.lineHeight)
        assertFalse(scaled.lineHeight.isSpecified)
    }

    @Test
    fun duetLanePaddingReservesOppositeMargin() {
        assertEquals(0.dp to 0.dp, duetLanePadding(duet = false, alignment = LyricAlignment.Start, inset = 44.dp))
        assertEquals(0.dp to 0.dp, duetLanePadding(duet = false, alignment = LyricAlignment.End, inset = 44.dp))
        // Primary (Start) line hugs start edge, reserves end lane.
        assertEquals(0.dp to 44.dp, duetLanePadding(duet = true, alignment = LyricAlignment.Start, inset = 44.dp))
        // Secondary (End) line hugs end edge, reserves start lane.
        assertEquals(44.dp to 0.dp, duetLanePadding(duet = true, alignment = LyricAlignment.End, inset = 44.dp))
    }

    @Test
    fun evaluateBackingStateWordSyncedTracksIndependentWindow() {
        val backing =
            LyricLine(
                timeMs = 2_000L,
                text = "ooh yeah",
                words =
                    listOf(
                        LyricWord(2_000L, 2_400L, "ooh"),
                        LyricWord(2_400L, 3_000L, "yeah"),
                    ),
            )
        val policy = BackingTimingPolicy(openLeadMs = 350L, closeGraceMs = 60L)
        // Before open lead: hidden, inactive, unsung even when lead is active.
        assertEquals(
            VoicePlaybackState(isVisible = false, isActive = false, isSung = false),
            evaluateBackingState(1_649L, backing, leadActive = true, isFocusLine = true, policy = policy),
        )
        // At open lead: visible ahead of first syllable, not yet active.
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = false, isSung = false),
            evaluateBackingState(1_650L, backing, leadActive = false, isFocusLine = false, policy = policy),
        )
        // During backing vocal: visible and active regardless of leadActive.
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = true, isSung = false),
            evaluateBackingState(2_500L, backing, leadActive = false, isFocusLine = false, policy = policy),
        )
        // Inside close grace period: still visible, marked sung.
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = false, isSung = true),
            evaluateBackingState(3_059L, backing, leadActive = false, isFocusLine = false, policy = policy),
        )
        // Past close grace: hidden immediately, marked sung.
        assertEquals(
            VoicePlaybackState(isVisible = false, isActive = false, isSung = true),
            evaluateBackingState(3_060L, backing, leadActive = true, isFocusLine = true, policy = policy),
        )
    }

    @Test
    fun evaluateBackingStateLineSyncedUsesExplicitWindowOrLeadFocus() {
        val explicit = LyricLine(timeMs = 4_000L, text = "echo", sungUntilMs = 5_000L)
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = true, isSung = false),
            evaluateBackingState(4_500L, explicit, leadActive = false, isFocusLine = false),
        )
        assertEquals(
            VoicePlaybackState(isVisible = false, isActive = false, isSung = true),
            evaluateBackingState(5_060L, explicit, leadActive = true, isFocusLine = true),
        )

        val untimed = LyricLine(timeMs = 4_000L, text = "echo")
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = true, isSung = false),
            evaluateBackingState(4_000L, untimed, leadActive = true, isFocusLine = false),
        )
        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = false, isSung = true),
            evaluateBackingState(4_100L, untimed, leadActive = false, isFocusLine = true),
        )
        assertEquals(
            VoicePlaybackState(isVisible = false, isActive = false, isSung = false),
            evaluateBackingState(3_900L, untimed, leadActive = false, isFocusLine = false),
        )

        assertEquals(
            VoicePlaybackState(isVisible = true, isActive = false, isSung = false),
            evaluateBackingState(0L, untimed, leadActive = false, isFocusLine = false, synced = false),
        )
    }

    @Test
    fun scaledFontUnitsScalesSpecifiedUnitsAndToleratesFullyUnspecifiedStyle() {
        val scaled = TextStyle(fontSize = 32.sp, lineHeight = 40.sp).scaledFontUnits(0.676f)
        assertEquals(32.sp * 0.676f, scaled.fontSize)
        assertEquals(40.sp * 0.676f, scaled.lineHeight)

        val untouched = TextStyle().scaledFontUnits(0.676f)
        assertEquals(TextUnit.Unspecified, untouched.fontSize)
        assertEquals(TextUnit.Unspecified, untouched.lineHeight)
    }

    @Test
    fun alignsRightHonoursLaneLockOnlyWhenLocked() {
        assertTrue(alignsRight("abc", alignEnd = true, laneLocked = true))
        assertTrue(!alignsRight("abc", alignEnd = true, laneLocked = false))
        assertTrue(alignsRight("مرحبا", alignEnd = false, laneLocked = false))
        assertTrue(!alignsRight("مرحبا", alignEnd = false, laneLocked = true))
    }

    @Test
    fun subLineDiffersFromIgnoresCaseAndWhitespace() {
        assertFalse("  Falling Down ".differsFrom("falling down"))
        assertFalse("hello".differsFrom("HELLO"))
        assertTrue("hola".differsFrom("hello"))
    }

    @Test
    fun asSubLyricLineInheritsTimingAndAlignmentWithoutWordsOrBackground() {
        val lead =
            LyricLine(
                timeMs = 1_500L,
                text = "さくら",
                sungUntilMs = 3_200L,
                words = listOf(LyricWord(1_500L, 3_200L, "さくら")),
                alignment = com.maxrave.simpmusic.data.lyrics.LyricAlignment.End,
                background = LyricLine(timeMs = 2_000L, text = "(ooh)"),
            )

        val sub = lead.asSubLyricLine("sakura")
        assertEquals(1_500L, sub.timeMs)
        assertEquals(3_200L, sub.sungUntilMs)
        assertEquals("sakura", sub.text)
        assertEquals(com.maxrave.simpmusic.data.lyrics.LyricAlignment.End, sub.alignment)
        assertTrue(sub.words.isEmpty())
        assertEquals(null, sub.background)
    }
}