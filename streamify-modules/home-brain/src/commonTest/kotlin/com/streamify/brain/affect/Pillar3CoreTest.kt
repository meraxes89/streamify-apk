package com.streamify.brain.affect

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.MergedCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Pillar3CoreTest {
    private val baseEpochMs = 1_760_000_000_000L

    private fun stubTasteCore(): TasteCore = object : TasteCore {
        override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(TasteSnapshot())
        override fun scoreArtist(id: ArtistId): Double = 0.0
        override fun scoreGenre(id: GenreId): Double = 0.0
        override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()
        override fun circadianBoost(artistIds: List<ArtistId>, genres: List<GenreId>, hourOfDay: Int): Double = 0.0
        override suspend fun ingest(signal: Signal) {}
        override suspend fun syncFromLog() {}
        override suspend fun rebuild() {}
    }

    private fun playSig(
        trackId: String,
        atMs: Long,
        playedMs: Long = 190_000L,
        durationMs: Long = 200_000L,
        source: InitiationSource = InitiationSource.USER_TAP_SHELF,
        artistId: String = "art_$trackId",
    ) = Signal.Played(
        id = "p_${trackId}_$atMs",
        atEpochMs = atMs,
        localHourOfDay = 20,
        trackKey = TrackKey(trackId),
        artistIds = listOf(ArtistId(artistId)),
        playedMs = playedMs,
        durationMs = durationMs,
        initiationSource = source,
    )

    private fun skipSig(
        trackId: String,
        atMs: Long,
        playedMs: Long = 4_000L,
        durationMs: Long = 200_000L,
        source: InitiationSource = InitiationSource.AUTOPLAY,
        artistId: String = "art_$trackId",
    ) = Signal.Skipped(
        id = "s_${trackId}_$atMs",
        atEpochMs = atMs,
        localHourOfDay = 20,
        trackKey = TrackKey(trackId),
        artistIds = listOf(ArtistId(artistId)),
        playedMs = playedMs,
        durationMs = durationMs,
        initiationSource = source,
        exitReason = ExitReason.USER_SKIP,
    )

    private fun rankedItem(
        trackId: String,
        artistId: String = "art_$trackId",
        score: Double = 2.0,
        bpm: Int? = 90,
        energy: Float? = 0.40f,
    ): RankedTrackItem = RankedTrackItem(
        candidate = CandidateItem(
            trackKey = TrackKey(trackId),
            videoId = trackId,
            title = "Track $trackId",
            artistIds = listOf(ArtistId(artistId)),
            artistNames = listOf("Artist $artistId"),
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.FAVORITES,
            audioFeatures = AudioFeatures(TrackKey(trackId), bpm = bpm, energy = energy, valence = null, affectiveConfidence = 0.3f),
        ),
        score = score,
        breakdown = ScoreBreakdown(
            total = score,
            components = emptyMap(),
            fatigueMultiplier = 1.0,
            dominantReason = Reason.RecommendedForYou,
        ),
        reason = Reason.RecommendedForYou,
    )

    @Test
    fun recalibratedSessionAppraiserTest() {
        val appraiser = SessionAppraiser(idleGapMs = 25 * 60_000L, maxHistory = 7)
        // (a) 8-track session: 6 completed (r=0.85), 1 early skip at #7 (r=0.10), 1 completion at #8 (r=0.80)
        var t = baseEpochMs
        repeat(6) { idx ->
            t += 180_000L
            appraiser.ingest(playSig("t_$idx", t), RegulationGoal.COMFORT, reward = 0.85, nowEpochMs = t)
        }
        t += 10_000L
        appraiser.ingest(skipSig("t_6", t, playedMs = 5_000L), RegulationGoal.COMFORT, reward = 0.10, nowEpochMs = t)
        t += 180_000L
        appraiser.ingest(playSig("t_7", t), RegulationGoal.COMFORT, reward = 0.80, nowEpochMs = t)

        val appraisalA = appraiser.closeActive()!!
        assertTrue(appraisalA.peakEndScore >= 0.65, "Continuous avg should dominate: ${appraisalA.peakEndScore}")
        assertEquals(0.0, appraiser.openingSafeHarborBoost(t + 60_000L))

        // (b) 4-track session with 3 SOCIAL_MISMATCH skips + 1 completion -> stormCount == 0
        repeat(3) { idx ->
            t += 30_000L
            appraiser.ingest(
                skipSig("soc_$idx", t),
                RegulationGoal.COMFORT,
                reward = 0.0,
                nowEpochMs = t,
                skipClass = SkipSemanticClass.SOCIAL_MISMATCH,
            )
        }
        assertEquals(0, appraiser.currentStormCount())
        appraiser.closeActive()

        // (c) 25-min calm session with 0 skips -> +0.08 autonomic settling credit
        repeat(5) { idx ->
            t += 300_000L
            appraiser.ingest(playSig("calm_$idx", t, playedMs = 300_000L, durationMs = 300_000L), RegulationGoal.SOLACE_CALM, reward = 0.60, nowEpochMs = t)
        }
        val appraisalC = appraiser.closeActive()!!
        // Without +0.08 credit, 0.60*(0.6) + 0.20*(0.6) + 0.20*(0.6) = 0.60; with credit -> 0.68
        assertTrue(appraisalC.peakEndScore >= 0.67, "Expected +0.08 autonomic credit: ${appraisalC.peakEndScore}")
    }

    @Test
    fun adaptiveRegulationTrajectoryTest() {
        val ctrl = RegulationTrajectoryController()
        val solaceModes = SituationalModeDistribution(
            weights = mapOf(SituationalMode.EMOTIONAL_SOLACE to 0.75f),
            dominantMode = SituationalMode.EMOTIONAL_SOLACE,
            confidence = 0.9f,
        )
        // Prefer bridge after holding unless user rejects
        ctrl.load(mapOf(RegulationTrajectory.GENTLE_ISO_BRIDGE.name to 4.0))

        // (1) 3 calm tracks over 12 min -> stays in HOLDING_SPACE (no premature cheerfulness before 15 min)
        val t0 = baseEpochMs
        ctrl.onSignal(playSig("s1", t0), RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.35, skipClass = null, ruminationRisk = 0.1f)
        ctrl.onSignal(playSig("s2", t0 + 6 * 60_000L), RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.35, skipClass = null, ruminationRisk = 0.1f)
        ctrl.onSignal(playSig("s3", t0 + 12 * 60_000L), RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.35, skipClass = null, ruminationRisk = 0.1f)
        assertEquals(TrajectoryPhase.HOLDING_SPACE, ctrl.phase)

        // (2) At 18 min, controller offers lateral path; user skips probe -> USER_PREFERS_HOLD
        ctrl.onSignal(playSig("s4", t0 + 18 * 60_000L), RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.35, skipClass = null, ruminationRisk = 0.1f)
        assertEquals(TrajectoryPhase.OFFERING_LATERAL_PATH, ctrl.phase)
        ctrl.markProbeOffered(setOf("probe_1"))
        ctrl.onSignal(
            skipSig("probe_1", t0 + 18 * 60_000L + 10_000L),
            RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.50,
            skipClass = SkipSemanticClass.WRONG_MOMENT_FAVORITE, ruminationRisk = 0.1f,
        )
        assertEquals(TrajectoryPhase.USER_PREFERS_HOLD, ctrl.phase)
        assertTrue(ctrl.toPersistedDirichlet()[RegulationTrajectory.HOLD_SPACE.name]!! > 1.5)

        // (3) Next 15 min -> bridge suppressed for >= 20 min
        assertFalse(ctrl.isLateralBridgeAllowed(t0 + 33 * 60_000L))
        ctrl.onSignal(playSig("s5", t0 + 33 * 60_000L), RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.35, skipClass = null, ruminationRisk = 0.1f)
        assertEquals(TrajectoryPhase.USER_PREFERS_HOLD, ctrl.phase)

        // (4) Direct compensatory search pivot -> USER_PIVOTED_COMPENSATORY
        ctrl.onSignal(
            playSig("uplift_search", t0 + 35 * 60_000L, source = InitiationSource.SEARCH),
            RegulationGoal.SOLACE_CALM, solaceModes, energy = 0.55, skipClass = null, ruminationRisk = 0.1f,
        )
        assertEquals(TrajectoryPhase.USER_PIVOTED_COMPENSATORY, ctrl.phase)
    }

    @Test
    fun sparseValenceNoFalseSadnessTest() {
        val detectorA = RuminationLockInDetector()
        assertEquals(0.0f, detectorA.inferredSadnessWhenValenceAbsent())

        // (a) 12 slow (68 BPM, -16 dB) instrumental ambient tracks at 23:30 (FOCUS_WALLPAPER / INSTRUMENTAL)
        repeat(12) { i ->
            detectorA.record(
                RuminationTrackSample(
                    trackId = "amb_$i",
                    artistId = "art_amb",
                    verbalLoad = 0.0f,
                    valence = null,
                    affectiveConfidence = 0.30f,
                    atEpochMs = baseEpochMs + i * 240_000L,
                ),
            )
        }
        val assessA = detectorA.assess(
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            utilityScope = UtilityScope.FOCUS_WALLPAPER,
            modes = SituationalModeDistribution(
                weights = mapOf(SituationalMode.COGNITIVE_SHIELD to 0.70f),
                dominantMode = SituationalMode.COGNITIVE_SHIELD,
                confidence = 0.9f,
            ),
            localHourOfDay = 23,
            nowEpochMs = baseEpochMs + 12 * 240_000L,
            stormCount = 0,
        )
        assertEquals(0.0f, assessA.risk)
        assertEquals(RuminationTier.NONE, assessA.tier)

        // (b) Comprehended vocal track looped 10x alone at 02:00 (PRIVATE_BUBBLE, EMOTIONAL_SOLACE, 40 min)
        val detectorB = RuminationLockInDetector()
        repeat(10) { i ->
            detectorB.record(
                RuminationTrackSample(
                    trackId = "bleak_vocal",
                    artistId = "art_bleak",
                    verbalLoad = 0.90f,
                    valence = null,
                    affectiveConfidence = 0.30f,
                    atEpochMs = baseEpochMs + i * 240_000L,
                    isAbruptSkipOrRestart = i >= 7,
                ),
            )
        }
        val assessB = detectorB.assess(
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            utilityScope = UtilityScope.NONE,
            modes = SituationalModeDistribution(
                weights = mapOf(SituationalMode.EMOTIONAL_SOLACE to 0.80f),
                dominantMode = SituationalMode.EMOTIONAL_SOLACE,
                confidence = 0.9f,
            ),
            localHourOfDay = 2,
            nowEpochMs = baseEpochMs + 40 * 60_000L,
            stormCount = 2,
        )
        assertTrue(assessB.risk >= 0.72f, "Expected >= 0.72, got ${assessB.risk}")
        assertEquals(RuminationTier.PROTECTIVE_CEILING, assessB.tier)

        val items = listOf(
            rankedItem("bleak_1", score = 5.0),
            rankedItem("bleak_2", score = 4.9),
            rankedItem("bleak_3", score = 4.8),
            rankedItem("bleak_4", score = 4.7),
            rankedItem("jarring_pop", score = 4.6, bpm = 148, energy = 0.95f),
            rankedItem("warm_inst_1", score = 3.5, bpm = 86, energy = 0.38f),
            rankedItem("safe_harbor_1", score = 3.4, bpm = 92, energy = 0.42f),
        )
        val filtered = AntiRuminationFilter.applyPillar3(
            items = items,
            tier = assessB.tier,
            lockingTrackIds = setOf("bleak_1", "bleak_2", "bleak_3", "bleak_4"),
            lateralExitTrackIds = setOf("jarring_pop", "warm_inst_1", "safe_harbor_1"),
            sessionEnergy = 0.35f,
            sessionBpm = 88f,
        )
        val top5Ids = filtered.take(5).map { it.candidate.trackKey.value }.toSet()
        assertTrue("warm_inst_1" in top5Ids && "safe_harbor_1" in top5Ids, "Missing gentle exits in top5: $top5Ids")
        assertFalse("jarring_pop" in top5Ids, "Jarring upbeat pop should not be picked as lateral exit")
    }

    @Test
    fun meamAmbushAndCooldownTest() {
        val mutes = MemoryMuteRegistry()
        val gate = MeamSafetyGate(mutes)
        val fatigue = FatigueEngine()
        val exposures = listOf(
            ExposureRecord(
                trackKey = TrackKey("meam_M"),
                shelfId = "test",
                atEpochMs = baseEpochMs - 95L * 86_400_000L,
                kind = ExposureKind.PLAYED,
            ),
        )
        val salience = MeamClassifier.salience(
            daysSinceLastPlay = 95f,
            lifetimeLiking = 2.8,
            trackAgeYears = 12,
            trackDomain = LinguisticDomain.EN,
            linguisticProfile = null,
            hasEpisodicDepthCue = true,
        )
        assertTrue(salience >= 0.55f)

        // (a) 01:30 AM solitary PRIVATE_BUBBLE (not user-initiated nostalgia) -> 0.0f
        val multA = gate.resurfacingMultiplier(
            trackId = "meam_M", albumId = null, clusterKey = null, isPrivateOnlyTrack = false,
            nowEpochMs = baseEpochMs, localHourOfDay = 1, acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY, userExplicitlyInitiatedNostalgia = false,
            ruminationTier = RuminationTier.NONE, lastSessionAppraisal = 0.8f, stormCount = 0,
        )
        assertEquals(0.0f, multA)
        assertEquals(
            0.0,
            fatigue.restedRevivalBonus(
                TrackKey("meam_M"), 4.0, exposures, baseEpochMs, HomeBrainConfig().fatigue,
                meamResurfacingMultiplier = multA.toDouble(),
            ),
        )

        // (b) 15:00 stable afternoon -> 1.0f
        val multB = gate.resurfacingMultiplier(
            trackId = "meam_M", albumId = null, clusterKey = null, isPrivateOnlyTrack = false,
            nowEpochMs = baseEpochMs, localHourOfDay = 15, acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY, userExplicitlyInitiatedNostalgia = false,
            ruminationTier = RuminationTier.NONE, lastSessionAppraisal = 0.8f, stormCount = 0,
        )
        assertEquals(1.0f, multB)

        // (c) 10 min after auto-MEAM played -> 0.0f (20-min Mehl & Belfi cooldown)
        gate.recordAutoMeamPlayed(baseEpochMs)
        val multC = gate.resurfacingMultiplier(
            trackId = "meam_M", albumId = null, clusterKey = null, isPrivateOnlyTrack = false,
            nowEpochMs = baseEpochMs + 10 * 60_000L, localHourOfDay = 15, acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            dominantMode = SituationalMode.BANDWIDTH_RECOVERY, userExplicitlyInitiatedNostalgia = false,
            ruminationTier = RuminationTier.NONE, lastSessionAppraisal = 0.8f, stormCount = 0,
        )
        assertEquals(0.0f, multC)

        // (d) Abrupt ambush skip -> 90d softMemoryQuarantine & recentMeamAmbushTrackId set
        gate.quarantineAmbush("meam_M", baseEpochMs + 30 * 60_000L)
        assertEquals("meam_M", gate.recentMeamAmbushTrackId)
        assertTrue(gate.isSoftQuarantined("meam_M", baseEpochMs + 10L * 86_400_000L))
    }

    @Test
    fun memoryMuteAbsoluteIsolationTest() {
        val mutes = MemoryMuteRegistry()
        val gate = MeamSafetyGate(mutes)
        mutes.mute(MemoryMuteScope.Track("track_T"), baseEpochMs)

        val fatigue = FatigueEngine()
        val exposures = listOf(
            ExposureRecord(
                trackKey = TrackKey("track_T"),
                shelfId = "test",
                atEpochMs = baseEpochMs - 60L * 86_400_000L,
                kind = ExposureKind.PLAYED,
            ),
        )
        assertEquals(
            0.0,
            fatigue.restedRevivalBonus(
                TrackKey("track_T"), 5.0, exposures, baseEpochMs, HomeBrainConfig().fatigue,
                isMemoryMuted = gate.resurfacingMultiplier(
                    "track_T", null, null, false, baseEpochMs, 15,
                    AcousticSpace.PRIVATE_BUBBLE, null, true, RuminationTier.NONE, 0.9f, 0,
                ) == 0.0f,
            ),
        )

        val kernel = ScoringKernel()
        val tasteCore = stubTasteCore()
        val c1 = MergedCandidate(rankedItem("track_T", artistId = "A").candidate, setOf(OriginTag.FAVORITES), emptyMap(), 0, null, null)
        val c2 = MergedCandidate(rankedItem("track_T2", artistId = "A").candidate, setOf(OriginTag.FAVORITES), emptyMap(), 0, null, null)
        val unmutedRanked = kernel.score(
            ScoringContext(
                taste = com.streamify.brain.api.TasteSnapshot(artistScores = mapOf(ArtistId("A") to 4.0)),
                tasteCore = tasteCore,
                config = HomeBrainConfig(),
                exposures = emptyList(),
                nowEpochMs = baseEpochMs,
                localHourOfDay = 15,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                dailySeed = 1L,
            ),
            listOf(c1, c2),
        )
        val mutedRanked = kernel.score(
            ScoringContext(
                taste = com.streamify.brain.api.TasteSnapshot(artistScores = mapOf(ArtistId("A") to 4.0)),
                tasteCore = tasteCore,
                config = HomeBrainConfig(),
                exposures = emptyList(),
                nowEpochMs = baseEpochMs,
                localHourOfDay = 15,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                dailySeed = 1L,
                mutedTrackIds = setOf("track_T"),
            ),
            listOf(c1, c2),
        )
        assertEquals(1, mutedRanked.size)
        assertEquals("track_T2", mutedRanked.single().candidate.trackKey.value)
        assertEquals(
            unmutedRanked.first { it.candidate.trackKey.value == "track_T2" }.score,
            mutedRanked.single().score,
        )
    }
}
