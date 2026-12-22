package com.maxrave.simpmusic.data.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Pins the ladder's race semantics: priority await order, syllable holdback,
 * plain-text shadowing rules, lazy Genius, loser cancellation inputs, shared
 * document dedup, and the remembered-ISRC shortcut.
 */
class LyricsRepositoryTest {
    private fun line(
        timeMs: Long,
        text: String = "words",
        wordSynced: Boolean = false,
    ): LyricLine =
        if (wordSynced) {
            LyricLine(
                timeMs = timeMs,
                text = text,
                words = listOf(LyricWord(timeMs, timeMs + 500L, text)),
            )
        } else {
            LyricLine(timeMs = timeMs, text = text)
        }

    private fun result(
        source: LyricsSource,
        lines: List<LyricLine>,
    ): LyricsRepository.Result = LyricsRepository.Result(source, lines)

    private fun repository(
        http: LyricsHttp = LyricsHttp(HttpClient(MockEngine { respond("", HttpStatusCode.OK) })),
        extraFetchers: Map<LyricsSource, LyricsFetcher> = emptyMap(),
        identifyHit: suspend (LyricsQuery) -> BiniLyricsProvider.Hit? = { null },
    ): LyricsRepository =
        LyricsRepository(
            http = http,
            extraFetchers = extraFetchers,
            identifyHit = identifyHit,
        )

    private fun racingOf(vararg entries: Pair<LyricsSource, LyricsRepository.Result?>) =
        entries.map { (source, found) -> source to suspend { found } }

    // ── pick() ───────────────────────────────────────────────────────────────

