package com.streamify.brain.affect

import com.streamify.brain.api.RankedTrackItem
import kotlin.math.abs
import kotlin.math.floor

/**
 * Hard ethical ceiling with Pillar 3 sparse-valence safety and non-coercive lateral exits.
 * Supports both legacy low-valence share filtering and Pillar 3 tiered exits (`SOFT_LATERAL_OFFER`
 * & `PROTECTIVE_CEILING`) that never force jarring upbeat pop jumps.
 */
internal object AntiRuminationFilter {
    fun apply(
        items: List<RankedTrackItem>,
        maxLowValenceShare: Double,
        lowValenceThreshold: Double,
        minAffectiveConfidence: Float,
    ): List<RankedTrackItem> {
        if (items.size < 2) return items
        val lowValence = items.filter { isLowValence(it, lowValenceThreshold, minAffectiveConfidence) }
        if (lowValence.isEmpty()) return items

        val allowedLow = floor(items.size * maxLowValenceShare.coerceIn(0.0, 1.0)).toInt()
        if (lowValence.size <= allowedLow) return items

        val result = ArrayList<RankedTrackItem>(items.size)
        var keptLow = 0
        for (item in items) {
            if (!isLowValence(item, lowValenceThreshold, minAffectiveConfidence)) {
                result.add(item)
            } else if (keptLow < allowedLow) {
                result.add(item)
                keptLow++
            }
        }

        if (result.isNotEmpty() && result.none { !isLowValence(it, lowValenceThreshold, minAffectiveConfidence) }) {
            val uplift = items.firstOrNull { !isLowValence(it, lowValenceThreshold, minAffectiveConfidence) }
            if (uplift != null) result.add(uplift)
        }
        return result
    }

    /**
     * Pillar 3 tiered shelf filter enforcing `SOFT_LATERAL_OFFER` (cap `0.65`, `>= 2` exits in top-7)
     * and `PROTECTIVE_CEILING` (cap `0.50`, `>= 2` exits in top-5) using gentle non-coercive exits.
     */
    fun applyPillar3(
        items: List<RankedTrackItem>,
        tier: RuminationTier,
        lockingTrackIds: Set<String>,
        lateralExitTrackIds: Set<String>,
        sessionEnergy: Float? = null,
        sessionBpm: Float? = null,
    ): List<RankedTrackItem> {
        if (tier == RuminationTier.NONE || items.size < 2) return items
        val maxClusterShare = if (tier == RuminationTier.PROTECTIVE_CEILING) 0.50 else 0.65
        val topWindow = if (tier == RuminationTier.PROTECTIVE_CEILING) 5 else 7

        val gentleExits = items.filter { item ->
            val id = item.candidate.trackKey.value
            id in lateralExitTrackIds && !isJarringUpbeatJump(item, sessionEnergy, sessionBpm)
        }
        val locked = items.filter { it.candidate.trackKey.value in lockingTrackIds }
        val others = items.filter {
            val id = it.candidate.trackKey.value
            id !in lockingTrackIds && id !in lateralExitTrackIds
        }

        val maxLockedCount = floor(items.size * maxClusterShare).toInt().coerceAtLeast(1)
        val cappedLocked = locked.take(maxLockedCount)

        val result = ArrayList<RankedTrackItem>(items.size)
        val remainingExits = ArrayDeque(gentleExits)
        val remainingNormal = ArrayDeque((cappedLocked + others).sortedByDescending { it.score })

        // Guarantee >= 2 gentle lateral exits within topWindow (top-5 / top-7)
        var exitsPlaced = 0
        while (result.size < items.size && (remainingExits.isNotEmpty() || remainingNormal.isNotEmpty())) {
            val needExitSoon = exitsPlaced < 2 &&
                remainingExits.isNotEmpty() &&
                (result.size == 1 || result.size == topWindow - 2 || remainingNormal.isEmpty())
            if (needExitSoon) {
                result.add(remainingExits.removeFirst())
                exitsPlaced++
            } else if (remainingNormal.isNotEmpty()) {
                result.add(remainingNormal.removeFirst())
            } else {
                result.add(remainingExits.removeFirst())
                exitsPlaced++
            }
        }
        return result
    }

    fun isJarringUpbeatJump(
        item: RankedTrackItem,
        sessionEnergy: Float?,
        sessionBpm: Float?,
    ): Boolean {
        val feat = item.candidate.audioFeatures ?: return false
        val energyJump = sessionEnergy != null && feat.energy != null &&
            abs(feat.energy - sessionEnergy) > 0.35f && feat.energy > sessionEnergy
        val bpmJump = sessionBpm != null && feat.bpm != null &&
            feat.bpm.toFloat() > sessionBpm + 30f
        return energyJump || bpmJump
    }

    fun isLowValence(
        item: RankedTrackItem,
        threshold: Double,
        minAffectiveConfidence: Float,
    ): Boolean {
        val features = item.candidate.audioFeatures ?: return false
        val valence = features.valence ?: return false
        if (features.affectiveConfidence < minAffectiveConfidence) return false
        return valence.toDouble() <= threshold
    }
}
