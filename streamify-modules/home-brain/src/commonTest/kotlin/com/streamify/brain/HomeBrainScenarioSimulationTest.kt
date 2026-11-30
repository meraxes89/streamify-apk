package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeBrainScenarioSimulationTest {
    @Test
    fun multiDayReplayProducesDeterministicIdenticalFeed() = runTest {
        suspend fun runFiveDayScenario(scope: CoroutineScope): List<HomeShelf> {
            val harness = BrainTestHarness(scope = scope, seedSalt = 999L)
            val brain = harness.brain

            harness.library.favoritesList = (1..8).map { idx ->
                testCandidate("fav_$idx", artistId = "art_$idx", origin = OriginTag.FAVORITES, genres = listOf("genre_${idx % 3}"))
            }
            harness.catalog.artistTopTracksProvider = { aid, _, _, origin ->
                ProviderOutcome.Ok(
                    (1..3).map { k ->
                        testCandidate(
                            id = "${aid.value}_top_$k",
                            artistId = aid.value,
                            pool = SlotPool.FAMILIAR,
                            origin = origin,
                            genres = listOf("synth"),
                        )
                    },
                )
            }
            harness.catalog.relatedArtistsProvider = { _, _, _ ->
                ProviderOutcome.Ok(
                    listOf(ArtistNode(artistId = ArtistId("rel_99"), name = "Rel 99", genres = listOf(GenreId("synth")))),
                )
            }
            harness.catalog.genreMixesProvider = { _, _, _ ->
                ProviderOutcome.Ok(listOf(GenreMixItem("m1", "Morning Synth", genreIds = listOf(GenreId("synth")))))
            }
            harness.catalog.regionalChartsProvider = { region, _ ->
                ProviderOutcome.Ok(
                    ChartSummary(
                        regionCode = region,
                        tracks = (1..4).map { idx ->
                            testCandidate("chart_$idx", artistId = "chart_art_$idx", pool = SlotPool.FRESHNESS, origin = OriginTag.REGIONAL_CHART, genres = listOf("pop"))
                        },
                    ),
                )
            }

            brain.saveCalibration(
                artists = listOf(testAnchor("anchor_1", genres = listOf("synth"))),
                genres = listOf(GenreId("synth")),
            )

            // Day 1..5 deterministic event stream
            repeat(5) { day ->
                harness.clock.hourOfDay = 8
                brain.onEvent(
                    HomeEvent.PlayFinished(
                        trackKey = TrackKey("fav_${(day % 4) + 1}"),
                        artistIds = listOf(ArtistId("art_${(day % 4) + 1}")),
                        genres = listOf(GenreId("genre_${day % 3}")),
                        playedMs = 200_000L,
                        durationMs = 210_000L,
                    ),
                )
                harness.clock.advanceHours(12) // evening
                brain.onEvent(
                    HomeEvent.TrackSkipped(
                        trackKey = TrackKey("chart_1"),
                        artistIds = listOf(ArtistId("chart_art_1")),
                        genres = listOf(GenreId("pop")),
                        playedMs = 5_000L,
                        durationMs = 190_000L,
                    ),
                )
                harness.clock.advanceHours(12) // next morning
            }

            brain.refresh()
            return brain.feed.value.shelves
        }

        val runA = runFiveDayScenario(backgroundScope)
        val runB = runFiveDayScenario(backgroundScope)

        assertTrue(runA.isNotEmpty())
        assertEquals(runA.size, runB.size)

        val quickA = runA.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items
        val quickB = runB.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items
        assertEquals(
            quickA.map { it.candidate.trackKey to it.score },
            quickB.map { it.candidate.trackKey to it.score },
            "Multi-day replay must be bit-for-bit deterministic",
        )
        assertEquals(
            quickA.map { it.reason },
            quickB.map { it.reason },
        )
    }
}
