package com.streamify.playback.core

import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.StreamLease
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.TrackChangeReason

/**
 * The single inbox of the playback engine. Exactly one
 * `(PlaybackEngineState, EngineIntent) -> Transition` is executed at a time
 * (single-actor); intents are queued, never processed concurrently.
 *
 * Intents split into three planes:
 *  1. **Commands** — user/queue-orchestrator transport actions;
 *  2. **Async callbacks** — S12 `StreamPlanEvent`s and driver reports, each
 *     fenced by [com.streamify.playback.contract.EpochId] and/or the slot
 *     generation, so stale ones are dropped by the reducer;
 *  3. **Virtual-time timers** — armed via [DriverEffect.ArmTimer] and fired
 *     back into the inbox by the runtime/harness at the scheduled millisecond.
 */
sealed interface EngineIntent {

    // ────────────────────────── 1. Command plane ──────────────────────────

    /**
     * Begin a new logical playback instance (user select, queue mutation,
     * auto-advance fallback, repeat restart). Bumps the epoch, releases every
     * non-IDLE slot (the #606 manual-switch order: outgoing players are paused
     * and stopped **before** incoming ones are promoted) and stages a
     * `PRECACHE` slot from [lease], or asks S12 to resolve when [lease] is
     * `null`.
     */
    data class LoadTrack(
        val mediaId: String,
        val queueIndex: Int,
        val lease: StreamLease?,
        val startPositionMs: Long,
        val atMs: Long,
        val reason: TrackChangeReason,
    ) : EngineIntent

    /** Convenience for a manual skip: a [LoadTrack] with `USER_SELECT` semantics. */
    data class ManualSkip(
        val mediaId: String,
        val queueIndex: Int,
        val lease: StreamLease?,
        val atMs: Long,
    ) : EngineIntent

    /**
     * Seek the primary slot. Tears down any in-flight crossfade (the outgoing
     * track is the seek target) and cancels an active hot-swap prepare while
     * keeping the ticket `ARMED` (ADR-027: seek cancels are uncounted).
     */
    data class Seek(
        val positionMs: Long,
        val atMs: Long,
    ) : EngineIntent

    /** Resume playback. Re-stages an `ARMED` upgrade ticket if the primary is READY. */
    data class Play(
        val atMs: Long,
    ) : EngineIntent

    /**
     * Pause playback — a transport entry: it cancels any in-flight crossfade and
     * parks a preparing upgrade ticket `ARMED` (ADR-027, uncounted), mirroring
     * #575's synchronous swap cancellation on Main.
     */
    data class Pause(
        val atMs: Long,
    ) : EngineIntent

    /** Transient focus loss / external ducking — primary gain scales to [PlaybackEngineConfig.duckGain], never zero. */
    data class Duck(
        val ducked: Boolean,
        val atMs: Long,
    ) : EngineIntent

    /** Permanent audio-focus loss — equivalent to [Pause]. */
    data class FocusLost(
        val atMs: Long,
    ) : EngineIntent

    /**
     * #606 matrix provenance: the audio route flipped (wired ↔ A2DP). The
     * engine records it only — the audio session id stays pinned, no slot work
     * is re-issued, which is exactly the invariant the matrix asserts.
     */
    data class AudioRouteChanged(
        val route: AudioRoute,
    ) : EngineIntent

    /**
     * Begin a crossfade to the next track (fired near track end). Bumps the
     * epoch and stages a muted `CROSSFADE_INCOMING` slot; the fade itself
     * starts on the incoming slot's READY callback and ticks via [FadeTick].
     */
    data class CrossfadeStart(
        val mediaId: String,
        val queueIndex: Int,
        val lease: StreamLease,
        val durationMs: Long,
        val atMs: Long,
    ) : EngineIntent

    // ─────────────────────── 2. Async callback plane ───────────────────────

    /** A `StreamPlanEvent` arrived from the S12 broker at [atMs] — dropped unless `event.epoch` is current. */
    data class StreamPlanArrived(
        val event: StreamPlanEvent,
        val atMs: Long,
    ) : EngineIntent

    /** Driver reports the slot reached `STATE_READY` at [positionMs] — dropped on stale [generation]. */
    data class SlotReady(
        val slotId: SlotId,
        val generation: Long,
        val positionMs: Long,
        val atMs: Long,
    ) : EngineIntent

    /** Driver reports a slot failure at [positionMs] — dropped on stale [generation]. */
    data class SlotError(
        val slotId: SlotId,
        val generation: Long,
        val error: String,
        val positionMs: Long,
        val atMs: Long,
    ) : EngineIntent

    /** Periodic driver position telemetry for a non-IDLE slot — dropped on stale [generation]. */
    data class SlotPositionUpdate(
        val slotId: SlotId,
        val generation: Long,
        val positionMs: Long,
        val atMs: Long,
    ) : EngineIntent

    /**
     * Driver reports the slot's media drained to the end (natural completion,
     * not a failure) — dropped on stale [generation]. A PRIMARY end releases
     * the served slot and lease without reverting (revert is failure-only);
     * non-primary ends degrade to the corresponding [SlotError] recovery.
     */
    data class SlotEnded(
        val slotId: SlotId,
        val generation: Long,
        val positionMs: Long,
        val atMs: Long,
    ) : EngineIntent

    // ─────────────────────── 3. Virtual-time timer plane ──────────────────

    /** Crossfade fade cadence tick — dropped unless a fade is in flight for the current generation. */
    data class FadeTick(
        val atMs: Long,
    ) : EngineIntent

    /** The hot-swap staging gain ramp completed — perform the zero-gap promotion. */
    data class HotSwapCommit(
        val atMs: Long,
    ) : EngineIntent

    /** The 8 s staging READY budget expired (ADR-027) — dropped on stale [generation]. */
    data class HotSwapPrepareTimeout(
        val slotId: SlotId,
        val generation: Long,
        val atMs: Long,
    ) : EngineIntent

    /** The 10 s `OUTGOING_WATCH` window expired — release the watched slot. */
    data class WatchElapsed(
        val atMs: Long,
    ) : EngineIntent

    /** A PRECACHE slot produced no READY within the prepare budget — bounded retry/re-resolve. */
    data class PrecachePrepareTimeout(
        val slotId: SlotId,
        val generation: Long,
        val atMs: Long,
    ) : EngineIntent
}
