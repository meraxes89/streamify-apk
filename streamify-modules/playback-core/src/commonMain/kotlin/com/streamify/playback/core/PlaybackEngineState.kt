package com.streamify.playback.core

import com.streamify.playback.contract.AudioOutputLease
import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole

/**
 * Tuning knobs of the FSM. All timings are **virtual milliseconds** — the
 * engine never sleeps; the runtime arms timers from these values.
 */
data class PlaybackEngineConfig(
    /** Size of the fixed physical `SlotId` pool (`0..slotCount-1`). */
    val slotCount: Int = DEFAULT_SLOT_COUNT,
    /** #606: the one audio session id pinned across every swapped player instance. */
    val audioSessionId: Int = 1,
    /** #575: window during which a failed hot-swap primary reverts to the outgoing slot. */
    val outgoingWatchWindowMs: Long = 10_000L,
    /** ADR-027: one 8 s READY budget for a hot-swap staging prepare. */
    val hotSwapPrepareBudgetMs: Long = 8_000L,
    /** #575: gain ramp applied to the staging slot before promotion. */
    val hotSwapRampMs: Long = 125L,
    /** Fade tick cadence while a crossfade is running. */
    val crossfadeTickMs: Long = 50L,
    /** Gain floor applied while ducked (transient focus loss) — never zero. */
    val duckGain: Float = 0.2f,
    /** ADR-027: bounded retries for a hot-swap prepare (first attempt + one retry). */
    val hotSwapMaxPrepareAttempts: Int = 2,
    /** Bounded retries for transient stream resolution of a fresh logical track. */
    val maxResolveAttempts: Int = 2,
    /** Watchdog for a PRECACHE slot that never reports READY (driver stall/load silence). */
    val precachePrepareBudgetMs: Long = 8_000L,
) {
    init {
        require(slotCount >= 2) { "slotCount must be >= 2, got $slotCount" }
        require(outgoingWatchWindowMs > 0L) { "outgoingWatchWindowMs must be positive" }
        require(hotSwapPrepareBudgetMs > 0L) { "hotSwapPrepareBudgetMs must be positive" }
        require(hotSwapRampMs > 0L) { "hotSwapRampMs must be positive" }
        require(crossfadeTickMs > 0L) { "crossfadeTickMs must be positive" }
        require(duckGain > 0f && duckGain <= 1f) { "duckGain must be in (0f..1f], got $duckGain" }
        require(precachePrepareBudgetMs > 0L) { "precachePrepareBudgetMs must be positive" }
        require(hotSwapMaxPrepareAttempts >= 1) { "hotSwapMaxPrepareAttempts must be >= 1" }
        require(maxResolveAttempts >= 1) { "maxResolveAttempts must be >= 1" }
    }

    companion object {
        /**
         * Legacy footprint: current player + precache + crossfade incoming +
         * hot-swap staging (`MAX_IDLE_PRECACHE_PLAYERS = 1` in ADR-032).
         */
        const val DEFAULT_SLOT_COUNT: Int = 4
    }
}

/**
 * Immutable single-actor state frame of the playback engine.
 *
 * Invariants held **by construction** (every `Transition` produced by
 * [PlaybackEngine.reduce] preserves them; the chaos suite asserts them after
 * every single step):
 *  - `slots` has exactly [PlaybackEngineConfig.slotCount] entries indexed by `slotId.index`;
 *  - at most one slot carries [SlotRole.PRIMARY];
 *  - [audioLease] is the single `AudioOutputLease` — `ownsDspSink` is true on
 *    at most one active topology at any frame, even mid-A2DP-switch/crossfade;
 *  - whenever the primary is `SlotPlayerState.READY` and playing it owns the
 *    lease with a non-zero gain (#606).
 */
