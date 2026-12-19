package com.streamify.continuity

import com.streamify.continuity.arbiter.PlaybackCommandArbitrator
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Seeded model-based stress for [PlaybackCommandArbitrator] (Trap 7 —
 * S29 handoff-race class). ~130 of the last 300 commits fixed S29/S06
 * concurrency bugs that deterministic scenario tests kept missing; this
 * drives 3 fixed seeds × 5,000 randomized actions through the arbitrator
 * and compares every accept/reject decision against an independent mirror
 * model of the contract (128-slot discrete dedup ring per controller,
 * strictly-increasing scrub seq per controller, epoch fencing).
 *
 * Production calls the arbitrator only under `CoordinatorLock`
 * (`ConnectSessionCoordinator.onBroadcastReceived`), so the apply loop is
 * serialized exactly like prod; the counter phase separately hammers the
 * atomic seq/token counters from real concurrent dispatchers.
 * Deadlock/explosion is bounded by runTest's default timeout.
 */
class PlaybackCommandArbitratorStressTest {
    /** Independent mirror of the arbitrator contract. */
    private class Mirror(
        private val ringCapacity: Int = 128,
    ) {
        private val seen = HashMap<String, ArrayDeque<String>>()
        private val highestVolume = HashMap<String, Long>()
        private val highestSeek = HashMap<String, Long>()

        fun reset() {
            seen.clear()
            highestVolume.clear()
            highestSeek.clear()
        }

        fun expect(
            cmd: ConnectCommand,
            currentEpoch: Long,
        ): Boolean {
            if (cmd.expectedEpoch != currentEpoch) return false
            return when (cmd.type) {
                ConnectCommandType.SET_VOLUME -> {
                    val prev = highestVolume[cmd.controllerDeviceId] ?: -1L
                    if (cmd.cmdSeq <= prev) {
                        false
                    } else {
                        highestVolume[cmd.controllerDeviceId] = cmd.cmdSeq
                        true
                    }
                }
                ConnectCommandType.SEEK -> {
                    val prev = highestSeek[cmd.controllerDeviceId] ?: -1L
                    if (cmd.cmdSeq <= prev) {
                        false
                    } else {
                        highestSeek[cmd.controllerDeviceId] = cmd.cmdSeq
                        true
                    }
                }
                else -> {
                    val ring = seen.getOrPut(cmd.controllerDeviceId) { ArrayDeque() }
                    if (ring.contains(cmd.cmdId)) {
                        false
                    } else {
                        if (ring.size >= ringCapacity) ring.removeFirst()
                        ring.addLast(cmd.cmdId)
                        true
                    }
                }
            }
        }
    }

    @Test
    fun seededInterleavingsMatchMirrorModel() {
        for (seed in listOf(1L, 42L, 20261219L)) {
            runSeed(seed, steps = 5_000)
        }
    }

    private fun runSeed(
        seed: Long,
        steps: Int,
    ) {
        val rng = Random(seed)
        val arbitrator = PlaybackCommandArbitrator(ringCapacity = 128, scrubThrottleMs = 40L)
        val mirror = Mirror(ringCapacity = 128)
        val controllers = listOf("ctrl-a", "ctrl-b", "ctrl-c")
        var epoch = 1L

        repeat(steps) { step ->
            // ~1% of steps: handoff epoch bump — prod fences by bumping the
            // epoch and resetting the arbitrator (ConnectSessionCoordinator).
            if (rng.nextInt(100) == 0) {
                epoch++
                arbitrator.reset()
                mirror.reset()
            }
            val controller = controllers[rng.nextInt(controllers.size)]
            val type =
                when (rng.nextInt(10)) {
                    0, 1, 2 -> ConnectCommandType.PLAY
                    3 -> ConnectCommandType.PAUSE
                    4 -> ConnectCommandType.SKIP_NEXT
                    5, 6, 7 -> ConnectCommandType.SEEK
                    else -> ConnectCommandType.SET_VOLUME
                }
            val cmd =
                ConnectCommand(
                    cmdId = "d-${rng.nextInt(200)}",
                    controllerDeviceId = controller,
                    targetDeviceId = "spk",
                    expectedEpoch =
                        when (rng.nextInt(10)) {
                            0 -> epoch - 1
                            1 -> epoch + 1
                            else -> epoch
                        },
                    cmdSeq = rng.nextLong(0L, 400L),
                    type = type,
                    positionMs = 1_000L,
                    volumePct = 50,
                )
            val expected = mirror.expect(cmd, epoch)
            val actual = arbitrator.shouldAcceptInbound(cmd, epoch)
            assertEquals(
                expected,
                actual,
                "seed=$seed step=$step epoch=$epoch cmd=$cmd",
            )
        }
    }

