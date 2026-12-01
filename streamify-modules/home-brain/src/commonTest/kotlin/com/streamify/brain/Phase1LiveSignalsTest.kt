package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.WeightPolicy
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.taste.TasteReducer
import com.streamify.brain.taste.WeightChannel
import com.streamify.brain.taste.WeightEvaluator
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Phase1LiveSignalsTest {
    private val weights = WeightPolicy()

    @Test
    fun skipLatencyCurveDistinguishesHardIntroAndSatisfiedOutroSkips() {
        val hard = Signal.Skipped(
            id = "s_hard",
            atEpochMs = 1_000_000L,
            localHourOfDay = 20,
            trackKey = TrackKey("t1"),
            playedMs = 3_000L,
            durationMs = 200_000L,
        )
        val intro = hard.copy(id = "s_intro", playedMs = 12_000L)
        val satisfiedOutro = hard.copy(id = "s_outro", playedMs = 140_000L) // 70%
        val playbackErr = hard.copy(id = "s_err", exitReason = ExitReason.PLAYBACK_ERROR)

        val hardEval = WeightEvaluator.evaluate(hard, weights, null)
        val introEval = WeightEvaluator.evaluate(intro, weights, null)
        val outroEval = WeightEvaluator.evaluate(satisfiedOutro, weights, null)
        val errEval = WeightEvaluator.evaluate(playbackErr, weights, null)

        assertEquals(WeightChannel.SKIP_PENALTY, hardEval.channel)
        assertEquals(WeightChannel.SKIP_PENALTY, introEval.channel)
        assertTrue(hardEval.delta < introEval.delta, "0-4s hard skip should penalize more than 5-18s intro skip")
        assertEquals(WeightChannel.PLAY_POSITIVE, outroEval.channel)
        assertTrue(outroEval.delta > 0.0, "60-74% outro skip should be a weak positive")
        assertEquals(WeightChannel.NONE, errEval.channel)
        assertEquals(0.0, errEval.delta, 1e-6)
    }

    @Test
    fun initiationSourceScalesPlayWeightAndSeekBackAddsBoundedBonus() {
        val base = Signal.Played(
            id = "p_base",
            atEpochMs = 2_000_000L,
            localHourOfDay = 15,
            trackKey = TrackKey("t2"),
            playedMs = 180_000L,
            durationMs = 200_000L,
        )
        val searchEval = WeightEvaluator.evaluate(
            base.copy(initiationSource = InitiationSource.SEARCH),
            weights,
            null,
        )
        val autoplayEval = WeightEvaluator.evaluate(
            base.copy(initiationSource = InitiationSource.AUTOPLAY),
            weights,
            null,
        )
        val seekBackEval = WeightEvaluator.evaluate(
            base.copy(seekBackCount = 10, engagedLyrics = true),
            weights,
            null,
        )

        assertTrue(searchEval.delta > autoplayEval.delta * 3.0)
        assertTrue(searchEval.effectivePlayMassDelta > autoplayEval.effectivePlayMassDelta)
        assertEquals(
            weights.fullPlayWeight + weights.maxSeekBackBonus + weights.engagedLyricsWeight,
            seekBackEval.delta,
            1e-6,
        )
    }

    @Test
    fun queueSurgeryAndPlaybackOutcomesFoldWithoutAutoplayCoPlayPollution() {
        val config = HomeBrainConfig()
        val envelopes = listOf(
            SignalEnvelope(
                1L,
                Signal.QueuePromoted(
                    id = "qp",
                    atEpochMs = 10_000L,
                    localHourOfDay = 21,
                    trackKey = TrackKey("t_love"),
                    artistIds = listOf(ArtistId("a1")),
                    genres = listOf(GenreId("indie")),
                    isPlayNext = true,
                    dayOfWeek = 5,
                ),
            ),
            SignalEnvelope(
                2L,
                Signal.Played(
                    id = "p_auto1",
                    atEpochMs = 20_000L,
                    localHourOfDay = 21,
                    trackKey = TrackKey("t_auto1"),
                    artistIds = listOf(ArtistId("a_auto")),
                    playedMs = 120_000L,
                    durationMs = 120_000L,
                    initiationSource = InitiationSource.AUTOPLAY,
                ),
            ),
            SignalEnvelope(
                3L,
                Signal.Played(
                    id = "p_auto2",
                    atEpochMs = 30_000L,
                    localHourOfDay = 21,
                    trackKey = TrackKey("t_auto2"),
                    artistIds = listOf(ArtistId("a_auto")),
                    playedMs = 120_000L,
                    durationMs = 120_000L,
                    initiationSource = InitiationSource.AUTOPLAY,
                ),
            ),
            SignalEnvelope(
                4L,
                Signal.QueueEvicted(
                    id = "qe",
                    atEpochMs = 40_000L,
                    localHourOfDay = 21,
                    trackKey = TrackKey("t_nope"),
                    artistIds = listOf(ArtistId("a2")),
                    dayOfWeek = 5,
                ),
            ),
            SignalEnvelope(
                5L,
                Signal.Skipped(
                    id = "sk_pause",
                    atEpochMs = 50_000L,
                    localHourOfDay = 21,
                    trackKey = TrackKey("t_nope"),
                    artistIds = listOf(ArtistId("a2")),
                    playedMs = 20_000L,
                    durationMs = 180_000L,
                    exitReason = ExitReason.REPLACED_FROM_PAUSE,
                    dayOfWeek = 5,
                ),
            ),
        )

        val state = TasteReducer.foldAll(PersistedTasteState(), envelopes, config)
        assertTrue((state.trackPlayWeights[TrackKey("t_love")] ?: 0.0) > 1.0)
        assertTrue((state.trackSkipWeights[TrackKey("t_nope")] ?: 0.0) < -1.0)
        assertTrue(state.coPlayEdges[TrackKey("t_auto1")].isNullOrEmpty(), "Autoplay should not pollute coPlayEdges")
    }

    @Test
    fun legacySerializedPlayedAndSkippedSignalsDecodeWithDefaults() {
        val json = Json { ignoreUnknownKeys = true }
        val legacyPlayed = """{"type":"com.streamify.brain.api.Signal.Played","id":"1","atEpochMs":100,"localHourOfDay":10,"trackKey":{"value":"v1"},"playedMs":10000,"durationMs":20000}"""
        val decoded = json.decodeFromString<Signal>(legacyPlayed) as Signal.Played
        assertEquals(InitiationSource.UNKNOWN, decoded.initiationSource)
        assertEquals(OutputRoute.UNKNOWN, decoded.outputRoute)
        assertEquals(1, decoded.dayOfWeek)
        assertEquals(0, decoded.seekBackCount)
        assertEquals(ExitReason.FINISHED, decoded.exitReason)
        assertEquals(false, decoded.engagedLyrics)
    }

    @Test
    fun defaultHomeBrainRoutesOutputRouteAndEngagedLyricsIntoSignalLog() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        harness.clock.epochMs = 5_000_000L
        harness.brain.onEvent(HomeEvent.OutputRouteChanged(OutputRoute.HEADPHONES))
        harness.brain.onEvent(
            HomeEvent.PlayFinished(
                trackKey = TrackKey("trk_route"),
                artistIds = listOf(ArtistId("art_route")),
                playedMs = 120_000L,
                durationMs = 120_000L,
                initiationSource = InitiationSource.SEARCH,
                seekBackCount = 2,
                engagedLyrics = true,
            ),
        )
        harness.brain.refresh(forceRemote = false)

        val logged = harness.signalLog.readAfter(0L, 20).map { it.signal }
        val played = logged.filterIsInstance<Signal.Played>().first()
        assertEquals(OutputRoute.HEADPHONES, played.outputRoute)
        assertEquals(InitiationSource.SEARCH, played.initiationSource)
        assertEquals(2, played.seekBackCount)
        assertTrue(played.engagedLyrics)
    }
}
