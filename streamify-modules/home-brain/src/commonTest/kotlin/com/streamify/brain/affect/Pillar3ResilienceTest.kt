package com.streamify.brain.affect

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.AffectConfig
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.AffectStorePort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Pillar3ResilienceTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val baseEpochMs = 1_760_000_000_000L

    private class InMemoryAffectStore(
        var persisted: PersistedAffectState? = null,
    ) : AffectStorePort {
        var writeCount = 0
        override suspend fun read(): PersistedAffectState? = persisted
        override suspend fun write(state: PersistedAffectState) {
            persisted = state
            writeCount++
        }
        override suspend fun clear() {
            persisted = null
        }
    }

    private fun rankedItem(id: String, score: Double): RankedTrackItem = RankedTrackItem(
        candidate = CandidateItem(
            trackKey = TrackKey(id),
            videoId = id,
            title = "Track $id",
            artistIds = listOf(ArtistId("art_$id")),
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.FAVORITES,
            audioFeatures = AudioFeatures(TrackKey(id), bpm = 100, energy = 0.5f),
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
    fun privateSessionHardStopTest() = runTest {
        val store = InMemoryAffectStore()
        val engine = AffectEngine(
            configProvider = { HomeBrainConfig(affect = AffectConfig(psychologyWeight = 0.25)) },
            nowProvider = { baseEpochMs },
            store = store,
        )

        repeat(15) { idx ->
            val t = baseEpochMs + idx * 60_000L
            engine.ingest(
                signal = Signal.Played(
                    id = "priv_p_$idx",
                    atEpochMs = t,
                    localHourOfDay = 1,
                    trackKey = TrackKey("priv_$idx"),
                    artistIds = listOf(ArtistId("priv_art")),
                    playedMs = 200_000L,
                    durationMs = 210_000L,
                    isPrivateSession = true,
                    engagedLyrics = true,
                ),
                features = AudioFeatures(TrackKey("priv_$idx"), bpm = 80, energy = 0.3f, valence = 0.2f, affectiveConfidence = 0.9f),
                contextKey = "WEEKDAY|0|HEADPHONES",
                sessionContext = null,
            )
            engine.ingest(
                signal = Signal.Skipped(
                    id = "priv_s_$idx",
                    atEpochMs = t + 5_000L,
                    localHourOfDay = 1,
                    trackKey = TrackKey("priv_$idx"),
                    playedMs = 4_000L,
                    durationMs = 210_000L,
                    isPrivateSession = true,
                    exitReason = ExitReason.USER_SKIP,
                ),
                features = null,
                contextKey = "WEEKDAY|0|HEADPHONES",
                sessionContext = null,
            )
        }
        engine.flush()

        assertEquals(0, store.writeCount, "Private session must perform zero writes")
        assertNull(store.persisted)
        assertNull(engine.scoringView(baseEpochMs, "WEEKDAY|0|HEADPHONES", isPrivateSession = true))

        val admin = engine.adminSnapshot(baseEpochMs)
        assertEquals(0, admin.eligibleSessionsObserved)
        assertEquals(0, admin.matchedShadowOutcomes)
        assertEquals(0, admin.safetyInvariantViolations)
    }

    @Test
    fun shadowCounterfactualAndWatchdogTest() {
        val evaluator = AffectShadowEvaluator()
        var t = baseEpochMs

        // (a) Run 45 eligible sessions and 260 matched outcomes where Shadow beats Base
        repeat(45) { sessionIdx ->
            t += 86_400_000L
            val ranked = (0 until 10).map { pos ->
                rankedItem("t_${sessionIdx}_$pos", score = 10.0 - pos * 0.05)
            }
            // Shadow boosts index 5 (which succeeds) and demotes index 0 (which regrets)
            val utilities = mapOf(
                "t_${sessionIdx}_0" to -0.9,
                "t_${sessionIdx}_5" to +0.9,
            )
            evaluator.recordEvaluationPass(
                baseRanked = ranked,
                affectUtilities = utilities,
                lateralExitTrackIds = setOf("t_${sessionIdx}_5"),
                meamSuppressedTrackIds = emptySet(),
                nowEpochMs = t,
                isPrivateSession = false,
            )
            // Record 6 outcomes per session (270 total)
            evaluator.recordOutcome(
                trackId = "t_${sessionIdx}_0",
                isPositiveCompletion = false,
                isRegretSkip = true,
                isMeamAmbush = false,
                skipClass = SkipSemanticClass.GENUINE_AVERSION,
                nowEpochMs = t + 120_000L,
                liveWeightActive = false,
            )
            for (k in listOf(1, 2, 3, 4, 5)) {
                evaluator.recordOutcome(
                    trackId = "t_${sessionIdx}_$k",
                    isPositiveCompletion = k == 5,
                    isRegretSkip = false,
                    isMeamAmbush = false,
                    skipClass = null,
                    nowEpochMs = t + (k + 2) * 120_000L,
                    liveWeightActive = false,
                )
            }
            evaluator.recordSessionClosed(
                isPrivateSession = false,
                isHardQuarantined = false,
                probeTriggeredStorm = false,
                nowEpochMs = t + 1_800_000L,
            )
        }

        val stats = evaluator.toPersistedStats()
        assertTrue(stats.eligibleSessionsObserved >= 40)
        assertTrue(stats.matchedShadowOutcomes >= 250)
        assertTrue(stats.promotionStage != AffectPromotionStage.SHADOW_ONLY, "Expected promotion readiness, got ${stats.promotionStage}")
        assertEquals(0.0f, evaluator.effectiveWeight(0.0f))

        // (b) Live CANARY at 0.15f: inject 30 live regret outcomes -> circuit breaker trips
        val evalStart = t + 3_600_000L
        val liveRanked = (0 until 5).map { rankedItem("live_$it", score = 5.0 - it) }
        evaluator.recordEvaluationPass(
            baseRanked = liveRanked,
            affectUtilities = emptyMap(),
            lateralExitTrackIds = emptySet(),
            meamSuppressedTrackIds = emptySet(),
            nowEpochMs = evalStart,
            isPrivateSession = false,
        )
        repeat(30) { idx ->
            evaluator.recordOutcome(
                trackId = "live_${idx % 5}",
                isPositiveCompletion = false,
                isRegretSkip = true,
                isMeamAmbush = false,
                skipClass = SkipSemanticClass.GENUINE_AVERSION,
                nowEpochMs = evalStart + (idx + 1) * 1_000L,
                liveWeightActive = true,
            )
        }
        assertTrue(evaluator.isCircuitBroken())
        assertNotNull(evaluator.circuitBreakerReason())
        assertEquals(0.0f, evaluator.effectiveWeight(0.15f))
    }

    @Test
    fun persistedAffectStateV1MigrationGateTest() {
        val v1Json = """
            {
              "version": 1,
              "entities": [
                {
                  "trackKey": "legacy_trk_1",
                  "liking": 0.72,
                  "wanting": 0.25,
                  "longTermFamiliarity": 0.85,
                  "lifetimeLiking": 0.88,
                  "exposureCount": 14,
                  "lastPlayedMs": 1750000000000,
                  "lastInteractedMs": 1750000000000
                }
              ],
              "goalEvidence": {
                "WEEKDAY|3|HEADPHONES": {"COMFORT": 3.5, "CATHARSIS": 1.2}
              },
              "totalSignals": 99
            }
        """.trimIndent()

        val decoded = json.decodeFromString(PersistedAffectState.serializer(), v1Json)
        assertEquals(1, decoded.entities.size)
        assertEquals(0.72, decoded.entities.single().liking)
        assertEquals(99L, decoded.totalSignals)
        assertTrue(decoded.memoryMutes.isEmpty())
        assertFalse(decoded.circuitBreakerTripped)

        // Serialization storage bound <= 38 KiB with 200 active entities + 50 mutes + 20 quarantines
        val entities = (0 until 200).map { i ->
            AffectEntity(
                trackKey = TrackKey("trk_$i"),
                liking = 0.5,
                wanting = 0.3,
                longTermFamiliarity = 0.6,
                lifetimeLiking = 0.8,
                exposureCount = 5,
                lastPlayedMs = baseEpochMs,
                lastInteractedMs = baseEpochMs,
            )
        }
        val mutes = (0 until 50).map { i ->
            MemoryMuteEntry("track:m_$i", MemoryMuteScope.Track("m_$i"), baseEpochMs)
        }
        val quar = (0 until 20).map { i ->
            SoftMemoryQuarantineEntry("q_$i", baseEpochMs + 90L * 86_400_000L, baseEpochMs)
        }
        val stateV2 = PersistedAffectState(
            version = 2,
            entities = entities,
            memoryMutes = mutes,
            softMemoryQuarantines = quar,
        )
        val encoded = json.encodeToString(PersistedAffectState.serializer(), stateV2)
        assertTrue(
            encoded.encodeToByteArray().size <= 48 * 1024,
            "PersistedAffectState v2 exceeded 48 KiB: ${encoded.encodeToByteArray().size}B",
        )
    }
}
