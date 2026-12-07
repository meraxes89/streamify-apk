package com.streamify.brain.pillar4

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArousalNudge
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DeferScope
import com.streamify.brain.api.FamiliarityNudge
import com.streamify.brain.api.FeedDensityTier
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SessionSteeringState
import com.streamify.brain.api.ShelfFramingKey
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.VocalNudge

data class DeferredTrackEntry(
    val trackId: String,
    val expiresAtEpochMs: Long,
    val scope: DeferScope,
    val spaceAtDefer: AcousticSpace,
)

/**
 * Ephemeral in-memory registry for reversible session/day deferrals (`Not for right now`).
 * Never writes to `SignalLogPort`, `TasteSnapshot`, or permanent `TrackVetoed` tables.
 */
internal class SessionMuteRegistry {
    private val deferred = LinkedHashMap<String, DeferredTrackEntry>()

    fun defer(
        trackId: String,
        scope: DeferScope,
        nowEpochMs: Long,
        currentSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
    ) {
        val ttlMs = when (scope) {
            DeferScope.CURRENT_SESSION -> TWO_HOURS_MS
            DeferScope.TODAY, DeferScope.THIS_SPACE_TODAY -> TWENTY_FOUR_HOURS_MS
        }
        deferred[trackId] = DeferredTrackEntry(
            trackId = trackId,
            expiresAtEpochMs = nowEpochMs + ttlMs,
            scope = scope,
            spaceAtDefer = currentSpace,
        )
        while (deferred.size > MAX_ENTRIES) {
            val eldest = deferred.keys.firstOrNull() ?: break
            deferred.remove(eldest)
        }
    }

    fun undefer(trackIds: Set<String>) {
        trackIds.forEach { deferred.remove(it) }
    }

    fun clearSessionOnly() {
        val it = deferred.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.scope == DeferScope.CURRENT_SESSION) it.remove()
        }
    }

    fun isDeferred(
        trackId: String,
        nowEpochMs: Long,
        currentSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
    ): Boolean {
        val entry = deferred[trackId] ?: return false
        if (nowEpochMs >= entry.expiresAtEpochMs) {
            deferred.remove(trackId)
            return false
        }
        if (entry.scope == DeferScope.THIS_SPACE_TODAY && entry.spaceAtDefer != currentSpace) {
            return false
        }
        return true
    }

    fun activeDeferredTrackIds(nowEpochMs: Long, currentSpace: AcousticSpace): Set<String> {
        val active = HashSet<String>()
        val it = deferred.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            if (nowEpochMs >= e.expiresAtEpochMs) {
                it.remove()
            } else if (e.scope != DeferScope.THIS_SPACE_TODAY || e.spaceAtDefer == currentSpace) {
                active.add(e.trackId)
            }
        }
        return active
    }

    companion object {
        private const val TWO_HOURS_MS = 2L * 3_600_000L
        private const val TWENTY_FOUR_HOURS_MS = 24L * 3_600_000L
        private const val MAX_ENTRIES = 256
    }
}

/**
 * Manages ephemeral session micro-steering (`MORE_FAMILIAR`, `CALMER`, `LYRIC_FREE_ONLY`,
 * `"Room DJ"`) with a 45-minute half-life and zero `SignalLogPort`/`TasteModel` pollution.
 */
internal class SessionSteeringController {
    var state: SessionSteeringState = SessionSteeringState()
        private set

    val sessionMutes = SessionMuteRegistry()

    fun updateSteering(
        familiarity: FamiliarityNudge? = null,
        arousal: ArousalNudge? = null,
        vocal: VocalNudge? = null,
        nowEpochMs: Long,
    ): SessionSteeringState {
        state = state.copy(
            familiarity = familiarity ?: state.familiarity,
            arousal = arousal ?: state.arousal,
            vocal = vocal ?: state.vocal,
            updatedAtEpochMs = nowEpochMs,
        )
        return state
    }

    fun setRoomDj(enabled: Boolean, nowEpochMs: Long): SessionSteeringState {
        state = state.copy(roomDjModeActive = enabled, updatedAtEpochMs = nowEpochMs)
        return state
    }

    fun reset(nowEpochMs: Long): SessionSteeringState {
        state = SessionSteeringState(updatedAtEpochMs = nowEpochMs)
        return state
    }

    fun onSessionBoundary(nowEpochMs: Long) {
        sessionMutes.clearSessionOnly()
        state = SessionSteeringState(updatedAtEpochMs = nowEpochMs)
    }

    /** Decays nudges cleanly back to NEUTRAL after 2 half-lives (`>= 90 min`). */
    fun currentDecayedState(nowEpochMs: Long): SessionSteeringState {
        if (state.isDefault || state.updatedAtEpochMs <= 0L) return state
        val elapsedMs = (nowEpochMs - state.updatedAtEpochMs).coerceAtLeast(0L)
        if (elapsedMs >= NINETY_MINUTES_MS) {
            state = SessionSteeringState(updatedAtEpochMs = nowEpochMs)
        }
        return state
    }

