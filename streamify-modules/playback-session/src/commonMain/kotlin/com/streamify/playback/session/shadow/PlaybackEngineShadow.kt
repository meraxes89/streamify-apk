package com.streamify.playback.session.shadow

import com.streamify.playback.contract.AudioFormatDescriptor
import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.StreamLease
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.contract.TrackChangeReason
import com.streamify.playback.core.EngineIntent
import com.streamify.playback.core.PlaybackEngine
import com.streamify.playback.core.PlaybackEngineConfig
import com.streamify.playback.core.PlaybackEngineState
import com.streamify.playback.core.activePlaybackQuality

/**
 * The live facts Shadow Mode needs from the legacy stack (RFC-009 Phase 2B,
 * issue #657 deliverable 3): one snapshot per progress tick plus every observed
 * `PlaybackDomainEvent`. The shadow never touches audio — it only mirrors these
 * observations into a private `PlaybackEngine` and reports divergences.
 */
data class LivePlaybackSnapshot(
    val mediaId: String,
    val queueIndex: Int = 0,
    val isPlaying: Boolean,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** What the legacy stack currently serves, when known (`ActivePlaybackQuality` counterpart). */
    val activeContentKey: ContentKey? = null,
    val activeBitrateBps: Int? = null,
) {
    init {
        require(mediaId.isNotBlank()) { "LivePlaybackSnapshot.mediaId must not be blank" }
    }
}

/** Which invariant diverged between the live legacy stack and the shadow engine. */
enum class ShadowDivergenceKind {
    /** The logical-track fence drifted: the two sides disagree on the playback instance count. */
    EPOCH,

    /** The shadow does not hold exactly one PRIMARY with the audio lease while playing (#606). */
    PRIMARY_COUNT,

    /** The shadow's attention state disagrees with the live isPlaying. */
    PLAYBACK_STATE,

    /** The shadow's `ActivePlaybackQuality` projection disagrees with the live quality. */
    QUALITY,
}

/** One structured divergence record — read-only diagnostics, never a playback decision. */
data class ShadowDivergence(
    val kind: ShadowDivergenceKind,
    val live: String,
    val shadow: String,
    val detail: String,
) {
    /** Stable single-line form for logcat/CI dashboards. */
    fun asLogLine(): String = "ShadowMode[${kind.name}] live=$live shadow=$shadow — $detail"
}

/** Observer of shadow divergences (logging, telemetry). */
fun interface ShadowDivergenceSink {
    fun onDivergence(divergence: ShadowDivergence)
}

/** A sink that swallows everything — the safe default when nobody observes (production LEGACY runs). */
object NoopShadowDivergenceSink : ShadowDivergenceSink {
    override fun onDivergence(divergence: ShadowDivergence) = Unit
}

/**
 * Read-only Shadow Mode comparator (issue #657 deliverable 3).
 *
 * While the app runs [com.streamify.playback.session.mode.PlaybackEngineMode.LEGACY],
 * the legacy stack's live transport/player/resolver observations are fed here:
 * each one is mirrored into a private [PlaybackEngine] through its **real** intent
 * paths (load + promotion, play/pause attention, position updates, the full
 * upgrade cycle), and after every step the comparator checks the invariants the
 * FSM promises by construction:
 *
 *  - the [EpochId] fence matches the live logical-track count;
 *  - exactly one `PRIMARY` slot, owning the audio lease, whenever the live
 *    stack is playing (#606);
 *  - the shadow's [ActivePlaybackQuality] projection matches the live quality;
 *  - the attention state matches live `isPlaying`.
 *
 * A divergence means either the legacy stack drifted (a missed/extra transition)
 * or the FSM would have decided differently — exactly what Debug/Nightly builds
 * want on record before the FSM_V2 cutover. The shadow emits **no** driver
 * effects: timer/arming effects are dropped, so it can never affect audio.
 */
