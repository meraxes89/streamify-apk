package com.streamify.playback.core

import com.streamify.playback.contract.AudioOutputLease
import com.streamify.playback.contract.AudioFormatDescriptor
import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.ResolutionOrigin
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.SlotTargetSpec
import com.streamify.playback.contract.StreamLease
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.contract.StreamResolutionBroker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Deterministic single-actor runtime for [PlaybackEngine], driving the FSM on
 * a [TestCoroutineScheduler]'s virtual clock (issue #649: the whole harness
 * runs in milliseconds of wall time with zero Android/ExoPlayer dependencies).
 *
 * All engine work happens through the inbox: intents are dispatched (possibly
 * in bursts at the same virtual millisecond), reduced one at a time, and every
 * resulting effect is interpreted by the fakes below. After **every** step
 * [assertEngineInvariants] verifies the construction invariants of the new
 * state — the "invariants by construction" property of the FSM is thus
 * continuously asserted, not just at the end of a scenario.
 */
class EngineHarness(
    val config: PlaybackEngineConfig = PlaybackEngineConfig(),
    internal val scope: TestScope,
) {
    var state: PlaybackEngineState = PlaybackEngine.initial(config)
        private set

    val scheduler get() = scope.testScheduler
    val nowMs: Long get() = scheduler.currentTime

    /** Full effect history, in reduction order. */
    val allEffects = mutableListOf<DriverEffect>()
    val domainEvents = mutableListOf<PlaybackDomainEvent>()
    val configureEffects = mutableListOf<SlotTargetSpec>()
    val leaseEffects = mutableListOf<AudioOutputLease?>()
    val staleDrops = mutableListOf<String>()

    val driver = FakePlayerSlotDriver(this)
    val broker = FakeStreamBroker()

    private val inbox = ArrayDeque<EngineIntent>()
    private val timerJobs = mutableMapOf<String, Job>()
    private val trackedJobs = mutableListOf<Job>()
    private var lastEpochValue = EpochId.INITIAL.value

    /**
     * Launch virtual-time work that [isIdle] must observe before settling.
     * The [CoroutineStart.UNDISPATCHED] start mirrors a real runtime: applying a
     * `ResolveStream`/`ArmTimer` effect initiates the work on the spot (the
     * broker collection records the call immediately) and only the wait itself
     * is deferred to the virtual clock.
     */
    internal fun launchTracked(block: suspend () -> Unit): Job {
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
        trackedJobs += job
        return job
    }

    /** Enqueue an intent (sequential inbox — nothing is reduced until [flush]). */
    fun dispatch(intent: EngineIntent) {
        inbox.addLast(intent)
    }

    /** Reduce every queued intent, one at a time, in arrival order. */
    fun flush() {
        while (inbox.isNotEmpty()) {
            step(inbox.removeFirst())
        }
    }

    /**
     * Advance virtual time by [ms] milliseconds: due driver callbacks and
     * timers fire as intents (deterministically, in arrival order), each
     * reduced before the next.
     */
    fun advanceTimeBy(ms: Long) {
        flush()
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
        flush()
    }

    /** Everything settled: no queued intents and no pending virtual-time work. */
    fun isIdle(): Boolean =
        inbox.isEmpty() && timerJobs.values.none { it.isActive } && trackedJobs.none { it.isActive }

    /**
     * Run the clock until nothing is scheduled anymore (bounded by [budgetMs] to
     * keep a runaway test observable).
     */
    fun settle(budgetMs: Long = 60_000L) {
        var spent = 0L
        while (!isIdle() && spent < budgetMs) {
            val step = 500L
            advanceTimeBy(step)
            spent += step
        }
        flush()
    }

    val primarySlot: SlotRuntimeState? get() = state.primarySlot

    private fun step(intent: EngineIntent) {
        val transition = PlaybackEngine.reduce(state, intent)
        state = transition.state
        assertEngineInvariants(state, transition.effects, "after $intent")
        transition.effects.forEach { applyEffect(it) }
        assertTrue(state.epoch.value >= lastEpochValue, "epoch must be monotonic after $intent")
        lastEpochValue = state.epoch.value
    }

    private fun applyEffect(effect: DriverEffect) {
        allEffects += effect
        when (effect) {
            is DriverEffect.ConfigureSlot -> {
                configureEffects += effect.spec
                driver.configure(effect.spec, state)
            }

            is DriverEffect.SeekSlot -> driver.seek(effect.slotId, effect.positionMs)
            is DriverEffect.RampGain -> driver.rampGain(effect)
            is DriverEffect.ApplyAudioLease -> leaseEffects += effect.lease
            is DriverEffect.ResolveStream -> launchResolve(effect)
            is DriverEffect.ArmTimer -> armTimer(effect)
            is DriverEffect.CancelTimer -> cancelTimer(effect.timer)
            is DriverEffect.EmitDomainEvent -> domainEvents += effect.event
            is DriverEffect.DroppedStaleEvent -> staleDrops += effect.description
        }
    }

    private fun launchResolve(effect: DriverEffect.ResolveStream) {
        launchTracked {
            broker.resolve(effect.mediaId, effect.epoch, effect.origin).collect { event ->
                dispatch(EngineIntent.StreamPlanArrived(event, nowMs))
                flush()
            }
        }
    }

    private fun armTimer(effect: DriverEffect.ArmTimer) {
        val key = effect.timer.key
        timerJobs.remove(key)?.cancel()
        timerJobs[key] = launchTracked {
            delay(maxOf(0L, effect.atMs - nowMs))
            dispatch(
                when (val timer = effect.timer) {
                    EngineTimer.OutgoingWatchTimer -> EngineIntent.WatchElapsed(effect.atMs)
                    EngineTimer.CrossfadeFadeTimer -> EngineIntent.FadeTick(effect.atMs)
                    EngineTimer.HotSwapRampTimer -> EngineIntent.HotSwapCommit(effect.atMs)
                    is EngineTimer.HotSwapPrepareTimer ->
                        EngineIntent.HotSwapPrepareTimeout(timer.slotId, effect.generation, effect.atMs)
                    is EngineTimer.PrecachePrepareTimer ->
                        EngineIntent.PrecachePrepareTimeout(timer.slotId, effect.generation, effect.atMs)
                },
            )
            flush()
        }
    }

    private fun cancelTimer(timer: EngineTimer) {
        timerJobs.remove(timer.key)?.cancel()
    }

    /** Deterministic fingerprint of the whole run — equal seeds must produce equal digests. */
    fun digest(): String = buildString {
        append("epoch=").append(state.epoch.value)
        append(",roles=").append(state.slots.joinToString(",") { it.role.name })
        append(",lease=").append(state.audioLease?.ownerSlot?.index)
        append(",dropped=").append(state.droppedStaleEvents)
        append(",events=").append(domainEvents.joinToString("|") { it.toString() })
    }
}

