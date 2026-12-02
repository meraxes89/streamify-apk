package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.LearnedUserPolicy
import com.streamify.brain.policy.SessionModeDistribution
import com.streamify.brain.taste.SessionContextAnalyzer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Phase2SessionModulationTest {

    @Test
    fun fourModeSimplexSumsToOneAndDeepFocusStretchesHorizonAndRelaxesArtistCap() {
        val now = 200_000_000L
        val artist = ArtistId("focus-artist")
        // 6 continuous plays over 80 minutes on the same artist -> Deep Focus + stretched horizon
        val signals = (0 until 6).map { idx ->
            Signal.Played(
                id = "f-$idx",
                atEpochMs = now - (80L - idx * 15L) * 60_000L,
                localHourOfDay = 22,
                trackKey = TrackKey("yt:focus-$idx"),
                artistIds = listOf(artist),
                playedMs = 200_000L,
                durationMs = 210_000L,
                initiationSource = InitiationSource.DIRECT_TAP,
            )
        }
        val ctx = SessionContextAnalyzer.analyze(
            tailSignals = signals,
            trackFeatures = emptyMap(),
            nowEpochMs = now,
            config = HomeBrainConfig(),
        )
        val modes = ctx.modeDistribution
        val sum = modes.focus + modes.discovery + modes.leanBack + modes.surfing
        assertTrue(abs(sum - 1.0) < 1e-6, "Simplex must sum to 1.0")
        assertTrue(modes.focus > modes.surfing, "Single-artist continuous session must favor focus over surfing")
        assertTrue(modes.effectiveHorizonMinutes > 45, "Unbroken 80m chain must stretch horizon beyond 45m")

        val policy = DefaultPolicyResolver.resolve(
            config = HomeBrainConfig(),
            learned = LearnedUserPolicy(),
            sessionModes = modes,
        )
        assertTrue(policy.quickPicksShelf.mmrLambda > HomeBrainConfig().quickPicksShelf.mmrLambda)
        assertTrue(policy.quickPicksShelf.maxPerArtist >= 2)
    }

    @Test
    fun channelSurfingCompressesHorizonLowersMmrLambdaAndEnforcesStrictArtistCap() {
        val now = 300_000_000L
        val signals = (0 until 4).map { idx ->
            Signal.Skipped(
                id = "s-$idx",
                atEpochMs = now - (4L - idx) * 60_000L,
                localHourOfDay = 14,
                trackKey = TrackKey("yt:skip-$idx"),
                artistIds = listOf(ArtistId("a-$idx")),
                playedMs = 5_000L,
                durationMs = 200_000L,
            )
        }
        val ctx = SessionContextAnalyzer.analyze(
            tailSignals = signals,
            trackFeatures = emptyMap(),
            nowEpochMs = now,
            config = HomeBrainConfig(),
        )
        val modes = ctx.modeDistribution
        assertTrue(modes.surfing > modes.focus)
        assertTrue(modes.effectiveHorizonMinutes <= 15)

        val policy = DefaultPolicyResolver.resolve(
            config = HomeBrainConfig(),
            learned = LearnedUserPolicy(),
            sessionModes = modes,
        )
        assertTrue(policy.quickPicksShelf.mmrLambda < HomeBrainConfig().quickPicksShelf.mmrLambda)
        assertEquals(1, policy.quickPicksShelf.maxPerArtist)
    }

    @Test
    fun emaHysteresisPreventsSingleSkipWhiplashAndZeroConfidencePreservesBaseline() {
        val now = 400_000_000L
        val prevFocus = SessionModeDistribution(
            focus = 0.75,
            discovery = 0.10,
            leanBack = 0.10,
            surfing = 0.05,
            confidence = 0.85,
            effectiveHorizonMinutes = 60,
        )
        val singleSkip = listOf(
            Signal.Skipped(
                id = "s-1",
                atEpochMs = now - 30_000L,
                localHourOfDay = 16,
                trackKey = TrackKey("yt:skip-one"),
                playedMs = 4_000L,
                durationMs = 180_000L,
            ),
        )
        val smoothed = SessionContextAnalyzer.analyze(
            tailSignals = singleSkip,
            trackFeatures = emptyMap(),
            nowEpochMs = now,
            config = HomeBrainConfig(),
            previousModes = prevFocus,
        ).modeDistribution

        assertTrue(smoothed.focus > 0.25, "EMA smoothing must retain prior focus momentum after a single skip")

        val coldPolicy = DefaultPolicyResolver.resolve(
            config = HomeBrainConfig(),
            learned = LearnedUserPolicy(),
            sessionModes = SessionModeDistribution(confidence = 0.0),
        )
        assertEquals(HomeBrainConfig().quickPicksShelf, coldPolicy.quickPicksShelf)
    }
}
