package com.streamify.wrapped.external

import com.streamify.wrapped.WrappedCompiler
import com.streamify.wrapped.WrappedRankingMode
import com.streamify.wrapped.WrappedSource
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WrappedExternalHistoryPortTest {

    @Test
    fun `LastFmWrappedHistoryAdapter paginates, skips nowplaying, and feeds Tier 2 excess-count merge`() = runTest {
        val page1Json = """
            {
              "recenttracks": {
                "@attr": { "page": "1", "totalPages": "2" },
                "track": [
                  {
                    "@attr": { "nowplaying": "true" },
                    "name": "Currently Playing",
                    "artist": { "#text": "Live Artist" }
                  },
                  {
                    "name": "Midnight Run",
                    "artist": { "#text": "Neon Pulse" },
                    "album": { "#text": "Night Drive" },
                    "date": { "uts": "1796472000" }
                  }
                ]
              }
            }
        """.trimIndent()

        val page2Json = """
            {
              "recenttracks": {
                "@attr": { "page": "2", "totalPages": "2" },
                "track": [
                  {
                    "name": "Midnight Run",
                    "artist": { "#text": "Neon Pulse" },
                    "album": { "#text": "Night Drive" },
                    "date": { "uts": "1796475600" }
                  }
                ]
              }
            }
        """.trimIndent()

        val lastFmAdapter = LastFmWrappedHistoryAdapter(
            usernameProvider = { "tester" },
            apiKeyProvider = { "test-key" },
            paceDelayMs = 0L,
            httpGet = { url -> if (url.contains("page=2")) page2Json else page1Json },
        )

        val ytmAdapter = YouTubeMusicWrappedHistoryAdapter { _ ->
            listOf(
                YouTubeMusicWrappedHistoryAdapter.YtmHistoryEntry(
                    videoId = "yt-1",
                    title = "Midnight Run",
                    artistName = "Neon Pulse",
                    utcMs = 1796472000L * 1000L,
                ),
            )
        }

        val failingAdapter = object : WrappedExternalHistoryPort {
            override val source = WrappedSource.YOUTUBE_MUSIC_HISTORY
            override suspend fun fetchYearHistory(year: Int): List<com.streamify.wrapped.ExternalTrackPlay> {
                error("simulated network error")
            }
        }

        val plays = CompositeExternalHistoryProvider(
            ports = listOf(lastFmAdapter, ytmAdapter, failingAdapter),
        ).fetchAll(2026)

        // 2 dated Last.fm scrobbles (nowplaying skipped) + 1 YTM entry = 3 raw external records.
        assertEquals(3, plays.size)

        // When compiled with 0 local plays, excess-count envelope takes max(2 Last.fm, 1 YTM) = 2 plays on that day!
        val snapshot = WrappedCompiler().compile(year = 2026, externalPlays = plays)
        assertEquals(2, snapshot.totalPlayCount)
        assertEquals(0L, snapshot.totalMeasuredTimeMs)
        assertEquals(WrappedRankingMode.COUNT_FALLBACK, snapshot.coverage.rankingMode)
        assertTrue(WrappedSource.LAST_FM in snapshot.coverage.activeSources)
        assertTrue(WrappedSource.YOUTUBE_MUSIC_HISTORY in snapshot.coverage.activeSources)
    }
}