/**
 * Pure-mirror player driver: applies `SlotTargetSpec` reconciliation on an
 * in-memory slot pool, schedules deterministic `SlotReady`/`SlotError`
 * callbacks on the harness' virtual clock, and echoes the engine's slot
 * generations so stale-callback fencing is exercised end to end.
 */
class FakePlayerSlotDriver(private val harness: EngineHarness) {

    inner class FakeSlot(val index: Int) {
        var generation = 0L
        var role: SlotRole = SlotRole.IDLE
        var lease: StreamLease? = null
        var playWhenReady = false
        var volume = 0f
        var positionMs = 0L
        var playerState = SlotPlayerState.IDLE
    }

    val slots = List(harness.config.slotCount) { FakeSlot(it) }

    /** Deterministic per-lease prepare latency (override per test; default is content-stable). */
    var prepareDelayMs: (StreamLease) -> Long = { lease ->
        40L + (abs(lease.contentKey.cacheKey.hashCode()) % 160L)
    }

    /** Optional deterministic failure injection consulted at prepare completion. */
    var failureInjection: ((SlotId, StreamLease) -> Boolean)? = null

    fun configure(spec: SlotTargetSpec, engineState: PlaybackEngineState) {
        val mirror = slots[spec.slotId.index]
        // A slot is re-tasked when it is handed new content: the engine always
        // releases to IDLE (null lease) before staging new work, so a lease
        // change is the reliable prepare trigger — a role-only change (promotion,
        // watch demotion, revert) never re-prepares an already READY player.
        val freshContent = mirror.lease != spec.lease && spec.lease != null && spec.role != SlotRole.IDLE
        // T1 protocol (#663): drivers adopt the SPEC's generation verbatim —
        // the engine is the only counter. (Previously the fake copied engine
        // state directly, masking the Media3 driver's +2 desync.)
        mirror.generation = spec.generation
        mirror.role = spec.role
        mirror.lease = spec.lease
        mirror.playWhenReady = spec.playWhenReady
        mirror.volume = spec.volume

        if (spec.role == SlotRole.IDLE) {
            mirror.playerState = SlotPlayerState.IDLE
            mirror.positionMs = 0L
        } else if (freshContent) {
            mirror.playerState = SlotPlayerState.PREPARING
            schedulePrepare(spec.slotId, mirror.generation, spec.lease!!)
        }
    }

