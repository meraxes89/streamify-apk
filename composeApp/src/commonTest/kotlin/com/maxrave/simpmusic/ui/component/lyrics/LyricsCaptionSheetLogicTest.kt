package com.maxrave.simpmusic.ui.component.lyrics

import com.maxrave.simpmusic.data.lyrics.LyricsProviderState
import com.maxrave.simpmusic.data.lyrics.LyricsSource
import com.maxrave.simpmusic.viewModel.LyricsProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pins the caption label resolution, sheet tap rules, and drag-reorder moves. */
class LyricsCaptionSheetLogicTest {
    @Test
    fun ladderSourceLabelWinsOverLegacyProvider() {
        assertEquals(
            "BiniLyrics",
            lyricsCaptionLabel(LyricsSource.BINI_LYRICS, LyricsProvider.SIMPMUSIC),
        )
    }

    @Test
    fun legacyProviderLabelsWhenNoLadderSource() {
        assertEquals("SimpMusic", lyricsCaptionLabel(null, LyricsProvider.SIMPMUSIC))
        assertEquals("LRCLIB", lyricsCaptionLabel(null, LyricsProvider.LRCLIB))
        assertEquals("Saved lyrics", lyricsCaptionLabel(null, LyricsProvider.OFFLINE))
        assertEquals("YouTube Music (SLYR)", lyricsCaptionLabel(null, LyricsProvider.YTM_ATV))
    }

    @Test
    fun nothingToCaptionIsNull() {
        assertNull(lyricsCaptionLabel(null, null))
    }

    @Test
    fun sheetRowsDisableOnlyForCurrentAndKnownMisses() {
        assertTrue(providerSheetRowEnabled(LyricsProviderState.FOUND, isCurrent = false))
        assertTrue(providerSheetRowEnabled(LyricsProviderState.FETCHING, isCurrent = false))
        assertTrue(providerSheetRowEnabled(LyricsProviderState.NOT_FETCHED, isCurrent = false))
        assertFalse(providerSheetRowEnabled(LyricsProviderState.FOUND, isCurrent = true))
        assertFalse(providerSheetRowEnabled(LyricsProviderState.NOT_FOUND, isCurrent = false))
    }

    @Test
    fun onlyCachedTapsDismissTheSheetImmediately() {
        assertTrue(shouldDismissAfterProviderTap(LyricsProviderState.FOUND))
        assertFalse(shouldDismissAfterProviderTap(LyricsProviderState.FETCHING))
        assertFalse(shouldDismissAfterProviderTap(LyricsProviderState.NOT_FETCHED))
        assertFalse(shouldDismissAfterProviderTap(LyricsProviderState.NOT_FOUND))
    }

    @Test
    fun movedSourceRelocatesAndClamps() {
        val order = listOf(LyricsSource.LRC_RED, LyricsSource.BINI_LYRICS, LyricsSource.UNISON, LyricsSource.LRCLIB)
        assertEquals(
            listOf(LyricsSource.BINI_LYRICS, LyricsSource.UNISON, LyricsSource.LRC_RED, LyricsSource.LRCLIB),
            movedSource(order, LyricsSource.LRC_RED, targetIndex = 2),
        )
        assertEquals(
            listOf(LyricsSource.BINI_LYRICS, LyricsSource.UNISON, LyricsSource.LRCLIB, LyricsSource.LRC_RED),
            movedSource(order, LyricsSource.LRC_RED, targetIndex = 99),
        )
        assertEquals(order, movedSource(order, LyricsSource.LRC_RED, targetIndex = 0))
        assertEquals(order, movedSource(order, LyricsSource.GENIUS, targetIndex = 2))
    }
}