package com.streamify.playback.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The shipped single-actor runtime for [PlaybackEngine] (issue #663 T3).
 *
 * The reducer is a pure function; this actor is what makes its "one intent
 * at a time" contract real under concurrent callers (transport threads,
 * driver callbacks, timers, MediaSession commands):
 *
 *  - **Serialization** — exactly one consumer loop reduces intents in inbox
 *    order and publishes each resulting state frame atomically. Callers may
 *    `dispatch` from any thread; there is no read-modify-write anywhere
 *    outside the loop (the shadow comparator's unsynchronized multi-step
 *    mirroring is the cautionary tale this replaces).
 *  - **Backpressure** — the inbox is bounded ([Channel.BUFFERED]): [dispatch]
 *    suspends when full instead of growing memory, [offer] reports refusal
 *    for callers that must not suspend. Callers choose their drop policy;
 *    the actor never drops silently — refused offers are the caller's signal.
 *  - **Failure isolation** — a throwing reducer step or effect sink is
 *    counted ([failedSteps]/[failedEffectBatches]) and reported, never fatal
 *    to the loop: one bad intent or driver batch cannot permanently end
 *    playback. State advances before effects are sunk (the reducer's frame
 *    is the truth), so [onEffectFailure] is the host's resync trigger.
 *
 * Lifecycle belongs to the caller: pass a [scope] that outlives playback
 * (a SupervisorJob scope — one failing child must not cancel siblings) and
 * call [close] at teardown. Effects are delivered synchronously on the
 * actor loop; sinks must be fast and non-suspending (post to the driver's
 * own thread — `Media3SlotDriver`/`LibMpvSlotDriver` own that hop).
 */
class PlaybackEngineActor(
    config: PlaybackEngineConfig = PlaybackEngineConfig(),
    scope: CoroutineScope,
    private val effectSink: (List<DriverEffect>) -> Unit,
    private val onEffectFailure: (Throwable, List<DriverEffect>) -> Unit = { _, _ -> },
) {
    /** The pool configuration this actor's engine was initialized with. */
    val config: PlaybackEngineConfig = config

    private val inbox = Channel<EngineIntent>(Channel.BUFFERED)

    private val _state = MutableStateFlow(PlaybackEngine.initial(config))

    /** Latest committed state frame; updates atomically per reduced intent. */
    val state: StateFlow<PlaybackEngineState> = _state.asStateFlow()

    private val _failedSteps = MutableStateFlow(0L)

    /** Reducer steps that threw (counted; the loop continues with the prior frame). */
    val failedSteps: StateFlow<Long> = _failedSteps.asStateFlow()

    private val _failedEffectBatches = MutableStateFlow(0L)

    /** Effect batches whose sink threw; [onEffectFailure] fired for each. */
    val failedEffectBatches: StateFlow<Long> = _failedEffectBatches.asStateFlow()

    init {
        scope.launch {
            for (intent in inbox) {
                val transition =
                    try {
                        PlaybackEngine.reduce(_state.value, intent)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _failedSteps.update { it + 1L }
                        null
                    }
                if (transition == null) continue
                _state.value = transition.state
                try {
                    effectSink(transition.effects)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _failedEffectBatches.update { it + 1L }
                    onEffectFailure(e, transition.effects)
                }
            }
        }
    }

    /** Queues [intent], suspending while the inbox is full (backpressure). */
    suspend fun dispatch(intent: EngineIntent) {
        inbox.send(intent)
    }

    /**
     * Non-suspending enqueue: `true` when accepted, `false` when the inbox is
     * full or the actor is closed. The caller owns the refusal policy
     * (retry, drop-with-log, shed stale telemetry first).
     */
    fun offer(intent: EngineIntent): Boolean = inbox.trySend(intent).isSuccess

    /** Stops accepting intents; the consumer drains what is queued, then ends. */
    fun close() {
        inbox.close()
    }
}
