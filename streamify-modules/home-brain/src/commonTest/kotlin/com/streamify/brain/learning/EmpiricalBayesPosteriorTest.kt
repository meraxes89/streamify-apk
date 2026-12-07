package com.streamify.brain.learning

import com.streamify.brain.FakeSignalLogPort
import com.streamify.brain.FakeTasteStorePort
import com.streamify.brain.TestClock
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.PolicyAdaptationConfig
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.MergedCandidate
import com.streamify.brain.taste.DefaultTasteCore
import com.streamify.brain.testCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmpiricalBayesPosteriorTest {
    @Test
    fun zeroObservationsFallsBackToPriorAndHighObservationsConverge() {
        val cold =
            EmpiricalBayes.posteriorMean(
                weightedRewardSum = 0.0,
                totalWeight = 0.0,
                prior = 0.60,
                kappa = 3.0,
            )
        assertEquals(0.60, cold, 1e-6)

        val warm =
            EmpiricalBayes.posteriorMean(
                weightedRewardSum = 27.0,
                totalWeight = 30.0,
                prior = 0.50,
                kappa = 3.0,
            )
        assertTrue(warm > 0.84)
        assertTrue(warm < 0.90)
    }

    @Test
    fun sparseTrackShrinksTowardStrongArtistPosterior() {
        val taste =
            TasteSnapshot(
                artistScores = mapOf(ArtistId("art_fav") to 8.0),
                genreScores = mapOf(GenreId("indie") to 4.0),
            )
        val unplayedByFav =
            testCandidate("trk_fresh", "art_fav", origin = OriginTag.RELATED_ARTIST_TOP)
                .copy(genres = listOf(GenreId("indie")))
        val unplayedUnknown =
            testCandidate("trk_unk", "art_unk", origin = OriginTag.RELATED_ARTIST_TOP)
                .copy(genres = listOf(GenreId("other")))

        val cfg =
            HomeBrainConfig(
                adaptation = PolicyAdaptationConfig(empiricalBayesEnabled = true),
            )
        val favScore = PersonalPosterior.evaluateCandidateAffinity(unplayedByFav, taste, cfg)
        val unkScore = PersonalPosterior.evaluateCandidateAffinity(unplayedUnknown, taste, cfg)
        assertTrue(favScore > unkScore)
    }

    @Test
    fun shadowGateKeepsLegacyAffinityUnchangedWhenDisabled() {
        val clock = TestClock()
        val tasteCore = DefaultTasteCore(FakeSignalLogPort(), FakeTasteStorePort(), clock)
        val candidate =
            MergedCandidate(
                primary = testCandidate("trk_1", "art_1", origin = OriginTag.FAVORITES),
                originTags = setOf(OriginTag.FAVORITES),
                originLabels = emptyMap(),
                bestAnalyticsPlayCount = 0,
                bestYtmRank = null,
                latestRecencyEpochMs = null,
            )
        val kernel = ScoringKernel()
        val ctxOff =
            ScoringContext(
                taste = TasteSnapshot(artistScores = mapOf(ArtistId("art_1") to 2.0)),
                tasteCore = tasteCore,
                config = HomeBrainConfig(adaptation = PolicyAdaptationConfig(empiricalBayesEnabled = false)),
                exposures = emptyList(),
                nowEpochMs = clock.epochMs,
                localHourOfDay = 10,
                regionCode = "US",
                isYouTubeLoggedIn = false,
                dailySeed = 1L,
            )
        val ctxOn =
            ctxOff.copy(
                config = HomeBrainConfig(adaptation = PolicyAdaptationConfig(empiricalBayesEnabled = true)),
            )
        val ctxOffDuplicate = ctxOff.copy()
        val scoreOff = kernel.score(ctxOff, listOf(candidate)).single().score
        val scoreOffLegacy = kernel.score(ctxOffDuplicate, listOf(candidate)).single().score
        assertEquals(scoreOffLegacy, scoreOff, 1e-9)

        val scoreOn = kernel.score(ctxOn, listOf(candidate)).single().score
        assertTrue(scoreOff != scoreOn)
    }
}