package com.streamify.playback.core

import com.streamify.playback.contract.AudioOutputLease
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.ResolutionOrigin
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.SlotTargetSpec
import com.streamify.playback.contract.StreamLease
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.TrackChangeReason

/**
 * The single-actor Mealy state machine of the S06 playback core (issue #649,
 * [RFC-009], Phase 1B).
 *
 * Every observable behaviour is a pure function
 * `(PlaybackEngineState, EngineIntent) -> Transition`:
 *  - **Sequential inbox** — the runtime queues [EngineIntent]s and reduces one
 *    at a time; `reduce` itself never suspends, never sleeps and never races,
 *    so the same intent sequence always yields the same [Transition] sequence.
 *  - **Fixed slot pool** — `SlotId(0..N-1)` with mutually exclusive [SlotRole]s.
 *  - **Monotonic [com.streamify.playback.contract.EpochId] fencing** — async
 *    callbacks tagged with a stale epoch or slot generation are dropped.
 *  - **Single [AudioOutputLease]** — `ownsDspSink` lives on at most one active
 *    topology at any frame (#606), the audio session id is pinned forever.
 *  - **Zero-gap hot-swap** — prepare `HOT_SWAP_STAGING` ahead of the live
 *    position, ramp its gain, promote atomically, demote the old slot to a
 *    10 s `OUTGOING_WATCH` with immediate revert on failure (#575/#578).
 */
object PlaybackEngine {

    fun initial(config: PlaybackEngineConfig = PlaybackEngineConfig()): PlaybackEngineState =
        PlaybackEngineState(
            config = config,
            slots = (0 until config.slotCount).map { SlotRuntimeState(slotId = SlotId(it)) },
        )

    /**
     * Pure Mealy reduction. Stale async work is dropped (with a diagnostics
     * effect) rather than applied; structural invariants hold for every
     * returned [Transition] (see `PlaybackEngineState` KDoc).
     */
    fun reduce(state: PlaybackEngineState, intent: EngineIntent): Transition = when (intent) {
        is EngineIntent.LoadTrack -> reduceLoadTrack(state, intent)
        is EngineIntent.ManualSkip ->
            reduceLoadTrack(
                state,
                EngineIntent.LoadTrack(
                    mediaId = intent.mediaId,
                    queueIndex = intent.queueIndex,
                    lease = intent.lease,
                    startPositionMs = 0L,
                    atMs = intent.atMs,
                    reason = TrackChangeReason.USER_SELECT,
                ),
            )

        is EngineIntent.Seek -> reduceSeek(state, intent)
        is EngineIntent.Play -> reducePlayPause(state, playWhenReady = true, atMs = intent.atMs)
        is EngineIntent.Pause -> reducePlayPause(state, playWhenReady = false, atMs = intent.atMs)
        is EngineIntent.FocusLost -> reducePlayPause(state, playWhenReady = false, atMs = intent.atMs)
        is EngineIntent.Duck -> reduceDuck(state, intent)
        is EngineIntent.AudioRouteChanged ->
            Transition(state.copy(audioRoute = intent.route), emptyList())

        is EngineIntent.CrossfadeStart -> reduceCrossfadeStart(state, intent)
        is EngineIntent.StreamPlanArrived -> reduceStreamPlanArrived(state, intent)
        is EngineIntent.SlotReady -> reduceSlotReady(state, intent)
        is EngineIntent.SlotError -> reduceSlotError(state, intent)
        is EngineIntent.SlotPositionUpdate -> reduceSlotPositionUpdate(state, intent)
        is EngineIntent.SlotEnded -> reduceSlotEnded(state, intent)
        is EngineIntent.FadeTick -> reduceFadeTick(state, intent)
        is EngineIntent.HotSwapCommit -> reduceHotSwapCommit(state, intent)
        is EngineIntent.HotSwapPrepareTimeout -> {
            val slot = state.slotOrNull(intent.slotId)
                ?: return dropped(state, "HotSwapPrepareTimeout for out-of-pool slot ${intent.slotId.index}")
            reduceStagingFailure(
                state = state,
                slotId = intent.slotId,
                generation = intent.generation,
                error = "hot-swap prepare budget expired",
                failedPositionMs = slot.positionMs,
                atMs = intent.atMs,
            )
        }

        is EngineIntent.WatchElapsed -> reduceWatchElapsed(state, intent)
        is EngineIntent.PrecachePrepareTimeout -> reducePrecachePrepareTimeout(state, intent)
    }

    // ───────────────────────────── Command plane ─────────────────────────────

    /**
     * #606 manual-switch order: outgoing players are stopped and released
     * **before** the incoming slot is staged/promoted, the audio session id
     * stays pinned, and the epoch fence advances so late broker events for the
     * previous track die at the reducer.
     */
    private fun reduceLoadTrack(state: PlaybackEngineState, intent: EngineIntent.LoadTrack): Transition {
        if (intent.startPositionMs < 0L) {
            return dropped(state, "LoadTrack with negative startPositionMs ${intent.startPositionMs}")
        }
        // Command-plane lease fencing (#663): a lease for another track must
        // never stage under this track's identity (PRIMARY would serve A's
        // audio as B). The epoch fence cannot apply here — the load itself
        // mints the new epoch — so media identity is the fence.
        intent.lease?.let { lease ->
            if (lease.mediaId != intent.mediaId) {
                return dropped(state, "LoadTrack lease for foreign media ${lease.mediaId}, expected ${intent.mediaId}")
            }
        }
        val newEpoch = state.epoch.next()
        val effects = mutableListOf<DriverEffect>()
        var slots = state.slots.map { if (it.role != SlotRole.IDLE) released(it, effects) else it }

        if (state.watch != null) effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
        if (state.crossfade != null) effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
        state.slots.firstOrNull { it.role == SlotRole.PRECACHE }?.let {
            effects += DriverEffect.CancelTimer(EngineTimer.PrecachePrepareTimer(it.slotId))
        }
        state.pendingUpgrade?.let {
            if (it.phase == UpgradePhase.PREPARING) {
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(it.stagingSlotId))
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            }
        }
        if (state.audioLease != null) effects += DriverEffect.ApplyAudioLease(null)

        var newState = state.copy(
            epoch = newEpoch,
            slots = slots,
            audioLease = null,
            logicalTrack = LogicalTrackState(
                epoch = newEpoch,
                mediaId = intent.mediaId,
                queueIndex = intent.queueIndex,
                reason = intent.reason,
                startPositionMs = intent.startPositionMs,
            ),
            pendingUpgrade = null,
            crossfade = null,
            watch = null,
            revertedContentKeys = emptySet(),
            // Selecting a track is an explicit play intent (documented choice).
            attention = state.attention.copy(playWhenReady = true),
        )

