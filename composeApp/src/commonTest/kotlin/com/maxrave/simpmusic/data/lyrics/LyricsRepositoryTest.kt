package com.maxrave.simpmusic.data.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the ladder's race semantics: priority await order, syllable holdback,
 * plain-text shadowing rules, lazy Genius, loser cancellation inputs, shared
 * document dedup, the remembered-ISRC shortcut — and that a cancelled lookup
 * propagates while an unwinding loser can neither crash it nor win it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

    // ── Race unwinding: the loser may not crash or win ───────────────────

    @Test
    fun graceWindowEarlyReturnLeavesTheLoserNoWayToCrashTheLookup() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    listOf(
                        LyricsSource.LRCLIB to
                            suspend { result(LyricsSource.LRCLIB, listOf(line(1_000L))) },
                        LyricsSource.BINI_LYRICS to
                            suspend {
                                // Loses the grace window and unwinds while the
                                // winner returns: the arrivals channel is being
                                // abandoned, never closed under its feet.
                                delay(LyricsRepository.WORD_GRACE_MS + 500L)
                                result(LyricsSource.BINI_LYRICS, listOf(line(2_000L, wordSynced = true)))
                            },
                        LyricsSource.KUGOU to
                            suspend {
                                delay(LyricsRepository.WORD_GRACE_MS + 1_000L)
                                result(LyricsSource.KUGOU, listOf(line(3_000L)))
                            },
                    ),
                    prioritizeSyllableSync = true,
                )
            // No ClosedSendChannelException escaped this scope on the way out.
            assertEquals(LyricsSource.LRCLIB, picked?.source)
        }

    @Test
    fun aCancelledLookupPropagatesInsteadOfReturningAWinner() =
        runTest {
            val repo = repository()
            var rethrownByPick = false
            var rethrownByOrder = false
            val racing =
                listOf(
                    LyricsSource.LRCLIB to
                        suspend {
                            delay(1_000_000L)
                            result(LyricsSource.LRCLIB, listOf(line(1_000L)))
                        },
                    // A stale plain winner ready and waiting behind the hang.
                    LyricsSource.KUGOU to suspend { result(LyricsSource.KUGOU, listOf(line(0L))) },
                )
            val syllable =
                launch {
                    try {
                        repo.pick(racing, prioritizeSyllableSync = true)
                    } catch (expected: CancellationException) {
                        rethrownByPick = true
                        throw expected
                    }
                }
            val ordered =
                launch {
                    try {
                        repo.pick(racing, prioritizeSyllableSync = false)
                    } catch (expected: CancellationException) {
                        rethrownByOrder = true
                        throw expected
                    }
                }
            runCurrent()
            syllable.cancel()
            ordered.cancel()
            syllable.join()
            ordered.join()
            // Neither flavour may swallow the cancellation into a miss —
            // or into returning the plain KUGOU winner waiting in line.
            assertTrue(rethrownByPick)
            assertTrue(rethrownByOrder)
        }

    @Test
    fun aSingleCancelledSourceIsAMissNotAStall() =
        runTest {
            val repo = repository()
            val picked =
                repo.pick(
                    listOf(
                        LyricsSource.LRCLIB to
                            suspend {
                                // This source's job died; the lookup itself did not.
                                throw CancellationException("source cancelled")
                            },
                        LyricsSource.KUGOU to suspend { result(LyricsSource.KUGOU, listOf(line(1_000L))) },
                    ),
                    prioritizeSyllableSync = true,
                )
            // The cancelled source scored as a miss and the survivor won —
            // had the cancellation leaked out, the receive loop would hang.
            assertEquals(LyricsSource.KUGOU, picked?.source)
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

    @Test
    fun geniusStaysLazyUnderSyllablePriority() =
        runTest {
            var geniusCalls = 0
            val withFallback =
                repository(
                    extraFetchers =
                        mapOf(
                            LyricsSource.LRCLIB to LyricsFetcher { _, _, _ -> ProviderHit(listOf(line(1_000L))) },
                            LyricsSource.GENIUS to
                                LyricsFetcher { _, _, _ ->
                                    geniusCalls++
                                    ProviderHit(listOf(line(0L, "Fallback")))
                                },
                        ),
                )
            val fallbackWinner =
                withFallback.lyrics(
                    videoId = "video000002",
                    title = "Song",
                    artist = "Artist",
                    durationMs = 180_000L,
                    sources = setOf(LyricsSource.LRCLIB, LyricsSource.GENIUS),
                    order = listOf(LyricsSource.LRCLIB, LyricsSource.GENIUS),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.LRCLIB, fallbackWinner?.source)
            assertEquals(0, geniusCalls)

            val onlyMisses =
                repository(
                    extraFetchers =
                        mapOf(
                            LyricsSource.LRCLIB to LyricsFetcher { _, _, _ -> null },
                            LyricsSource.GENIUS to
                                LyricsFetcher { _, _, _ ->
                                    geniusCalls++
                                    ProviderHit(listOf(line(0L, "Genius hit")))
                                },
                        ),
                )
            val geniusWinner =
                onlyMisses.lyrics(
                    videoId = "video000003",
                    title = "Song",
                    artist = "Artist",
                    durationMs = 180_000L,
                    sources = setOf(LyricsSource.LRCLIB, LyricsSource.GENIUS),
                    order = listOf(LyricsSource.LRCLIB, LyricsSource.GENIUS),
                    prioritizeSyllableSync = true,
                )
            assertEquals(LyricsSource.GENIUS, geniusWinner?.source)
            assertEquals(1, geniusCalls)
        }
}