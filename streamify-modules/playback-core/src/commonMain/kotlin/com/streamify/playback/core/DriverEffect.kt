package com.streamify.playback.core

import com.streamify.playback.contract.AudioOutputLease
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.ResolutionOrigin
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotTargetSpec

/**
 * Timers the engine arms through [DriverEffect.ArmTimer]. The runtime maps
 * each one back to its [EngineIntent] form at the scheduled virtual
 * millisecond; a [DriverEffect.CancelTimer] disarms it. [generation] on the
 * effect fences the timer against slot re-tasks (the harness reflects it into
 * [EngineIntent.HotSwapPrepareTimeout] and drops it if the slot moved on).
 */
sealed interface EngineTimer {
    val key: String

    data object OutgoingWatchTimer : EngineTimer {
        override val key: String = "outgoing-watch"
    }

    data object CrossfadeFadeTimer : EngineTimer {
        override val key: String = "crossfade-fade"
    }

    data object HotSwapRampTimer : EngineTimer {
        override val key: String = "hot-swap-ramp"
    }

    data class HotSwapPrepareTimer(val slotId: SlotId) : EngineTimer {
        override val key: String = "hot-swap-prepare[${slotId.index}]"
    }

    data class PrecachePrepareTimer(val slotId: SlotId) : EngineTimer {
        override val key: String = "precache-prepare[${slotId.index}]"
    }
}

/**
 * The only way the engine talks to the outside world. Effects are declarative
 * and side-effect free: the runtime (Phase 2 `Media3SlotDriver` host, or the
 * deterministic harness in `commonTest`) interprets them.
 */
sealed interface DriverEffect {

    /** Reconcile a physical slot to [spec] — the declarative driver boundary of Phase 0. */
    data class ConfigureSlot(val spec: SlotTargetSpec) : DriverEffect

    /** Position the slot's player to [positionMs] (staging alignment, seeks, revert restores). */
    data class SeekSlot(val slotId: SlotId, val positionMs: Long) : DriverEffect

    /** Driver-side gain ramp ([fromGain] → [toGain] over [durationMs]) — #575's ~125 ms swap ramp. */
    data class RampGain(
        val slotId: SlotId,
        val fromGain: Float,
        val toGain: Float,
        val durationMs: Long,
    ) : DriverEffect

    /**
     * The single audio-session / DSP-sink lease changed hands (or was
     * released with `null`). Emitted at most once per transition; #606 keeps
     * the session id constant across every swap.
     */
    data class ApplyAudioLease(val lease: AudioOutputLease?) : DriverEffect

    /** Ask the S12 broker to resolve [mediaId] for [epoch]. */
    data class ResolveStream(
        val mediaId: String,
        val epoch: EpochId,
        val origin: ResolutionOrigin,
    ) : DriverEffect

    /** Schedule a virtual-time timer (see [EngineTimer]). */
    data class ArmTimer(
        val timer: EngineTimer,
        val generation: Long,
        val atMs: Long,
    ) : DriverEffect

    /** Disarm a previously armed timer. */
    data class CancelTimer(val timer: EngineTimer) : DriverEffect

    /** Publish a domain event for downstream observers (session tracker, UI, telemetry). */
    data class EmitDomainEvent(val event: PlaybackDomainEvent) : DriverEffect

    /** Diagnostics companion of a fenced callback: the reducer dropped it as stale. */
    data class DroppedStaleEvent(val description: String) : DriverEffect
}

/**
 * The full output of one reduction step — a Mealy transition: the new state
 * plus the driver effects the platform side must interpret. The state is
 * never observable mid-transition: atomicity of invariants comes from
 * constructing the whole [Transition] at once.
 */
data class Transition(
    val state: PlaybackEngineState,
    val effects: List<DriverEffect>,
)