    fun seek(slotId: SlotId, positionMs: Long) {
        slots[slotId.index].positionMs = positionMs
    }

    /** The fake applies the ramp as an end-of-duration gain assignment (the FSM only arms the ramp timer). */
    fun rampGain(effect: DriverEffect.RampGain) {
        val mirror = slots[effect.slotId.index]
        mirror.volume = effect.toGain
        harness.launchTracked {
            delay(effect.durationMs)
            if (mirror.role != SlotRole.IDLE) {
                mirror.volume = effect.toGain
            }
        }
    }

    private fun schedulePrepare(slotId: SlotId, generation: Long, lease: StreamLease) {
        val delayMs = prepareDelayMs(lease)
        harness.launchTracked {
            delay(delayMs)
            val mirror = slots[slotId.index]
            if (mirror.generation == generation && mirror.role != SlotRole.IDLE) {
                if (failureInjection?.invoke(slotId, lease) == true) {
                    mirror.playerState = SlotPlayerState.FAILED
                    dispatch(
                        EngineIntent.SlotError(
                            slotId = slotId,
                            generation = generation,
                            error = "injected driver failure for ${lease.contentKey.cacheKey}",
                            positionMs = mirror.positionMs,
                            atMs = harness.nowMs,
                        ),
                    )
                } else {
                    mirror.playerState = SlotPlayerState.READY
                    dispatch(
                        EngineIntent.SlotReady(
                            slotId = slotId,
                            generation = generation,
                            positionMs = mirror.positionMs,
                            atMs = harness.nowMs,
                        ),
                    )
                }
                harness.flush()
            }
        }
    }

    private fun dispatch(intent: EngineIntent) = harness.dispatch(intent)
}

/**
 * Scripted S12 broker implementing the frozen [StreamResolutionBroker]
 * contract: resolves on the harness' virtual clock and tags events with the
 * epoch the engine asked for, so epoch fencing is exercised for real.
 */
class FakeStreamBroker : StreamResolutionBroker {

    data class ScriptedEvent(
        val delayMs: Long,
        val make: (EpochId) -> StreamPlanEvent,
    )

    private val script = mutableMapOf<String, MutableList<ScriptedEvent>>()

    /** Per-media resolve counter so retry budgets can be exercised deterministically. */
    val resolveCount = mutableMapOf<String, Int>()

    /**
     * The first [n] resolves of [mediaId] fail transiently after [delayMs];
     * later resolves fall through to the scripted success events.
     */
    val transientFailuresBeforeSuccess = mutableMapOf<String, Int>()

    val resolveCalls = mutableListOf<Triple<String, EpochId, ResolutionOrigin>>()
    val refreshCalls = mutableListOf<Pair<ContentKey, String>>()

    fun scriptInitial(mediaId: String, lease: (EpochId) -> StreamLease, delayMs: Long = 50L) {
        script.getOrPut(mediaId) { mutableListOf() }.add(ScriptedEvent(delayMs) { epoch -> StreamPlanEvent.InitialLease(lease(epoch)) })
    }

    fun scriptUpgrade(mediaId: String, lease: (EpochId) -> StreamLease, delayMs: Long = 50L) {
        script.getOrPut(mediaId) { mutableListOf() }.add(ScriptedEvent(delayMs) { epoch -> StreamPlanEvent.UpgradeCandidateLease(lease(epoch)) })
    }

    fun scriptFailure(mediaId: String, reason: String, isTransient: Boolean, delayMs: Long = 50L) {
        script.getOrPut(mediaId) { mutableListOf() }.add(
            ScriptedEvent(delayMs) { epoch -> StreamPlanEvent.ResolutionFailed(epoch, mediaId, reason, isTransient) },
        )
    }

