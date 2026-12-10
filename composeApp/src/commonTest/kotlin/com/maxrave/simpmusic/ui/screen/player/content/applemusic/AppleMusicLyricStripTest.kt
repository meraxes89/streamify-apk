package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.data.lyrics.LyricLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppleMusicLyricStripTest {
    private fun line(words: String, start: String = "0"): Line =
        Line(
            endTimeMs = "0",
            startTimeMs = start,
            syllables = emptyList(),
            words = words,
        )

    @Test
    fun unsyncedOrEmptyReturnsEmpty() {
        assertEquals(LyricStripKind.Empty, resolveLyricStripKind(null, synced = true, currentIndex = -1))
        assertEquals(LyricStripKind.Empty, resolveLyricStripKind(emptyList(), synced = true, currentIndex = -1))
        assertEquals(LyricStripKind.Empty, resolveLyricStripKind(null, synced = false, currentIndex = -1))
        assertEquals(LyricStripKind.Empty, resolveLyricStripKind(emptyList(), synced = false, currentIndex = -1))
    }

    @Test
    fun unsyncedLinesReturnUnsynced() {
        // Lines exist but carry no timing: the strip offers to open them
        // (instrumental glyph + label + chevron) instead of sitting blank.
        assertEquals(
            LyricStripKind.Unsynced,
            resolveLyricStripKind(listOf(line("Hello")), synced = false, currentIndex = 0),
        )
    }

    @Test
    fun lineFadeAlphaUsesRemainingTimeWindow() {
        // Long line: fade window clamps to the 700ms max.
        assertEquals(0.78f, lyricStripLineAlpha(startMs = 0, endMs = 10_000, nowMs = 0))
        assertEquals(0.78f, lyricStripLineAlpha(startMs = 0, endMs = 10_000, nowMs = 9_300))
        assertEquals(0.39f, lyricStripLineAlpha(startMs = 0, endMs = 10_000, nowMs = 9_650))
        assertEquals(0f, lyricStripLineAlpha(startMs = 0, endMs = 10_000, nowMs = 10_000))
        // Short line: fade window is the 0.28 fraction (280ms here).
        assertEquals(0.39f, lyricStripLineAlpha(startMs = 0, endMs = 1_000, nowMs = 860))
        assertTrue(lyricStripLineAlpha(startMs = 5_000, endMs = 6_000, nowMs = 5_500) > 0.39f)
    }

    @Test
    fun beforeFirstSungLineReturnsIntro() {
        val lines = listOf(line("First line", "5000"), line("Second line", "9000"))
        assertEquals(LyricStripKind.Intro, resolveLyricStripKind(lines, synced = true, currentIndex = -1))
    }

    @Test
    fun leadingBlankGapLineReturnsIntro() {
        val lines = listOf(line("", "0"), line("<00:05.00>   ", "5000"), line("First sung", "8000"))
        assertEquals(LyricStripKind.Intro, resolveLyricStripKind(lines, synced = true, currentIndex = 0))
        assertEquals(LyricStripKind.Intro, resolveLyricStripKind(lines, synced = true, currentIndex = 1))
    }

    @Test
    fun midSongBlankGapLineReturnsInstrumental() {
        val lines = listOf(line("First sung", "5000"), line("", "10000"), line("Chorus", "20000"))
        assertEquals(LyricStripKind.Instrumental, resolveLyricStripKind(lines, synced = true, currentIndex = 1))
    }

    private fun renderLine(
        timeMs: Long,
        text: String,
        background: LyricLine? = null,
    ) = LyricLine(timeMs = timeMs, text = text, background = background)

    @Test
    fun renderBackingNeverBecomesStripCurrent() {
        // The backing vocal is nested inside its lead: even after its own
        // start time passes, the strip stays on the lead (BitChord policy).
        val lead = renderLine(1_000, "Lead line", background = renderLine(3_000, "(echo)"))
        val next = renderLine(6_000, "Next line")
        val lines = listOf(lead, next)
        assertEquals(LyricStripKind.RenderSung(lead, 0), resolveRenderLyricStripKind(lines, nowMs = 4_000))
        assertEquals(LyricStripKind.RenderSung(next, 1), resolveRenderLyricStripKind(lines, nowMs = 6_500))
    }

    @Test
    fun renderGapWithSoundingBackingIsInstrumental() {
        val gap = renderLine(5_000, "", background = renderLine(6_000, "(ooh)"))
        val lines = listOf(renderLine(1_000, "First"), gap, renderLine(10_000, "Back"))
        assertEquals(LyricStripKind.Instrumental, resolveRenderLyricStripKind(lines, nowMs = 7_000))
    }

    @Test
    fun renderStatesIntroUnsyncedAndFallback() {
        val lines = listOf(renderLine(5_000, "First"))
        assertEquals(LyricStripKind.Intro, resolveRenderLyricStripKind(lines, nowMs = 0))
        assertEquals(
            LyricStripKind.Unsynced,
            resolveRenderLyricStripKind(listOf(renderLine(0, "Hello")), nowMs = 1_000),
        )
        assertEquals(null, resolveRenderLyricStripKind(null, nowMs = 1_000))
        assertEquals(null, resolveRenderLyricStripKind(emptyList(), nowMs = 1_000))
    }

    @Test
    fun sungLineReturnsSungWithLine() {
        val sung = line("First sung", "5000")
        val lines = listOf(line("", "0"), sung)
        assertEquals(LyricStripKind.Sung(sung), resolveLyricStripKind(lines, synced = true, currentIndex = 1))
    }
}
