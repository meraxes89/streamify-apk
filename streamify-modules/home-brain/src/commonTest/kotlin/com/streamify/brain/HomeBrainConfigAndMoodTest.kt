package com.streamify.brain

import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.composer.ShelfComposer
import com.streamify.brain.config.GraphPolicy
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.RankingWeights
import com.streamify.brain.config.ShelfSpec
import com.streamify.brain.config.SimilarityPolicy
import com.streamify.brain.config.SlotRule
import com.streamify.brain.engine.DefaultHomeBrain
import com.streamify.brain.taste.TripartiteGraph
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomeBrainConfigAndMoodTest {

    @Test
    fun moodRankingUsesCanonicalMoodKeyEvenWhenLocalizedLabelAndOpaqueParamsArePassed() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.library.favoritesList = listOf(
            testCandidate("ambient_trk", artistId = "a_amb", origin = OriginTag.FAVORITES, genres = listOf("ambient")),
            testCandidate("metal_trk", artistId = "a_met", origin = OriginTag.FAVORITES, genres = listOf("metal")),
        )

        // Localized Arabic label + opaque YouTube protobuf params, with canonical key "focus"
        harness.brain.onEvent(
            HomeEvent.MoodFilterChanged(
                moodParams = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAD",
                moodLabel = "تركيز",
                moodKey = "focus",
            ),
        )
        harness.brain.refresh(forceRemote = true)

        val quick = harness.brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items
        val ambient = quick.first { it.candidate.trackKey == TrackKey("ambient_trk") }
        val metal = quick.first { it.candidate.trackKey == TrackKey("metal_trk") }
        assertTrue((ambient.breakdown.components["moodFit"] ?: 0.0) > 0.0)
        assertEquals(0.0, metal.breakdown.components["moodFit"] ?: 0.0)
    }

    @Test
    fun moodFitWeightAndSimilarityAndGraphCapFollowConfig() = runTest {
        val customConfig = HomeBrainConfig(
            ranking = RankingWeights(moodFit = 2.0),
        )
        val harness = BrainTestHarness(
            config = customConfig,
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        harness.library.favoritesList = listOf(
            testCandidate("amb_1", artistId = "a1", origin = OriginTag.FAVORITES, genres = listOf("ambient")),
        )
        harness.brain.onEvent(HomeEvent.MoodFilterChanged(moodParams = null, moodKey = "focus"))
        harness.brain.refresh(forceRemote = true)

        val item = harness.brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items.first()
        // ambient genre hit = 0.75 * weight(2.0) = 1.50
        assertEquals(1.50, item.breakdown.components["moodFit"] ?: 0.0, 0.001)

        // Verify SimilarityPolicy controls MMR penalization
        val t1 = RankedTrackItem(
            candidate = testCandidate("t1", artistId = "same_art", genres = listOf("pop")),
            score = 10.0,
            breakdown = ScoreBreakdown(10.0, emptyMap(), 1.0, Reason.FromYourFavorites),
            reason = Reason.FromYourFavorites,
        )
        val t2SameArtist = RankedTrackItem(
            candidate = testCandidate("t2", artistId = "same_art", genres = listOf("pop")),
            score = 9.0,
            breakdown = ScoreBreakdown(9.0, emptyMap(), 1.0, Reason.FromYourFavorites),
            reason = Reason.FromYourFavorites,
        )
        val t3OtherArtist = RankedTrackItem(
            candidate = testCandidate("t3", artistId = "other_art", genres = listOf("rock")),
            score = 6.0,
            breakdown = ScoreBreakdown(6.0, emptyMap(), 1.0, Reason.FromYourFavorites),
            reason = Reason.FromYourFavorites,
        )
        val spec = ShelfSpec(
            id = "test",
            title = "Test",
            targetCount = 2,
            maxPerArtist = 2,
            mmrLambda = 0.5,
            slotRules = listOf(SlotRule(SlotPool.FAMILIAR, 1.0)),
        )
        val strictPicks = ShelfComposer().composeQuickPicks(
            ranked = listOf(t1, t2SameArtist, t3OtherArtist),
            spec = spec,
            similarityPolicy = SimilarityPolicy(sameArtistSimilarity = 1.0),
        )
        assertEquals(TrackKey("t3"), strictPicks[1].candidate.trackKey)

        // Verify GraphPolicy.maxCoPlayEdgeWeight caps co-play diffusion
        val cappedGraph = TripartiteGraph(GraphPolicy(maxCoPlayEdgeWeight = 1.0, coPlayEdgeWeight = 0.5, degreeNormalizationPower = 0.0))
        val a = TrackKey("a")
        val b = TrackKey("b")
        cappedGraph.addTrack(a, 1.0, emptyList(), emptyList())
        cappedGraph.addTrack(b, 0.0, emptyList(), emptyList())
        cappedGraph.addCoPlay(a, b, 10.0)
        val diffused = cappedGraph.diffuse()
        assertEquals(0.5, diffused.trackScores[b] ?: 0.0, 0.001)
    }

    @Test
    fun configLoaderAndSaverPersistConfigAndIgnoreMismatchedSchema() = runTest {
        val eagerDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        val harness = BrainTestHarness(
            scope = kotlinx.coroutines.CoroutineScope(eagerDispatcher),
            computeDispatcher = eagerDispatcher,
        )
        val savedConfigs = ArrayList<HomeBrainConfig>()
        val loadedConfig = HomeBrainConfig(
            schemaVersion = HomeBrainConfig.CURRENT_SCHEMA_VERSION,
            minCalibrationArtists = 8,
        )
        val brainWithValidConfig = DefaultHomeBrain(
            signalLog = harness.signalLog,
            library = harness.library,
            catalog = harness.catalog,
            exposureStore = harness.exposureStore,
            candidateCache = harness.candidateCache,
            tasteStore = harness.tasteStore,
            clock = harness.clock,
            scope = kotlinx.coroutines.CoroutineScope(eagerDispatcher),
            computeDispatcher = eagerDispatcher,
            configLoader = { loadedConfig },
            configSaver = { savedConfigs.add(it) },
        )

        brainWithValidConfig.refresh()
        assertEquals(8, brainWithValidConfig.currentConfig().minCalibrationArtists)

        brainWithValidConfig.updateConfig { it.copy(minCalibrationGenres = 7) }
        advanceUntilIdle()
        assertEquals(1, savedConfigs.size)
        assertEquals(7, savedConfigs.first().minCalibrationGenres)

        // Mismatched schemaVersion must fall back to default config
        val staleBrain = DefaultHomeBrain(
            signalLog = harness.signalLog,
            library = harness.library,
            catalog = harness.catalog,
            exposureStore = harness.exposureStore,
            candidateCache = harness.candidateCache,
            tasteStore = harness.tasteStore,
            clock = harness.clock,
            scope = backgroundScope,
            computeDispatcher = StandardTestDispatcher(testScheduler),
            configLoader = { HomeBrainConfig(schemaVersion = 999, minCalibrationArtists = 12) },
        )
        staleBrain.refresh()
        assertEquals(5, staleBrain.currentConfig().minCalibrationArtists)
    }

    @Test
    fun configClampsOutOfRangeValuesAtLoadAndSerializesConcurrentUpdates() = runTest {
        val eagerDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        val harness = BrainTestHarness(
            scope = kotlinx.coroutines.CoroutineScope(eagerDispatcher),
            computeDispatcher = eagerDispatcher,
        )
        val savedConfigs = mutableListOf<HomeBrainConfig>()
        val brain = DefaultHomeBrain(
            signalLog = harness.signalLog,
            library = harness.library,
            catalog = harness.catalog,
            exposureStore = harness.exposureStore,
            candidateCache = harness.candidateCache,
            tasteStore = harness.tasteStore,
            clock = harness.clock,
            scope = kotlinx.coroutines.CoroutineScope(eagerDispatcher),
            computeDispatcher = eagerDispatcher,
            configLoader = {
                HomeBrainConfig(
                    schemaVersion = HomeBrainConfig.CURRENT_SCHEMA_VERSION,
                    minCalibrationArtists = 0,
                    quickPicksShelf = HomeBrainConfig().quickPicksShelf.copy(targetCount = 0),
                )
            },
            configSaver = { savedConfigs.add(it) },
        )

        brain.refresh()
        assertEquals(1, brain.currentConfig().minCalibrationArtists)
        assertEquals(1, brain.currentConfig().quickPicksShelf.targetCount)

        // Two consecutive updates both apply cleanly and persist the latest state.
        brain.updateConfig { it.copy(minCalibrationArtists = 6) }
        brain.updateConfig { it.copy(minCalibrationGenres = 9) }
        advanceUntilIdle()

        assertEquals(6, brain.currentConfig().minCalibrationArtists)
        assertEquals(9, brain.currentConfig().minCalibrationGenres)
        assertEquals(6, savedConfigs.last().minCalibrationArtists)
        assertEquals(9, savedConfigs.last().minCalibrationGenres)
    }
}