    /** Applies ephemeral steering modulation to [SessionPolicyVector]. */
    fun applyToPolicy(
        base: SessionPolicyVector,
        nowEpochMs: Long,
    ): SessionPolicyVector {
        val active = currentDecayedState(nowEpochMs)
        if (active.isDefault) return base

        var novelty = base.noveltyBudget
        var strictness = base.acousticStrictness
        var breadth = base.crossDomainBreadth
        var slowBurn = base.slowBurnQuota

        when (active.familiarity) {
            FamiliarityNudge.MORE_FAMILIAR -> {
                novelty = 0.02f
                breadth = 0.0f
            }
            FamiliarityNudge.MORE_DISCOVERY -> {
                novelty = maxOf(novelty, 0.52f)
                breadth = maxOf(breadth, 0.45f)
                slowBurn = maxOf(slowBurn, 0.15f)
            }
            FamiliarityNudge.NEUTRAL -> Unit
        }
        if (active.roomDjModeActive) {
            novelty = 0.22f
            strictness = maxOf(strictness, 0.65f)
            breadth = minOf(breadth, 0.20f)
        }
        return base.copy(
            noveltyBudget = novelty.coerceIn(0.01f, 0.72f),
            acousticStrictness = strictness.coerceIn(0.15f, 0.96f),
            crossDomainBreadth = breadth.coerceIn(0.0f, 0.80f),
            slowBurnQuota = slowBurn.coerceIn(0.0f, 0.30f),
        )
    }

    /** Applies steering-driven read mask overrides (`Room DJ` / `LYRIC_FREE_ONLY`). */
    fun applyToContextContract(
        base: ContextReadContract,
        nowEpochMs: Long,
    ): ContextReadContract {
        val active = currentDecayedState(nowEpochMs)
        var contract = base
        if (active.roomDjModeActive) {
            contract = contract.copy(
                activeSpace = AcousticSpace.SHARED_ROOM,
                blockPrivateOnlyTracks = true,
            )
        }
        when (active.vocal) {
            VocalNudge.LYRIC_FREE_ONLY -> contract = contract.copy(preferredVocalShield = true)
            VocalNudge.VOCALS_WELCOME -> contract = contract.copy(preferredVocalShield = false)
            VocalNudge.NEUTRAL -> Unit
        }
        return contract
    }

    fun resolveFramingKey(
        tier: FeedDensityTier,
        contextContract: ContextReadContract,
        pillar2Context: Pillar2DecisionContext?,
        localHourOfDay: Int,
        trustRepairActive: Boolean,
        nowEpochMs: Long,
    ): ShelfFramingKey {
        val active = currentDecayedState(nowEpochMs)
        if (trustRepairActive) return ShelfFramingKey.REANCHORED_FOR_NOW
        if (active.roomDjModeActive || contextContract.activeSpace == AcousticSpace.SHARED_ROOM) {
            return ShelfFramingKey.ROOM_DJ_READY
        }
        if (contextContract.activeSpace == AcousticSpace.VEHICLE) {
            return ShelfFramingKey.DRIVE_SAFE_CONTINUITY
        }
        val domMode = pillar2Context?.modeDistribution?.dominantMode
        val uArousal = pillar2Context?.traitProfile?.centeredVector()?.getOrNull(4) ?: 0f
        if (contextContract.preferredVocalShield || active.vocal == VocalNudge.LYRIC_FREE_ONLY) {
            return if (uArousal > 0.15f) {
                ShelfFramingKey.FOCUS_RHYTHM_NO_VOCALS
            } else {
                ShelfFramingKey.STEADY_NO_LYRICS
            }
        }
        if (domMode == SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL && contextContract.activeLinguisticCoherence != null) {
            return ShelfFramingKey.EVENING_HERITAGE_HOME
        }
        if (domMode == SituationalMode.ACTIVE_EXPLORATION || tier == FeedDensityTier.EXPLORATORY) {
            return ShelfFramingKey.EXPLORE_BEYOND_USUAL
        }
        if (localHourOfDay >= 20 || localHourOfDay <= 4 || domMode == SituationalMode.BANDWIDTH_RECOVERY) {
            return ShelfFramingKey.QUIET_EVENING_COMFORT
        }
        if (tier == FeedDensityTier.EXHALED) {
            return ShelfFramingKey.EASY_FAMILIAR_START
        }
        return ShelfFramingKey.UNWIND_FAMILIAR
    }

    companion object {
        private const val NINETY_MINUTES_MS = 90L * 60_000L
    }
}