        val lease = intent.lease
        if (lease != null) {
            newState = stagePreCache(newState, lease, intent.startPositionMs, effects, intent.atMs)
        } else {
            effects += DriverEffect.ResolveStream(intent.mediaId, newEpoch, ResolutionOrigin.FOREGROUND_PLAY)
        }
        return Transition(newState, effects)
    }

    /**
     * Seeks re-target the primary; an in-flight crossfade is cancelled (the
     * outgoing track stays logical) and a preparing upgrade ticket is parked
     * `ARMED` — ADR-027's "seek cancels keep the ticket armed uncounted" —
     * then re-staged immediately at the new position while READY+playing.
     */
    private fun reduceSeek(state: PlaybackEngineState, intent: EngineIntent.Seek): Transition {
        if (intent.positionMs < 0L) {
            return dropped(state, "Seek with negative positionMs ${intent.positionMs}")
        }
        val primary = state.primarySlot
        if (primary == null) {
            // No serving slot yet: buffer the seek as the logical track's start
            // position so the staged precache lands there instead of vanishing.
            val track = state.logicalTrack ?: return dropped(state, "Seek without primary or logical track")
            return dropped(
                state.copy(logicalTrack = track.copy(startPositionMs = intent.positionMs)),
                "Seek without primary; buffered as startPositionMs",
            )
        }
        val effects = mutableListOf<DriverEffect>()
        val midFade = state.crossfade?.startedAtMs != null
        val primaryUpdated = primary.copy(
            positionMs = intent.positionMs,
            gain = if (midFade) state.effectiveGain() else primary.gain,
        )
        var slots = state.slots.map { if (it.slotId == primary.slotId) primaryUpdated else it }
        effects += DriverEffect.SeekSlot(primary.slotId, intent.positionMs)
        if (midFade) {
            // Cancelled mid-fade: the outgoing primary resumes at full (or ducked) gain.
            effects += DriverEffect.ConfigureSlot(
                specOf(primaryUpdated, ownsDspSink = state.isLeaseOwner(primaryUpdated)),
            )
        }

        var crossfade = state.crossfade
        if (crossfade != null) {
            slots = releaseSlotIn(slots, crossfade.incomingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
            crossfade = null
        }

        var pending = state.pendingUpgrade
        if (pending != null && pending.phase == UpgradePhase.PREPARING) {
            slots = releaseSlotIn(slots, pending.stagingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(pending.stagingSlotId))
            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            pending = pending.copy(phase = UpgradePhase.ARMED)
        }

        var newState =
            state.copy(
                slots = slots,
                crossfade = crossfade,
                pendingUpgrade = pending,
                // Cancelling the crossfade adopts its epoch into the still-
                // logical outgoing track (epoch stays monotonic — rewinding
                // would reissue fence values and break monotonicity).
                logicalTrack = state.logicalTrack?.copy(epoch = state.epoch),
            )
        newState = maybeRestageUpgrade(newState, effects, intent.atMs)
        return Transition(newState, effects)
    }

    /**
     * Transport entry (#575): pausing cancels any in-flight crossfade and parks
     * a preparing ticket `ARMED`; playing re-stages it when eligible.
     */
    private fun reducePlayPause(state: PlaybackEngineState, playWhenReady: Boolean, atMs: Long): Transition {
        // Duplicate transport is a no-op (#663): re-issuing Play while already
        // playing used to re-publish every slot spec with playWhenReady=false
        // on non-PRIMARY slots, spuriously pausing PREPARING stagings into
        // prepare-timeouts/retries. Play still gets its re-staging evaluation.
        if (playWhenReady == state.attention.playWhenReady) {
            val effects = mutableListOf<DriverEffect>()
            val evaluated =
                if (playWhenReady) {
                    maybeRestageUpgrade(state, effects, atMs)
                } else {
                    state
                }
            return Transition(evaluated, effects)
        }
        val effects = mutableListOf<DriverEffect>()
        var slots = state.slots

        var crossfade = state.crossfade
        if (!playWhenReady && crossfade != null) {
            // Cancelled mid-fade: the outgoing primary resumes at full (or ducked)
            // gain; the refresh loop below re-publishes its spec.
            val restoredGain = state.effectiveGain()
            crossfade.outgoingSlotId?.let { outId ->
                slots = slots.map {
                    if (it.slotId == outId && it.role == SlotRole.PRIMARY) it.copy(gain = restoredGain) else it
                }
            }
            slots = releaseSlotIn(slots, crossfade.incomingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
            crossfade = null
        }

        var pending = state.pendingUpgrade
        if (!playWhenReady && pending != null && pending.phase == UpgradePhase.PREPARING) {
            slots = releaseSlotIn(slots, pending.stagingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(pending.stagingSlotId))
            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            pending = pending.copy(phase = UpgradePhase.ARMED)
        }

        var newState = state.copy(
            slots = slots,
            crossfade = crossfade,
            pendingUpgrade = pending,
            // Pause cancelling a crossfade adopts its epoch into the still-
            // logical outgoing track (see reduceSeek — monotonic, never rewound).
            logicalTrack =
                if (!playWhenReady) state.logicalTrack?.copy(epoch = state.epoch) else state.logicalTrack,
            attention = state.attention.copy(playWhenReady = playWhenReady),
        )

        // Refresh playWhenReady on every live slot spec: the primary follows the
        // attention state, muted staging/incoming slots stop their silent prepare.
        newState = newState.copy(
            slots = newState.slots.map { slot ->
                if (slot.role == SlotRole.IDLE) {
                    slot
                } else {
                    val updated = slot.copy(playWhenReady = playWhenReady && slot.role == SlotRole.PRIMARY)
                    effects += DriverEffect.ConfigureSlot(specOf(updated, ownsDspSink = newState.isLeaseOwner(updated)))
                    updated
                }
            },
        )
        if (playWhenReady) {
            newState = maybeRestageUpgrade(newState, effects, atMs)
        }
        return Transition(newState, effects)
    }

    /** Transient focus loss: the primary ducks but never to zero gain. */
    private fun reduceDuck(state: PlaybackEngineState, intent: EngineIntent.Duck): Transition {
        val attention = state.attention.copy(ducked = intent.ducked)
        var newState = state.copy(attention = attention)
        val effects = mutableListOf<DriverEffect>()

        // Mid-fade duck/unduck must re-derive BOTH gains from the fade progress:
        // setting the primary straight to effectiveGain would destroy the
        // interpolation (and the next tick would snap it back).
        val plan = state.crossfade
        val startedAt = plan?.startedAtMs
        if (plan != null && startedAt != null && plan.durationMs > 0L) {
            val progress = ((intent.atMs - startedAt).toFloat() / plan.durationMs).coerceIn(0f, 1f)
            val duckFactor = if (attention.ducked) state.config.duckGain else 1f
            val incoming = newState.slotOrNull(plan.incomingSlotId)
            if (incoming != null && incoming.role == SlotRole.CROSSFADE_INCOMING) {
                val updated = incoming.copy(gain = progress * duckFactor)
                newState = newState.copy(slots = replaceSlot(newState.slots, updated))
                effects += DriverEffect.ConfigureSlot(specOf(updated, ownsDspSink = false))
            }
            plan.outgoingSlotId?.let { outId ->
                val outgoing = newState.slotOrNull(outId)
                if (outgoing != null && outgoing.role == SlotRole.PRIMARY) {
                    // At/past fade end the commit tick hasn't landed yet: the
                    // outgoing primary still holds full (duck-scaled) gain —
                    // zeroing it would break the READY+playing gain invariant.
                    val outgoingGain = (if (progress >= 1f) 1f else 1f - progress) * duckFactor
                    val updated = outgoing.copy(gain = outgoingGain)
                    newState = newState.copy(slots = replaceSlot(newState.slots, updated))
                    effects += DriverEffect.ConfigureSlot(specOf(updated, ownsDspSink = newState.isLeaseOwner(updated)))
                }
            }
            return Transition(newState, effects)
        }

        val primary = newState.primarySlot
        if (primary != null) {
            val updated = primary.copy(gain = newState.effectiveGain())
            newState = newState.copy(slots = replaceSlot(newState.slots, updated))
            effects += DriverEffect.ConfigureSlot(specOf(updated, ownsDspSink = newState.isLeaseOwner(updated)))
        }
        return Transition(newState, effects)
    }

    /**
     * Near track-end transition to the next track: the epoch fence advances
     * (ADR-027's precache boundary) and a muted `CROSSFADE_INCOMING` slot is
     * staged; with no READY primary the crossfade degrades to a hard switch
     * (staged as `PRECACHE`, promoted by its READY callback).
     */
    private fun reduceCrossfadeStart(state: PlaybackEngineState, intent: EngineIntent.CrossfadeStart): Transition {
        if (intent.durationMs <= 0L) {
            return dropped(state, "CrossfadeStart with non-positive durationMs ${intent.durationMs}")
        }
        // A paused engine has no audible outgoing track to fade from: staging
        // an incoming slot at full playWhenReady would fade it in audibly
        // behind the pause (the upgrade path gates on READY+playing likewise).
        // The crossfade still supersedes any upgrade ticket (it dies with the
        // crossfade in ANY phase — see the teardown below), then drops.
        if (!state.attention.playWhenReady) {
            val effects = mutableListOf<DriverEffect>()
            var slots = state.slots
            state.pendingUpgrade?.let { ticket ->
                if (ticket.phase == UpgradePhase.PREPARING) {
                    slots = releaseSlotIn(slots, ticket.stagingSlotId, effects)
                    effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(ticket.stagingSlotId))
                    effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
                }
            }
            effects += DriverEffect.DroppedStaleEvent("CrossfadeStart while paused")
            return Transition(
                state.copy(
                    slots = slots,
                    pendingUpgrade = null,
                    droppedStaleEvents = state.droppedStaleEvents + 1,
                ),
                effects,
            )
        }
        if (intent.lease.mediaId != intent.mediaId) {
            return dropped(state, "CrossfadeStart lease for foreign media ${intent.lease.mediaId}, expected ${intent.mediaId}")
        }
        val newEpoch = state.epoch.next()
        val effects = mutableListOf<DriverEffect>()
        var slots = state.slots

        var crossfade = state.crossfade
        if (crossfade != null) {
            slots = releaseSlotIn(slots, crossfade.incomingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
            crossfade = null
        }
        var pending = state.pendingUpgrade
        if (pending != null) {
            if (pending.phase == UpgradePhase.PREPARING) {
                slots = releaseSlotIn(slots, pending.stagingSlotId, effects)
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(pending.stagingSlotId))
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            }
            // The ticket dies with the crossfade in ANY phase: an ARMED ticket
            // re-staging mid-crossfade would let HotSwapCommit promote a
            // second primary while the fade plan is still alive (found by the
            // #578 chaos matrix).
            pending = null
        }
        // A PRECACHE staging a not-yet-promoted fresh load belongs to the
        // superseded instance — the crossfade's next track wins.
        slots = slots.map {
            if (it.role == SlotRole.PRECACHE) released(it, effects) else it
        }

        var logicalTrack = state.logicalTrack
        val readyPrimary = slots.firstOrNull { it.role == SlotRole.PRIMARY && it.playerState == SlotPlayerState.READY }

        if (readyPrimary == null) {
            // Hard-switch fallback: stage as PRECACHE and promote on READY.
            logicalTrack = LogicalTrackState(
                epoch = newEpoch,
                mediaId = intent.mediaId,
                queueIndex = intent.queueIndex,
                reason = TrackChangeReason.AUTO_ADVANCE,
            )
            var staged = state.copy(
                epoch = newEpoch,
                slots = slots,
                logicalTrack = logicalTrack,
                crossfade = null,
                pendingUpgrade = pending,
                revertedContentKeys = emptySet(),
            )
            staged = stagePreCache(staged, intent.lease, 0L, effects, intent.atMs)
            return Transition(staged, effects)
        }

        val free = slots.firstOrNull { it.role == SlotRole.IDLE }
        if (free == null) {
            // Fixed pool exhausted (primary + watch + incoming): the current track
            // keeps playing — the crossfade is dropped with a diagnostic and the
            // epoch fence still advances.
            effects += DriverEffect.DroppedStaleEvent("CrossfadeStart dropped: no free slot in the fixed pool")
            return Transition(
                // Epoch adopted into the still-logical track: the aborted
                // crossfade must not fence out its own track's broker plans,
                // and the fence never rewinds.
                state.copy(
                    epoch = newEpoch,
                    slots = slots,
                    logicalTrack = state.logicalTrack?.copy(epoch = newEpoch),
                    crossfade = null,
                    pendingUpgrade = pending,
                ),
                effects,
            )
        }

        val incoming = free.copy(
            role = SlotRole.CROSSFADE_INCOMING,
            generation = free.generation + 1L,
            lease = intent.lease,
            playerState = SlotPlayerState.PREPARING,
            playWhenReady = state.attention.playWhenReady,
            gain = 0f,
            positionMs = 0L,
            hotSwapPromoted = false,
        )
        slots = replaceSlot(slots, incoming)
        effects += DriverEffect.ConfigureSlot(specOf(incoming, ownsDspSink = false))
        effects += DriverEffect.SeekSlot(incoming.slotId, 0L)
        crossfade = CrossfadePlan(
            lease = intent.lease,
            mediaId = intent.mediaId,
            queueIndex = intent.queueIndex,
            incomingSlotId = incoming.slotId,
            generation = incoming.generation,
            outgoingSlotId = readyPrimary.slotId,
            durationMs = intent.durationMs,
        )

        return Transition(
            state.copy(
                epoch = newEpoch,
                slots = slots,
                logicalTrack = logicalTrack,
                crossfade = crossfade,
                pendingUpgrade = pending,
                revertedContentKeys = emptySet(),
            ),
            effects,
        )
    }

    // ──────────────────────── Async callback plane ───────────────────────────

    /** Epoch-fenced entry point for S12 `StreamPlanEvent`s. */
    private fun reduceStreamPlanArrived(state: PlaybackEngineState, intent: EngineIntent.StreamPlanArrived): Transition {
        val event = intent.event
        if (event.epoch != state.epoch) {
            return dropped(state, "StreamPlanEvent (${event.name}) for stale epoch ${event.epoch.value}, current ${state.epoch.value}")
        }
        return when (event) {
            is StreamPlanEvent.InitialLease -> reduceInitialLease(state, event, intent.atMs)
            is StreamPlanEvent.UpgradeCandidateLease -> reduceUpgradeCandidate(state, event, intent.atMs)
            is StreamPlanEvent.ResolutionFailed -> reduceResolutionFailed(state, event)
        }
    }

    private val StreamPlanEvent.name: String
        get() = when (this) {
            is StreamPlanEvent.InitialLease -> "InitialLease"
            is StreamPlanEvent.UpgradeCandidateLease -> "UpgradeCandidateLease"
            is StreamPlanEvent.ResolutionFailed -> "ResolutionFailed"
        }

    private fun reduceInitialLease(state: PlaybackEngineState, event: StreamPlanEvent.InitialLease, atMs: Long): Transition {
        val track = state.logicalTrack
            ?: return dropped(state, "InitialLease without logical track")
        if (event.lease.mediaId != track.mediaId) {
            return dropped(state, "InitialLease for foreign media ${event.lease.mediaId}")
        }
        val primary = state.primarySlot
        if (primary != null && primary.playerState == SlotPlayerState.READY) {
            return dropped(state, "InitialLease while primary already serving")
        }
        if (state.slots.any { it.role == SlotRole.PRECACHE && it.lease?.mediaId == event.lease.mediaId }) {
            return dropped(state, "InitialLease already staged")
        }
        val effects = mutableListOf<DriverEffect>()
        val newState = stagePreCache(state, event.lease, track.startPositionMs, effects, atMs)
        return Transition(newState, effects)
    }

    /**
     * Hot-swap ticket acceptance (ADR-027 eligibility): current logical track,
     * READY + playing primary, one ticket at a time, never during a crossfade
     * or while the previous swap is still inside its `OUTGOING_WATCH` window.
     */
    private fun reduceUpgradeCandidate(
        state: PlaybackEngineState,
        event: StreamPlanEvent.UpgradeCandidateLease,
        atMs: Long,
    ): Transition {
        val track = state.logicalTrack
            ?: return dropped(state, "UpgradeCandidateLease without logical track")
        if (event.lease.mediaId != track.mediaId) {
            return dropped(state, "UpgradeCandidateLease for foreign media (next-track prefetch is not consumed here)")
        }
        val primary = state.primarySlot
            ?: return dropped(state, "UpgradeCandidateLease without primary")
        if (primary.playerState != SlotPlayerState.READY || !state.attention.playWhenReady) {
            return dropped(state, "UpgradeCandidateLease while primary not READY+playing")
        }
        if (state.pendingUpgrade != null) return dropped(state, "UpgradeCandidateLease while a ticket is already in flight")
        if (state.crossfade != null) return dropped(state, "UpgradeCandidateLease during crossfade")
        if (state.watch != null) return dropped(state, "UpgradeCandidateLease during OUTGOING_WATCH (primary unproven)")
        val primaryLease = primary.lease
            ?: return dropped(state, "UpgradeCandidateLease while primary holds no lease")
        val free = state.freeSlot
            ?: return dropped(state, "UpgradeCandidateLease dropped: fixed slot pool exhausted")
        // A key whose promotion already failed and reverted inside the watch
        // window is blacklisted for this logical instance: re-candidating it
        // would loop revert → re-upgrade → revert.
        if (event.lease.contentKey in state.revertedContentKeys) {
            return dropped(state, "UpgradeCandidateLease for previously reverted key ${event.lease.contentKey.cacheKey}")
        }

        val aligned = primary.positionMs
        val effects = mutableListOf<DriverEffect>()
        val staging = free.copy(
            role = SlotRole.HOT_SWAP_STAGING,
            generation = free.generation + 1L,
            lease = event.lease,
            playerState = SlotPlayerState.PREPARING,
            playWhenReady = true,
            gain = 0f,
            positionMs = aligned,
            hotSwapPromoted = false,
        )
        effects += DriverEffect.ConfigureSlot(specOf(staging, ownsDspSink = false))
        effects += DriverEffect.SeekSlot(staging.slotId, aligned)
        effects += DriverEffect.ArmTimer(
            EngineTimer.HotSwapPrepareTimer(staging.slotId),
            staging.generation,
            atMs + state.config.hotSwapPrepareBudgetMs,
        )
        val ticket = PendingUpgrade(
            lease = event.lease,
            stagingSlotId = staging.slotId,
            generation = staging.generation,
            previousKey = primaryLease.contentKey,
            armedAtMs = atMs,
            prepareAttempts = 1,
            phase = UpgradePhase.PREPARING,
            alignedPositionMs = aligned,
        )
        return Transition(
            state.copy(slots = replaceSlot(state.slots, staging), pendingUpgrade = ticket),
            effects,
        )
    }

    private fun reduceResolutionFailed(state: PlaybackEngineState, event: StreamPlanEvent.ResolutionFailed): Transition {
        val track = state.logicalTrack
            ?: return dropped(state, "ResolutionFailed without logical track")
        if (event.mediaId != track.mediaId) {
            return dropped(state, "ResolutionFailed for foreign media ${event.mediaId}")
        }
        val effects = mutableListOf<DriverEffect>()
        var slots = state.slots
        // Drop any PRECACHE staged for this unresolved instance.
        slots = slots.map {
            if (it.role == SlotRole.PRECACHE && it.lease?.mediaId == event.mediaId) released(it, effects) else it
        }
        var newState = state.copy(slots = slots)
        if (event.isTransient && track.resolveAttempts < state.config.maxResolveAttempts) {
            newState = newState.copy(
                logicalTrack = track.copy(resolveAttempts = track.resolveAttempts + 1),
            )
            effects += DriverEffect.ResolveStream(track.mediaId, track.epoch, ResolutionOrigin.FOREGROUND_PLAY)
        }
        // Terminal failure (or exhausted retries): nothing is staged, the quality
        // projection honestly reports no primary. The orchestrator decides the
        // next move; the contract deliberately has no failure domain event.
        return Transition(newState, effects)
    }

    // ── Driver callbacks ──

    private fun reduceSlotReady(state: PlaybackEngineState, intent: EngineIntent.SlotReady): Transition {
        val slot = state.slotOrNull(intent.slotId)
            ?: return dropped(state, "SlotReady for out-of-pool slot ${intent.slotId.index}")
        if (slot.generation != intent.generation || slot.role == SlotRole.IDLE) {
            return dropped(state, "SlotReady for stale generation ${intent.generation} on slot ${slot.slotId.index}, current ${slot.generation}")
        }
        return when (slot.role) {
            SlotRole.PRECACHE -> promoteFreshLoad(state, slot, intent.positionMs, effects = mutableListOf())
            SlotRole.HOT_SWAP_STAGING -> beginHotSwapRamp(state, slot, intent.positionMs, intent.atMs)
            SlotRole.CROSSFADE_INCOMING -> onIncomingReady(state, slot, intent.positionMs, intent.atMs)
            SlotRole.PRIMARY -> {
                // Adopt the driver's authoritative position and re-publish the
                // spec so engine/driver volume+playWhenReady models reconverge
                // (a duplicate READY previously rewound silently, no effects).
                val updated = slot.copy(playerState = SlotPlayerState.READY, positionMs = intent.positionMs)
                val newState = state.copy(slots = replaceSlot(state.slots, updated))
                Transition(
                    newState,
                    listOf(DriverEffect.ConfigureSlot(specOf(updated, ownsDspSink = newState.isLeaseOwner(updated)))),
                )
            }

            SlotRole.OUTGOING_WATCH -> dropped(state, "SlotReady on paused OUTGOING_WATCH slot")
            SlotRole.IDLE -> dropped(state, "SlotReady for IDLE slot") // unreachable: fenced above
        }
    }

    /**
     * `PRECACHE -> PRIMARY` promotion of a fresh logical track: every other
     * non-IDLE slot is released **in the same transition** in which the audio
     * lease is granted — there is no frame where two topologies could own the
     * DSP sink (#606).
     */
    private fun promoteFreshLoad(
        state: PlaybackEngineState,
        slot: SlotRuntimeState,
        readyPositionMs: Long,
        effects: MutableList<DriverEffect>,
    ): Transition {
        var slots = state.slots.map {
            if (it.slotId != slot.slotId && it.role != SlotRole.IDLE) released(it, effects) else it
        }
        val promoted = slot.copy(
            role = SlotRole.PRIMARY,
            playerState = SlotPlayerState.READY,
            positionMs = readyPositionMs,
            playWhenReady = state.attention.playWhenReady,
            gain = state.effectiveGain(),
            hotSwapPromoted = false,
        )
        slots = replaceSlot(slots, promoted)
        effects += DriverEffect.CancelTimer(EngineTimer.PrecachePrepareTimer(promoted.slotId))
        var watch = state.watch
        if (watch != null && slots[watch.slotId.index].role == SlotRole.IDLE) {
            // The release-all above swept the watched slot: retire the watch too.
            effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
            watch = null
        }
        // A fresh load supersedes every in-flight plan from the previous
        // instance: their slots were swept above, so clear ticket/crossfade
        // and disarm their timers — an orphan ticket would block all future
        // upgrade candidates forever.
        state.pendingUpgrade?.let { ticket ->
            if (ticket.phase == UpgradePhase.PREPARING) {
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(ticket.stagingSlotId))
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            }
        }
        if (state.crossfade != null) {
            effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
        }
        val lease = AudioOutputLease(promoted.slotId, state.config.audioSessionId, ownsDspSink = true)
        effects += DriverEffect.ApplyAudioLease(lease)
        effects += DriverEffect.ConfigureSlot(specOf(promoted, ownsDspSink = true))
        state.logicalTrack?.let {
            effects += DriverEffect.EmitDomainEvent(
                PlaybackDomainEvent.LogicalTrackChanged(
                    epoch = it.epoch,
                    mediaId = it.mediaId,
                    queueIndex = it.queueIndex,
                    reason = it.reason,
                ),
            )
        }
        return Transition(
            state.copy(
                slots = slots,
                audioLease = lease,
                watch = watch,
                pendingUpgrade = null,
                crossfade = null,
            ),
            effects,
        )
    }

    /**
     * Staging reported READY: start the ~125 ms gain ramp (#575) — the old
     * primary keeps playing at full gain and owns the lease throughout, so the
     * invariant `PRIMARY holds the lease & non-zero gain when READY` holds at
     * every frame of the handoff. [EngineIntent.HotSwapCommit] lands at the
     * ramp end.
     */
    private fun beginHotSwapRamp(
        state: PlaybackEngineState,
        slot: SlotRuntimeState,
        readyPositionMs: Long,
        atMs: Long,
    ): Transition {
        val ticket = state.pendingUpgrade
        if (ticket == null || ticket.phase != UpgradePhase.PREPARING || ticket.stagingSlotId != slot.slotId) {
            return dropped(state, "SlotReady on staging without a PREPARING ticket")
        }
        val effects = mutableListOf<DriverEffect>()
        // The prepare budget is spent: disarm it so a late timeout cannot
        // fail a staging slot that is already ramping.
        effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(slot.slotId))
        // Alignment recheck (#663): the staging slot was seeked once at ticket
        // acceptance; if it drifted from the live primary position, re-seek
        // under the ramp (legacy #575 behaviour) instead of committing stale.
        val aligned = state.primarySlot?.positionMs ?: readyPositionMs
        val ready = slot.copy(playerState = SlotPlayerState.READY, positionMs = aligned)
        if (aligned != readyPositionMs) {
            effects += DriverEffect.SeekSlot(slot.slotId, aligned)
        }
        // Ramp to the *effective* gain: a ducked staging slot must not ramp to
        // full volume over the ducked primary.
        effects += DriverEffect.RampGain(
            slot.slotId,
            fromGain = 0f,
            toGain = state.effectiveGain(),
            durationMs = state.config.hotSwapRampMs,
        )
        effects += DriverEffect.ArmTimer(
            EngineTimer.HotSwapRampTimer,
            slot.generation,
            atMs + state.config.hotSwapRampMs,
        )
        return Transition(state.copy(slots = replaceSlot(state.slots, ready)), effects)
    }

    private fun onIncomingReady(
        state: PlaybackEngineState,
        slot: SlotRuntimeState,
        readyPositionMs: Long,
        atMs: Long,
    ): Transition {
        val plan = state.crossfade
            ?: return dropped(state, "SlotReady on CROSSFADE_INCOMING without a crossfade plan")
        if (plan.incomingSlotId != slot.slotId || plan.generation != slot.generation) {
            return dropped(state, "SlotReady on CROSSFADE_INCOMING for a stale plan generation")
        }
        val effects = mutableListOf<DriverEffect>()

        if (plan.startedAtMs != null) {
            // Fade already in flight; a redundant READY re-confirmation is fenced.
            return dropped(state, "SlotReady on CROSSFADE_INCOMING after fade started")
        }
        val incoming = slot.copy(playerState = SlotPlayerState.READY, positionMs = readyPositionMs)
        effects += DriverEffect.ConfigureSlot(specOf(incoming, ownsDspSink = false))
        effects += DriverEffect.ArmTimer(
            EngineTimer.CrossfadeFadeTimer,
            incoming.generation,
            atMs + state.config.crossfadeTickMs,
        )
        return Transition(
            state.copy(slots = replaceSlot(state.slots, incoming), crossfade = plan.copy(startedAtMs = atMs)),
            effects,
        )
    }

    /**
     * Generation-fenced driver failure. The role decides the recovery:
     *  - `PRIMARY` inside the watch window → immediate revert to the watched
     *    slot at the failed position (#575);
     *  - `HOT_SWAP_STAGING` → bounded retry, then ticket expiry;
     *  - `CROSSFADE_INCOMING` → cancel the crossfade, the old primary keeps playing;
     *  - `OUTGOING_WATCH` → release the watched slot early, the new primary keeps serving.
     */
    private fun reduceSlotError(state: PlaybackEngineState, intent: EngineIntent.SlotError): Transition {
        val slot = state.slotOrNull(intent.slotId)
            ?: return dropped(state, "SlotError for out-of-pool slot ${intent.slotId.index}")
        if (slot.generation != intent.generation || slot.role == SlotRole.IDLE) {
            return dropped(state, "SlotError for stale generation ${intent.generation} on slot ${slot.slotId.index}, current ${slot.generation}")
        }
        return when (slot.role) {
            SlotRole.PRIMARY -> {
                val watch = state.watch
                // Revert only strictly inside the window: an error timestamped at
                // or past watch.untilMs must never resurrect a slot the spec
                // says is released for good — inbox order must not decide this.
                if (watch != null && intent.atMs < watch.untilMs) {
                    revertFromWatch(state, watch, slot, intent)
                } else {
                    val effects = mutableListOf<DriverEffect>()
                    var slots = replaceSlot(state.slots, released(slot, effects))
                    // The upgrade ticket belongs to the dead logical instance:
                    // tear it down so the staging slot can never be orphaned.
                    state.pendingUpgrade?.let { ticket ->
                        if (ticket.phase == UpgradePhase.PREPARING) {
                            slots = releaseSlotIn(slots, ticket.stagingSlotId, effects)
                            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(ticket.stagingSlotId))
                            effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
                        }
                    }
                    // An in-flight crossfade dies with its outgoing primary:
                    // release the incoming slot and disarm the fade timer, or
                    // it strands PREPARING forever and rejects all upgrades.
                    state.crossfade?.let { plan ->
                        slots = releaseSlotIn(slots, plan.incomingSlotId, effects)
                        effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
                    }
                    // Window already expired (WatchElapsed lost the race): the
                    // watched slot is released for good below, never reverted to.
                    if (watch != null) {
                        slots = releaseSlotIn(slots, watch.slotId, effects)
                        effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
                    }
                    effects += DriverEffect.ApplyAudioLease(null)
                    Transition(
                        state.copy(
                            slots = slots,
                            audioLease = null,
                            pendingUpgrade = null,
                            crossfade = null,
                            watch = null,
                        ),
                        effects,
                    )
                }
            }

            SlotRole.OUTGOING_WATCH -> {
                val effects = mutableListOf<DriverEffect>()
                val slots = replaceSlot(state.slots, released(slot, effects))
                effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
                Transition(state.copy(slots = slots, watch = null), effects)
            }

            SlotRole.HOT_SWAP_STAGING -> reduceStagingFailure(
                state = state,
                slotId = intent.slotId,
                generation = intent.generation,
                error = intent.error,
                failedPositionMs = intent.positionMs,
                atMs = intent.atMs,
            )

            SlotRole.CROSSFADE_INCOMING -> {
                val effects = mutableListOf<DriverEffect>()
                var slots = state.slots
                slots = replaceSlot(slots, released(slot, effects))
                effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
                // Mid-fade failure: restore the outgoing primary's gain (it was
                // faded toward zero; leaving it there strands it near-silent).
                state.crossfade?.outgoingSlotId?.let { outId ->
                    val outgoing = slots.firstOrNull { it.slotId == outId && it.role == SlotRole.PRIMARY }
                    if (outgoing != null) {
                        val restored = outgoing.copy(gain = state.effectiveGain())
                        slots = replaceSlot(slots, restored)
                        effects += DriverEffect.ConfigureSlot(
                            specOf(restored, ownsDspSink = state.isLeaseOwner(restored)),
                        )
                    }
                }
                Transition(
                    state.copy(
                        slots = slots,
                        crossfade = null,
                        // Aborted crossfade: adopt its epoch into the still-
                        // logical outgoing track (see reduceSeek).
                        logicalTrack = state.logicalTrack?.copy(epoch = state.epoch),
                    ),
                    effects,
                )
            }

            SlotRole.PRECACHE -> precacheFailure(state, slot)

            SlotRole.IDLE -> dropped(state, "SlotError for IDLE slot") // unreachable: fenced above
        }
    }

    /**
     * A fresh-load slot died (driver error or prepare watchdog): release it and
     * re-resolve within the same bounded budget [reduceResolutionFailed] uses,
     * then fail honestly (expiry-class driver errors land here).
     */
    private fun precacheFailure(state: PlaybackEngineState, slot: SlotRuntimeState): Transition {
        val effects = mutableListOf<DriverEffect>()
        val slots = replaceSlot(state.slots, released(slot, effects))
        effects += DriverEffect.CancelTimer(EngineTimer.PrecachePrepareTimer(slot.slotId))
        val track = state.logicalTrack
        var logicalTrack = track
        if (track != null && track.resolveAttempts < state.config.maxResolveAttempts) {
            logicalTrack = track.copy(resolveAttempts = track.resolveAttempts + 1)
            effects += DriverEffect.ResolveStream(
                track.mediaId,
                track.epoch,
                ResolutionOrigin.FOREGROUND_PLAY,
            )
        }
        return Transition(state.copy(slots = slots, logicalTrack = logicalTrack), effects)
    }

    /** PRECACHE watchdog: still PREPARING after the budget — same recovery as a driver error. */
    private fun reducePrecachePrepareTimeout(state: PlaybackEngineState, intent: EngineIntent.PrecachePrepareTimeout): Transition {
        val slot = state.slotOrNull(intent.slotId)
            ?: return dropped(state, "PrecachePrepareTimeout for out-of-pool slot ${intent.slotId.index}")
        if (slot.generation != intent.generation || slot.role != SlotRole.PRECACHE || slot.playerState != SlotPlayerState.PREPARING) {
            return dropped(state, "PrecachePrepareTimeout for stale slot ${intent.slotId.index}")
        }
        return precacheFailure(state, slot)
    }

    /**
     * #575 revert: the watched slot becomes `PRIMARY` again **in the same
     * transition** the failed slot is released, the audio lease moves back
     * atomically and the watched player seeks to the failed position.
     *
     * The epoch DOES advance (contract: "recovery revert" increments, see
     * `StreamPlan.kt`): the failed promotion's instance is fenced off, so an
     * in-flight upgrade candidate for the failed key arrives stale and dies
     * at the broker fence — and the key is additionally blacklisted for this
     * logical track (`revertedContentKeys`) so a fresh candidate cannot loop
     * revert → re-upgrade → revert. No `LogicalTrackChanged` is emitted — the
     * listener never changed track, so scrobble/history/Discord RPC must not
     * restart; only the `ActivePlaybackQuality` projection flips back.
     */
    private fun revertFromWatch(
        state: PlaybackEngineState,
        watch: OutgoingWatch,
        failed: SlotRuntimeState,
        intent: EngineIntent.SlotError,
    ): Transition {
        val effects = mutableListOf<DriverEffect>()
        val watched = state.slot(watch.slotId)
        val restored = watched.copy(
            role = SlotRole.PRIMARY,
            playWhenReady = state.attention.playWhenReady,
            gain = state.effectiveGain(),
            positionMs = intent.positionMs,
            hotSwapPromoted = false,
        )
        var slots = replaceSlot(state.slots, restored)
        slots = replaceSlot(slots, released(failed, effects))
        val lease = AudioOutputLease(restored.slotId, state.config.audioSessionId, ownsDspSink = true)
        effects += DriverEffect.ApplyAudioLease(lease)
        effects += DriverEffect.ConfigureSlot(specOf(restored, ownsDspSink = true))
        effects += DriverEffect.SeekSlot(restored.slotId, intent.positionMs)
        effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
        val newEpoch = state.epoch.next()
        val revertedKey = failed.lease?.contentKey
        return Transition(
            state.copy(
                epoch = newEpoch,
                slots = slots,
                audioLease = lease,
                watch = null,
                pendingUpgrade = null,
                logicalTrack = state.logicalTrack?.copy(epoch = newEpoch),
                revertedContentKeys =
                    if (revertedKey != null) state.revertedContentKeys + revertedKey else state.revertedContentKeys,
            ),
            effects,
        )
    }

    /** Staging prepare failed or timed out: one bounded retry (ADR-027), then the ticket dies. */
    private fun reduceStagingFailure(
        state: PlaybackEngineState,
        slotId: SlotId,
        generation: Long,
        error: String,
        failedPositionMs: Long,
        atMs: Long,
    ): Transition {
        val slot = state.slotOrNull(slotId)
            ?: return dropped(state, "staging failure for out-of-pool slot ${slotId.index}")
        if (slot.generation != generation || slot.role != SlotRole.HOT_SWAP_STAGING) {
            return dropped(state, "staging failure for stale generation $generation on slot ${slot.slotId.index}, current ${slot.generation}")
        }
        val effects = mutableListOf<DriverEffect>()
        var slots = replaceSlot(state.slots, released(slot, effects))
        effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(slotId))
        effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)

        val ticket = state.pendingUpgrade
        val primary = state.primarySlot
        if (ticket == null || ticket.phase != UpgradePhase.PREPARING || primary == null) {
            return Transition(state.copy(slots = slots, pendingUpgrade = null), effects)
        }
        if (ticket.prepareAttempts >= state.config.hotSwapMaxPrepareAttempts || primary.playerState != SlotPlayerState.READY || !state.attention.playWhenReady) {
            // Ticket expired (or primary no longer eligible) — the badge falls back honestly.
            return Transition(state.copy(slots = slots, pendingUpgrade = null), effects)
        }
        // Bounded retry: re-stage on the freed slot, aligned to the live position.
        val free = slots.firstOrNull { it.slotId == slotId && it.role == SlotRole.IDLE }
            ?: slots.firstOrNull { it.role == SlotRole.IDLE }
            ?: return Transition(state.copy(slots = slots, pendingUpgrade = null), effects)
        val aligned = primary.positionMs
        val staging = free.copy(
            role = SlotRole.HOT_SWAP_STAGING,
            generation = free.generation + 1L,
            lease = ticket.lease,
            playerState = SlotPlayerState.PREPARING,
            playWhenReady = true,
            gain = 0f,
            positionMs = aligned,
            lastError = error,
            hotSwapPromoted = false,
        )
        slots = replaceSlot(slots, staging)
        effects += DriverEffect.ConfigureSlot(specOf(staging, ownsDspSink = false))
        effects += DriverEffect.SeekSlot(staging.slotId, aligned)
        effects += DriverEffect.ArmTimer(
            EngineTimer.HotSwapPrepareTimer(staging.slotId),
            staging.generation,
            atMs + state.config.hotSwapPrepareBudgetMs,
        )
        val retried = ticket.copy(
            stagingSlotId = staging.slotId,
            generation = staging.generation,
            prepareAttempts = ticket.prepareAttempts + 1,
            alignedPositionMs = aligned,
        )
        return Transition(state.copy(slots = slots, pendingUpgrade = retried), effects)
    }

    private fun reduceSlotPositionUpdate(state: PlaybackEngineState, intent: EngineIntent.SlotPositionUpdate): Transition {
        val slot = state.slotOrNull(intent.slotId)
            ?: return dropped(state, "SlotPositionUpdate for out-of-pool slot ${intent.slotId.index}")
        if (slot.generation != intent.generation || slot.role == SlotRole.IDLE) {
            return dropped(state, "SlotPositionUpdate for stale generation ${intent.generation} on slot ${slot.slotId.index}, current ${slot.generation}")
        }
        val updated = slot.copy(positionMs = intent.positionMs)
        var newState = state.copy(slots = replaceSlot(state.slots, updated))
        val effects = mutableListOf<DriverEffect>()
        if (updated.role == SlotRole.PRIMARY) {
            // ADR-027 re-evaluation point: an ARMED ticket re-stages once the primary is READY+playing.
            newState = maybeRestageUpgrade(newState, effects, intent.atMs)
        }
        return Transition(newState, effects)
    }

    /**
     * Natural media completion (driver ENDED report). A PRIMARY end is NOT a
     * failure: no watch-revert (the track is simply over), the served slot and
     * lease are released and any in-flight upgrade/crossfade/watch plans for
     * the dead instance are torn down. Non-primary ends reuse the matching
     * [SlotError] recovery (staging retry, incoming cancel, precache retry).
     */
    private fun reduceSlotEnded(state: PlaybackEngineState, intent: EngineIntent.SlotEnded): Transition {
        val slot = state.slotOrNull(intent.slotId)
            ?: return dropped(state, "SlotEnded for out-of-pool slot ${intent.slotId.index}")
        if (slot.generation != intent.generation || slot.role == SlotRole.IDLE) {
            return dropped(state, "SlotEnded for stale generation ${intent.generation} on slot ${slot.slotId.index}, current ${slot.generation}")
        }
        if (slot.role != SlotRole.PRIMARY) {
            return reduceSlotError(
                state,
                EngineIntent.SlotError(intent.slotId, intent.generation, "ended before ready", intent.positionMs, intent.atMs),
            )
        }
        val effects = mutableListOf<DriverEffect>()
        var slots = replaceSlot(state.slots, released(slot, effects))
        state.pendingUpgrade?.let { ticket ->
            if (ticket.phase == UpgradePhase.PREPARING) {
                slots = releaseSlotIn(slots, ticket.stagingSlotId, effects)
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(ticket.stagingSlotId))
                effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
            }
        }
        state.crossfade?.let { plan ->
            slots = releaseSlotIn(slots, plan.incomingSlotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.CrossfadeFadeTimer)
        }
        state.watch?.let { watch ->
            slots = releaseSlotIn(slots, watch.slotId, effects)
            effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
        }
        effects += DriverEffect.ApplyAudioLease(null)
        return Transition(
            state.copy(
                slots = slots,
                audioLease = null,
                pendingUpgrade = null,
                crossfade = null,
                watch = null,
            ),
            effects,
        )
    }

    // ──────────────────────── Virtual-time timer plane ───────────────────────

    /**
     * Crossfade cadence tick: both slots' gains interpolate toward the
     * inversion point; the final tick commits the swap — the incoming slot
     * becomes `PRIMARY`, takes the audio lease and emits exactly one
     * `LogicalTrackChanged(AUTO_ADVANCE)`.
     */
    private fun reduceFadeTick(state: PlaybackEngineState, intent: EngineIntent.FadeTick): Transition {
        val plan = state.crossfade
            ?: return dropped(state, "FadeTick without a crossfade plan")
        if (plan.startedAtMs == null) {
            return dropped(state, "FadeTick before the fade started")
        }
        val incoming = state.slot(plan.incomingSlotId)
        if (incoming.role != SlotRole.CROSSFADE_INCOMING || incoming.generation != plan.generation) {
            return dropped(state, "FadeTick for a stale incoming generation")
        }
        val effects = mutableListOf<DriverEffect>()
        val progress = ((intent.atMs - plan.startedAtMs).toFloat() / plan.durationMs).coerceIn(0f, 1f)

        if (progress >= 1f) {
            // Commit: the incoming slot becomes PRIMARY and EVERY other live
            // slot is released in the same transition — not just the plan's
            // outgoing — so a single PRIMARY holds by construction even if the
            // fade plan outlived one of its parties (chaos hardening).
            var slots = state.slots.map {
                if (it.slotId != incoming.slotId && it.role != SlotRole.IDLE) released(it, effects) else it
            }
            val promoted = incoming.copy(
                role = SlotRole.PRIMARY,
                playerState = SlotPlayerState.READY,
                playWhenReady = state.attention.playWhenReady,
                gain = state.effectiveGain(),
                hotSwapPromoted = false,
            )
            slots = replaceSlot(slots, promoted)
            var watch = state.watch
            if (watch != null && slots[watch.slotId.index].role == SlotRole.IDLE) {
                effects += DriverEffect.CancelTimer(EngineTimer.OutgoingWatchTimer)
                watch = null
            }
            val lease = AudioOutputLease(promoted.slotId, state.config.audioSessionId, ownsDspSink = true)
            effects += DriverEffect.ApplyAudioLease(lease)
            effects += DriverEffect.ConfigureSlot(specOf(promoted, ownsDspSink = true))
            effects += DriverEffect.EmitDomainEvent(
                PlaybackDomainEvent.LogicalTrackChanged(
                    epoch = state.epoch,
                    mediaId = plan.mediaId,
                    queueIndex = plan.queueIndex,
                    reason = TrackChangeReason.AUTO_ADVANCE,
                ),
            )
            return Transition(
                state.copy(
                    slots = slots,
                    audioLease = lease,
                    logicalTrack = LogicalTrackState(
                        epoch = state.epoch,
                        mediaId = plan.mediaId,
                        queueIndex = plan.queueIndex,
                        reason = TrackChangeReason.AUTO_ADVANCE,
                    ),
                    crossfade = null,
                    watch = watch,
                ),
                effects,
            )
        }

        // Duck scales the whole fade (never an un-ducked incoming over a ducked
        // primary); tick specs follow the attention state, never forced playing.
        val duckFactor = if (state.attention.ducked) state.config.duckGain else 1f
        val incomingGain = progress * duckFactor
        val outgoingGain = (1f - progress) * duckFactor
        var slots = replaceSlot(state.slots, incoming.copy(gain = incomingGain))
        effects += DriverEffect.ConfigureSlot(
            specOf(
                incoming.copy(gain = incomingGain),
                ownsDspSink = false,
                playWhenReady = state.attention.playWhenReady,
            ),
        )
        plan.outgoingSlotId?.let {
            val outgoing = state.slot(it)
            if (outgoing.role == SlotRole.PRIMARY) {
                slots = replaceSlot(slots, outgoing.copy(gain = outgoingGain))
                effects += DriverEffect.ConfigureSlot(
                    specOf(outgoing.copy(gain = outgoingGain), ownsDspSink = state.isLeaseOwner(outgoing)),
                )
            }
        }
        effects += DriverEffect.ArmTimer(
            EngineTimer.CrossfadeFadeTimer,
            plan.generation,
            intent.atMs + state.config.crossfadeTickMs,
        )
        return Transition(state.copy(slots = slots, crossfade = plan), effects)
    }

    /**
     * Zero-gap hot-swap promotion (#575 / issue #649): staging ramps audibly
     * under the old primary, then in ONE atomic transition the staging slot
     * becomes `PRIMARY` (taking the single audio lease) and the old primary is
     * demoted to a paused, muted `OUTGOING_WATCH` for the 10 s window. Emits
     * `StreamQualityUpgraded` — never `LogicalTrackChanged`.
     */
    private fun reduceHotSwapCommit(state: PlaybackEngineState, intent: EngineIntent.HotSwapCommit): Transition {
        val ticket = state.pendingUpgrade
            ?: return dropped(state, "HotSwapCommit without a ticket")
        if (ticket.phase != UpgradePhase.PREPARING) {
            return dropped(state, "HotSwapCommit while the ticket is parked ARMED")
        }
        val staging = state.slot(ticket.stagingSlotId)
        if (staging.role != SlotRole.HOT_SWAP_STAGING || staging.generation != ticket.generation) {
            return dropped(state, "HotSwapCommit for a stale staging slot")
        }
        // Never promote a still-PREPARING staging slot (a leaked ramp timer
        // re-firing after a retry used to force-READY it here).
        if (staging.playerState != SlotPlayerState.READY) {
            return dropped(state, "HotSwapCommit while staging is ${staging.playerState}, not READY")
        }
        val primary = state.primarySlot
            ?: return dropped(state, "HotSwapCommit without a primary")
        val track = state.logicalTrack
            ?: return dropped(state, "HotSwapCommit without a logical track")

        val effects = mutableListOf<DriverEffect>()
        val promoted = staging.copy(
            role = SlotRole.PRIMARY,
            playerState = SlotPlayerState.READY,
            playWhenReady = state.attention.playWhenReady,
            gain = state.effectiveGain(),
            hotSwapPromoted = true,
        )
        val watched = primary.copy(role = SlotRole.OUTGOING_WATCH, playWhenReady = false, gain = 0f)
        val slots = replaceSlot(replaceSlot(state.slots, promoted), watched)
        val lease = AudioOutputLease(promoted.slotId, state.config.audioSessionId, ownsDspSink = true)
        val watchUntilMs = intent.atMs + state.config.outgoingWatchWindowMs

        effects += DriverEffect.CancelTimer(EngineTimer.HotSwapPrepareTimer(staging.slotId))
        effects += DriverEffect.CancelTimer(EngineTimer.HotSwapRampTimer)
        // Demote-before-lease (sibling order): the outgoing slot's muted spec
        // lands before the lease moves, so no frame shows two owners.
        effects += DriverEffect.ConfigureSlot(specOf(watched, ownsDspSink = false))
        effects += DriverEffect.ApplyAudioLease(lease)
        effects += DriverEffect.ConfigureSlot(specOf(promoted, ownsDspSink = true))
        // Zero-gap alignment at commit: the primary kept playing through the
        // ramp, so seek the promoted slot to its live position, not the
        // position captured when the ramp began.
        effects += DriverEffect.SeekSlot(promoted.slotId, primary.positionMs)
        effects += DriverEffect.ArmTimer(EngineTimer.OutgoingWatchTimer, watched.generation, watchUntilMs)
        effects += DriverEffect.EmitDomainEvent(
            PlaybackDomainEvent.StreamQualityUpgraded(
                epoch = track.epoch,
                mediaId = track.mediaId,
                previousKey = ticket.previousKey,
                newKey = ticket.lease.contentKey,
                verifiedBitrateBps = ticket.lease.format.bitrateBps,
            ),
        )
        return Transition(
            state.copy(
                slots = slots,
                audioLease = lease,
                pendingUpgrade = null,
                watch = OutgoingWatch(slotId = watched.slotId, untilMs = watchUntilMs),
            ),
            effects,
        )
    }

    /**
     * The 10 s `OUTGOING_WATCH` boundary (#575): at `t+10.0s` the watched slot
     * is released for good — a later failure of the promoted primary can no
     * longer revert (revert only happens strictly inside the window).
     */
    private fun reduceWatchElapsed(state: PlaybackEngineState, intent: EngineIntent.WatchElapsed): Transition {
        val watch = state.watch ?: return dropped(state, "WatchElapsed without an active watch")
        if (intent.atMs < watch.untilMs) {
            return dropped(state, "WatchElapsed at ${intent.atMs} before window end ${watch.untilMs}")
        }
        val effects = mutableListOf<DriverEffect>()
        val slots = releaseSlotIn(state.slots, watch.slotId, effects)
        return Transition(state.copy(slots = slots, watch = null), effects)
    }

    // ─────────────────────────────── helpers ────────────────────────────────

    /**
     * Re-stages a parked (`ARMED`) upgrade ticket: ADR-027's re-evaluation on
     * play / seek-settle / READY. The re-stage does not consume the retry
     * budget; the prepare timer is re-armed.
     */
    private fun maybeRestageUpgrade(
        state: PlaybackEngineState,
        effects: MutableList<DriverEffect>,
        atMs: Long,
    ): PlaybackEngineState {
        val ticket = state.pendingUpgrade ?: return state
        if (ticket.phase != UpgradePhase.ARMED) return state
        // Never re-stage while a crossfade is in flight — the hot-swap commit
        // would fight the fade for the PRIMARY role.
        if (state.crossfade != null) return state
        val primary = state.primarySlot ?: return state
        if (primary.playerState != SlotPlayerState.READY || !state.attention.playWhenReady) return state
        val free = state.freeSlot ?: return state
        val aligned = primary.positionMs
        val staging = free.copy(
            role = SlotRole.HOT_SWAP_STAGING,
            generation = free.generation + 1L,
            lease = ticket.lease,
            playerState = SlotPlayerState.PREPARING,
            playWhenReady = true,
            gain = 0f,
            positionMs = aligned,
            hotSwapPromoted = false,
        )
        effects += DriverEffect.ConfigureSlot(specOf(staging, ownsDspSink = false))
        effects += DriverEffect.SeekSlot(staging.slotId, aligned)
        effects += DriverEffect.ArmTimer(
            EngineTimer.HotSwapPrepareTimer(staging.slotId),
            staging.generation,
            atMs + state.config.hotSwapPrepareBudgetMs,
        )
        return state.copy(
            slots = replaceSlot(state.slots, staging),
            pendingUpgrade = ticket.copy(
                phase = UpgradePhase.PREPARING,
                stagingSlotId = staging.slotId,
                generation = staging.generation,
                alignedPositionMs = aligned,
            ),
        )
    }

    /** Stage a fresh logical track's lease on a free `PRECACHE` slot. */
    private fun stagePreCache(
        state: PlaybackEngineState,
        lease: StreamLease,
        positionMs: Long,
        effects: MutableList<DriverEffect>,
        atMs: Long,
    ): PlaybackEngineState {
        val free = state.freeSlot
            ?: // Unreachable after a full teardown (pool has >= 2 slots and nothing else is live).
            return state
        val staged = free.copy(
            role = SlotRole.PRECACHE,
            generation = free.generation + 1L,
            lease = lease,
            playerState = SlotPlayerState.PREPARING,
            playWhenReady = true,
            gain = 0f,
            positionMs = positionMs,
            hotSwapPromoted = false,
        )
        effects += DriverEffect.ConfigureSlot(specOf(staged, ownsDspSink = false))
        effects += DriverEffect.SeekSlot(staged.slotId, positionMs)
        // Prepare watchdog (#663): a load that never reports READY (driver
        // stall, silent load failure) retries resolution instead of hanging.
        effects += DriverEffect.ArmTimer(
            EngineTimer.PrecachePrepareTimer(staged.slotId),
            staged.generation,
            atMs + state.config.precachePrepareBudgetMs,
        )
        return state.copy(slots = replaceSlot(state.slots, staged))
    }

    /** Build the declarative reconcile spec for a slot (contract-enforced invariants). */
    private fun specOf(
        slot: SlotRuntimeState,
        ownsDspSink: Boolean,
        volume: Float = slot.gain,
        playWhenReady: Boolean = slot.playWhenReady,
    ): SlotTargetSpec = SlotTargetSpec(
        slotId = slot.slotId,
        role = slot.role,
        lease = slot.lease,
        playWhenReady = playWhenReady,
        volume = volume,
        ownsDspSink = ownsDspSink,
        generation = slot.generation,
    )

    /** Return the slot's IDLE form (generation bumped to fence late callbacks) plus its release spec effect. */
    private fun released(slot: SlotRuntimeState, effects: MutableList<DriverEffect>): SlotRuntimeState {
        val idle = slot.copy(
            role = SlotRole.IDLE,
            generation = slot.generation + 1L,
            lease = null,
            playerState = SlotPlayerState.IDLE,
            playWhenReady = false,
            gain = 0f,
            positionMs = 0L,
            hotSwapPromoted = false,
            lastError = null,
        )
        effects += DriverEffect.ConfigureSlot(specOf(idle, ownsDspSink = false))
        return idle
    }

    private fun releaseSlotIn(
        slots: List<SlotRuntimeState>,
        slotId: SlotId,
        effects: MutableList<DriverEffect>,
    ): List<SlotRuntimeState> = slots.map { if (it.slotId == slotId) released(it, effects) else it }

    private fun replaceSlot(slots: List<SlotRuntimeState>, slot: SlotRuntimeState): List<SlotRuntimeState> =
        slots.map { if (it.slotId == slot.slotId) slot else it }

    private fun PlaybackEngineState.isLeaseOwner(slot: SlotRuntimeState): Boolean =
        audioLease?.ownerSlot == slot.slotId

    private fun dropped(state: PlaybackEngineState, description: String): Transition =
        Transition(
            state.copy(droppedStaleEvents = state.droppedStaleEvents + 1),
            listOf(DriverEffect.DroppedStaleEvent(description)),
        )
}
