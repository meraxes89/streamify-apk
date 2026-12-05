package com.streamify.brain.affect

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ExposureKind
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.spi.AffectStorePort
import com.streamify.brain.spi.ExposureRecord
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AffectLayerTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    // ---- Liking vs wanting -------------------------------------------------

    @Test
    fun earwormTrapRanksBelowSafeHarbor() {
        val store = LikingWantingStore()
        val earworm = TrackKey("earworm")
        val safeHarbor = TrackKey("safe_harbor")

        store.recordWanting(earworm, 0.9, now)
        store.recordLiking(earworm, -0.3, now)
        store.recordLiking(safeHarbor, 0.8, now)
        store.recordWanting(safeHarbor, 0.1, now)

        val ear = store.effective(earworm, now)
        val safe = store.effective(safeHarbor, now)

        assertTrue(ear.wanting - ear.liking > safe.wanting - safe.liking)
        assertEquals(earworm, store.cravingTraps(now, limit = 5).first().trackKey)
    }

    @Test
    fun dormantFavoriteTriggersNostalgiaButRecentRepeatDoesNot() {
        val store = LikingWantingStore()
        val key = TrackKey("dormant")

        store.load(
            listOf(
                AffectEntity(
                    trackKey = key,
                    liking = 0.2,
                    longTermFamiliarity = 0.9,
                    lifetimeLiking = 0.8,
                    exposureCount = 20,
                    lastPlayedMs = now - 120 * day,
                    lastInteractedMs = now - 120 * day,
                ),
            ),
        )
        assertTrue(store.nostalgiaBoost(key, now, minDays = 60) > 0.0)

        store.load(
            listOf(
                AffectEntity(
                    trackKey = key,
                    liking = 0.2,
                    longTermFamiliarity = 0.9,
                    lifetimeLiking = 0.8,
                    exposureCount = 20,
                    lastPlayedMs = now - day,
                    lastInteractedMs = now - day,
                ),
            ),
        )
        assertEquals(0.0, store.nostalgiaBoost(key, now, minDays = 60))
    }

    // ---- Private session hard stop ----------------------------------------

    @Test
    fun privateSessionLeavesPersistedStateByteIdentical() = runTest {
        val fake = FakeAffectStore()
        val engine = AffectEngine(
            configProvider = { HomeBrainConfig() },
            nowProvider = { now },
            store = fake,
        )
        engine.ingest(playSignal("public", now), null, "ctx", null)
        engine.maybePersist(force = true)
        val afterPublic = fake.state
        assertNotNull(afterPublic)

        engine.ingest(playSignal("private", now, privateSession = true), null, "ctx", null)
        engine.maybePersist(force = true)

        assertEquals(afterPublic, fake.state)
    }

    // ---- Session peak-end --------------------------------------------------

    @Test
    fun skipStormExitScoresBelowCleanExit() {
        val clean = SessionAppraiser(idleGapMs = 25 * 60_000L, maxHistory = 7)
        clean.ingest(playSignal("a", now), RegulationGoal.COMFORT, reward = 0.9, nowEpochMs = now)
        clean.ingest(playSignal("b", now + 1), RegulationGoal.COMFORT, reward = 0.9, nowEpochMs = now + 1)
        val cleanAppraisal = clean.flush(now + 30 * 60_000L)

        val storm = SessionAppraiser(idleGapMs = 25 * 60_000L, maxHistory = 7)
        storm.ingest(playSignal("a", now), RegulationGoal.COMFORT, reward = 0.9, nowEpochMs = now)
        repeat(3) { index ->
            storm.ingest(
                skipSignal("skip_$index", now + index + 1),
                RegulationGoal.COMFORT,
                reward = 0.0,
                nowEpochMs = now + index + 1,
            )
        }
        val stormAppraisal = storm.flush(now + 30 * 60_000L)

        assertNotNull(cleanAppraisal)
        assertNotNull(stormAppraisal)
        assertTrue(stormAppraisal.endedInSkipStorm)
        assertTrue(stormAppraisal.peakEndScore < cleanAppraisal.peakEndScore)
    }

    // ---- Goal posterior ----------------------------------------------------

    @Test
    fun goalPosteriorRespectsFloorAndDisablesCatharsisWithoutValence() {
        val goals = GoalPosteriorEngine(priorAlpha = 2.0, minPosterior = 0.05)
        val posterior = goals.posterior("ctx", catharsisAllowed = false)

        assertFalse(RegulationGoal.CATHARSIS in posterior.distribution)
        posterior.distribution.values.forEach { assertTrue(it >= 0.05) }
        assertEquals(1.0, posterior.distribution.values.sum(), 1e-6)
    }

    @Test
    fun catharsisRequiresConfidentLowValence() {
        val goals = GoalPosteriorEngine()
        val lowValence = AudioFeatures(
            trackKey = TrackKey("t"),
            energy = 0.3f,
            valence = 0.2f,
            affectiveConfidence = 0.9f,
        )
        val guessedValence = lowValence.copy(affectiveConfidence = 0.1f)

        assertEquals(
            RegulationGoal.CATHARSIS,
            goals.inferGoal(lowValence, familiarity = 0.5, initiation = com.streamify.brain.api.InitiationSource.UNKNOWN, sessionMode = null),
        )
        assertTrue(
            goals.inferGoal(guessedValence, familiarity = 0.5, initiation = com.streamify.brain.api.InitiationSource.UNKNOWN, sessionMode = null) !=
                RegulationGoal.CATHARSIS,
        )
    }

    // ---- Iso trajectory ----------------------------------------------------

    @Test
    fun rejectedProbeConfirmsCatharsisChoiceAndAntiRuminationStaysActive() {
        val goals = GoalPosteriorEngine()
        val iso = IsoTrajectoryController()
        iso.onSignal(playSignal("a", now), valence = 0.2, valenceConfident = true, contextKey = "ctx", goals = goals)
        iso.onSignal(playSignal("b", now + 1), valence = 0.2, valenceConfident = true, contextKey = "ctx", goals = goals)
        assertEquals(IsoPhase.PROBE, iso.phase())

        iso.onSignal(skipSignal("probe", now + 2), valence = 0.2, valenceConfident = true, contextKey = "ctx", goals = goals)

        assertEquals(IsoPhase.RESOLVED, iso.phase())
        assertTrue(iso.catharsisChoiceConfirmed())
        assertTrue(iso.antiRuminationActive(RegulationGoal.CATHARSIS))
    }

    @Test
    fun acceptedProbeResolvesTowardComfort() {
        val goals = GoalPosteriorEngine()
        val iso = IsoTrajectoryController()
        iso.onSignal(playSignal("a", now), valence = 0.2, valenceConfident = true, contextKey = "ctx", goals = goals)
        iso.onSignal(playSignal("b", now + 1), valence = 0.2, valenceConfident = true, contextKey = "ctx", goals = goals)
        iso.onSignal(playSignal("probe", now + 2, playedMs = 190_000), valence = 0.5, valenceConfident = true, contextKey = "ctx", goals = goals)

        assertEquals(IsoPhase.RESOLVED, iso.phase())
        assertFalse(iso.catharsisChoiceConfirmed())
    }

    // ---- Anti-rumination ceiling ------------------------------------------

    @Test
    fun antiRuminationCapsLowValenceShare() {
        val items = (0 until 10).map { index ->
            ranked("track_$index", valence = if (index < 8) 0.2f else 0.8f)
        }
        val filtered = AntiRuminationFilter.apply(
            items = items,
            maxLowValenceShare = 0.65,
            lowValenceThreshold = 0.35,
            minAffectiveConfidence = 0.6f,
        )
        val lowCount = filtered.count { AntiRuminationFilter.isLowValence(it, 0.35, 0.6f) }
        assertTrue(lowCount <= 6)
        assertTrue(filtered.any { !AntiRuminationFilter.isLowValence(it, 0.35, 0.6f) })
    }

    // ---- Single-owner satiation -------------------------------------------

    @Test
    fun satiationIsDerivedOnceFromFatigueMultiplier() {
        val fatigue = FatigueEngine()
        val exposures = listOf(
            ExposureRecord(
                trackKey = TrackKey("t"),
                shelfId = "playback",
                atEpochMs = now - 60 * 60_000L,
                kind = ExposureKind.PLAYED,
            ),
        )
        val policy = HomeBrainConfig().fatigue
        val multiplier = fatigue.multiplier(
            trackKey = TrackKey("t"),
            artistIds = emptyList(),
            exposures = exposures,
            nowEpochMs = now,
            policy = policy,
        )
        val satiation = fatigue.satiation(
            trackKey = TrackKey("t"),
            artistIds = emptyList(),
            exposures = exposures,
            nowEpochMs = now,
            policy = policy,
        )
        assertEquals(1.0 - multiplier, satiation, 1e-9)
        assertTrue(
            OptimalArousalUtility.utility(0.6, 0.5, RegulationGoal.FOCUS, 0.0) >
                OptimalArousalUtility.utility(0.6, 1.0, RegulationGoal.FOCUS, 0.0),
        )
    }

    // ---- Helpers -----------------------------------------------------------

    private fun playSignal(
        id: String,
        at: Long,
        privateSession: Boolean = false,
        playedMs: Long = 180_000,
        durationMs: Long = 200_000,
    ): Signal.Played = Signal.Played(
        id = id,
        atEpochMs = at,
        localHourOfDay = 12,
        trackKey = TrackKey(id),
        playedMs = playedMs,
        durationMs = durationMs,
        isPrivateSession = privateSession,
    )

    private fun skipSignal(id: String, at: Long): Signal.Skipped = Signal.Skipped(
        id = id,
        atEpochMs = at,
        localHourOfDay = 12,
        trackKey = TrackKey(id),
        playedMs = 1_000,
        durationMs = 200_000,
    )

    private fun ranked(id: String, valence: Float?): RankedTrackItem {
        val key = TrackKey(id)
        val candidate = CandidateItem(
            trackKey = key,
            videoId = id,
            title = id,
            sourcePool = SlotPool.DISCOVERY,
            originTag = OriginTag.GENRE_MIX,
            audioFeatures = AudioFeatures(
                trackKey = key,
                energy = 0.5f,
                valence = valence,
                affectiveConfidence = if (valence != null) 0.9f else 0f,
            ),
        )
        return RankedTrackItem(
            candidate = candidate,
            score = 0.0,
            breakdown = ScoreBreakdown(
                total = 0.0,
                components = emptyMap(),
                fatigueMultiplier = 1.0,
                dominantReason = Reason.RecommendedForYou,
            ),
            reason = Reason.RecommendedForYou,
        )
    }

    private class FakeAffectStore : AffectStorePort {
        var state: PersistedAffectState? = null
        var writes: Int = 0

        override suspend fun read(): PersistedAffectState? = state

        override suspend fun write(state: PersistedAffectState) {
            this.state = state
            writes++
        }

        override suspend fun clear() {
            state = null
        }
    }
}
