package com.streamify.brain.pillar4

import com.streamify.brain.affect.Pillar3AffectHooks
import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.FamiliarityNudge
import com.streamify.brain.api.FeedDensityTier
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.RefreshApplyPolicy
import com.streamify.brain.api.RepairTriggerKind
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.ShelfFramingKey
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.VocalNudge
import com.streamify.brain.composer.ViewportLockMerger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Pillar4CoreTest {
    private val baseEpochMs = 1_760_000_000_000L

    private fun ranked(id: String, score: Double = 2.0): RankedTrackItem = RankedTrackItem(
        candidate = CandidateItem(
            trackKey = TrackKey(id),
            videoId = id,
            title = "Track $id",
            artistIds = listOf(ArtistId("art_$id")),
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.FAVORITES,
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
    fun adaptiveChoiceBudgetTest() {
        val calmHooks = Pillar3AffectHooks()
        val privateContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE)

        // (a) Depleted bandwidth (0.18f) -> EXHALED
        val exhaled = FeedDensityPolicy.resolveBudget(
            cognitiveBandwidth = 0.18f,
            affectHooks = calmHooks,
            contextContract = privateContract,
            browsingStalled = false,
        )
        assertEquals(FeedDensityTier.EXHALED, exhaled.tier)
        assertEquals(2, exhaled.maxTotalShelves)
        assertEquals(8, exhaled.quickPicksVisibleBudget)
        assertEquals(6, exhaled.speedDialVisibleBudget)
        assertEquals(2, exhaled.sduiSpeedDialPayload.columnsHint)
        assertTrue(exhaled.showPrimaryZeroEffortPlay)

        // (b) Balanced (0.50f) -> BALANCED
        val balanced = FeedDensityPolicy.resolveBudget(
            cognitiveBandwidth = 0.50f,
            affectHooks = calmHooks,
            contextContract = privateContract,
            browsingStalled = false,
        )
        assertEquals(FeedDensityTier.BALANCED, balanced.tier)
        assertEquals(14, balanced.quickPicksVisibleBudget)
        assertEquals(12, balanced.speedDialVisibleBudget)

        // (c) Replenished (0.82f) -> EXPLORATORY
        val exploratory = FeedDensityPolicy.resolveBudget(
            cognitiveBandwidth = 0.82f,
            affectHooks = calmHooks,
            contextContract = privateContract,
            browsingStalled = false,
        )
        assertEquals(FeedDensityTier.EXPLORATORY, exploratory.tier)
        assertEquals(24, exploratory.quickPicksVisibleBudget)
        assertEquals(27, exploratory.speedDialVisibleBudget)
    }

    @Test
    fun choiceParalysisExhaleTest() {
        val budget = FeedDensityPolicy.resolveBudget(
            cognitiveBandwidth = 0.50f,
            affectHooks = Pillar3AffectHooks(),
            contextContract = ContextReadContract(activeSpace = AcousticSpace.PRIVATE_BUBBLE),
            browsingStalled = true,
        )
        assertEquals(FeedDensityTier.EXHALED, budget.tier)
        assertEquals(8, budget.quickPicksVisibleBudget)
        assertTrue(budget.showPrimaryZeroEffortPlay)
    }

    @Test
    fun viewportLockZeroJumpTest() {
        val merger = ViewportLockMerger()
        val currentItems = (0 until 24).map { ranked("old_$it", score = 10.0 - it * 0.1) }
        val current = HomeFeedSnapshot(
            sessionId = "s1",
            revision = 1L,
            phase = FeedPhase.LOCAL_READY,
            needsCalibration = false,
            shelves = listOf(
                HomeShelf.QuickPicksShelf("quick_picks", "Quick picks", currentItems),
            ),
        )
        val lockedPrefix = (0 until 6).map { TrackKey("old_$it") }
        merger.setLockedSlots("quick_picks", lockedPrefix)

        // Background contraction shifts incoming list -> staged cleanly, visible slots 0..5 frozen
        val contractedIncoming = HomeFeedSnapshot(
            sessionId = "s1",
            revision = 2L,
            phase = FeedPhase.HYDRATED,
            needsCalibration = false,
            shelves = listOf(
                HomeShelf.QuickPicksShelf("quick_picks", "Quick picks", (0 until 8).map { ranked("new_$it") }),
            ),
        )
        val mergedBg = merger.merge(current, contractedIncoming, "quick_picks")
        assertTrue(mergedBg.hasStagedRefresh)
        val mergedQuick = mergedBg.shelves.first() as HomeShelf.QuickPicksShelf
        assertEquals((0 until 6).map { "old_$it" }, mergedQuick.items.take(6).map { it.candidate.trackKey.value })

        // Surgical Trust Repair -> bypasses staging for tail 6..23 while keeping 0..5 byte-identical
        val repairedTail = (6 until 24).map { ranked("rep_$it") }
        val repairIncoming = current.copy(
            revision = 3L,
            shelves = listOf(
                HomeShelf.QuickPicksShelf(
                    "quick_picks",
                    "Quick picks",
                    currentItems.take(6) + repairedTail,
                ),
            ),
        )
        val mergedRepair = merger.merge(
            current = current,
            incoming = repairIncoming,
            quickPicksShelfId = "quick_picks",
            bypassLock = false,
        )
        val repQuick = mergedRepair.shelves.first() as HomeShelf.QuickPicksShelf
        assertEquals((0 until 6).map { "old_$it" }, repQuick.items.take(6).map { it.candidate.trackKey.value })
    }

    @Test
    fun sessionSteeringIsolationAndDecayTest() {
        val steering = SessionSteeringController()
        steering.updateSteering(
            familiarity = FamiliarityNudge.MORE_DISCOVERY,
            vocal = VocalNudge.LYRIC_FREE_ONLY,
            nowEpochMs = baseEpochMs,
        )

        val steeredPolicy = steering.applyToPolicy(SessionPolicyVector(), baseEpochMs + 60_000L)
        assertTrue(steeredPolicy.noveltyBudget >= 0.52f)
        val steeredContract = steering.applyToContextContract(ContextReadContract(), baseEpochMs + 60_000L)
        assertTrue(steeredContract.preferredVocalShield)

        // Advance clock by 90 min (2 half-lives) -> nudges decay back to NEUTRAL
        val decayed = steering.currentDecayedState(baseEpochMs + 90L * 60_000L)
        assertTrue(decayed.isDefault)
        assertFalse(steering.applyToContextContract(ContextReadContract(), baseEpochMs + 90L * 60_000L).preferredVocalShield)
    }

    @Test
    fun roomDjFlowTest() {
        val steering = SessionSteeringController()
        steering.setRoomDj(true, baseEpochMs)

        val baseContract = ContextReadContract(
            activeSpace = AcousticSpace.PRIVATE_BUBBLE,
            blockPrivateOnlyTracks = false,
            privateOnlyTrackIds = setOf("priv_1", "priv_2"),
        )
        val roomContract = steering.applyToContextContract(baseContract, baseEpochMs)
        assertEquals(AcousticSpace.SHARED_ROOM, roomContract.activeSpace)
        assertTrue(roomContract.blockPrivateOnlyTracks)

        val framing = steering.resolveFramingKey(
            tier = FeedDensityTier.EXHALED,
            contextContract = roomContract,
            pillar2Context = null,
            localHourOfDay = 20,
            trustRepairActive = false,
            nowEpochMs = baseEpochMs,
        )
        assertEquals(ShelfFramingKey.ROOM_DJ_READY, framing)
    }

    @Test
    fun fiveSecondTrustRepairTest() {
        val steering = SessionSteeringController()
        val repair = TrustRepairEngine(steering)
        val candidates = (1..5).map { ranked("fam_$it", score = 5.0 - it * 0.2) } +
            listOf(ranked("A", score = 4.8), ranked("B", score = 4.7))
        val familiarIds = (1..5).mapTo(HashSet()) { "fam_$it" }
        val contract = ContextReadContract()

        // Skip A at 3s, then skip B at 4s (within 45s) -> RAPID_SKIP_CLUSTER triggers repair
        assertNull(
            repair.evaluateSkipOrDefer(
                "A", SkipSemanticClass.GENUINE_AVERSION, 3_000L, null,
                candidates, familiarIds, contract, isOffline = false, nowEpochMs = baseEpochMs,
            ),
        )
        val directive = repair.evaluateSkipOrDefer(
            "B", SkipSemanticClass.GENUINE_AVERSION, 4_000L, null,
            candidates, familiarIds, contract, isOffline = false, nowEpochMs = baseEpochMs + 8_000L,
        )
        assertNotNull(directive)
        assertEquals(RepairTriggerKind.RAPID_SKIP_CLUSTER, directive.triggerKind)
        assertTrue(repair.currentLock(baseEpochMs + 8_000L).active)
        assertEquals(2, repair.currentLock(baseEpochMs + 8_000L).remainingAnchorTracks)
        assertTrue(steering.sessionMutes.isDeferred("A", baseEpochMs + 10_000L))
        assertTrue(steering.sessionMutes.isDeferred("B", baseEpochMs + 10_000L))
        assertTrue(directive.reAnchorTracks.all { it.candidate.trackKey.value in familiarIds })

        // Undo restores A & B and releases lock
        repair.undoLastRepair()
        assertFalse(repair.currentLock(baseEpochMs + 12_000L).active)
        assertFalse(steering.sessionMutes.isDeferred("A", baseEpochMs + 12_000L))
    }

    @Test
    fun reAnchorReleaseOnFamiliarSurfingTest() {
        val steering = SessionSteeringController()
        val repair = TrustRepairEngine(steering)
        val candidates = (1..4).map { ranked("fam_$it", score = 4.0) }
        val familiarIds = (1..4).mapTo(HashSet()) { "fam_$it" }
        val contract = ContextReadContract()

        // Activate FamiliarReAnchorLock via SOCIAL_MISMATCH
        val d = repair.evaluateSkipOrDefer(
            "social_bad", SkipSemanticClass.SOCIAL_MISMATCH, 1_500L, null,
            candidates, familiarIds, contract, isOffline = false, nowEpochMs = baseEpochMs,
        )
        assertNotNull(d)
        assertTrue(repair.currentLock(baseEpochMs).active)

        // User skips both familiar anchor tracks within 15s -> release lock & nudge MORE_DISCOVERY
        repair.evaluateSkipOrDefer(
            "fam_1", SkipSemanticClass.GENUINE_AVERSION, 3_000L, null,
            candidates, familiarIds, contract, isOffline = false, nowEpochMs = baseEpochMs + 5_000L,
        )
        repair.evaluateSkipOrDefer(
            "fam_2", SkipSemanticClass.GENUINE_AVERSION, 3_000L, null,
            candidates, familiarIds, contract, isOffline = false, nowEpochMs = baseEpochMs + 15_000L,
        )
        assertFalse(repair.currentLock(baseEpochMs + 15_000L).active)
        assertEquals(FamiliarityNudge.MORE_DISCOVERY, steering.state.familiarity)
    }
}