    @Test
    fun seqAndMutationTokenCountersAreUniqueUnderConcurrency() =
        runTest {
            val arbitrator = PlaybackCommandArbitrator()
            val workers = 4
            val perWorker = 1_250

            val seqs =
                (1..workers)
                    .map {
                        async(Dispatchers.Default) { List(perWorker) { arbitrator.nextCmdSeq() } }
                    }.awaitAll()
                    .flatten()
            assertEquals(workers * perWorker, seqs.size)
            assertEquals(workers * perWorker, seqs.toSet().size, "cmdSeq values must be unique across threads")
            assertEquals((workers * perWorker).toLong(), seqs.max())

            val tokens =
                (1..workers)
                    .map {
                        async(Dispatchers.Default) { List(perWorker) { arbitrator.nextCausalMutationToken() } }
                    }.awaitAll()
                    .flatten()
            assertEquals(workers * perWorker, tokens.toSet().size, "causal tokens must be unique across threads")
            assertEquals((workers * perWorker).toLong(), tokens.max())
            assertTrue(tokens.all { it > 0L })
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dispatchOutboundConflatesScrubsAndResetCancelsPendingJobs() =
        runTest {
            val arbitrator = PlaybackCommandArbitrator(ringCapacity = 128, scrubThrottleMs = 40L)
            val emitted = mutableListOf<ConnectCommand>()

            fun cmd(
                id: String,
                type: ConnectCommandType,
                seq: Long,
            ) = ConnectCommand(
                cmdId = id,
                controllerDeviceId = "ctrl-a",
                targetDeviceId = "spk",
                expectedEpoch = 1L,
                cmdSeq = seq,
                type = type,
                positionMs = seq * 1_000L,
                volumePct = seq.toInt().coerceIn(0, 100),
            )

            // Discrete commands emit immediately without waiting for the throttle window.
            arbitrator.dispatchOutbound(this, cmd("play-1", ConnectCommandType.PLAY, 1L)) { emitted += it }
            assertEquals(listOf("play-1"), emitted.map { it.cmdId })

            // Rapid SEEK scrubs conflate to the latest frame on the trailing edge.
            arbitrator.dispatchOutbound(this, cmd("seek-1", ConnectCommandType.SEEK, 1L)) { emitted += it }
            arbitrator.dispatchOutbound(this, cmd("seek-2", ConnectCommandType.SEEK, 2L)) { emitted += it }
            arbitrator.dispatchOutbound(this, cmd("seek-3", ConnectCommandType.SEEK, 3L)) { emitted += it }
            runCurrent()
            assertEquals(listOf("play-1"), emitted.map { it.cmdId })

            advanceTimeBy(40L)
            runCurrent()
            assertEquals(listOf("play-1", "seek-3"), emitted.map { it.cmdId })

            // reset() cancels in-flight throttle jobs and drains buffered scrubs.
            arbitrator.dispatchOutbound(this, cmd("vol-1", ConnectCommandType.SET_VOLUME, 10L)) { emitted += it }
            advanceTimeBy(10L)
            runCurrent()
            arbitrator.reset()
            advanceTimeBy(100L)
            runCurrent()
            assertEquals(listOf("play-1", "seek-3"), emitted.map { it.cmdId })
        }
}