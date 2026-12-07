package com.streamify.brain.pillar2

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DomainComprehensionState
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.PlaybackContextFact
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TraitDimensionState
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.api.VocalMode
import com.streamify.brain.config.Pillar2Config
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Pillar2CoreTest {
    private val baseEpochMs = 1_760_000_000_000L

    private fun interpretedPlay(
        trackId: String,
        atEpochMs: Long,
        localHour: Int = 20,
        playedMs: Long = 200_000L,
        durationMs: Long = 210_000L,
        source: InitiationSource = InitiationSource.USER_TAP_SHELF,
        acousticSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
        lyricsClass: LyricsSemanticClass = LyricsSemanticClass.NONE,
        utilityScope: UtilityScope = UtilityScope.NONE,
        vocalMode: VocalMode = VocalMode.FULL_VOCAL,
        domain: LinguisticDomain = LinguisticDomain.EN,
        seekBackCount: Int = 0,
        loopIndex: Int = 0,
        artistId: String = "artist_$trackId",
    ): InterpretedSignal = InterpretedSignal(
        envelopeSeq = 1L,
        rawSignal = Signal.Played(
            id = "sig_${trackId}_$atEpochMs",
            atEpochMs = atEpochMs,
            localHourOfDay = localHour,
            trackKey = TrackKey(trackId),
            artistIds = listOf(ArtistId(artistId)),
            genres = listOf(GenreId("indie")),
            playedMs = playedMs,
            durationMs = durationMs,
            initiationSource = source,
            seekBackCount = seekBackCount,
            consecutiveSameTrackLoopIndex = loopIndex,
        ),
        acousticSpace = acousticSpace,
        skipClass = null,
        lyricsClass = lyricsClass,
        utilityScope = utilityScope,
        quarantineTier = QuarantineTier.NONE,
        trackLinguistic = TrackLinguisticDescriptor(
            domain = domain,
            domainConfidence = 0.9f,
            vocalMode = vocalMode,
        ),
        withinPersonSkipZ = null,
        effectivePrivateTasteWeight = 1.0f,
        effectiveScopedWeight = 1.0f,
        eudaimonicImmunityApplied = lyricsClass == LyricsSemanticClass.DEEP_RESONANCE,
        diagnosticsCode = "OK",
    )

    private fun interpretedSkip(
        trackId: String,
        atEpochMs: Long,
        localHour: Int = 20,
        playedMs: Long = 5_000L,
        durationMs: Long = 210_000L,
        skipClass: SkipSemanticClass = SkipSemanticClass.GENUINE_AVERSION,
        source: InitiationSource = InitiationSource.AUTOPLAY,
        acousticSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
        utilityScope: UtilityScope = UtilityScope.NONE,
        vocalMode: VocalMode = VocalMode.FULL_VOCAL,
        artistId: String = "artist_$trackId",
    ): InterpretedSignal = InterpretedSignal(
        envelopeSeq = 2L,
        rawSignal = Signal.Skipped(
            id = "skip_${trackId}_$atEpochMs",
            atEpochMs = atEpochMs,
            localHourOfDay = localHour,
            trackKey = TrackKey(trackId),
            artistIds = listOf(ArtistId(artistId)),
            playedMs = playedMs,
            durationMs = durationMs,
            initiationSource = source,
            exitReason = ExitReason.USER_SKIP,
        ),
        acousticSpace = acousticSpace,
        skipClass = skipClass,
        lyricsClass = LyricsSemanticClass.NONE,
        utilityScope = utilityScope,
        quarantineTier = QuarantineTier.NONE,
        trackLinguistic = TrackLinguisticDescriptor(
            domain = LinguisticDomain.EN,
            domainConfidence = 0.9f,
            vocalMode = vocalMode,
        ),
        withinPersonSkipZ = null,
        effectivePrivateTasteWeight = 1.0f,
        effectiveScopedWeight = 1.0f,
        eudaimonicImmunityApplied = false,
        diagnosticsCode = "SKIP",
    )

    @Test
    fun sameTriggerOppositeBrainsTest() {
        val depletedModes = SituationalModeDistribution(
            weights = mapOf(
                SituationalMode.BANDWIDTH_RECOVERY to 0.85f,
                SituationalMode.COGNITIVE_SHIELD to 0.05f,
                SituationalMode.EMOTIONAL_SOLACE to 0.05f,
                SituationalMode.AROUSAL_ACTIVATION to 0.01f,
                SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL to 0.02f,
                SituationalMode.ACTIVE_EXPLORATION to 0.01f,
                SituationalMode.SHARED_SOCIAL_HOSTING to 0.01f,
            ),
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY,
            confidence = 0.90f,
            cognitiveBandwidth = 0.15f,
        )

        // (A) Predictability & Anchor Seeker: u_pred = +0.40
        val profileA = TraitTendencyProfile(
            predictabilityNeed = TraitDimensionState(observedMean = 0.95f, effectiveSessions = 120f),
        )
        // (B) Novelty-Hungry Explorer: u_nov = +0.40
        val profileB = TraitTendencyProfile(
            noveltyAppetite = TraitDimensionState(observedMean = 0.95f, effectiveSessions = 120f),
        )
        // (C) Functional Utility: u_util = +0.40
        val profileC = TraitTendencyProfile(
            functionalUtility = TraitDimensionState(observedMean = 0.95f, effectiveSessions = 120f),
        )

        val policyA = SessionPolicyBilinearModel.resolve(depletedModes, profileA, true)
        val policyB = SessionPolicyBilinearModel.resolve(depletedModes, profileB, true)
        val policyC = SessionPolicyBilinearModel.resolve(depletedModes, profileC, true)

        assertTrue(policyA.noveltyBudget <= 0.03f, "Profile A novelty=${policyA.noveltyBudget}")
        assertTrue(policyB.noveltyBudget >= 0.12f, "Profile B novelty=${policyB.noveltyBudget}")
        assertTrue(policyB.noveltyBudget > policyA.noveltyBudget * 3f)
        assertTrue(policyA.acousticStrictness > policyB.acousticStrictness)
        assertTrue(policyC.crossDomainBreadth <= 0.02f)

        // Check Wundt fit prefers familiar over complex unfamiliar for A
        val fitUnfamiliarA = PredictiveComplexityEstimator.predictiveFluencyFit(
            priorComplexityH = 0.78f,
            exposureCount = 0,
            traits = profileA,
            modes = depletedModes,
            policy = policyA,
        )
        val fitFamiliarA = PredictiveComplexityEstimator.predictiveFluencyFit(
            priorComplexityH = 0.12f,
            exposureCount = 8,
            traits = profileA,
            modes = depletedModes,
            policy = policyA,
        )
        assertTrue(fitFamiliarA > fitUnfamiliarA + 0.5f)
    }

    @Test
    fun sevenModeAndLegacyProjectionTest() {
        val inferencer = SessionModeInferencer()
        val fixtures = listOf(
            SituationalMode.COGNITIVE_SHIELD to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay(
                        "t1", baseEpochMs, localHour = 10,
                        utilityScope = UtilityScope.FOCUS_WALLPAPER,
                        vocalMode = VocalMode.INSTRUMENTAL,
                        loopIndex = 4,
                    ),
                    interpretedSkip(
                        "t2", baseEpochMs + 60_000L, localHour = 10,
                        skipClass = SkipSemanticClass.VOCAL_ENTRY_SHIELD,
                        vocalMode = VocalMode.FULL_VOCAL,
                    ),
                ),
                familiarTracks = setOf(TrackKey("t1")),
                eudaimonicAnchorIds = emptySet(),
                trackFeatures = emptyMap(),
                contextContract = ContextReadContract(
                    activeSpace = AcousticSpace.PRIVATE_BUBBLE,
                    preferredVocalShield = true,
                ),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 105f,
                circadianMeanLoudnessDb = -12f,
                localHourOfDay = 10,
                isWeekend = false,
                sleepTimerActive = false,
            ),
            SituationalMode.EMOTIONAL_SOLACE to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay(
                        "e1", baseEpochMs, localHour = 22,
                        lyricsClass = LyricsSemanticClass.DEEP_RESONANCE,
                        seekBackCount = 2,
                    ),
                    interpretedSkip(
                        "e2", baseEpochMs + 120_000L, localHour = 22,
                        skipClass = SkipSemanticClass.WRONG_MOMENT_FAVORITE,
                        source = InitiationSource.SEARCH,
                    ),
                ),
                familiarTracks = setOf(TrackKey("e1")),
                eudaimonicAnchorIds = setOf("e1"),
                trackFeatures = emptyMap(),
                contextContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 100f,
                circadianMeanLoudnessDb = -12f,
                localHourOfDay = 22,
                isWeekend = false,
                sleepTimerActive = false,
            ),
            SituationalMode.AROUSAL_ACTIVATION to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay("a1", baseEpochMs, localHour = 8, utilityScope = UtilityScope.WORKOUT),
                    interpretedPlay("a2", baseEpochMs + 200_000L, localHour = 8, utilityScope = UtilityScope.WORKOUT),
                ),
                familiarTracks = setOf(TrackKey("a1"), TrackKey("a2")),
                eudaimonicAnchorIds = emptySet(),
                trackFeatures = mapOf(
                    "a1" to AudioFeatures(TrackKey("a1"), bpm = 136, loudnessDb = -5.5f),
                    "a2" to AudioFeatures(TrackKey("a2"), bpm = 138, loudnessDb = -5.0f),
                ),
                contextContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 105f,
                circadianMeanLoudnessDb = -11f,
                localHourOfDay = 8,
                isWeekend = false,
                sleepTimerActive = false,
            ),
            SituationalMode.BANDWIDTH_RECOVERY to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay("r1", baseEpochMs, localHour = 23, utilityScope = UtilityScope.SLEEP),
                ),
                familiarTracks = setOf(TrackKey("r1")),
                eudaimonicAnchorIds = emptySet(),
                trackFeatures = emptyMap(),
                contextContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 95f,
                circadianMeanLoudnessDb = -14f,
                localHourOfDay = 23,
                isWeekend = false,
                sleepTimerActive = true,
            ),
            SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay(
                        "h1", baseEpochMs, localHour = 21,
                        source = InitiationSource.SEARCH,
                        lyricsClass = LyricsSemanticClass.DEEP_RESONANCE,
                        seekBackCount = 1,
                        domain = LinguisticDomain.ES,
                    ),
                ),
                familiarTracks = setOf(TrackKey("h1")),
                eudaimonicAnchorIds = setOf("h1"),
                trackFeatures = mapOf(
                    "h1" to AudioFeatures(TrackKey("h1"), releaseYear = 2008),
                ),
                contextContract = ContextReadContract(
                    activeSpace = AcousticSpace.PRIVATE_BUBBLE,
                    activeLinguisticCoherence = LinguisticDomain.ES,
                ),
                linguisticProfile = UserLinguisticProfile(
                    domains = mapOf(
                        LinguisticDomain.ES to DomainComprehensionState(
                            comprehensionScore = 0.95f,
                            eveningHeritageShare = 0.80f,
                            observedPlays = 30,
                        ),
                    ),
                ),
                circadianMeanBpm = 100f,
                circadianMeanLoudnessDb = -12f,
                localHourOfDay = 21,
                isWeekend = true,
                sleepTimerActive = false,
            ),
            SituationalMode.ACTIVE_EXPLORATION to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay(
                        "d1", baseEpochMs, localHour = 11,
                        playedMs = 95_000L,
                        source = InitiationSource.SEARCH,
                        lyricsClass = LyricsSemanticClass.LANGUAGE_LEARNING,
                    ),
                ),
                familiarTracks = emptySet(),
                eudaimonicAnchorIds = emptySet(),
                trackFeatures = emptyMap(),
                contextContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 105f,
                circadianMeanLoudnessDb = -11f,
                localHourOfDay = 11,
                isWeekend = true,
                sleepTimerActive = false,
            ),
            SituationalMode.SHARED_SOCIAL_HOSTING to SessionInferenceInput(
                recentSignals = listOf(
                    interpretedPlay("s1", baseEpochMs, localHour = 19, utilityScope = UtilityScope.HOUSEHOLD_SHARED),
                ),
                familiarTracks = setOf(TrackKey("s1")),
                eudaimonicAnchorIds = emptySet(),
                trackFeatures = emptyMap(),
                contextContract = ContextReadContract(activeSpace = AcousticSpace.SHARED_ROOM),
                linguisticProfile = UserLinguisticProfile(),
                circadianMeanBpm = 105f,
                circadianMeanLoudnessDb = -11f,
                localHourOfDay = 19,
                isWeekend = true,
                sleepTimerActive = false,
            ),
        )

        for ((expectedMode, input) in fixtures) {
            val dist = inferencer.infer(input)
            assertEquals(expectedMode, dist.dominantMode, "Failed fixture $expectedMode: ${dist.weights}")
            assertTrue(dist.weightOf(expectedMode) >= 0.55f, "Weight too low for $expectedMode: ${dist.weightOf(expectedMode)}")
            val sum7 = dist.weights.values.sum()
            assertTrue(abs(sum7 - 1.0f) < 1e-4f, "7-mode sum=$sum7")

            val legacy = dist.toLegacy4ModeDistribution()
            val sum4 = legacy.focus + legacy.discovery + legacy.leanBack + legacy.surfing
            assertTrue(abs(sum4 - 1.0) < 1e-5, "4-mode sum=$sum4")
            assertTrue(legacy.focus >= 0.0 && legacy.discovery >= 0.0 && legacy.leanBack >= 0.0 && legacy.surfing >= 0.0)
        }
    }

    @Test
    fun slowBurnPatienceLifecycleTest() {
        var ledger = TrackLifecycleLedger()
        val neutralTraits = TraitTendencyProfile()
        val t0 = baseEpochMs

        // (1) Tentative 42s listen on complex track S -> SLOW_BURN_INCUBATING
        val sigS1 = interpretedSkip(
            "slow_S", t0,
            playedMs = 42_000L,
            skipClass = SkipSemanticClass.OFFLINE_INTERRUPTION,
            source = InitiationSource.AUTOPLAY,
        )
        ledger = ledger.recordSignal(sigS1, complexityH = 0.72f, baselineSkipP25Ms = 12_000L, baselineSkipP55Ms = 30_000L, traits = neutralTraits)
        assertEquals(ExposureLifecycleState.SLOW_BURN_INCUBATING, ledger.entryFor("slow_S")?.state)

        // Control R receives fast GENUINE_AVERSION -> REJECTED_AVERSION
        val sigR1 = interpretedSkip(
            "reject_R", t0,
            playedMs = 3_000L,
            skipClass = SkipSemanticClass.GENUINE_AVERSION,
        )
        ledger = ledger.recordSignal(sigR1, complexityH = 0.70f, baselineSkipP25Ms = 12_000L, baselineSkipP55Ms = 30_000L, traits = neutralTraits)
        assertEquals(ExposureLifecycleState.REJECTED_AVERSION, ledger.entryFor("reject_R")?.state)

        // (2) 4 passive scroll impressions during BANDWIDTH_RECOVERY must NOT increment exploratory ignores
        val recoveryModes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.BANDWIDTH_RECOVERY to 0.85f),
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY,
            confidence = 0.9f,
        )
        repeat(4) { i ->
            ledger = ledger.recordImpression("slow_S", t0 + (i + 1) * 3_600_000L, recoveryModes)
        }
        assertEquals(0, ledger.entryFor("slow_S")?.exploratoryIgnoredImpressions)

        // (3) ACTIVE_EXPLORATION spacing gate: 0f at +24h, >0f at +52h
        val exploreModes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.ACTIVE_EXPLORATION to 0.80f),
            dominantMode = SituationalMode.ACTIVE_EXPLORATION,
            confidence = 0.9f,
            cognitiveBandwidth = 0.80f,
        )
        val explorePolicy = SessionPolicyVector(noveltyBudget = 0.45f, slowBurnQuota = 0.20f)

        val boostAt24h = ledger.slowBurnReintroBoost("slow_S", t0 + 24L * 3_600_000L, exploreModes, explorePolicy, neutralTraits)
        assertEquals(0.0f, boostAt24h)
        val boostAt52h = ledger.slowBurnReintroBoost("slow_S", t0 + 52L * 3_600_000L, exploreModes, explorePolicy, neutralTraits)
        assertTrue(boostAt52h > 0.0f, "Expected positive reintro boost at +52h, got $boostAt52h")
        assertEquals(0.0f, ledger.slowBurnReintroBoost("reject_R", t0 + 52L * 3_600_000L, exploreModes, explorePolicy, neutralTraits))

        // (4) Full completion at +52h promotes S -> ACTIVE_ASCENDING
        val sigSComplete = interpretedPlay("slow_S", t0 + 52L * 3_600_000L, playedMs = 205_000L, durationMs = 210_000L)
        ledger = ledger.recordSignal(sigSComplete, complexityH = 0.72f, baselineSkipP25Ms = 12_000L, baselineSkipP55Ms = 30_000L, traits = neutralTraits)
        assertEquals(ExposureLifecycleState.ACTIVE_ASCENDING, ledger.entryFor("slow_S")?.state)
    }

    @Test
    fun adhdArousalAndLoopProtectionTest() {
        val tracker = TraitTendencyTracker()
        var profile = TraitTendencyProfile()
        var modeCentroids = ModeAcousticCentroids()
        val trackFeatures = mapOf(
            "focus_fast" to AudioFeatures(TrackKey("focus_fast"), bpm = 134, loudnessDb = -8.5f),
        )

        repeat(35) { s ->
            val t = baseEpochMs + s * 86_400_000L
            val sig = interpretedPlay(
                "focus_fast", t, localHour = 10,
                utilityScope = UtilityScope.FOCUS_WALLPAPER,
                vocalMode = VocalMode.INSTRUMENTAL,
                loopIndex = 4,
            )
            val evidence = tracker.extractEvidence(
                sessionSignals = listOf(sig),
                familiarTracks = setOf(TrackKey("focus_fast")),
                trackFeatures = trackFeatures,
                eudaimonicAnchorIds = emptySet(),
                organicArtistEntropy30d = 0.4f,
            )
            profile = tracker.updateAtSessionCommit(profile, evidence)
            modeCentroids = modeCentroids.recordObservation(
                SituationalMode.COGNITIVE_SHIELD,
                trackFeatures["focus_fast"],
                VocalMode.INSTRUMENTAL,
            )
        }

        val arousalEst = profile.arousalDivergence.estimate(TraitTendencyProfile.KAPPA_AROUSAL)
        assertTrue(arousalEst > 0.65f, "Expected arousalDivergence > 0.65, got $arousalEst")
        val focusCentroid = modeCentroids.centroids[SituationalMode.COGNITIVE_SHIELD]!!
        assertTrue(focusCentroid.meanBpm in 125f..140f, "Expected ~134 BPM centroid, got ${focusCentroid.meanBpm}")

        // 12-play loop keeps ActiveLoopProtection active until manual switch
        var gapTracker = RepeatGapTracker()
        val focusModes = SituationalModeDistribution(
            weights = mapOf(
                SituationalMode.COGNITIVE_SHIELD to 0.85f,
                SituationalMode.BANDWIDTH_RECOVERY to 0.15f,
            ),
            dominantMode = SituationalMode.COGNITIVE_SHIELD,
            confidence = 0.9f,
        )
        repeat(12) { idx ->
            val eval = gapTracker.recordSignal(
                signal = interpretedPlay(
                    "loop_track", baseEpochMs + idx * 180_000L,
                    utilityScope = UtilityScope.FOCUS_WALLPAPER,
                    vocalMode = VocalMode.INSTRUMENTAL,
                    loopIndex = idx + 1,
                ),
                lifecycleEntry = null,
                modes = focusModes,
                traits = profile,
            )
            gapTracker = eval.tracker
            if (idx >= 1) {
                assertEquals("loop_track", eval.activeLoopTrackId)
            }
        }

        // Manual switch to different track exits loop and triggers cooldown tracking
        val exitEval = gapTracker.recordSignal(
            signal = interpretedPlay(
                "leisure_other", baseEpochMs + 13 * 180_000L,
                source = InitiationSource.USER_TAP_SHELF,
            ),
            lifecycleEntry = null,
            modes = focusModes,
            traits = profile,
        )
        assertEquals("loop_track", exitEval.loopExitedTrackId)
        assertEquals(null, exitEval.activeLoopTrackId)
    }

    @Test
    fun sensoryContinuityVsComplexityTest() {
        val strictPolicy = SessionPolicyVector(acousticStrictness = 0.88f, noveltyBudget = 0.12f)
        val prevBpm = 92f
        val prevLoud = -14.0f
        val prevVerbal = 0.05f

        val shockX = computeTransitionShockPenalty(
            prevBpm = prevBpm,
            prevLoudnessDb = prevLoud,
            prevVerbalLoad = prevVerbal,
            candBpm = 138f,
            candLoudnessDb = -6.0f,
            candVerbalLoad = 0.85f,
            strictness = strictPolicy.acousticStrictness,
            isFamiliar = false,
        )
        val shockY = computeTransitionShockPenalty(
            prevBpm = prevBpm,
            prevLoudnessDb = prevLoud,
            prevVerbalLoad = prevVerbal,
            candBpm = 95f,
            candLoudnessDb = -13.5f,
            candVerbalLoad = 0.05f,
            strictness = strictPolicy.acousticStrictness,
            isFamiliar = false,
        )
        assertTrue(shockX <= -1.2f, "Expected jarring X shock <= -1.2, got $shockX")
        assertEquals(0.0f, shockY)
    }

    @Test
    fun auDhdDualTraitCompositionTest() {
        val dualProfile = TraitTendencyProfile(
            predictabilityNeed = TraitDimensionState(observedMean = 0.90f, effectiveSessions = 80f),
            arousalDivergence = TraitDimensionState(observedMean = 0.90f, effectiveSessions = 80f),
        )
        val focusModes = SituationalModeDistribution(
            weights = mapOf(
                SituationalMode.COGNITIVE_SHIELD to 0.85f,
                SituationalMode.BANDWIDTH_RECOVERY to 0.15f,
            ),
            dominantMode = SituationalMode.COGNITIVE_SHIELD,
            confidence = 0.9f,
        )
        val policy = SessionPolicyBilinearModel.resolve(focusModes, dualProfile, true)
        assertTrue(policy.focusBpmShift > 10f, "Expected upward focus BPM shift")
        assertTrue(policy.acousticStrictness > 0.80f, "Expected high acoustic strictness simultaneously")

        val smoothHighGrooveShock = computeTransitionShockPenalty(
            prevBpm = 130f, prevLoudnessDb = -10f, prevVerbalLoad = 0.05f,
            candBpm = 132f, candLoudnessDb = -10f, candVerbalLoad = 0.05f,
            strictness = policy.acousticStrictness,
            isFamiliar = false,
        )
        val jarringLoudSpikeShock = computeTransitionShockPenalty(
            prevBpm = 130f, prevLoudnessDb = -10f, prevVerbalLoad = 0.05f,
            candBpm = 132f, candLoudnessDb = -4f, candVerbalLoad = 0.05f,
            strictness = policy.acousticStrictness,
            isFamiliar = false,
        )
        assertEquals(0.0f, smoothHighGrooveShock)
        assertTrue(jarringLoudSpikeShock < -0.5f)
    }

    @Test
    fun earwormBurnoutVsEudaimonicTest() {
        var ledger = TrackLifecycleLedger()
        var gapTracker = RepeatGapTracker()
        val traits = TraitTendencyProfile()
        val modes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.EMOTIONAL_SOLACE to 0.70f),
            dominantMode = SituationalMode.EMOTIONAL_SOLACE,
            confidence = 0.9f,
        )

        // Track E: rapid burst then widening gaps (1h, 1.5h, 2h, 6h, 18h) + BOREDOM_GLANCE -> SATIATING_EARWORM
        val gapHours = listOf(0.0, 1.0, 1.5, 2.0, 6.0, 18.0)
        var t = baseEpochMs
        var burnoutDetected = false
        for ((i, g) in gapHours.withIndex()) {
            t += (g * 3_600_000.0).toLong()
            val lyrics = if (i == gapHours.lastIndex) LyricsSemanticClass.BOREDOM_GLANCE else LyricsSemanticClass.NONE
            val sig = interpretedPlay("earworm_E", t, lyricsClass = lyrics)
            ledger = ledger.recordSignal(sig, 0.3f, 10_000L, 25_000L, traits)
            val eval = gapTracker.recordSignal(sig, ledger.entryFor("earworm_E"), modes, traits)
            gapTracker = eval.tracker
            if (eval.burnoutDetected) {
                burnoutDetected = true
                ledger = ledger.markState(
                    "earworm_E",
                    ExposureLifecycleState.SATIATING_EARWORM,
                    t,
                    burnoutCooldownUntilEpochMs = t + eval.burnoutCooldownMs,
                )
            }
        }
        assertTrue(burnoutDetected)
        assertEquals(ExposureLifecycleState.SATIATING_EARWORM, ledger.entryFor("earworm_E")?.state)

        // Track F: 12 distinct days spanning 20 days + DEEP_RESONANCE -> EUDAIMONIC_ANCHOR
        repeat(12) { day ->
            val tf = baseEpochMs + day * 2L * 86_400_000L
            val sigF = interpretedPlay(
                "anchor_F", tf,
                source = InitiationSource.SEARCH,
                lyricsClass = LyricsSemanticClass.DEEP_RESONANCE,
                seekBackCount = 1,
            )
            ledger = ledger.recordSignal(sigF, 0.5f, 10_000L, 25_000L, traits)
        }
        assertEquals(ExposureLifecycleState.EUDAIMONIC_ANCHOR, ledger.entryFor("anchor_F")?.state)
        assertTrue("anchor_F" in ledger.eudaimonicAnchorIds())
    }

    @Test
    fun antiFilterBubbleBandwidthGateTest() {
        var diversity = DiversityHealthTracker()
        // Build high organic entropy across 8 artists vs narrow algorithmic concentration on 2 artists
        repeat(8) { a ->
            diversity = diversity.recordSignal(
                interpretedPlay("org_$a", baseEpochMs + a * 1000L, source = InitiationSource.SEARCH, artistId = "orgA_$a"),
                genres = listOf("jazz"),
                releaseYear = 2020,
            )
        }
        repeat(10) { a ->
            diversity = diversity.recordSignal(
                interpretedPlay("alg_$a", baseEpochMs + 20_000L + a * 1000L, source = InitiationSource.AUTOPLAY, artistId = if (a < 9) "pop_dom" else "pop_alt"),
                genres = listOf("pop"),
                releaseYear = 2024,
            )
        }
        assertTrue(diversity.filterBubbleGap > 0.30f, "Expected filterBubbleGap > 0.30, got ${diversity.filterBubbleGap}")

        val exploreModes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.ACTIVE_EXPLORATION to 0.85f),
            dominantMode = SituationalMode.ACTIVE_EXPLORATION,
            confidence = 0.9f,
            cognitiveBandwidth = 0.85f,
        )
        val recoveryModes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.BANDWIDTH_RECOVERY to 0.85f),
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY,
            confidence = 0.9f,
            cognitiveBandwidth = 0.15f,
        )

        val breadthExplore = diversity.effectiveBreadth(crossDomainBreadth = 0.42f, modes = exploreModes)
        val breadthRecovery = diversity.effectiveBreadth(crossDomainBreadth = 0.42f, modes = recoveryModes)
        assertTrue(breadthExplore > 0.50f)
        assertEquals(0.0f, breadthRecovery)
    }

    private fun computeTransitionShockPenalty(
        prevBpm: Float,
        prevLoudnessDb: Float,
        prevVerbalLoad: Float,
        candBpm: Float?,
        candLoudnessDb: Float?,
        candVerbalLoad: Float,
        strictness: Float,
        isFamiliar: Boolean,
    ): Float {
        if (candBpm == null && candLoudnessDb == null) {
            return if (strictness >= 0.75f && !isFamiliar) -0.25f * strictness else 0f
        }
        val sigmaBpm = (24.0f * (1.25f - 0.80f * strictness)).coerceIn(10.8f, 30.0f)
        val sigmaDb = (5.0f * (1.25f - 0.80f * strictness)).coerceIn(2.25f, 6.25f)
        val dBpm = if (candBpm != null) ((candBpm - prevBpm) / sigmaBpm) else 0f
        val dDb = if (candLoudnessDb != null) ((candLoudnessDb - prevLoudnessDb) / sigmaDb) else 0f
        val dVerb = candVerbalLoad - prevVerbalLoad
        val delta = kotlin.math.sqrt((dBpm * dBpm + 1.4f * dDb * dDb + 0.8f * dVerb * dVerb).toDouble()).toFloat()
        val excess = (delta - 1.15f).coerceAtLeast(0f)
        if (excess <= 0f) return 0f
        val raw = -strictness * excess.toDouble().pow(1.5).toFloat()
        return raw.coerceIn(-2.0f, 0.0f)
    }
}
