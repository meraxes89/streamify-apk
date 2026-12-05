package com.streamify.brain.affect

import com.streamify.brain.api.RankedTrackItem
import kotlin.math.floor

/**
 * Hard ethical ceiling: no shelf may be dominated by low-valence tracks, and at least one
 * neutral/uplift option stays visible when a catharsis lead is active. This is a filter, not a
 * score, so no policy weight can override it.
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

        // If the ceiling removed everything after the low-valence block, make sure an uplift
        // option survives rather than returning an empty tail.
        if (result.isNotEmpty() && result.none { !isLowValence(it, lowValenceThreshold, minAffectiveConfidence) }) {
            val uplift = items.firstOrNull { !isLowValence(it, lowValenceThreshold, minAffectiveConfidence) }
            if (uplift != null) result.add(uplift)
        }
        return result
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