    @Test
    fun syllablePriorityHoldsALineSyncedAnswerForAWordSyncedOne() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    racingOf(
                        LyricsSource.LRCLIB to result(LyricsSource.LRCLIB, listOf(line(1_000L))),
                        LyricsSource.BINI_LYRICS to
                            result(
                                LyricsSource.BINI_LYRICS,
                                listOf(line(2_000L, wordSynced = true)),
                            ),
                    ),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.BINI_LYRICS, picked?.source)
        }

    @Test
    fun withoutSyllablePriorityTheFirstTimedAnswerWins() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    racingOf(
                        LyricsSource.LRCLIB to result(LyricsSource.LRCLIB, listOf(line(1_000L))),
                        LyricsSource.BINI_LYRICS to
                            result(
                                LyricsSource.BINI_LYRICS,
                                listOf(line(2_000L, wordSynced = true)),
                            ),
                    ),
                    prioritizeSyllableSync = false,
                )
            assertEquals(LyricsSource.LRCLIB, picked?.source)
        }

    @Test
    fun aSlowWordSyncedAnswerBeatsAFastLineSyncedOneInsideTheGraceWindow() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    listOf(
                        LyricsSource.LRCLIB to
                            suspend { result(LyricsSource.LRCLIB, listOf(line(1_000L))) },
                        LyricsSource.BINI_LYRICS to
                            suspend {
                                delay(1_000L)
                                result(LyricsSource.BINI_LYRICS, listOf(line(2_000L, wordSynced = true)))
                            },
                    ),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.BINI_LYRICS, picked?.source)
        }

    @Test
    fun afterTheGraceWindowTheHeldLineSyncedAnswerWins() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    listOf(
                        LyricsSource.LRCLIB to
                            suspend { result(LyricsSource.LRCLIB, listOf(line(1_000L))) },
                        LyricsSource.BINI_LYRICS to
                            suspend {
                                delay(LyricsRepository.WORD_GRACE_MS + 500L)
                                result(LyricsSource.BINI_LYRICS, listOf(line(2_000L, wordSynced = true)))
                            },
                    ),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.LRCLIB, picked?.source)
        }

    @Test
    fun plainTextNeverShadowsALineSyncedAnswer() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    racingOf(
                        LyricsSource.GENIUS to result(LyricsSource.GENIUS, listOf(line(0L))),
                        LyricsSource.KUGOU to result(LyricsSource.KUGOU, listOf(line(3_000L))),
                    ),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.KUGOU, picked?.source)
        }

    @Test
    fun geniusIsSkippedEntirelyOnceAFallbackExists() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    racingOf(
                        LyricsSource.LRCLIB to result(LyricsSource.LRCLIB, listOf(line(0L))),
                        LyricsSource.GENIUS to
                            result(
                                LyricsSource.GENIUS,
                                listOf(line(2_000L, wordSynced = true)),
                            ),
                    ),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.LRCLIB, picked?.source)
        }

    // ── Race + dedup + identify ──────────────────────────────────────────────

    @Test
    fun withoutSyllablePriorityTheLadderOrderDecidesTheRace() =
        runTest {
            val repo =
                repository(
                    extraFetchers =
                        mapOf(
                            LyricsSource.BINI_LYRICS to
                                LyricsFetcher { _, _, _ ->
                                    ProviderHit(listOf(line(1_000L)))
                                },
                            LyricsSource.LRCLIB to
                                LyricsFetcher { _, _, _ ->
                                    ProviderHit(listOf(line(2_000L, wordSynced = true)))
                                },
                        ),
                )
            val picked =
                repo.lyrics(
                    videoId = "video000001",
                    title = "Song",
                    artist = "Artist",
                    durationMs = 180_000L,
                    sources = setOf(LyricsSource.BINI_LYRICS, LyricsSource.LRCLIB),
                    order = listOf(LyricsSource.BINI_LYRICS, LyricsSource.LRCLIB),
                    // Priority off: strict ladder order, so the first source's
                    // line-synced answer wins even though a word-synced one is
                    // racing right behind it.
                    prioritizeSyllableSync = false,
                )
            assertNotNull(picked)
            assertEquals(LyricsSource.BINI_LYRICS, picked.source)
        }

    @Test
    fun sharedDocumentsDownloadTheSameUrlOnce() =
        runTest {
            val requests = MutableStateFlow(0)
            val http =
                LyricsHttp(
                    HttpClient(
                        MockEngine {
                            requests.update { it + 1 }
                            respond("shared-body", HttpStatusCode.OK)
                        },
                    ),
                )
            val repo =
                repository(
                    http = http,
                    extraFetchers =
                        mapOf(
                            LyricsSource.BINI_LYRICS to
                                LyricsFetcher { _, _, get ->
                                    val first = get("https://example.test/song.ttml")
                                    val second = get("https://example.test/song.ttml")
                                    ProviderHit(listOf(line(1_000L, wordSynced = true)))
                                        .takeIf { first == second }
                                },
                        ),
                )
            val picked =
                repo.lyrics(
                    videoId = "video000001",
                    title = "Song",
                    artist = "Artist",
                    durationMs = 180_000L,
                    sources = setOf(LyricsSource.BINI_LYRICS),
                    order = listOf(LyricsSource.BINI_LYRICS),
                )
            assertNotNull(picked)
            assertEquals(1, requests.value)
        }

    @Test
    fun identifyIsRememberedPerVideo() =
        runTest {
            val identifies = MutableStateFlow(0)
            val repo =
                repository(
                    extraFetchers =
                        mapOf(
                            LyricsSource.BINI_LYRICS to
                                LyricsFetcher { _, _, _ ->
                                    ProviderHit(listOf(line(1_000L, wordSynced = true)))
                                },
                        ),
                    identifyHit = {
                        identifies.update { it + 1 }
                        BiniLyricsProvider.Hit(isrc = "USRC17600001")
                    },
                )
            repeat(2) {
                val picked =
                    repo.lyrics(
                        videoId = "video000001",
                        title = "Song",
                        artist = "Artist",
                        durationMs = 180_000L,
                        sources = setOf(LyricsSource.BINI_LYRICS),
                        order = listOf(LyricsSource.BINI_LYRICS),
                    )
                assertNotNull(picked)
            }
            assertEquals(1, identifies.value)
        }

    @Test
    fun disabledSourcesAreNeverContactedIncludingIdentify() =
        runTest {
            val identifies = MutableStateFlow(0)
            var lrclibCalls = 0
            val repo =
                repository(
                    extraFetchers =
                        mapOf(
                            LyricsSource.LRCLIB to
                                LyricsFetcher { _, _, _ ->
                                    lrclibCalls++
                                    ProviderHit(listOf(line(1_000L)))
                                },
                        ),
                    identifyHit = {
                        identifies.update { it + 1 }
                        BiniLyricsProvider.Hit(isrc = "USRC17600001")
                    },
                )
            val picked =
                repo.lyrics(
                    videoId = "video000001",
                    title = "Song",
                    artist = "Artist",
                    durationMs = 180_000L,
                    sources = setOf(LyricsSource.LRCLIB),
                    order = listOf(LyricsSource.LRCLIB),
                )
            assertNotNull(picked)
            assertEquals(1, lrclibCalls)
            assertEquals(0, identifies.value)
        }
}