class PlaybackEngineShadowComparator(
    private val config: PlaybackEngineConfig = PlaybackEngineConfig(),
    private val sink: ShadowDivergenceSink,
    private val clockMs: () -> Long = { 0L },
) {
    var state: PlaybackEngineState = PlaybackEngine.initial(config)
        private set

    /** Live logical-track fence: the latest epoch seen on a live `LogicalTrackChanged`. */
    private var liveEpoch: EpochId = EpochId.INITIAL

    /** The mediaId the shadow currently mirrors (null before the first snapshot). */
    private var mirroredMediaId: String? = null

    /** The live epoch the shadow's current load was taken at (heal/resync fence). */
    private var mirroredEpoch: EpochId = EpochId.INITIAL

    /** Divergences already reported and still occurring — transition-only reporting. */
    private val reportedDivergences = mutableSetOf<ShadowDivergence>()

    private var divergencesThisPass: MutableSet<ShadowDivergence>? = null

    /** Observe a live domain event (the handler's `PlaybackDomainEvent` flow). */
    fun onLiveDomainEvent(event: PlaybackDomainEvent) {
        if (event is PlaybackDomainEvent.LogicalTrackChanged) {
            liveEpoch = event.epoch
        }
    }

    /**
     * Observe a live snapshot: mirror it through the engine's real intent paths,
     * then check every invariant. Feeding this the legacy progress ticker (5 s
     * cadence) plus transition callbacks is enough for full coverage.
     */
    fun onLiveSnapshot(live: LivePlaybackSnapshot) {
        val now = clockMs()
        mirrorSnapshot(live, now)
        checkDivergences(live)
    }

    /** Drop all shadow state (session teardown, engine mode switch). */
    fun reset() {
        state = PlaybackEngine.initial(config)
        liveEpoch = EpochId.INITIAL
        mirroredMediaId = null
        mirroredEpoch = EpochId.INITIAL
        reportedDivergences.clear()
    }

    private fun mirrorSnapshot(
        live: LivePlaybackSnapshot,
        now: Long,
    ) {
        // Expire a due OUTGOING_WATCH first (#575 10 s window): the shadow owns
        // no timers, so without this the watched slot leaks forever — and the
        // engine drops every later upgrade candidate while a watch is open.
        if (state.watch?.let { now >= it.untilMs } == true) {
            step(EngineIntent.WatchElapsed(now))
        }

        // Load on media change OR epoch drift (heal): attaching mid-session or
        // missing transitions leaves the shadow's fence behind the live one;
        // without resync the EPOCH divergence would repeat forever. Each
        // LoadTrack bumps the shadow epoch by one toward liveEpoch (bounded
        // catch-up per snapshot; remaining gap converges on later ticks).
        val epochDrifted = liveEpoch != EpochId.INITIAL && mirroredEpoch != liveEpoch
        if (live.mediaId != mirroredMediaId || epochDrifted) {
            // The engine's real load path: epoch fence + staged promotion.
            mirroredMediaId = live.mediaId
            mirroredEpoch = liveEpoch
            var guard = 0
            do {
                step(
                    EngineIntent.LoadTrack(
                        mediaId = live.mediaId,
                        queueIndex = live.queueIndex,
                        lease = shadowLease(live),
                        startPositionMs = live.positionMs,
                        atMs = now,
                        reason = TrackChangeReason.USER_SELECT,
                    ),
                )
            } while (state.epoch.value < liveEpoch.value && ++guard < 64)
            // The shadow owns no driver: drive the staged slot to READY directly so
            // the primary/lease/projection mirror the live topology.
            state.slots.firstOrNull { it.role == SlotRole.PRECACHE }?.let { staged ->
                step(
                    EngineIntent.SlotReady(
                        slotId = staged.slotId,
                        generation = staged.generation,
                        positionMs = live.positionMs,
                        atMs = now,
                    ),
                )
            }
        }

        if (live.isPlaying != state.attention.playWhenReady) {
            step(if (live.isPlaying) EngineIntent.Play(atMs = now) else EngineIntent.Pause(atMs = now))
        }

        if (live.isPlaying) {
            state.primarySlot?.let { primary ->
                if (live.positionMs != primary.positionMs) {
                    step(
                        EngineIntent.SlotPositionUpdate(
                            slotId = primary.slotId,
                            generation = primary.generation,
                            positionMs = live.positionMs,
                            atMs = now,
                        ),
                    )
                }
            }
        }

        // A live quality flip is replayed through the engine's real upgrade cycle
        // (ticket -> staging READY -> commit), never a shortcut, so the shadow
        // proves the full hot-swap path on every legacy quality change.
        val liveKey = live.activeContentKey
        val primaryLease = state.primarySlot?.lease
        if (liveKey != null && state.attention.playWhenReady &&
            primaryLease != null && primaryLease.contentKey != liveKey
        ) {
            step(
                EngineIntent.StreamPlanArrived(
                    // Stamped with the shadow's current epoch, like the real broker
                    // (DefaultStreamResolutionBroker): shadowLease's epoch 0 would be
                    // dropped by the engine's stale-epoch fence (PlaybackEngine.kt:360).
                    event = StreamPlanEvent.UpgradeCandidateLease(shadowLease(live).copy(epoch = state.epoch)),
                    atMs = now,
                ),
            )
            state.slots.firstOrNull { it.role == SlotRole.HOT_SWAP_STAGING }?.let { staging ->
                step(EngineIntent.SlotReady(staging.slotId, staging.generation, live.positionMs, now))
                step(EngineIntent.HotSwapCommit(now))
            }
        }
    }

    private fun checkDivergences(live: LivePlaybackSnapshot) {
        val thisPass = mutableSetOf<ShadowDivergence>()
        divergencesThisPass = thisPass
        checkDivergencesPass(live)
        divergencesThisPass = null
        // Transition-only reporting: a divergence that persists across ticks is
        // reported once, then forgotten when it resolves (and re-reported if
        // it recurs). A permanent offset at a 5 s tick otherwise logs ~720
        // lines/hour/kind.
        reportedDivergences.retainAll(thisPass)
    }

    private fun checkDivergencesPass(live: LivePlaybackSnapshot) {
        // 1. Epoch fence: the FSM's logical-track fence must match the live count.
        if (state.epoch != liveEpoch && liveEpoch != EpochId.INITIAL) {
            report(
                ShadowDivergenceKind.EPOCH,
                live = liveEpoch.value.toString(),
                shadow = state.epoch.value.toString(),
                detail = "logical-track fence drift (missed or extra transition on one side)",
            )
        }

        // 2. Primary topology (#606): exactly one PRIMARY, owning the lease, while playing.
        val primaries = state.slots.count { it.role == SlotRole.PRIMARY }
        if (primaries > 1) {
            report(
                ShadowDivergenceKind.PRIMARY_COUNT,
                live = "1",
                shadow = primaries.toString(),
                detail = "shadow holds more than one PRIMARY slot",
            )
        }
        if (live.isPlaying && primaries == 0) {
            report(
                ShadowDivergenceKind.PRIMARY_COUNT,
                live = "1",
                shadow = primaries.toString(),
                detail = "live stack is playing but the shadow does not hold exactly one PRIMARY",
            )
        }
        if (live.isPlaying && primaries == 1) {
            val lease = state.audioLease
            val primary = state.primarySlot
            if (lease == null || primary?.lease == null || lease.ownerSlot != primary.slotId) {
                report(
                    ShadowDivergenceKind.PRIMARY_COUNT,
                    live = "primary owns the audio lease",
                    shadow = if (lease == null) "no lease" else "lease owner ${lease.ownerSlot.index}",
                    detail = "#606 invariant: a READY+playing primary must own the single audio lease",
                )
            }
        }

        // 3. Attention state must track live isPlaying.
        if (live.isPlaying != state.attention.playWhenReady) {
            report(
                ShadowDivergenceKind.PLAYBACK_STATE,
                live = live.isPlaying.toString(),
                shadow = state.attention.playWhenReady.toString(),
                detail = "shadow attention disagrees with the live play state",
            )
        }

        // 4. Quality provenance: pure projection vs the live quality badge.
        val liveKey = live.activeContentKey
        if (liveKey != null) {
            val shadowQuality = state.activePlaybackQuality
            if (shadowQuality == null || shadowQuality.key != liveKey) {
                report(
                    ShadowDivergenceKind.QUALITY,
                    live = liveKey.cacheKey,
                    shadow = shadowQuality?.key?.cacheKey ?: "none",
                    detail = "ActivePlaybackQuality projection diverged from the live quality",
                )
            }
        }
    }

    private fun step(intent: EngineIntent) {
        val transition = PlaybackEngine.reduce(state, intent)
        state = transition.state
        // Driver effects (ConfigureSlot/ArmTimer/...) are deliberately dropped:
        // read-only shadow — it can never affect audio output.
    }

    private fun report(
        kind: ShadowDivergenceKind,
        live: String,
        shadow: String,
        detail: String,
    ) {
        val divergence = ShadowDivergence(kind = kind, live = live, shadow = shadow, detail = detail)
        divergencesThisPass?.add(divergence)
        if (reportedDivergences.add(divergence)) {
            sink.onDivergence(divergence)
        }
    }

    companion object {
        /**
         * A synthetic, deterministic lease describing what the legacy stack serves —
         * good enough to drive the shadow's real load/upgrade paths without a broker.
         */
        fun shadowLease(live: LivePlaybackSnapshot): StreamLease =
            StreamLease(
                epoch = EpochId(0L),
                mediaId = live.mediaId,
                contentKey =
                    live.activeContentKey
                        ?: ContentKey(StreamProvider.UNKNOWN, live.mediaId, "legacy"),
                uri = "shadow://playback/${live.mediaId}",
                format =
                    AudioFormatDescriptor(
                        mimeType = "audio/mpeg",
                        bitrateBps = live.activeBitrateBps,
                    ),
            )
    }
}