data class PlaybackEngineState(
    val config: PlaybackEngineConfig,
    val epoch: EpochId = EpochId.INITIAL,
    val slots: List<SlotRuntimeState>,
    val audioLease: AudioOutputLease? = null,
    val logicalTrack: LogicalTrackState? = null,
    val pendingUpgrade: PendingUpgrade? = null,
    val crossfade: CrossfadePlan? = null,
    val watch: OutgoingWatch? = null,
    val attention: AttentionState = AttentionState(),
    val audioRoute: AudioRoute = AudioRoute.SPEAKER,
    /** Diagnostics counter of epoch/generation-fenced async callbacks. */
    val droppedStaleEvents: Int = 0,
    /**
     * Content keys of hot-swap promotions that failed and reverted inside the
     * watch window (#663): re-candidating the same failed key under the new
     * epoch would loop revert → re-upgrade → revert. Cleared on every new
     * logical track (load/crossfade boundaries).
     */
    val revertedContentKeys: Set<ContentKey> = emptySet(),
) {
    init {
        require(slots.size == config.slotCount) {
            "state.slots must mirror the fixed pool (${config.slotCount}), got ${slots.size}"
        }
        require(slots.withIndex().all { (index, slot) -> slot.slotId.index == index }) {
            "state.slots must be indexed by slotId.index"
        }
    }

    fun slot(slotId: SlotId): SlotRuntimeState = slots[slotId.index]

    /** Bounds-checked slot lookup for driver-reported ids — out-of-pool reports fence instead of crashing the inbox. */
    fun slotOrNull(slotId: SlotId): SlotRuntimeState? =
        slots.getOrNull(slotId.index)?.takeIf { it.slotId == slotId }

    /** The single slot currently holding [SlotRole.PRIMARY], if any. */
    val primarySlot: SlotRuntimeState?
        get() = slots.firstOrNull { it.role == SlotRole.PRIMARY }

    /** The single slot currently holding [SlotRole.OUTGOING_WATCH], if any. */
    val watchSlot: SlotRuntimeState?
        get() = slots.firstOrNull { it.role == SlotRole.OUTGOING_WATCH }

    /** First slot with no assigned role, if the pool has spare capacity. */
    val freeSlot: SlotRuntimeState?
        get() = slots.firstOrNull { it.role == SlotRole.IDLE }

    /** Gain the primary (and promotion targets) should hold for the current attention state. */
    fun effectiveGain(): Float = if (attention.ducked) config.duckGain else 1f
}

/** Provenance of the currently playing quality, mirroring ADR-028's badge authority. */
enum class QualityProvenance {
    /** Nothing playing now (no primary / paused-hold / aborted or reverted upgrade). */
    IDLE,

    /** Primary is preparing or rebuffering its lease. */
    RESOLVING,

    /** A hot-swap upgrade ticket is staged and preparing on a spare slot. */
    PREPARING_SWAP,

    /** Steady state: the primary serves its lease and is playing. */
    READY,

    /** The primary was promoted by a hot-swap commit; verified bitrate is authoritative. */
    LIVE_UPGRADED,
}

/**
 * Engine-published playback quality — a **pure projection** of
 * `state.primarySlot.lease`: it flips atomically in the same transition that
 * promotes a `HOT_SWAP_STAGING` slot to `PRIMARY` (issue #649, ADR-028).
 */
data class ActivePlaybackQuality(
    val epoch: EpochId,
    val mediaId: String,
    val key: ContentKey,
    val bitrateBps: Int?,
    val provenance: QualityProvenance,
)

/**
 * The quality projection consumed by the UI badge (single authority — the
 * resolver's catalog row and `racingVideoIds` are never consulted).
 *
 * `null` while no slot holds a lease (nothing known about the audio — e.g. a
 * broker resolve in flight without a staged lease yet). A staged `PRECACHE`
 * reports [QualityProvenance.RESOLVING]; a paused primary reports
 * [QualityProvenance.IDLE] ("paused-hold", ADR-028).
 */
val PlaybackEngineState.activePlaybackQuality: ActivePlaybackQuality?
    get() {
        val track = logicalTrack ?: return null
        val serving = primarySlot ?: slots.firstOrNull { it.role == SlotRole.PRECACHE && it.lease != null }
            ?: return null
        val lease = serving.lease ?: return null
        val provenance = when {
            serving.playerState != SlotPlayerState.READY -> QualityProvenance.RESOLVING
            !attention.playWhenReady -> QualityProvenance.IDLE
            pendingUpgrade != null && pendingUpgrade.phase == UpgradePhase.PREPARING ->
                QualityProvenance.PREPARING_SWAP
            serving.hotSwapPromoted -> QualityProvenance.LIVE_UPGRADED
            else -> QualityProvenance.READY
        }
        return ActivePlaybackQuality(
            epoch = track.epoch,
            mediaId = track.mediaId,
            key = lease.contentKey,
            bitrateBps = lease.format.bitrateBps,
            provenance = provenance,
        )
    }
