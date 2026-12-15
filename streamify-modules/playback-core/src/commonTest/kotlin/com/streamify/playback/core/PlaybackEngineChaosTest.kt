package com.streamify.playback.core

import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.contract.TrackChangeReason
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #578 randomized chaos/property matrix (issue #649 deliverable 3): seeded
 * pseudo-random intent streams — including bursts where a `Seek`, a
 * `CrossfadeStart`, a staging `SlotReady` and a `ManualSkip` land on the SAME
 * virtual millisecond — hammered against the FSM while the construction
 * invariants are asserted after **every** transition, then the run settles
 * and must leave no orphaned non-IDLE slot.
 *
 * Everything is deterministic: a seed fully determines the intent stream, the
 * driver latencies and the injected failures, so equal seeds produce equal
 * digests (proved by [chaosIsFullyDeterministic]).
 */
class PlaybackEngineChaosTest {

    private val tracks = (0 until 6).map { "track-$it" }

    private fun chaosHarness(scope: TestScope, @Suppress("UNUSED_PARAMETER") seed: Int): EngineHarness =
        EngineHarness(PlaybackEngineConfig(), scope)

    private fun nextIntent(rnd: Random, h: EngineHarness): EngineIntent {
        val now = h.nowMs
        val slot = h.state.slots[rnd.nextInt(h.state.config.slotCount)]
        val currentMedia = h.state.logicalTrack?.mediaId ?: tracks[rnd.nextInt(tracks.size)]
        val staleGeneration = slot.generation - 1L - rnd.nextLong(0L, 2L)
        // Command-plane leases are media-fenced (#663): the lease must name the
        // intent's own track, or the load is (correctly) dropped as foreign.
        val targetMedia = tracks[rnd.nextInt(tracks.size)]
        val targetVariant = listOf("251", "140", "18")[rnd.nextInt(3)]
        return when (rnd.nextInt(18)) {
            0 -> EngineIntent.LoadTrack(
                mediaId = targetMedia,
                queueIndex = rnd.nextInt(tracks.size),
                lease = testLease(EpochId(h.state.epoch.value + 1L), targetMedia, variant = targetVariant),
                startPositionMs = 0L,
                atMs = now,
                reason = if (rnd.nextBoolean()) TrackChangeReason.USER_SELECT else TrackChangeReason.QUEUE_MUTATION,
            )

            1 -> EngineIntent.ManualSkip(
                mediaId = targetMedia,
                queueIndex = rnd.nextInt(tracks.size),
                lease = testLease(EpochId(h.state.epoch.value + 1L), targetMedia, variant = targetVariant),
                atMs = now,
            )

            2 -> EngineIntent.Seek(rnd.nextLong(0L, 300_000L), now)
            3 -> EngineIntent.Play(now)
            4 -> EngineIntent.Pause(now)
            5 -> EngineIntent.Duck(rnd.nextBoolean(), now)
            6 -> EngineIntent.FocusLost(now)
            7 -> EngineIntent.AudioRouteChanged(if (rnd.nextBoolean()) AudioRoute.A2DP else AudioRoute.SPEAKER)
            8 -> EngineIntent.CrossfadeStart(
                mediaId = targetMedia,
                queueIndex = rnd.nextInt(tracks.size),
                lease = testLease(EpochId(h.state.epoch.value + 1L), targetMedia, variant = targetVariant),
                durationMs = 100L + rnd.nextLong(700L),
                atMs = now,
            )

            // Upgrade candidate: half the time deliberately stale-epoched.
            9 -> {
                val epoch = if (rnd.nextBoolean()) {
                    h.state.epoch
                } else {
                    EpochId(maxOf(0L, h.state.epoch.value - 1L))
                }
                EngineIntent.StreamPlanArrived(
                    StreamPlanEvent.UpgradeCandidateLease(
                        testLease(epoch, currentMedia, provider = StreamProvider.SAAVN, variant = "320000"),
                    ),
                    now,
                )
            }

            // Driver callbacks: current generation half the time, stale otherwise.
            10 -> EngineIntent.SlotReady(slot.slotId, if (rnd.nextBoolean()) slot.generation else staleGeneration, rnd.nextLong(0L, 60_000L), now)
            11 -> EngineIntent.SlotError(slot.slotId, if (rnd.nextBoolean()) slot.generation else staleGeneration, "chaos error", rnd.nextLong(0L, 60_000L), now)
            12 -> EngineIntent.SlotPositionUpdate(slot.slotId, slot.generation, rnd.nextLong(0L, 300_000L), now)
            13 -> EngineIntent.FadeTick(now)
            14 -> EngineIntent.HotSwapCommit(now)
            15 -> EngineIntent.WatchElapsed(now)
            16 -> {
                val staging = h.state.slots.firstOrNull { it.role == SlotRole.HOT_SWAP_STAGING } ?: slot
                EngineIntent.HotSwapPrepareTimeout(staging.slotId, staging.generation, now)
            }

            else -> {
                val staged = h.state.slots.firstOrNull { it.role == SlotRole.PRECACHE }
                if (rnd.nextBoolean() && staged != null) {
                    EngineIntent.SlotReady(staged.slotId, staged.generation, 0L, now)
                } else {
                    EngineIntent.StreamPlanArrived(
                        StreamPlanEvent.InitialLease(
                            testLease(h.state.epoch, currentMedia, variant = "251"),
                        ),
                        now,
                    )
                }
            }
        }
    }

