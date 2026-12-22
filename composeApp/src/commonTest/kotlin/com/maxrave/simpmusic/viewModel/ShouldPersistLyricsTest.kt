package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.LyricsEntity
import com.maxrave.domain.data.model.metadata.Line
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins the Room write guard used by SharedViewModel.updateLyrics(). */
class ShouldPersistLyricsTest {
    private val lineA =
        Line(
            endTimeMs = "2000",
            startTimeMs = "1000",
            syllables = emptyList(),
            words = "<00:01.000>Hello",
        )
    private val lineB =
        Line(
            endTimeMs = "2000",
            startTimeMs = "1000",
            syllables = emptyList(),
            words = "Hello",
        )
    private val lineC =
        Line(
            endTimeMs = "2000",
            startTimeMs = "1000",
            syllables = emptyList(),
            words = "<00:01.000>World",
        )

    private fun entity(
        syncType: String,
        lines: List<Line>,
    ) = LyricsEntity(
        videoId = "v1",
        error = false,
        lines = lines,
        syncType = syncType,
    )

    @Test
    fun writesWhenNothingIsSaved() {
        assertTrue(shouldPersistLyrics(null, "LINE_SYNCED", listOf(lineB), forcePersist = false))
    }

    @Test
    fun automaticWritesRefuseDowngradeAndWordSyncClobber() {
        val rich = entity("RICH_SYNCED", listOf(lineA))
        assertFalse(shouldPersistLyrics(rich, "LINE_SYNCED", listOf(lineB), forcePersist = false))
        assertFalse(shouldPersistLyrics(rich, "RICH_SYNCED", listOf(lineC), forcePersist = false))
    }

    @Test
    fun manualSelectionOverridesTierGuardButSkipsIdentical() {
        val rich = entity("RICH_SYNCED", listOf(lineA))
        assertTrue(shouldPersistLyrics(rich, "LINE_SYNCED", listOf(lineB), forcePersist = true))
        assertTrue(shouldPersistLyrics(rich, "RICH_SYNCED", listOf(lineC), forcePersist = true))
        assertFalse(shouldPersistLyrics(rich, "RICH_SYNCED", listOf(lineA), forcePersist = true))
    }
}