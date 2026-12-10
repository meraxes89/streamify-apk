package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import com.maxrave.domain.data.model.metadata.Line
import kotlin.test.Test
import kotlin.test.assertEquals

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
        assertEquals(
            LyricStripKind.Empty,
            resolveLyricStripKind(listOf(line("Hello")), synced = false, currentIndex = 0),
        )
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

    @Test
    fun sungLineReturnsSungWithLine() {
        val sung = line("First sung", "5000")
        val lines = listOf(line("", "0"), sung)
        assertEquals(LyricStripKind.Sung(sung), resolveLyricStripKind(lines, synced = true, currentIndex = 1))
    }
}