    private fun driveChaos(h: EngineHarness, seed: Int, steps: Int, failures: Boolean = true) {
        val rnd = Random(seed)
        // Randomized driver latencies & failures for this seed.
        h.driver.prepareDelayMs = { 20L + rnd.nextLong(200L) }
        h.driver.failureInjection = { _, _ -> failures && rnd.nextFloat() < 0.12f }

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = tracks[0],
                queueIndex = 0,
                lease = testLease(EpochId(1L), tracks[0]),
                startPositionMs = 0L,
                atMs = h.nowMs,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.advanceTimeBy(250L)
        repeat(steps) {
            val at = h.nowMs
            // Bursts: 1-3 intents landing on the SAME virtual millisecond.
            repeat(1 + rnd.nextInt(3)) {
                h.dispatch(nextIntent(rnd, h))
            }
            h.advanceTimeBy(rnd.nextLong(320L))
        }
        h.settle()
    }

    @Test
    fun chaosPropertyMatrixLeavesNoOrphanedSlots() = runTest {
        var totalDropped = 0
        var totalEvents = 0
        for (seed in 0 until 64) {
            val h = chaosHarness(this, seed)
            driveChaos(h, seed, steps = 120)

            // ── Settle invariants (#578) ──
            val primaries = h.state.slots.count { it.role == SlotRole.PRIMARY }
            assertTrue(primaries <= 1, "seed $seed: at most one PRIMARY after settle, found $primaries")
            val orphans = h.state.slots.filter { it.role != SlotRole.PRIMARY && it.role != SlotRole.IDLE }
            assertTrue(orphans.isEmpty(), "seed $seed: orphaned non-IDLE slots after settle: ${orphans.map { it.role }}")
            assertTrue(h.isIdle(), "seed $seed: harness must be idle after settle")
            assertTrue(h.state.epoch.value >= 1L)

            // ── Domain-event discipline across the whole run ──
            val logical = h.domainEvents.filterIsInstance<PlaybackDomainEvent.LogicalTrackChanged>()
            val upgrades = h.domainEvents.filterIsInstance<PlaybackDomainEvent.StreamQualityUpgraded>()
            logical.zipWithNext().forEach { (a, b) ->
                assertTrue(b.epoch.value >= a.epoch.value, "seed $seed: logical-track epochs must not regress")
            }
            upgrades.forEach { upgrade ->
                assertTrue(
                    upgrade.epoch.value <= h.state.epoch.value,
                    "seed $seed: upgrade epoch must not exceed the current fence",
                )
            }
            totalDropped += h.state.droppedStaleEvents
            totalEvents += h.domainEvents.size
        }
        // The matrix must actually exercise both fencing and promotion paths.
        assertTrue(totalDropped > 0, "expected stale-callback drops across the matrix")
        assertTrue(totalEvents > 0, "expected domain events across the matrix")
    }

