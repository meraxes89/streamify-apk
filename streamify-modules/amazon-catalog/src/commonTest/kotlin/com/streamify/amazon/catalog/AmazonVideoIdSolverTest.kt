package com.streamify.amazon.catalog

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AmazonVideoIdSolverTest {

    @Test
    fun rejectsGenericTitleWithZeroArtistMatchViaDimensionFloor() = runTest {
        val port = FakeSearchPort(
            atvResults = listOf(
                YtmCandidate(
                    videoId = "abc12345678",
                    title = "Stay",
                    artist = "Completely Wrong Artist",
                    durationMs = 200_000L,
                    videoType = YtmVideoType.ATV
                )
            )
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })
        val track = AmazonTrack(
            id = "amzn:track:STAY1",
            videoId = "",
            title = "Stay",
            artists = listOf(AmazonArtistRef("The Kid LAROI")),
            durationSeconds = 200,
            rawAsin = "STAY1"
        )

        val outcome = solver.resolve(track)
        assertIs<ResolveOutcome.NotFound>(outcome)
    }

    @Test
    fun suffixOnlyQualifiersDoNotFalsePositiveOnMainStem() = runTest {
        val port = FakeSearchPort(
            atvResults = listOf(
                YtmCandidate(
                    videoId = "1D_LIVE_001",
                    title = "Live While We're Young",
                    artist = "One Direction",
                    durationMs = 200_000L,
                    videoType = YtmVideoType.ATV
                )
            )
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })
        val track = AmazonTrack(
            id = "amzn:track:1D1",
            videoId = "",
            title = "Live While We're Young",
            artists = listOf(AmazonArtistRef("One Direction")),
            durationSeconds = 200,
            rawAsin = "1D1"
        )

        val outcome = solver.resolve(track)
        val matched = assertIs<ResolveOutcome.Matched>(outcome)
        assertEquals("1D_LIVE_001", matched.match.videoId)
    }

    @Test
    fun penalizesExplicitToCleanSwapSoExplicitSiblingWins() = runTest {
        val port = FakeSearchPort(
            atvResults = listOf(
                YtmCandidate(
                    videoId = "CLEAN_EDIT1",
                    title = "Starboy",
                    artist = "The Weeknd",
                    durationMs = 230_000L,
                    videoType = YtmVideoType.ATV,
                    isExplicit = false
                ),
                YtmCandidate(
                    videoId = "EXPLICIT_01",
                    title = "Starboy",
                    artist = "The Weeknd",
                    durationMs = 230_000L,
                    videoType = YtmVideoType.ATV,
                    isExplicit = true
                )
            )
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })
        val track = AmazonTrack(
            id = "amzn:track:STAR1",
            videoId = "",
            title = "Starboy",
            artists = listOf(AmazonArtistRef("The Weeknd")),
            durationSeconds = 230,
            rawAsin = "STAR1",
            isExplicit = true
        )

        val outcome = solver.resolve(track)
        val matched = assertIs<ResolveOutcome.Matched>(outcome)
        assertEquals("EXPLICIT_01", matched.match.videoId)
    }

    @Test
    fun hybridRelativeDurationGuardProtectsInterludesAndLongTracks() = runTest {
        val port = FakeSearchPort(
            atvResults = listOf(
                YtmCandidate(
                    videoId = "INTERLUDE_1",
                    title = "Intro",
                    artist = "Artist X",
                    durationMs = 64_000L, // 19s drift on a 45s track (> 10s cap) -> reject
                    videoType = YtmVideoType.ATV
                ),
                YtmCandidate(
                    videoId = "LONG_TRACK1",
                    title = "Echoes",
                    artist = "Pink Floyd",
                    durationMs = 562_000L, // 22s drift on a 540s track (within 28s cap) -> accept
                    videoType = YtmVideoType.ATV
                )
            )
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })

        val shortOutcome = solver.resolve(
            AmazonTrack("1", "", "Intro", listOf(AmazonArtistRef("Artist X")), durationSeconds = 45, rawAsin = "SHORT1")
        )
        assertIs<ResolveOutcome.NotFound>(shortOutcome)

        val longOutcome = solver.resolve(
            AmazonTrack("2", "", "Echoes", listOf(AmazonArtistRef("Pink Floyd")), durationSeconds = 540, rawAsin = "LONG1")
        )
        assertIs<ResolveOutcome.Matched>(longOutcome)
    }

    @Test
    fun pass0IsrcDirectProbeResolvesCrossScriptTracks() = runTest {
        val port = FakeSearchPort(
            byQuery = mapOf(
                "JPU901902914" to listOf(
                    YtmCandidate(
                        videoId = "YORU_KAKERU",
                        title = "Yoru ni Kakeru",
                        artist = "YOASOBI",
                        durationMs = 261_000L,
                        videoType = YtmVideoType.ATV
                    )
                )
            )
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })
        val track = AmazonTrack(
            id = "amzn:track:YOASOBI1",
            videoId = "",
            title = "Yoru ni Kakeru",
            artists = listOf(AmazonArtistRef("YOASOBI")),
            durationSeconds = 261,
            rawAsin = "YOASOBI1",
            isrc = "JPU901902914"
        )

        val outcome = solver.resolve(track)
        val matched = assertIs<ResolveOutcome.Matched>(outcome)
        assertEquals(ResolutionPass.ISRC_ATV, matched.match.passUsed)
        assertEquals("YORU_KAKERU", matched.match.videoId)
    }

    @Test
    fun singleFlightDecouplesWaitersAndNeverCachesTransientErrors() = runTest {
        val port = FakeSearchPort(
            delayMs = 50L,
            throwOnCall = YtmSearchException(httpStatus = 429, retryAfterMs = 1000L)
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })
        val track = AmazonTrack("1", "", "Blinding Lights", listOf(AmazonArtistRef("The Weeknd")), durationSeconds = 200, rawAsin = "BL1")

        val job1 = async { solver.resolve(track) }
        val job2 = async { solver.resolve(track) }
        val out1 = job1.await()
        val out2 = job2.await()

        assertIs<ResolveOutcome.TransientError>(out1)
        assertIs<ResolveOutcome.TransientError>(out2)
        assertEquals(1, port.calls) // Coalesced into 1 network call

        // Next call should retry (transient error was NOT negative-cached)
        port.throwOnCall = null
        port.atvResults = listOf(
            YtmCandidate("BL_VID_0001", "Blinding Lights", "The Weeknd", 200_000L, YtmVideoType.ATV)
        )
        val out3 = solver.resolve(track)
        assertIs<ResolveOutcome.Matched>(out3)
        assertEquals(2, port.calls)
    }

    @Test
    fun albumClusterBatchShortcutResolvesSharedAlbumInOneFetch() = runTest {
        val tracks = (1..4).map { idx ->
            AmazonTrack(
                id = "amzn:track:A$idx",
                videoId = "",
                title = "Track $idx",
                artists = listOf(AmazonArtistRef("Album Artist")),
                album = AmazonAlbumRef("Shared Album", "ALBUM_1"),
                durationSeconds = 180 + idx,
                rawAsin = "A$idx"
            )
        }
        val port = FakeSearchPort(
            albumResults = (1..4).map { idx ->
                YtmCandidate("VID_ALBUM_$idx", "Track $idx", "Album Artist", (180 + idx) * 1000L, YtmVideoType.ATV)
            }
        )
        // #625: the token-bucket limiter/refill and the error breaker read nowMs(); the
        // default is a real wall clock, which never advances under runTest's virtual
        // delays, so a spent bucket spins in delay() forever (the suite was never
        // CI-gated before Phase 7 wired :streamify-amazon-catalog:jvmTest). Tie the
        // solver's clock to the test scheduler's virtual currentTime instead.
        val solver = HardenedAmazonVideoIdSolver(port, nowMs = { currentTime })

        val emitted = solver.resolveBatch(tracks).toList()

        assertEquals(4, emitted.size)
        assertTrue(emitted.all { (_, outcome) ->
            outcome is ResolveOutcome.Matched && outcome.match.passUsed == ResolutionPass.ALBUM_BATCH
        })
        assertEquals(1, port.albumCalls)
        assertEquals(0, port.calls)
    }

    private class FakeSearchPort(
        var atvResults: List<YtmCandidate> = emptyList(),
        var byQuery: Map<String, List<YtmCandidate>> = emptyMap(),
        var albumResults: List<YtmCandidate> = emptyList(),
        var delayMs: Long = 0L,
        var throwOnCall: YtmSearchException? = null
    ) : YtmTrackSearchPort {
        var calls = 0
        var albumCalls = 0

        override suspend fun searchSongsAtv(query: String, limit: Int): List<YtmCandidate> {
            calls++
            if (delayMs > 0L) delay(delayMs)
            throwOnCall?.let { throw it }
            return byQuery[query] ?: atvResults
        }

        override suspend fun searchBroad(query: String, limit: Int): List<YtmCandidate> {
            calls++
            throwOnCall?.let { throw it }
            return emptyList()
        }

        override suspend fun fetchAlbumTracks(albumQuery: String, artist: String): List<YtmCandidate> {
            albumCalls++
            return albumResults
        }
    }
}
