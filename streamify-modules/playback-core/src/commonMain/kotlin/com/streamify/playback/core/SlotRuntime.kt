package com.streamify.playback.core

import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.StreamLease
import com.streamify.playback.contract.TrackChangeReason

/**
 * Physical player state mirrored from the platform driver (`Media3SlotDriver` /
 * `LibMpvSlotDriver` in Phase 2). The engine only ever *observes* this state
 * through driver callbacks; it never guesses it.
 */
enum class SlotPlayerState {
    /** Slot has no lease and no player work is outstanding. */
    IDLE,

    /** Driver is preparing the leased media (buffering before first frame). */
    PREPARING,

    /** Mid-stream stall after READY (network rebuffer); reserved for driver fidelity. */
    BUFFERING,

    /** Driver rendered the first frame — the slot can be promoted / faded in. */
    READY,

    /** Media drained to the end (drives `CrossfadeStart` from the orchestrator). */
    ENDED,

    /** Driver reported a terminal error for the current generation. */
    FAILED,
}

/**
 * Engine-side mirror of one physical player slot in the fixed `0..N` pool.
 *
 * [generation] fences driver callbacks: it bumps on every **re-task** — a new
 * assignment of work (role change onto fresh content, or release to IDLE) —
 * so late callbacks from the previous task are dropped by the reducer. Pure
 * promotions/demotions of the *same* task (PRECACHE→PRIMARY, staging→PRIMARY,
 * PRIMARY→OUTGOING_WATCH, revert) keep the generation: the driver keeps
 * serving the same prepared player, and a callback racing the promotion is
 * still current-task work. The generation travels verbatim on every
 * `SlotTargetSpec` (issue #663 T1) — drivers never invent their own counter.
 */
data class SlotRuntimeState(
    val slotId: SlotId,
    val role: SlotRole = SlotRole.IDLE,
    val generation: Long = 0L,
    val lease: StreamLease? = null,
    val playerState: SlotPlayerState = SlotPlayerState.IDLE,
    val playWhenReady: Boolean = false,
    /** Target output gain for the slot (ramp targets are delivered as [DriverEffect.RampGain]). */
    val gain: Float = 0f,
    val positionMs: Long = 0L,
    /** True while this slot serves a lease promoted via a hot-swap commit (`ActivePlaybackQuality` provenance). */
    val hotSwapPromoted: Boolean = false,
    val lastError: String? = null,
)

/**
 * The logical (queue-level) track the engine is currently presenting. The
 * [epoch] fences every async callback belonging to this playback instance.
 */
data class LogicalTrackState(
    val epoch: EpochId,
    val mediaId: String,
    val queueIndex: Int,
    val reason: TrackChangeReason,
    /** Position the track must start at once a slot is staged for it. */
    val startPositionMs: Long = 0L,
    /** Bounded retry budget for transient S12 resolution failures of this instance. */
    val resolveAttempts: Int = 0,
)

/** Lifecycle phase of an accepted hot-swap upgrade ticket (ADR-027 semantics). */
enum class UpgradePhase {
    /** A staging slot is preparing / ramping the upgrade lease. */
    PREPARING,

    /**
     * Ticket is parked (seek/pause cancelled the prepare without consuming the
     * budget — "armed instead of dropping"); re-staged once the primary is
     * READY and playing again.
     */
    ARMED,
}

/**
 * A hot-swap upgrade ticket accepted from `StreamPlanEvent.UpgradeCandidateLease`.
 * At most one exists at any time; [prepareAttempts] bounds re-prepares
 * (one bounded retry after failure or prepare-timeout, matching the 8 s READY
 * budget + single retry of ADR-027).
 */
data class PendingUpgrade(
    val lease: StreamLease,
    val stagingSlotId: SlotId,
    val generation: Long,
    /** Content key of the lease the primary served when the ticket was accepted. */
    val previousKey: ContentKey,
    val armedAtMs: Long,
    val prepareAttempts: Int,
    val phase: UpgradePhase,
    val alignedPositionMs: Long,
)

/**
 * An in-flight crossfade. [startedAtMs] is `null` until the incoming slot
 * reports READY — the fade only then begins ticking ([EngineIntent.FadeTick]).
 */
data class CrossfadePlan(
    val lease: StreamLease,
    val mediaId: String,
    val queueIndex: Int,
    val incomingSlotId: SlotId,
    val generation: Long,
    val outgoingSlotId: SlotId?,
    val durationMs: Long,
    val startedAtMs: Long? = null,
)

/**
 * The 10 s post-hot-swap watch over a demoted outgoing slot: if the promoted
 * primary fails before [untilMs] the engine reverts to the watched slot at the
 * failed position; after it the watched slot is released for good.
 */
data class OutgoingWatch(
    val slotId: SlotId,
    val untilMs: Long,
)

/**
 * Engine-level attention state (audio focus). `Duck` models transient loss /
 * external ducking (gain scaled to [PlaybackEngineConfig.duckGain], never to
 * zero); `FocusLost` models permanent loss (pause).
 */
data class AttentionState(
    val playWhenReady: Boolean = false,
    val ducked: Boolean = false,
)

/** Output route provenance for the #606 A2DP switch matrix. */
enum class AudioRoute {
    SPEAKER,
    A2DP,
}
