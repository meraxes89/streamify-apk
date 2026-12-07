package com.streamify.brain.pillar4

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArousalNudge
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DeferScope
import com.streamify.brain.api.FamiliarReAnchorLock
import com.streamify.brain.api.FamiliarityNudge
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.RepairTriggerKind
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrustRepairDirective

/**
 * 5-Second Trust-Repair state machine (Slovic Trust Asymmetry; Pareek et al. FAccT 2024):
 * executes a visible, contextual Model Update on rapid skips, social/vocal collisions,
 * MEAM ambushes, or explicit track deferrals with a 2,500 ms refractory debounce,
 * Familiar Re-Anchoring (`2` tracks), familiar-surfing auto-release, and instant Undo.
 */
internal class TrustRepairEngine(
    private val steeringController: SessionSteeringController,
) {
    private var nextRepairId = 1L
    private val recentRuptureSkips = ArrayDeque<Pair<String, Long>>() // (trackId, atMs)
    private var lastDirectiveAtMs: Long = Long.MIN_VALUE
    private var lastDirective: TrustRepairDirective? = null
    private var skippedAnchorTimestamps = ArrayDeque<Long>()

    var lock: FamiliarReAnchorLock = FamiliarReAnchorLock()
        private set

    fun currentLock(nowEpochMs: Long): FamiliarReAnchorLock {
        if (lock.active && (nowEpochMs >= lock.expiresAtEpochMs || lock.remainingAnchorTracks <= 0)) {
            lock = FamiliarReAnchorLock()
        }
        return lock
    }

    fun observeCompletedTrack(trackId: String, isFamiliar: Boolean, nowEpochMs: Long) {
        val active = currentLock(nowEpochMs)
        if (!active.active || !isFamiliar) return
        val remaining = (active.remainingAnchorTracks - 1).coerceAtLeast(0)
        lock = if (remaining == 0) {
            FamiliarReAnchorLock()
        } else {
            active.copy(remainingAnchorTracks = remaining)
        }
    }

    fun evaluateSkipOrDefer(
        trackId: String,
        skipClass: SkipSemanticClass?,
        playedMs: Long,
        explicitDefer: DeferScope?,
        candidates: List<RankedTrackItem>,
        familiarTrackIds: Set<String>,
        contextContract: ContextReadContract,
        isOffline: Boolean,
        locallyPlayableIds: Set<String> = emptySet(),
        nowEpochMs: Long,
    ): TrustRepairDirective? {
        // Release lock if user skips both familiar re-anchor tracks within 20s (actively surfing)
        val active = currentLock(nowEpochMs)
        if (active.active && trackId in familiarTrackIds) {
            skippedAnchorTimestamps.addLast(nowEpochMs)
            while (skippedAnchorTimestamps.size > 2) skippedAnchorTimestamps.removeFirst()
            if (skippedAnchorTimestamps.size == 2 &&
                (nowEpochMs - skippedAnchorTimestamps.first()) <= TWENTY_SECONDS_MS
            ) {
                lock = FamiliarReAnchorLock()
                skippedAnchorTimestamps.clear()
                steeringController.updateSteering(familiarity = FamiliarityNudge.MORE_DISCOVERY, nowEpochMs = nowEpochMs)
                return null
            }
        }

        val trigger: RepairTriggerKind? = when {
            explicitDefer != null -> RepairTriggerKind.USER_DEFERRED_TRACK
            skipClass == SkipSemanticClass.SOCIAL_MISMATCH -> RepairTriggerKind.SOCIAL_SPACE_COLLISION
            skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD -> RepairTriggerKind.VOCAL_FOCUS_INTRUSION
            skipClass == SkipSemanticClass.GENUINE_AVERSION || skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE || playedMs <= 18_000L -> {
                recentRuptureSkips.addLast(trackId to nowEpochMs)
                while (recentRuptureSkips.isNotEmpty() && (nowEpochMs - recentRuptureSkips.first().second) > FORTY_FIVE_SECONDS_MS) {
                    recentRuptureSkips.removeFirst()
                }
                if (recentRuptureSkips.size >= 2) RepairTriggerKind.RAPID_SKIP_CLUSTER else null
            }
            else -> null
        }
        if (trigger == null) return null

        val deferScope = explicitDefer ?: DeferScope.CURRENT_SESSION
        val mutedNow = (recentRuptureSkips.map { it.first } + trackId).toSet()
        for (mutedId in mutedNow) {
            steeringController.sessionMutes.defer(mutedId, deferScope, nowEpochMs, contextContract.activeSpace)
        }

        // 2,500 ms refractory debounce for rapid skip mashing
        if (lastDirectiveAtMs != Long.MIN_VALUE && (nowEpochMs - lastDirectiveAtMs) < REFRACTORY_MS && lastDirective != null) {
            val prev = lastDirective!!
            val updatedLock = lock.copy(
                mutedTrackIds = lock.mutedTrackIds + mutedNow,
            )
            lock = updatedLock
            val updatedDir = prev.copy(
                reAnchorTracks = prev.reAnchorTracks.filterNot { it.candidate.trackKey.value in updatedLock.mutedTrackIds },
            )
            lastDirective = updatedDir
            return updatedDir
        }

        val enforceVocal = trigger == RepairTriggerKind.VOCAL_FOCUS_INTRUSION || contextContract.preferredVocalShield
        val enforceShared = trigger == RepairTriggerKind.SOCIAL_SPACE_COLLISION ||
            contextContract.activeSpace == AcousticSpace.SHARED_ROOM ||
            contextContract.activeSpace == AcousticSpace.VEHICLE

        val reAnchorPool = selectReAnchorTracks(
            candidates = candidates,
            familiarTrackIds = familiarTrackIds,
            mutedIds = mutedNow + contextContract.blockedTrackIdsForSpace,
            privateOnlyIds = if (enforceShared) contextContract.privateOnlyTrackIds else emptySet(),
            isOffline = isOffline,
            locallyPlayableIds = locallyPlayableIds,
        )

        lock = FamiliarReAnchorLock(
            active = true,
            remainingAnchorTracks = 2,
            triggerKind = trigger,
            mutedTrackIds = mutedNow,
            enforcedVocalShield = enforceVocal,
            enforcedSharedSafe = enforceShared,
            expiresAtEpochMs = nowEpochMs + THIRTY_MINUTES_MS,
        )
        skippedAnchorTimestamps.clear()

        val directive = TrustRepairDirective(
            repairId = nextRepairId++,
            triggerKind = trigger,
            reAnchorTracks = reAnchorPool.take(3),
            suggestedQuickNudge = if (trigger == RepairTriggerKind.RAPID_SKIP_CLUSTER) ArousalNudge.CALMER else null,
            suggestVocalShield = enforceVocal,
            suggestMemoryMuteOption = trigger == RepairTriggerKind.MEMORY_AMBUSH_ESCAPE,
            timestampMs = nowEpochMs,
        )
        lastDirectiveAtMs = nowEpochMs
        lastDirective = directive
        return directive
    }

    fun triggerMemoryAmbushRepair(
        trackId: String,
        candidates: List<RankedTrackItem>,
        familiarTrackIds: Set<String>,
        contextContract: ContextReadContract,
        isOffline: Boolean,
        nowEpochMs: Long,
    ): TrustRepairDirective {
        steeringController.sessionMutes.defer(trackId, DeferScope.TODAY, nowEpochMs, contextContract.activeSpace)
        val reAnchorPool = selectReAnchorTracks(
            candidates = candidates,
            familiarTrackIds = familiarTrackIds,
            mutedIds = setOf(trackId) + contextContract.blockedTrackIdsForSpace,
            privateOnlyIds = emptySet(),
            isOffline = isOffline,
            locallyPlayableIds = emptySet(),
        )
        lock = FamiliarReAnchorLock(
            active = true,
            remainingAnchorTracks = 2,
            triggerKind = RepairTriggerKind.MEMORY_AMBUSH_ESCAPE,
            mutedTrackIds = setOf(trackId),
            enforcedVocalShield = contextContract.preferredVocalShield,
            enforcedSharedSafe = false,
            expiresAtEpochMs = nowEpochMs + THIRTY_MINUTES_MS,
        )
        val directive = TrustRepairDirective(
            repairId = nextRepairId++,
            triggerKind = RepairTriggerKind.MEMORY_AMBUSH_ESCAPE,
            reAnchorTracks = reAnchorPool.take(3),
            suggestMemoryMuteOption = true,
            timestampMs = nowEpochMs,
        )
        lastDirectiveAtMs = nowEpochMs
        lastDirective = directive
        return directive
    }

    fun undoLastRepair(): Set<String> {
        val restored = lock.mutedTrackIds
        steeringController.sessionMutes.undefer(restored)
        lock = FamiliarReAnchorLock()
        lastDirective = null
        lastDirectiveAtMs = Long.MIN_VALUE
        recentRuptureSkips.clear()
        return restored
    }

    private fun selectReAnchorTracks(
        candidates: List<RankedTrackItem>,
        familiarTrackIds: Set<String>,
        mutedIds: Set<String>,
        privateOnlyIds: Set<String>,
        isOffline: Boolean,
        locallyPlayableIds: Set<String>,
    ): List<RankedTrackItem> {
        val eligible = candidates.filter { item ->
            val id = item.candidate.trackKey.value
            id !in mutedIds &&
                id !in privateOnlyIds &&
                (!isOffline || locallyPlayableIds.isEmpty() || id in locallyPlayableIds)
        }
        val familiar = eligible.filter { it.candidate.trackKey.value in familiarTrackIds }
        // Cold-start fallback: if 0 familiar tracks, fall back to highest-fluency eligible candidates
        return (if (familiar.isNotEmpty()) familiar else eligible)
            .sortedByDescending { it.score }
            .take(5)
    }

    companion object {
        private const val FORTY_FIVE_SECONDS_MS = 45_000L
        private const val TWENTY_SECONDS_MS = 20_000L
        private const val THIRTY_MINUTES_MS = 30L * 60_000L
        private const val REFRACTORY_MS = 2_500L
    }
}
