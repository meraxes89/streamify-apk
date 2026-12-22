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
        strictDuration: Boolean = true,
        lines: List<LyricLine> = listOf(LyricLine(1_000L, "words")),
    ) = LyricsCandidate(
        providerId = "Test",
        title = title,
        artist = artist,
        durationMs = durationMs,
        isrc = isrc,
        strictDuration = strictDuration,
        syncTier = LyricsMatchGate.tierOf(lines),
        lines = lines,
    )

    @Test
    fun acceptsTheSameRecordingWithinTolerance() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Artist Y", durationMs = 203_000L),
            ),
        )
    }

    @Test
    fun rejectsADifferentVersionOfTheSameSong() {
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X (Live)", "Artist Y"),
            ),
        )
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X (Sped Up)", "Artist Y"),
                candidate("Song X", "Artist Y"),
            ),
        )
    }

    @Test
    fun durationToleranceFollowsTheCandidateStrictness() {
        // A TTML/KRC-exact duration is held to ±3 s; community-mirror search
        // seconds only to ±10 s — the provider says which, not the call site.
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Artist Y", durationMs = 205_000L, strictDuration = true),
            ),
        )
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Artist Y", durationMs = 205_000L, strictDuration = false),
            ),
        )
    }

    @Test
    fun isrcEqualityShortCircuitsEveryOtherCheck() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Whatever Title", "Someone", durationMs = 10_000L, isrc = "USRC17600001"),
                candidate("Totally Different", "Else", durationMs = 999_000L, isrc = "usrc17600001"),
            ),
        )
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y", isrc = "USRC17600001"),
                candidate("Song X", "Artist Y", isrc = "USRC17600002"),
            ),
        )
    }

    @Test
    fun blankCandidateArtistsAreRejectedUnlessTheIsrcMatches() {
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "", durationMs = 200_000L),
            ),
        )
        // The one exception: the ISRC names the recording without an artist.
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y", isrc = "USRC17600001"),
                candidate("Song X", "", isrc = "USRC17600001"),
            ),
        )
        // No query artists to compare against: a blank artist is not evidence.
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "", artists = listOf("")),
                candidate("Song X", ""),
            ),
        )
    }

    @Test
    fun packagingNoiseDoesNotChangeTheRecording() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X (Official Video)", "Artist Y"),
            ),
        )
    }

    @Test
    fun rejectsWhenNoArtistIsShared() {
        assertFalse(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y"),
                candidate("Song X", "Someone Else"),
            ),
        )
    }

    @Test
    fun anyCreditedQueryArtistCounts() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X", "Artist Y", artists = listOf("Artist Y", "Guest Z")),
                candidate("Song X", "Guest Z"),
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

    @Test
    fun benignVersionPhrasesMatchPlainTitle() {
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X (Radio Edit)", "Artist Y"),
                candidate("Song X", "Artist Y"),
            ),
        )
        assertTrue(
            LyricsMatchGate.accept(
                query("Song X (Album Version)", "Artist Y"),
                candidate("Song X", "Artist Y"),
            ),
        )
    }

    @Test
    fun devanagariCombiningMarksSurviveNormalization() {
        assertTrue(
            LyricsMatchGate.accept(
                query("तुम ही हो", "अरिजीत सिंह"),
                candidate("तुम ही हो", "अरिजीत सिंह"),
            ),
        )
    }
}