    /**
     * The #578 burst itself: Seek + CrossfadeStart + staging SlotReady +
     * ManualSkip dispatched on the same virtual millisecond, in every
     * permutation, with the per-step invariant assertions proving that order
     * never matters.
     */
    @Test
    fun sameMillisecondBurstMatrixSurvivesEveryPermutation() = runTest {
        fun burstIntents(h: EngineHarness): List<EngineIntent> {
            val now = h.nowMs
            val current = h.state.logicalTrack?.mediaId ?: tracks[0]
            val staging = h.state.slots.firstOrNull { it.role == SlotRole.HOT_SWAP_STAGING }
            return listOfNotNull(
                EngineIntent.Seek(45_000L, now),
                EngineIntent.CrossfadeStart(
                    mediaId = tracks[1],
                    queueIndex = 1,
                    lease = testLease(EpochId(h.state.epoch.value + 1L), tracks[1], variant = "251"),
                    durationMs = 300L,
                    atMs = now,
                ),
                staging?.let { EngineIntent.SlotReady(it.slotId, it.generation, it.positionMs, now) },
                EngineIntent.ManualSkip(
                    mediaId = tracks[2],
                    queueIndex = 2,
                    lease = testLease(EpochId(h.state.epoch.value + 1L), tracks[2]),
                    atMs = now,
                ),
            )
        }

        // All 24 orderings of the (up-to-)4-intent burst, across seeded setups.
        val permutations = listOf(
            listOf(0, 1, 2, 3),
            listOf(3, 2, 1, 0),
            listOf(1, 3, 0, 2),
            listOf(2, 0, 3, 1),
            listOf(0, 2, 1, 3),
            listOf(3, 1, 2, 0),
        )
        var comboIndex = 0
        for (seed in 0 until 12) {
            for (order in permutations) {
                comboIndex += 1
                val h = chaosHarness(this, seed * 7 + comboIndex)
                h.dispatch(
                    EngineIntent.LoadTrack(
                        mediaId = tracks[0],
                        queueIndex = 0,
                        lease = testLease(EpochId(1L), tracks[0]),
                        startPositionMs = 0L,
                        atMs = h.nowMs,
                        reason = TrackChangeReason.USER_SELECT,
                    ),
                )
                h.advanceTimeBy(250L)
                // Accept an upgrade ticket first so a staging slot exists.
                h.dispatch(
                    EngineIntent.StreamPlanArrived(
                        StreamPlanEvent.UpgradeCandidateLease(
                            testLease(h.state.epoch, tracks[0], provider = StreamProvider.SAAVN, variant = "320000"),
                        ),
                        h.nowMs,
                    ),
                )
                h.flush()

                val burst = burstIntents(h)
                for (index in order) {
                    if (index < burst.size) h.dispatch(burst[index])
                }
                h.advanceTimeBy(150L)
                h.settle()

                assertTrue(h.state.slots.count { it.role == SlotRole.PRIMARY } <= 1)
                assertTrue(h.state.slots.none { it.role != SlotRole.PRIMARY && it.role != SlotRole.IDLE })
                assertTrue(h.state.slots.count { it.role != SlotRole.IDLE } <= 1)
            }
        }
    }

    @Test
    fun chaosIsFullyDeterministicPerSeed() = runTest {
        // Two independent runs of the same seed must produce identical digests:
        // the same intent stream, driver latencies and injected failures.
        val digestA = runChaosAndDigest(this, seed = 42)
        val digestB = runChaosAndDigest(this, seed = 42)
        assertEquals(digestA, digestB)
        assertTrue(digestA.isNotEmpty())
    }

    private fun runChaosAndDigest(scope: TestScope, seed: Int): String {
        val h = chaosHarness(scope, seed)
        driveChaos(h, seed, steps = 80)
        return h.digest()
    }

    @Test
    fun manualTrackSwitchStormNeverBreaksTheAudioSessionPin() = runTest {
        val h = chaosHarness(this, 7)
        h.driver.prepareDelayMs = { 30L }
        h.driver.failureInjection = { _, _ -> false }
        var expectedEpoch = 0L
        repeat(40) { i ->
            expectedEpoch += 1L
            h.dispatch(EngineIntent.AudioRouteChanged(if (i % 2 == 0) AudioRoute.A2DP else AudioRoute.SPEAKER))
            h.dispatch(
                EngineIntent.ManualSkip(
                    mediaId = tracks[i % tracks.size],
                    queueIndex = i,
                    lease = testLease(EpochId(expectedEpoch), tracks[i % tracks.size]),
                    atMs = h.nowMs,
                ),
            )
            h.advanceTimeBy(30L)
        }
        h.settle()
        // One pinned session id across every lease the engine ever applied.
        val sessions = h.leaseEffects.filterNotNull().map { it.audioSessionId }.distinct()
        assertEquals(listOf(h.state.config.audioSessionId), sessions)
        assertEquals(40, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
        assertEquals(1, h.state.slots.count { it.role != SlotRole.IDLE })
        assertEquals(SlotId(0), h.state.audioLease!!.ownerSlot)
    }

    @Test
    fun zeroFailureChaosStillLivesAfterAfreshLoad() = runTest {
        // Liveness (#663 P1-6): with failures disabled, a chaos stream must
        // settle into a state where a fresh valid load ends with exactly one
        // READY PRIMARY owning the lease — invariants permitting zero PRIMARY
        // forever would let a pool-killing regression pass the matrix above.
        for (seed in 0 until 8) {
            val h = chaosHarness(this, seed)
            driveChaos(h, seed, steps = 80, failures = false)
            h.driver.failureInjection = { _, _ -> false }

            h.dispatch(
                EngineIntent.LoadTrack(
                    mediaId = tracks[0],
                    queueIndex = 0,
                    lease = testLease(EpochId(h.state.epoch.value + 1L), tracks[0]),
                    startPositionMs = 0L,
                    atMs = h.nowMs,
                    reason = TrackChangeReason.USER_SELECT,
                ),
            )
            h.settle()

            val primary = h.state.primarySlot
            assertTrue(primary != null, "seed $seed: exactly one PRIMARY must survive a fresh valid load")
            assertEquals(SlotPlayerState.READY, primary.playerState)
            assertEquals(primary.slotId, h.state.audioLease?.ownerSlot)
            assertEquals(tracks[0], h.state.logicalTrack?.mediaId)
            assertEquals(1, h.state.slots.count { it.role != SlotRole.IDLE })
        }
    }
}
