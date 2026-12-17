package com.streamify.continuity.arbiter

import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * Arbitrates inbound and outbound Connect commands:
 * - **Discrete Ring:** 128-slot `cmd_id` deduplication ring per controller device.
 * - **Conflated Scrub Channels:** 40 ms trailing-edge throttle on `SET_VOLUME` & `SEEK`,
 *   rejecting stale out-of-order `cmdSeq` values on the active speaker.
 * - **Causal Mutation Token:** Generates monotonic tokens so `ConnectPlaybackBridge` can
 *   distinguish remote-applied player callbacks from local hardware interruptions.
 */
@OptIn(ExperimentalAtomicApi::class)
class PlaybackCommandArbitrator(
    private val ringCapacity: Int = DISCRETE_DEDUP_CAPACITY,
    private val scrubThrottleMs: Long = SCRUB_THROTTLE_MS,
) {
    private val seenByController = HashMap<String, ArrayDeque<String>>()
    private val highestVolumeSeqByController = HashMap<String, Long>()
    private val highestSeekSeqByController = HashMap<String, Long>()

    private val outboundSeq = AtomicLong(0L)
    private val mutationTokenCounter = AtomicLong(0L)

    private val volumeChannel = Channel<ConnectCommand>(Channel.CONFLATED)
    private var volumeThrottleJob: Job? = null

    private val seekChannel = Channel<ConnectCommand>(Channel.CONFLATED)
    private var seekThrottleJob: Job? = null

    fun nextCmdSeq(): Long = outboundSeq.incrementAndFetch()

    fun nextCausalMutationToken(): Long = mutationTokenCounter.incrementAndFetch()

    /**
     * Returns `true` if the inbound [cmd] should be executed by the active speaker,
     * or `false` if it is a duplicate discrete command or stale scrub frame.
     */
    fun shouldAcceptInbound(cmd: ConnectCommand, currentEpoch: Long): Boolean {
        if (cmd.expectedEpoch != currentEpoch) return false

        return when (cmd.type) {
            ConnectCommandType.SET_VOLUME -> {
                val prev = highestVolumeSeqByController[cmd.controllerDeviceId] ?: -1L
                if (cmd.cmdSeq <= prev) {
                    false
                } else {
                    highestVolumeSeqByController[cmd.controllerDeviceId] = cmd.cmdSeq
                    true
                }
            }
            ConnectCommandType.SEEK -> {
                val prev = highestSeekSeqByController[cmd.controllerDeviceId] ?: -1L
                if (cmd.cmdSeq <= prev) {
                    false
                } else {
                    highestSeekSeqByController[cmd.controllerDeviceId] = cmd.cmdSeq
                    true
                }
            }
            else -> recordDiscreteIfNew(cmd.controllerDeviceId, cmd.cmdId)
        }
    }

    private fun recordDiscreteIfNew(controllerId: String, cmdId: String): Boolean {
        val ring = seenByController.getOrPut(controllerId) { ArrayDeque() }
        if (ring.contains(cmdId)) return false
        if (ring.size >= ringCapacity) {
            ring.removeFirst()
        }
        ring.addLast(cmdId)
        return true
    }

    /**
     * Conflates rapid 60/120 Hz `SEEK` or `SET_VOLUME` scrubs on the controller into a
     * 40 ms trailing-edge emission, while dispatching discrete commands immediately.
     */
    fun dispatchOutbound(
        scope: CoroutineScope,
        cmd: ConnectCommand,
        emit: (ConnectCommand) -> Unit,
    ) {
        when (cmd.type) {
            ConnectCommandType.SET_VOLUME -> {
                volumeChannel.trySend(cmd)
                if (volumeThrottleJob?.isActive != true) {
                    volumeThrottleJob = scope.launch {
                        delay(scrubThrottleMs)
                        while (true) {
                            val next = volumeChannel.tryReceive().getOrNull() ?: break
                            emit(next)
                            delay(scrubThrottleMs)
                        }
                    }
                }
            }
            ConnectCommandType.SEEK -> {
                seekChannel.trySend(cmd)
                if (seekThrottleJob?.isActive != true) {
                    seekThrottleJob = scope.launch {
                        delay(scrubThrottleMs)
                        while (true) {
                            val next = seekChannel.tryReceive().getOrNull() ?: break
                            emit(next)
                            delay(scrubThrottleMs)
                        }
                    }
                }
            }
            else -> emit(cmd)
        }
    }

    fun reset() {
        seenByController.clear()
        highestVolumeSeqByController.clear()
        highestSeekSeqByController.clear()
        volumeThrottleJob?.cancel()
        volumeThrottleJob = null
        seekThrottleJob?.cancel()
        seekThrottleJob = null
        while (volumeChannel.tryReceive().isSuccess) Unit
        while (seekChannel.tryReceive().isSuccess) Unit
    }

    companion object {
        const val DISCRETE_DEDUP_CAPACITY = 128
        const val SCRUB_THROTTLE_MS = 40L
    }
}
