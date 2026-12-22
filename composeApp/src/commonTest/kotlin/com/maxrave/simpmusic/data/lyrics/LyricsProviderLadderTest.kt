package com.maxrave.simpmusic.data.lyrics

import com.streamify.testing.MockKtorClientFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MockEngine fixture-driven contracts for the HTTP rungs of the lyrics
 * ladder (#625, S14) — providers raced through the #615 harness, zero real
 * network: LRCLIB exact→fuzzy fallback, KuGou's three-call hash chain and
 * instrumental gate, BiniLyrics identify-by-ISRC + TTML document, SimpMusic
 * duration tolerance and rich-sync preference, Megalobiz HTML scraping, and
 * a repository-level race where a failing LRCLIB must not shadow BINI_LYRICS.
 */
class LyricsProviderLadderTest {
    private fun http(factory: MockKtorClientFactory): LyricsHttp = LyricsHttp(factory.buildClient())

    private fun query(
        title: String,
        artist: String,
        durationMs: Long,
    ) = LyricsQuery(videoId = "v1", title = title, artist = artist, durationMs = durationMs)

    /** Proven TTML shape (see [LyricsParsersTest]): two word-synced + plain lines. */
    private val ttml =
        """<?xml version="1.0" encoding="UTF-8"?>
        |<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#parameter">
        | <head><metadata>
        |  <ttm:agent xml:id="v1" type="person"/>
        |  <ttm:agent xml:id="v2" type="person"/>
        | </metadata></head>
        | <body><div>
        |  <p begin="10.0" end="14.0" ttm:agent="v1"><span begin="10.0" end="10.4">I</span> <span begin="10.5" end="11.0">been</span> <span begin="11.1" end="11.5">call</span><span begin="11.5" end="12.0">ing</span><span begin="12.1" end="13.0" ttm:role="x-bg">(ooh)</span></p>
        |  <p begin="20.0" end="22.0" ttm:agent="v2">Second line plain</p>
        | </div></body>
        |</tt>
        """.trimMargin()

    // ── LRCLIB ───────────────────────────────────────────────────────────────

    @Test
    fun lrclibExactLineSyncedHitStillSearchesForAWordSyncedSibling() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                body = """{"syncedLyrics":"[00:01.00]Hello there\n[00:05.00]Second line"}""",
            )
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/search",
                body = """[]""",
            )

            val lines =
                LrcLibLyrics
                    .lyrics(query("Blinding Lights", "The Weeknd", 200_000L), http(factory))
                    ?.lines

            assertNotNull(lines)
            assertEquals(2, lines.size)
            assertEquals(1_000L, lines.first().timeMs)
            // A line-only exact record still costs one search call: a
            // word-synced sibling is worth one extra request.
            assertEquals(2, factory.requests.size)
            assertEquals(
                "/api/get",
                factory.requests
                    .first()
                    .url.encodedPath,
            )
            assertEquals(
                "/api/search",
                factory.requests
                    .last()
                    .url.encodedPath,
            )
            // The cleaned title is what the catalogue is keyed on.
            assertEquals(
                "Blinding Lights",
                factory.requests
                    .first()
                    .url.parameters["track_name"],
            )
            assertEquals(
                "The Weeknd",
                factory.requests
                    .first()
                    .url.parameters["artist_name"],
            )
            assertEquals(
                "200",
                factory.requests
                    .first()
                    .url.parameters["duration"],
            )
        }

    @Test
    fun lrclibNoisyTitlesAreCleanedBeforeMatching() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                body = """{"syncedLyrics":"[00:01.00]Cleaned"}""",
            )
            factory.route(host = "lrclib.net", pathPrefix = "/api/search", body = """[]""")

            val lines =
                LrcLibLyrics
                    .lyrics(
                        query(
                            "Blinding Lights (Official Music Video)",
                            "The Weeknd - Topic",
                            180_000L,
                        ),
                        http(factory),
                    )?.lines

            assertNotNull(lines)
            val request = factory.requests.first()
            assertEquals("Blinding Lights", request.url.parameters["track_name"])
            assertEquals("The Weeknd - Topic", request.url.parameters["artist_name"])
        }

    @Test
    fun lrclibFallsBackToSearchAndPicksTheClosestDuration() =
        runTest {
            val factory = MockKtorClientFactory()
            // The exact `get` misses with a 404.
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                status = io.ktor.http.HttpStatusCode.NotFound,
                body = """{"message":"not found"}""",
            )
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/search",
                body =
                    """[
                        {"trackName":"Blinding Lights","artistName":"The Weeknd","syncedLyrics":"[00:01.00]Far duration","duration":420.0},
                        {"trackName":"Blinding Lights","artistName":"The Weeknd","syncedLyrics":"[00:02.00]Closest duration","duration":203.0},
                        {"trackName":"Blinding Lights","artistName":"The Weeknd","syncedLyrics":"","duration":200.0}
                    ]""",
            )

            val lines =
                LrcLibLyrics
                    .lyrics(query("Blinding Lights", "The Weeknd", 200_000L), http(factory))
                    ?.lines

            assertNotNull(lines)
            assertEquals(1, lines.size)
            assertEquals("Closest duration", lines.first().text)
            // Two ladder calls only: the failed get, then the search.
            assertEquals(2, factory.requests.size)
            assertEquals(
                "/api/get",
                factory.requests
                    .first()
                    .url.encodedPath,
            )
            assertEquals(
                "/api/search",
                factory.requests
                    .last()
                    .url.encodedPath,
            )
        }

    @Test
    fun lrclibRanksDurationBearingHitsAheadOfNullDurationOnes() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                status = io.ktor.http.HttpStatusCode.NotFound,
                body = """{"message":"not found"}""",
            )
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/search",
                body =
                    """[
                        {"trackName":"Song X","artistName":"Artist Y","syncedLyrics":"[00:01.00]No duration"},
                        {"trackName":"Song X","artistName":"Artist Y","duration":200.0,"syncedLyrics":"[00:02.00]Timed cut"}
                    ]""",
            )

            val lines =
                LrcLibLyrics
                    .lyrics(query("Song X", "Artist Y", 200_000L), http(factory))
                    ?.lines

            assertNotNull(lines)
            // The first search row carries no duration: it never beats the
            // row that was matched on one, whatever order the API used.
            assertEquals("Timed cut", lines.first().text)
        }

    @Test
    fun lrclibLyricsfileWordSyncBeatsALineSyncedExactHit() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                body = """{"trackName":"Song X","artistName":"Artist Y","duration":200.0,"syncedLyrics":"[00:01.00]Hello world"}""",
            )
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/search",
                body =
                    """[{
                        "trackName":"Song X","artistName":"Artist Y","duration":200.0,
                        "hasWordSync":true,
                        "lyricsfile":"version: 1.0\nmetadata:\n  title: Song X\n  artist: Artist Y\nlines:\n  - text: Hello world\n    start_ms: 1000\n    words:\n      - text: Hello\n        start_ms: 1000\n        end_ms: 1400\n      - text: ' world'\n        start_ms: 1500\n        end_ms: 1900\n"
                    }]""",
            )

            val hit = LrcLibLyrics.lyrics(query("Song X", "Artist Y", 200_000L), http(factory))

            assertNotNull(hit)
            assertTrue(hit.lines.any { it.isWordSynced })
            assertEquals(
                listOf("Hello", "world"),
                hit.lines
                    .first()
                    .words
                    .map { it.text },
            )
        }

    @Test
    fun lrclibRejectsASearchHitForADifferentRecording() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/get",
                status = io.ktor.http.HttpStatusCode.NotFound,
                body = """{"message":"not found"}""",
            )
            factory.route(
                host = "lrclib.net",
                pathPrefix = "/api/search",
                body =
                    """[{
                        "trackName":"Song X (Live)","artistName":"Artist Y","duration":200.0,
                        "syncedLyrics":"[00:01.00]Wrong edit"
                    }]""",
            )

            assertNull(LrcLibLyrics.lyrics(query("Song X", "Artist Y", 200_000L), http(factory)))
        }

    // ── LrcCx ───────────────────────────────────────────────────────────────

    @Test
    fun lrcCxPrefersTtmlInsideTheDurationWindow() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "api.lrc.cx",
                pathPrefix = "/jsonapi",
                body =
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("title", "Far")
                                put("artist", "Artist Y")
                                put("duration", JsonPrimitive(420.0))
                                put("lrc", JsonPrimitive("[00:01.00]Far cut"))
                            },
                        )
                        add(
                            buildJsonObject {
                                put("title", "Song X")
                                put("artist", "Artist Y")
                                put("duration", JsonPrimitive(200.0))
                                put("lrc", JsonPrimitive("[00:01.00]Plain cut"))
                            },
                        )
                        add(
                            buildJsonObject {
                                put("title", "Song X")
                                put("artist", "Artist Y")
                                put("duration", JsonPrimitive(200_000.0))
                                put("lrc_ttml", JsonPrimitive(ttml))
                            },
                        )
                    }.toString(),
            )

            val hit = LrcCxLyricsProvider.lyrics(query("Song X", "Artist Y", 200_000L), http(factory))

            assertNotNull(hit)
            assertTrue(hit.lines.any { it.isWordSynced })
            // Album is absent from the query, so it is not sent.
            assertEquals(
                "Song X",
                factory.requests
                    .single()
                    .url.parameters["title"],
            )
            assertNull(
                factory.requests
                    .single()
                    .url.parameters["album"],
            )
        }

    // ── Paxsenix ────────────────────────────────────────────────────────────

    @Test
    fun paxsenixSearchesItunesThenFetchesLyricsByTrackId() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "itunes.apple.com",
                pathPrefix = "/search",
                body =
                    """{"results":[
                        {"trackId":7,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":420000},
                        {"trackId":42,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":200500}
                    ]}""",
            )
            factory.route(
                host = "lyrics.paxsenix.org",
                pathPrefix = "/apple-music/lyrics",
                body = buildJsonObject { put("ttmlContent", JsonPrimitive(ttml)) }.toString(),
            )

            val hit = PaxsenixLyricsProvider.lyrics(query("Song X", "Artist Y", 200_000L), http(factory))

            assertNotNull(hit)
            assertTrue(hit.lines.any { it.isWordSynced })
            assertEquals(
                "42",
                factory.requests
                    .last()
                    .url.parameters["id"],
            )
        }

    @Test
    fun paxsenixSendsNothingWhenTheiTunesCutIsFarOff() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "itunes.apple.com",
                pathPrefix = "/search",
                body = """{"results":[{"trackId":7,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":420000}]}""",
            )

            assertNull(PaxsenixLyricsProvider.lyrics(query("Song X", "Artist Y", 200_000L), http(factory)))
            assertEquals(1, factory.requests.size)
        }

    @Test
    fun paxsenixSyllablesOutsideTheirLineOrWithoutLengthStayLineSynced() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "itunes.apple.com",
                pathPrefix = "/search",
                body = """{"results":[{"trackId":42,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":200000}]}""",
            )
            factory.route(
                host = "lyrics.paxsenix.org",
                pathPrefix = "/apple-music/lyrics",
                body =
                    """{"type":"Syllable","content":[
                        {"timestamp":1000,"text":[
                            {"text":"Early","timestamp":500,"endtime":900},
                            {"text":" word","timestamp":1000,"endtime":1500}
                        ]},
                        {"timestamp":3000,"text":[
                            {"text":"Flat","timestamp":3000,"endtime":3000}
                        ]}
                    ]}""",
            )

            val hit = PaxsenixLyricsProvider.lyrics(query("Song X", "Artist Y", 200_000L), http(factory))

            assertNotNull(hit)
            // A word before its line's stamp, and a word with no length: both
            // sweeps are stripped, both lines still sing, line-synced.
            assertFalse(hit.lines[0].isWordSynced)
            assertEquals("Early word", hit.lines[0].text)
            assertFalse(hit.lines[1].isWordSynced)
            assertEquals("Flat", hit.lines[1].text)
        }

    // ── KuGou ───────────────────────────────────────────────────────────────

    @Test
    fun kugouChainsHashSearchThenDownloadAndFiltersByDuration() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "mobileservice.kugou.com",
                pathPrefix = "/api/v3/search/song",
                body =
                    """
                    {"data":{"info":[
                        {"hash":"H_FAR","duration":250},
                        {"hash":"H_NEAR","duration":200}
                    ]}}
                    """.trimIndent(),
            )
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/search",
                body =
                    """{"candidates":[{
                        "id":"42","accesskey":"ak42","krctype":0,
                        "song":"Song X","singer":"Artist Y","duration":200000
                    }]}""",
            )
            val lrc = "[00:01.00]Kugou line one\n[00:04.00]Kugou line two"
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/download",
                body = """{"content":"${Base64.encode(lrc.encodeToByteArray())}"}""",
            )

            val query = LyricsQuery(videoId = "v1", title = "Song X", artist = "Artist Y", durationMs = 200_000L)
            val hit = KuGouProvider.lyrics(query, http(factory))

            assertNotNull(hit)
            assertEquals(2, hit.lines.size)
            assertEquals(1_000L, hit.lines.first().timeMs)
            // The answer carries its recording facts for the repository's gate.
            assertEquals("Song X", hit.candidate?.title)
            assertEquals("Artist Y", hit.candidate?.artist)
            assertEquals(200_000L, hit.candidate?.durationMs)
            assertEquals(true, hit.candidate?.strictDuration)

            // The song search ranked the in-tolerance hash first…
            assertEquals("H_NEAR", factory.requests[1].url.parameters["hash"])
            // …and the download used the candidate from the lyrics search.
            assertEquals("42", factory.requests[2].url.parameters["id"])
            assertEquals("ak42", factory.requests[2].url.parameters["accesskey"])
        }

    @Test
    fun kugouInstrumentalNoticeIsNoLyricsAtAll() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "mobileservice.kugou.com",
                pathPrefix = "/api/v3/search/song",
                body = """{"data":{"info":[{"hash":"H1","duration":200}]}}""",
            )
            factory.route(host = "lyrics.kugou.com", pathPrefix = "/search", body = """{"candidates":[{"id":"7","accesskey":"ak7"}]}""")
            val notice = "[00:00.00]纯音乐，请欣赏"
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/download",
                body = """{"content":"${Base64.encode(notice.encodeToByteArray())}"}""",
            )

            val query = LyricsQuery(videoId = "v1", title = "Instrumental", artist = "Anyone", durationMs = 200_000L)
            assertNull(KuGouProvider.lyrics(query, http(factory)))
        }

    // ── BiniLyrics ──────────────────────────────────────────────────────────

    @Test
    fun biniIdentifiesByIsrcAloneAndFetchesTheTtmlDocument() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lyrics-api.binimum.org",
                pathPrefix = "/",
                body =
                    """
                    {"total":1,"results":[{
                        "track_name":"Song X",
                        "artist_name":"Artist Y",
                        "duration":200,
                        "isrc":"USRC17600001",
                        "timing_type":"word",
                        "lyricsUrl":"https://docs.test/song.ttml"
                    }]}
                    """.trimIndent(),
            )
            factory.route(host = "docs.test", pathPrefix = "/song.ttml", body = ttml)

            val query =
                LyricsQuery(
                    videoId = "vid",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    album = null,
                    isrc = "USRC17600001",
                )
            val lyricsHttp = http(factory)

            // With a known ISRC, the search carries the recording alone.
            val hit = BiniLyricsProvider.identify(query, lyricsHttp)
            assertNotNull(hit)
            assertEquals("USRC17600001", hit.isrc)
            assertEquals(
                "isrc",
                factory.requests
                    .first()
                    .url.parameters
                    .names()
                    .single(),
            )

            // The hit's document is fetched through the caller's shared `get`.
            val match =
                BiniLyricsProvider.lyrics(query, lyricsHttp, { url -> lyricsHttp.get(url) }, knownHit = hit)
            assertNotNull(match)
            assertEquals("USRC17600001", match.isrc)
            assertTrue(match.lines.any { it.isWordSynced })
            // Exactly two requests: the identify search and the TTML document.
            assertEquals(2, factory.requests.size)
            assertEquals(
                "docs.test",
                factory.requests
                    .last()
                    .url.host,
            )
        }

    @Test
    fun biniSearchMissesGracefullyAndBestFiltersWrongVersions() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "lyrics-api.binimum.org",
                pathPrefix = "/",
                status = io.ktor.http.HttpStatusCode.NotFound,
                body = """{"results":[]}""",
            )

            val query = LyricsQuery(videoId = "vid", title = "Unknown", artist = "Nobody", durationMs = 200_000L)
            assertNull(BiniLyricsProvider.identify(query, http(factory)))

            // The same checks as lrc.red's search gate apply to Bini's results
            // (ISRC format, version words, credited artist, duration tolerance):
            val hits =
                listOf(
                    BiniLyricsProvider.Hit(isrc = "USRC17600001", trackName = "Song X", artistName = "Artist Y", duration = 200),
                    BiniLyricsProvider.Hit(isrc = "USRC17600002", trackName = "Song X (Live)", artistName = "Artist Y", duration = 200),
                    BiniLyricsProvider.Hit(isrc = "USRC17600003", trackName = "Song X", artistName = "Someone Else", duration = 200),
                )
            val best = BiniLyricsProvider.best(hits, "Song X", "Artist Y", 200_000L)
            assertEquals("USRC17600001", best?.isrc)
        }

    // ── SimpMusic ────────────────────────────────────────────────────────────

    @Test
    fun simpMusicPrefersRichSyncAndFiltersDurations() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "api-lyrics.simpmusic.org",
                pathPrefix = "/v1/",
                body =
                    """
                    {"success":true,"data":[
                        {"id":"rec_far","vote":1,"duration":250,"syncedLyrics":"[00:01.00]Far cut"},
                        {"id":"rec_rich","vote":9,"duration":200,
                         "richSyncLyrics":"[00:01.00]<00:01.00>Hello <00:01.50>world",
                         "syncedLyrics":"[00:01.00]Hello world"}
                    ]}
                    """.trimIndent(),
            )

            val match = SimpMusicLyricsProvider.lyrics("vid_rich", 200_000L, http(factory))

            assertNotNull(match)
            assertEquals("rec_rich", match.recordId)
            assertEquals(9, match.vote)
            val line = match.lines.single()
            // Word timings came from the rich sync, not the plain line.
            assertTrue(line.isWordSynced)
            assertEquals(listOf("Hello", "world"), line.words.map { it.text })
        }

    @Test
    fun simpMusicGeoblockAndUnsuccessfulResponsesAreMisses() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "api-lyrics.simpmusic.org",
                pathPrefix = "/v1/blocked",
                status = io.ktor.http.HttpStatusCode.Forbidden,
                body = """{"message":"denied"}""",
            )

            assertNull(SimpMusicLyricsProvider.lyrics("blocked", 200_000L, http(factory)))

            val factory2 = MockKtorClientFactory()
            factory2.route(host = "api-lyrics.simpmusic.org", pathPrefix = "/v1/", body = """{"success":false,"data":null}""")
            assertNull(SimpMusicLyricsProvider.lyrics("unlucky", 200_000L, http(factory2)))

            // A blank video id never goes out at all.
            val factory3 = MockKtorClientFactory()
            factory3.route(host = "api-lyrics.simpmusic.org", pathPrefix = "/v1/", body = """{"success":true}""")
            assertNull(SimpMusicLyricsProvider.lyrics("", 200_000L, http(factory3)))
            assertTrue(factory3.requests.isEmpty())
        }

    // ── Megalobiz ───────────────────────────────────────────────────────────

    @Test
    fun megalobizScrapesSearchLinkThenLrcBodyFromHtml() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "www.megalobiz.com",
                pathPrefix = "/searchall",
                body = """results <a href="/lrc/maker/download/abc?x=1&amp;y=2">download</a> end""",
            )
            factory.route(
                host = "www.megalobiz.com",
                pathPrefix = "/lrc/maker/download/abc",
                body =
                    """noise <span id="lrc_abc_details">[00:02.00]Line A<br/>[00:07.00]Line B</span> trailing""",
            )

            val query = LyricsQuery(videoId = "v1", title = "Song X", artist = "Artist Y", durationMs = 200_000L)
            val lines = MegalobizProvider.lyrics(query, http(factory))

            assertNotNull(lines)
            assertEquals(2, lines.size)
            assertEquals("Line A", lines.first().text)
            assertEquals(2_000L, lines.first().timeMs)
            // The &amp; entity in the scraped link is decoded before the fetch.
            assertEquals("1", factory.requests[1].url.parameters["x"])
            assertEquals("2", factory.requests[1].url.parameters["y"])
        }

    // ── Repository-level race through the real fetch paths ──────────────────

    @Test
    fun failingLrclibNeverShadowsBiniThroughTheRealLadder() =
        runTest {
            val factory = MockKtorClientFactory()
            // LRCLIB is hard-down.
            factory.route(host = "lrclib.net", pathPrefix = "/api", status = io.ktor.http.HttpStatusCode.InternalServerError, body = "boom")
            // BiniLyrics identify answers with a word-timed document URL…
            factory.route(
                host = "lyrics-api.binimum.org",
                pathPrefix = "/",
                body =
                    """
                    {"total":1,"results":[{
                        "track_name":"Song X",
                        "artist_name":"Artist Y",
                        "duration":200,
                        "isrc":"USRC17600001",
                        "lyricsUrl":"https://docs.test/song.ttml"
                    }]}
                    """.trimIndent(),
            )
            // …and the document itself is served once, shared across sources.
            factory.route(host = "docs.test", pathPrefix = "/song.ttml", body = ttml)

            val repository =
                LyricsRepository(
                    http = http(factory),
                    // The same identify the repository would default to, but
                    // pinned to the mock engine (the private default builds
                    // its own client).
                    identifyHit = { query -> BiniLyricsProvider.identify(query.copy(isrc = null), http(factory)) },
                )

            val picked =
                repository.lyrics(
                    videoId = "video000001",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    sources = setOf(LyricsSource.LRCLIB, LyricsSource.BINI_LYRICS),
                    order = listOf(LyricsSource.LRCLIB, LyricsSource.BINI_LYRICS),
                    prioritizeSyllableSync = true,
                )

            assertNotNull(picked)
            assertEquals(LyricsSource.BINI_LYRICS, picked.source)
            assertTrue(picked.lines.any { it.isWordSynced })
            assertFalse(picked.lines.isEmpty())
        }

    // ── Repository-level match-gate enforcement ───────────────────────────

    @Test
    fun kugouAnswersForAnotherRecordingAreGatedByTheRepository() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "mobileservice.kugou.com",
                pathPrefix = "/api/v3/search/song",
                body = """{"data":{"info":[{"hash":"H1","duration":200}]}}""",
            )
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/search",
                body =
                    """{"candidates":[{
                        "id":"7","accesskey":"ak7","krctype":0,
                        "song":"Song X","singer":"Someone Else","duration":200000
                    }]}""",
            )
            val lrc = "[00:01.00]A perfectly singable wrong cut"
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/download",
                body = """{"content":"${Base64.encode(lrc.encodeToByteArray())}"}""",
            )

            val picked =
                LyricsRepository(http = http(factory)).lyrics(
                    videoId = "v1",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    sources = setOf(LyricsSource.KUGOU),
                    order = listOf(LyricsSource.KUGOU),
                )

            // The lyrics are fine; the recording is not: another artist's
            // words are an honest miss, not a win.
            assertNull(picked)
        }

    @Test
    fun kugouAnswersAreHeldToTheStrictDurationWindow() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "mobileservice.kugou.com",
                pathPrefix = "/api/v3/search/song",
                body = """{"data":{"info":[{"hash":"H1","duration":200}]}}""",
            )
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/search",
                body =
                    """{"candidates":[{
                        "id":"7","accesskey":"ak7","krctype":0,
                        "song":"Song X","singer":"Artist Y","duration":204000
                    }]}""",
            )
            val lrc = "[00:01.00]Same name, different cut"
            factory.route(
                host = "lyrics.kugou.com",
                pathPrefix = "/download",
                body = """{"content":"${Base64.encode(lrc.encodeToByteArray())}"}""",
            )

            val picked =
                LyricsRepository(http = http(factory)).lyrics(
                    videoId = "v1",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    sources = setOf(LyricsSource.KUGOU),
                    order = listOf(LyricsSource.KUGOU),
                )

            // 4 s apart is inside the loose search window but outside the
            // strict ±3 s one a KuGou (catalogue ms) candidate must meet.
            assertNull(picked)
        }

    @Test
    fun paxsenixAnswersAreHeldToTheStrictDurationWindow() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "itunes.apple.com",
                pathPrefix = "/search",
                // 205 s against a 200 s query: within the provider's own ±5 s
                // pre-filter, outside the gate's strict ±3 s.
                body =
                    """{"results":[{"trackId":42,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":205000}]}""",
            )
            factory.route(
                host = "lyrics.paxsenix.org",
                pathPrefix = "/apple-music/lyrics",
                body = buildJsonObject { put("ttmlContent", JsonPrimitive(ttml)) }.toString(),
            )

            val picked =
                LyricsRepository(http = http(factory)).lyrics(
                    videoId = "v1",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    sources = setOf(LyricsSource.PAXSENIX),
                    order = listOf(LyricsSource.PAXSENIX),
                )

            assertNull(picked)
        }

    @Test
    fun paxsenixSkipsWrongArtistBeforePicking() =
        runTest {
            val ttml =
                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Hello </span><span begin="00:02.000" end="00:03.000">world</span></p></div></body></tt>"""
            val factory = MockKtorClientFactory()
            factory.route(
                host = "itunes.apple.com",
                pathPrefix = "/search",
                body =
                    """{"results":[""" +
                        """{"trackId":1,"trackName":"Song X","artistName":"Wrong Artist","trackTimeMillis":200000},""" +
                        """{"trackId":2,"trackName":"Song X","artistName":"Artist Y","trackTimeMillis":201000}""" +
                        """]}""",
            )
            factory.route(
                host = "lyrics.paxsenix.org",
                pathPrefix = "/apple-music/lyrics",
                body = buildJsonObject { put("ttmlContent", JsonPrimitive(ttml)) }.toString(),
            )

            val picked =
                LyricsRepository(http = http(factory)).lyrics(
                    videoId = "v2",
                    title = "Song X",
                    artist = "Artist Y",
                    durationMs = 200_000L,
                    sources = setOf(LyricsSource.PAXSENIX),
                    order = listOf(LyricsSource.PAXSENIX),
                )

            assertEquals(LyricsSource.PAXSENIX, picked?.source)
            assertEquals(
                "2",
                factory.requests
                    .last()
                    .url.parameters["id"],
            )
        }

    @Test
    fun lrcCxSkipsWrongArtistAndHandlesLongDurationInSeconds() =
        runTest {
            val ttml =
                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Long </span><span begin="00:02.000" end="00:03.000">track</span></p></div></body></tt>"""
            val factory = MockKtorClientFactory()
            factory.route(
                host = "api.lrc.cx",
                pathPrefix = "/jsonapi",
                body =
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("title", JsonPrimitive("Epic"))
                                put("artist", JsonPrimitive("Wrong Artist"))
                                put("duration", JsonPrimitive(1200.0))
                                put("lrc_ttml", JsonPrimitive(ttml))
                            },
                        )
                        add(
                            buildJsonObject {
                                put("title", JsonPrimitive("Epic"))
                                put("artist", JsonPrimitive("Artist Y"))
                                put("duration", JsonPrimitive(1200.0))
                                put("lrc_ttml", JsonPrimitive(ttml))
                            },
                        )
                    }.toString(),
            )

            val picked =
                LyricsRepository(http = http(factory)).lyrics(
                    videoId = "v3",
                    title = "Epic",
                    artist = "Artist Y",
                    durationMs = 1_200_000L,
                    sources = setOf(LyricsSource.LRC_CX),
                    order = listOf(LyricsSource.LRC_CX),
                )

            assertEquals(LyricsSource.LRC_CX, picked?.source)
        }
}