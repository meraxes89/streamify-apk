package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.PolicyAdaptationConfig
import com.streamify.brain.policy.AttributedSignal
import com.streamify.brain.policy.AttributionLedger
import com.streamify.brain.policy.AttributionToken
import com.streamify.brain.policy.DefaultPolicyReducer
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.LearnedUserPolicy
import com.streamify.brain.policy.RankSource
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.taste.TasteReducer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Phase1PolicyAndAttributionTest {

    @Test
    fun attributionLedgerJoinsWithinFiveMinuteWindowAndExpiresAfter() = runBlocking {
        val ledger = AttributionLedger()
        val track = TrackKey("yt:track-1")
        val token = AttributionToken(
            shelfId = "quick_picks",
            rankPosition = 2,
            poolBucket = SlotPool.DISCOVERY,
            primaryRankSource = RankSource.FRESH_ARTIST,
            policyHash = "static-v1",
        )
        ledger.recordImpression(track, token, atEpochMs = 1_000_000L)

        val joined = ledger.resolve(track, shelfId = "quick_picks", atEpochMs = 1_000_000L + 120_000L)
        assertEquals(token, joined)

        val expired = ledger.resolve(track, shelfId = "quick_picks", atEpochMs = 1_000_000L + 360_000L)
        assertNull(expired)
    }

    @Test
    fun shadowModeAndColdStartReturnStaticDefaultsBitForBit() {
        val baseConfig = HomeBrainConfig()
        val activePolicy = LearnedUserPolicy(attributedSessions = 40)

        // adaptationStrength = 0.0 (shadow mode / kill switch)
        val shadowConfig = baseConfig.copy(
            adaptation = PolicyAdaptationConfig(adaptationStrength = 0.0),
        )
        val shadowResolved = DefaultPolicyResolver.resolve(shadowConfig, activePolicy)
        assertFalse(shadowResolved.isAdapted)
        assertEquals("static-v1", shadowResolved.policyHash)
        assertEquals(baseConfig.ranking, shadowResolved.rankingWeights)
        assertEquals(baseConfig.fatigue, shadowResolved.fatiguePolicy)
        assertEquals(baseConfig.quickPicksShelf, shadowResolved.quickPicksShelf)

        // adaptationStrength > 0.0 but under coldStartMinSessions (15)
        val enabledConfig = baseConfig.copy(
            adaptation = PolicyAdaptationConfig(adaptationStrength = 1.0, coldStartMinSessions = 15),
        )
        val coldPolicy = LearnedUserPolicy(attributedSessions = 14)
        val coldResolved = DefaultPolicyResolver.resolve(enabledConfig, coldPolicy)
        assertFalse(coldResolved.isAdapted)
        assertEquals(enabledConfig.quickPicksShelf, coldResolved.quickPicksShelf)
    }

    @Test
    fun dualBasisWeightsSeedFromLegacyStateAndDecayAtDistinctHalfLives() {
        val track = TrackKey("yt:legacy-1")
        val legacyState = PersistedTasteState(
            cursor = 1L,
            lastFoldEpochMs = 1_000_000L,
            trackPlayWeights = mapOf(track to 4.0),
        )
        val followUpSignal = SignalEnvelope(
            cursor = 2L,
            signal = Signal.Played(
                id = "p-2",
                atEpochMs = 1_000_000L + 8L * 86_400_000L,
                localHourOfDay = 12,
                trackKey = TrackKey("yt:other"),
                artistIds = listOf(ArtistId("a1")),
                playedMs = 180_000L,
                durationMs = 200_000L,
            ),
        )
        val folded = TasteReducer.foldOne(legacyState, followUpSignal, HomeBrainConfig())

        val fastRemaining = folded.trackPlayFastWeights[track] ?: 0.0
        val slowRemaining = folded.trackPlaySlowWeights[track] ?: 0.0
        assertTrue(fastRemaining > 0.0, "Legacy play weight must seed fast basis")
        assertTrue(slowRemaining > fastRemaining, "45d slow basis must retain more weight than 4d fast basis after 8 days")
    }

    @Test
    fun policyReducerCapsSessionDeltaAndIsolatesSatiationToSystemSurfacedPlays() {
        val config = HomeBrainConfig(
            adaptation = PolicyAdaptationConfig(maxSessionObservationDelta = 2.0),
        )
        val token = AttributionToken(
            shelfId = "quick_picks",
            rankPosition = 0,
            poolBucket = SlotPool.FAMILIAR,
            primaryRankSource = RankSource.AFFINITY,
            policyHash = "static-v1",
        )
        var policy = LearnedUserPolicy()
        val sessionStart = 10_000_000L

        // Feed 5 attributed plays in the same session: deltaN must stay capped at 2.0
        for (i in 0 until 5) {
            policy = DefaultPolicyReducer.fold(
                current = policy,
                event = AttributedSignal(
                    signal = Signal.Played(
                        id = "p-$i",
                        atEpochMs = sessionStart + i * 60_000L,
                        localHourOfDay = 18,
                        trackKey = TrackKey("yt:t-$i"),
                        playedMs = 180_000L,
                        durationMs = 200_000L,
                        initiationSource = InitiationSource.DIRECT_TAP,
                    ),
                    attribution = token,
                    isRecentRepeatExposure = true,
                ),
                config = config,
            )
        }

        assertTrue(policy.currentSessionDeltaN <= 2.0 + 1e-6)
        assertEquals(0.0, policy.recentRepeatCompletion.totalCount, "Deliberate user repeats must not pollute satiation")

        // System-surfaced autoplay repeat updates satiation numerator
        policy = DefaultPolicyReducer.fold(
            current = policy,
            event = AttributedSignal(
                signal = Signal.Played(
                    id = "auto-1",
                    atEpochMs = sessionStart + 40 * 60_000L,
                    localHourOfDay = 18,
                    trackKey = TrackKey("yt:auto"),
                    playedMs = 180_000L,
                    durationMs = 200_000L,
                    initiationSource = InitiationSource.AUTOPLAY,
                ),
                isRecentRepeatExposure = true,
            ),
            config = config,
        )
        assertNotNull(policy.recentRepeatCompletion)
        assertTrue(policy.recentRepeatCompletion.alpha > 0.0)
    }
}
