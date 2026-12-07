package com.streamify.brain.pillar2

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackLifecycleEntry
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TraitDimensionState
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.api.VocalMode
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.Pillar2Config
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.LearnedUserPolicy
import com.streamify.brain.policy.SessionModeDistribution
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.MergedCandidate
import com.streamify.brain.spi.PersistedTasteState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Pillar2ResilienceTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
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

    private fun candidate(
        id: String,
        bpm: Int? = 120,
        loudnessDb: Float? = -9.0f,
        releaseYear: Int? = 2022,
        genres: List<String> = listOf("indie"),
        pool: SlotPool = SlotPool.DISCOVERY,
    ): MergedCandidate {
        val feat = if (bpm != null || loudnessDb != null || releaseYear != null) {
            AudioFeatures(TrackKey(id), bpm = bpm, loudnessDb = loudnessDb, releaseYear = releaseYear)
        } else {
            null
        }
        val item = CandidateItem(
            trackKey = TrackKey(id),
            videoId = id,
            title = "Track $id",
            artistIds = listOf(ArtistId("art_$id")),
            artistNames = listOf("Artist $id"),
            durationSeconds = 210,
            genres = genres.map { GenreId(it) },
            sourcePool = pool,
            originTag = OriginTag.RELATED_ARTIST_TOP,
            audioFeatures = feat,
        )
        return MergedCandidate(
            primary = item,
            originTags = setOf(OriginTag.RELATED_ARTIST_TOP),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
    }

    @Test
    fun legacyPersistedStateCompatibilityAndKillSwitchParityTest() {
        val legacyTasteJson = """{"cursor":42}"""
        val legacyConfigJson = """{"schemaVersion":2}"""

        val decodedState = json.decodeFromString(PersistedTasteState.serializer(), legacyTasteJson)
        val decodedConfig = json.decodeFromString(HomeBrainConfig.serializer(), legacyConfigJson)

        assertNull(decodedState.pillar2State)
        assertTrue(decodedConfig.pillar2.enabled)

        // Kill switch parity: pillar2.enabled = false produces identical scores with or without pillar2Context
        val kernel = ScoringKernel()
        val tasteCore = stubTasteCore()
        val snap = TasteSnapshot(trackScores = mapOf(TrackKey("t1") to 3.0))
        val items = listOf(candidate("t1"), candidate("t2", bpm = 135, loudnessDb = -6f))

        val disabledCfg = HomeBrainConfig(pillar2 = Pillar2Config(enabled = false))
        val baseline = kernel.score(
            ScoringContext(
                taste = snap,
                tasteCore = tasteCore,
                config = disabledCfg,
                exposures = emptyList(),
                nowEpochMs = baseEpochMs,
                localHourOfDay = 14,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                dailySeed = 99L,
            ),
            items,
        )
        val withStateButDisabled = kernel.score(
            ScoringContext(
                taste = snap,
                tasteCore = tasteCore,
                config = disabledCfg,
                exposures = emptyList(),
                nowEpochMs = baseEpochMs,
                localHourOfDay = 14,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                dailySeed = 99L,
                pillar2State = Pillar2PersistedState(),
                pillar2Context = Pillar2DecisionContext(),
            ),
            items,
        )
        assertEquals(baseline.map { it.candidate.trackKey to it.score }, withStateButDisabled.map { it.candidate.trackKey to it.score })
    }

    @Test
    fun sparseMetadataZeroNanAndConservativeDiscountTest() {
        val kernel = ScoringKernel()
        val tasteCore = stubTasteCore()
        val snap = TasteSnapshot(
            trackScores = mapOf(TrackKey("fam_null") to 4.5),
            artistScores = mapOf(ArtistId("art_fam_null") to 3.0),
        )
        val candidates = (0 until 200).map { idx ->
            when {
                idx == 0 -> candidate("fam_null", bpm = null, loudnessDb = null, releaseYear = null, genres = emptyList(), pool = SlotPool.FAMILIAR)
                idx % 2 == 0 -> candidate("sparse_$idx", bpm = null, loudnessDb = null, releaseYear = null, genres = emptyList())
                else -> candidate("full_$idx", bpm = 110 + (idx % 30), loudnessDb = -10f, releaseYear = 2020)
            }
        }

        for (mode in SituationalMode.entries) {
            val strictPolicy = SessionPolicyVector(
                noveltyBudget = 0.15f,
                acousticStrictness = 0.88f,
                crossDomainBreadth = 0.05f,
            )
            val ranked = kernel.score(
                ScoringContext(
                    taste = snap,
                    tasteCore = tasteCore,
                    config = HomeBrainConfig(),
                    exposures = emptyList(),
                    nowEpochMs = baseEpochMs,
                    localHourOfDay = 21,
                    regionCode = "US",
                    isYouTubeLoggedIn = true,
                    dailySeed = 7L,
                    activeTrackFeatures = AudioFeatures(TrackKey("anchor"), bpm = 100, loudnessDb = -12f),
                    pillar2State = Pillar2PersistedState(),
                    pillar2Context = Pillar2DecisionContext(
                        modeDistribution = SituationalModeDistribution(
                            weights = mapOf(mode to 0.85f),
                            dominantMode = mode,
                            confidence = 0.90f,
                            cognitiveBandwidth = 0.25f,
                        ),
                        policyVector = strictPolicy,
                    ),
                ),
                candidates,
            )
            assertEquals(200, ranked.size)
            for (r in ranked) {
                assertTrue(r.score.isFinite(), "Non-finite score in mode $mode for ${r.candidate.trackKey}")
                for ((k, v) in r.breakdown.components) {
                    assertTrue(v.isFinite(), "Non-finite component $k in mode $mode")
                }
            }
            val famItem = ranked.first { it.candidate.trackKey.value == "fam_null" }
            val sparseUnfam = ranked.first { it.candidate.trackKey.value == "sparse_2" }
            assertEquals(null, famItem.breakdown.components["transitionShockPenalty"])
            assertTrue((sparseUnfam.breakdown.components["transitionShockPenalty"] ?: 0.0) < 0.0)
        }
    }

    @Test
    fun storageAndLedgerBoundGateTest() {
        val pipeline = Pillar2Pipeline()
        var state = Pillar2PersistedState()
        val cfg = Pillar2Config()
        val contract = ContextReadContract()
        val ling = UserLinguisticProfile()

        for (i in 0 until 12_000) {
            val trackIdx = i % 4_000
            val artistIdx = i % 1_500
            val t = baseEpochMs + i * 60_000L
            val sig = InterpretedSignal(
                envelopeSeq = i.toLong(),
                rawSignal = Signal.Played(
                    id = "s_$i",
                    atEpochMs = t,
                    localHourOfDay = ((i / 20) % 24),
                    trackKey = TrackKey("trk_$trackIdx"),
                    artistIds = listOf(ArtistId("art_$artistIdx")),
                    genres = listOf(GenreId("g_${i % 40}")),
                    playedMs = 180_000L,
                    durationMs = 200_000L,
                    initiationSource = if (i % 3 == 0) InitiationSource.SEARCH else InitiationSource.AUTOPLAY,
                ),
                acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
                skipClass = null,
                lyricsClass = LyricsSemanticClass.NONE,
                utilityScope = UtilityScope.NONE,
                quarantineTier = QuarantineTier.NONE,
                trackLinguistic = TrackLinguisticDescriptor(
                    domain = LinguisticDomain.EN,
                    domainConfidence = 0.8f,
                    vocalMode = VocalMode.FULL_VOCAL,
                ),
                withinPersonSkipZ = null,
                effectivePrivateTasteWeight = 1.0f,
                effectiveScopedWeight = 1.0f,
                eudaimonicImmunityApplied = false,
                diagnosticsCode = "OK",
            )
            state = pipeline.ingestSignal(
                state = state,
                signal = sig,
                complexityH = 0.60f,
                baselineSkipP25Ms = 10_000L,
                baselineSkipP55Ms = 25_000L,
                genres = listOf("g_${i % 40}"),
                trackFeatures = null,
                familiarTracks = emptySet(),
                contextContract = contract,
                linguisticProfile = ling,
                allFeatures = emptyMap(),
                circadianMeanBpm = 110f,
                circadianMeanLoudnessDb = -10f,
                localHourOfDay = 14,
                isWeekend = false,
                sleepTimerActive = false,
                config = cfg,
            )
        }

        assertTrue(state.lifecycleLedger.entries.size <= 600, "Ledger exceeded 600: ${state.lifecycleLedger.entries.size}")
        assertTrue(state.repeatGapTracker.entries.size <= 80, "RepeatGapTracker exceeded 80: ${state.repeatGapTracker.entries.size}")
        val encoded = json.encodeToString(Pillar2PersistedState.serializer(), state)
        assertTrue(encoded.encodeToByteArray().size <= 42 * 1024, "Serialized pillar2State exceeded 42 KiB: ${encoded.encodeToByteArray().size}B")
    }

    @Test
    fun fatigueAndPolicyResolverIntegrationTest() {
        val fatigue = FatigueEngine()
        val earwormLedger = TrackLifecycleLedger(
            entries = mapOf(
                "earworm" to TrackLifecycleEntry(
                    trackId = "earworm",
                    state = ExposureLifecycleState.SATIATING_EARWORM,
                    burnoutCooldownUntilEpochMs = baseEpochMs + 7L * 86_400_000L,
                ),
                "anchor" to TrackLifecycleEntry(
                    trackId = "anchor",
                    state = ExposureLifecycleState.EUDAIMONIC_ANCHOR,
                    hasEudaimonicMarkers = true,
                ),
            ),
        )
        val p2State = Pillar2PersistedState(
            lifecycleLedger = earwormLedger,
            repeatGapTracker = RepeatGapTracker(activeLoopTrackId = "looping", activeLoopCount = 6),
        )
        val exposures = (0 until 5).map { idx ->
            ExposureRecord(
                trackKey = TrackKey("anchor"),
                shelfId = "test",
                atEpochMs = baseEpochMs - (idx + 1) * 3_600_000L,
                kind = ExposureKind.PLAYED,
            )
        } + ExposureRecord(
            trackKey = TrackKey("earworm"),
            shelfId = "test",
            atEpochMs = baseEpochMs - 3_600_000L,
            kind = ExposureKind.PLAYED,
        ) + ExposureRecord(
            trackKey = TrackKey("looping"),
            shelfId = "test",
            atEpochMs = baseEpochMs - 600_000L,
            kind = ExposureKind.PLAYED,
        )

        val earwormMult = fatigue.multiplier(
            trackKey = TrackKey("earworm"),
            artistIds = emptyList(),
            exposures = exposures,
            nowEpochMs = baseEpochMs,
            policy = HomeBrainConfig().fatigue,
            pillar2State = p2State,
        )
        val anchorMult = fatigue.multiplier(
            trackKey = TrackKey("anchor"),
            artistIds = emptyList(),
            exposures = exposures,
            nowEpochMs = baseEpochMs,
            policy = HomeBrainConfig().fatigue,
            pillar2State = p2State,
            activeSituationalMode = SituationalMode.EMOTIONAL_SOLACE,
        )
        val loopMult = fatigue.multiplier(
            trackKey = TrackKey("looping"),
            artistIds = emptyList(),
            exposures = exposures,
            nowEpochMs = baseEpochMs,
            policy = HomeBrainConfig().fatigue,
            pillar2State = p2State,
        )

        assertTrue(earwormMult <= 0.08, "Earworm multiplier=$earwormMult")
        assertTrue(anchorMult >= 0.50, "Anchor multiplier=$anchorMult")
        assertEquals(1.0, loopMult)

        // Bandwidth-gated AntiFilterBubble shelf quotas
        val depletedCtx = Pillar2DecisionContext(
            modeDistribution = SituationalModeDistribution(
                weights = mapOf(SituationalMode.BANDWIDTH_RECOVERY to 0.80f),
                dominantMode = SituationalMode.BANDWIDTH_RECOVERY,
                confidence = 0.90f,
                cognitiveBandwidth = 0.18f,
            ),
            policyVector = SessionPolicyVector(crossDomainBreadth = 0.30f),
        )
        val depletedPolicy = DefaultPolicyResolver.resolveWithPillar2(
            config = HomeBrainConfig(),
            learned = LearnedUserPolicy(),
            sessionModes = SessionModeDistribution(),
            pillar2Context = depletedCtx,
            diversityHealth = DiversityHealthTracker(),
        )
        val famRatio = depletedPolicy.quickPicksShelf.slotRules.first { it.pool == SlotPool.FAMILIAR }.ratio
        assertTrue(famRatio >= 0.72, "Expected FAMILIAR >= 0.72 when depleted, got $famRatio")
        assertTrue(depletedPolicy.quickPicksShelf.mmrLambda in 0.84..0.92)

        // ContextReadContract hard space exclusion
        val kernel = ScoringKernel()
        val ranked = kernel.score(
            ScoringContext(
                taste = TasteSnapshot(),
                tasteCore = DefaultTasteCore(),
                config = HomeBrainConfig(),
                exposures = emptyList(),
                nowEpochMs = baseEpochMs,
                localHourOfDay = 19,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                dailySeed = 1L,
                contextContract = ContextReadContract(
                    activeSpace = AcousticSpace.SHARED_ROOM,
                    blockPrivateOnlyTracks = true,
                    privateOnlyTrackIds = setOf("secret"),
                ),
            ),
            listOf(candidate("secret"), candidate("public")),
        )
        assertEquals(1, ranked.size)
        assertEquals("public", ranked.single().candidate.trackKey.value)
    }
}