    override fun resolve(mediaId: String, epoch: EpochId, origin: ResolutionOrigin): Flow<StreamPlanEvent> = flow {
        resolveCalls.add(Triple(mediaId, epoch, origin))
        val callIndex = resolveCount[mediaId] ?: 0
        resolveCount[mediaId] = callIndex + 1
        val transientFailures = transientFailuresBeforeSuccess[mediaId] ?: 0
        if (callIndex < transientFailures) {
            delay(30L)
            emit(StreamPlanEvent.ResolutionFailed(epoch, mediaId, "transient upstream failure", isTransient = true))
            return@flow
        }
        script[mediaId].orEmpty().forEach { scripted ->
            delay(scripted.delayMs)
            emit(scripted.make(epoch))
        }
    }

    override suspend fun refreshExpiredUrl(contentKey: ContentKey, failedUri: String): Result<String> {
        refreshCalls.add(contentKey to failedUri)
        return Result.success("$failedUri#refreshed")
    }
}

/** Lease factory for tests: provider-scoped key, deterministic uri and format. */
internal fun testLease(
    epoch: EpochId,
    mediaId: String,
    provider: StreamProvider = StreamProvider.YOUTUBE,
    variant: String = "251",
    bitrateBps: Int = 160_000,
): StreamLease = StreamLease(
    epoch = epoch,
    mediaId = mediaId,
    contentKey = ContentKey(provider, mediaId, variant),
    uri = "https://example.test/${provider.prefix}/$mediaId/$variant",
    format = AudioFormatDescriptor(
        mimeType = if (provider == StreamProvider.YOUTUBE) "audio/webm" else "audio/mp4",
        bitrateBps = bitrateBps,
        codec = if (provider == StreamProvider.YOUTUBE) "opus" else "aac",
    ),
)

/**
 * Structural invariants of every [Transition] — the by-construction guarantees
 * the chaos matrix asserts continuously:
 *  - at most one `PRIMARY`;
 *  - a `READY`+playing primary holds the single `AudioOutputLease` with
 *    non-zero gain (#606);
 *  - the lease owner is never `IDLE` and the audio session id never changes;
 *  - at most one `ownsDspSink` slot per effect batch, and a lease effect
 *    matches the resulting state exactly.
 */
internal fun assertEngineInvariants(state: PlaybackEngineState, effects: List<DriverEffect>, label: String) {
    val primaryCount = state.slots.count { it.role == SlotRole.PRIMARY }
    assertTrue(primaryCount <= 1, "$label: at most one PRIMARY expected, found $primaryCount")

    state.audioLease?.let { lease ->
        val owner = state.slots[lease.ownerSlot.index]
        assertTrue(owner.role != SlotRole.IDLE, "$label: audio lease owned by IDLE slot ${lease.ownerSlot.index}")
        assertEquals(
            state.config.audioSessionId,
            lease.audioSessionId,
            "$label: audio session id must stay pinned (#606)",
        )
    }

    val primary = state.slots.firstOrNull { it.role == SlotRole.PRIMARY }
    if (primary != null && primary.playerState == SlotPlayerState.READY && state.attention.playWhenReady) {
        val lease = state.audioLease
        assertNotNull(lease, "$label: READY+playing primary must hold the audio lease (#606)")
        assertEquals(primary.slotId, lease.ownerSlot, "$label: audio lease owner must be the READY primary (#606)")
        assertTrue(primary.gain > 0f, "$label: READY+playing primary must have non-zero gain (#606), got ${primary.gain}")
    }

    val dspOwners = effects.filterIsInstance<DriverEffect.ConfigureSlot>()
        .map { it.spec }
        .filter { it.ownsDspSink }
        .map { it.slotId }
        .distinct()
    assertTrue(dspOwners.size <= 1, "$label: at most one DSP-sink owner per transition, found $dspOwners")

    val leaseEffect = effects.filterIsInstance<DriverEffect.ApplyAudioLease>().singleOrNull()
    if (leaseEffect != null) {
        assertEquals(
            state.audioLease,
            leaseEffect.lease,
            "$label: ApplyAudioLease must match the new state's lease",
        )
    }
}
