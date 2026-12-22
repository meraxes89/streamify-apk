package com.maxrave.simpmusic.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LyricsMatchGateTest {
    private fun query(
        title: String,
        artist: String,
        durationMs: Long = 200_000L,
        isrc: String? = null,
        artists: List<String> = listOf(artist),
    ) = LyricsQuery(
        videoId = "v1",
        title = title,
        artist = artist,
        durationMs = durationMs,
        isrc = isrc,
        artists = artists,
    )

    private fun candidate(
        title: String,
        artist: String,
        durationMs: Long? = 200_000L,
        isrc: String? = null,
        lines: List<LyricLine> = listOf(LyricLine(1_000L, "words")),
    ) = LyricsCandidate(
        providerId = "Test",
        title = title,
        artist = artist,
        durationMs = durationMs,
        isrc = isrc,
        syncTier = LyricsMatchGate.tierOf(lines),
        lines = lines,
    )

    @Test
    fun acceptsTheSameRecordingWithinTolerance() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Artist Y", durationMs = 203_000L),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun rejectsADifferentVersionOfTheSameSong() {
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X (Live)", "Artist Y"),
                strictDuration = true,
            ),
        )
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X (Sped Up)", "Artist Y"),
                candidate("Song X", "Artist Y"),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun durationToleranceIsStrictForTtmlAndLooseForSearchHits() {
        val candidate = candidate("Song X", "Artist Y", durationMs = 205_000L)
        assertFalse(LyricsMatchGate.accept(query("Song X", "Artist Y"), candidate, strictDuration = true))
        assertTrue(LyricsMatchGate.accept(query("Song X", "Artist Y"), candidate, strictDuration = false))
    }

    @Test
    fun isrcEqualityShortCircuitsEveryOtherCheck() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Whatever Title", "Someone", durationMs = 10_000L, isrc = "USRC17600001"),
                candidate("Totally Different", "Else", durationMs = 999_000L, isrc = "usrc17600001"),
                strictDuration = true,
            ),
        )
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y", isrc = "USRC17600001"),
                candidate("Song X", "Artist Y", isrc = "USRC17600002"),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun packagingNoiseDoesNotChangeTheRecording() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X (Official Video)", "Artist Y"),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun rejectsWhenNoArtistIsShared() {
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Someone Else"),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun anyCreditedQueryArtistCounts() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y", artists = listOf("Artist Y", "Guest Z")),
                candidate("Song X", "Guest Z"),
                strictDuration = true,
            ),
        )
    }

    @Test
    fun tiersFollowTheTimingTheyCarry() {
        assertEquals(SyncTier.NONE, LyricsMatchGate.tierOf(listOf(LyricLine(0L, "plain"))))
        assertEquals(SyncTier.LINE, LyricsMatchGate.tierOf(listOf(LyricLine(1_000L, "line"))))
        assertEquals(
            SyncTier.WORD,
            LyricsMatchGate.tierOf(
                listOf(LyricLine(1_000L, "word", words = listOf(LyricWord(1_000L, 1_400L, "word")))),
            ),
        )
    }
}