package com.streamify.brain.pillar2

import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import kotlinx.serialization.Serializable
import kotlin.math.ln
import kotlin.math.max

/**
 * Tracks 30-day organic vs. algorithmic normalized artist entropy and a compact
 * 14-day top-32 genre/era cluster histogram to prevent filter-bubble narrowing.
 */
@Serializable
data class DiversityHealthTracker(
    val organicArtistCounts: Map<String, Int> = emptyMap(),
    val algorithmicArtistCounts: Map<String, Int> = emptyMap(),
    val clusterCounts14d: Map<String, Int> = emptyMap(),
    val lastDecayEpochMs: Long = 0L,
) {
    val organicEntropy30d: Float
        get() = normalizedShannonEntropy(organicArtistCounts)

    val algorithmicEntropy30d: Float
        get() = normalizedShannonEntropy(algorithmicArtistCounts)

    val filterBubbleGap: Float
        get() = max(0f, organicEntropy30d - algorithmicEntropy30d).coerceIn(0f, 1f)

    fun recordSignal(
        signal: InterpretedSignal,
        genres: List<String>,
        releaseYear: Int?,
    ): DiversityHealthTracker {
        val artist = signal.artistIdStrings().firstOrNull()?.takeIf { it.isNotBlank() }
        val isOrganic = signal.initiationSource == InitiationSource.SEARCH ||
            signal.initiationSource == InitiationSource.LIBRARY ||
            signal.initiationSource == InitiationSource.QUEUE_MANUAL

        var nextOrganic = organicArtistCounts
        var nextAlgo = algorithmicArtistCounts
        if (artist != null) {
            if (isOrganic) {
                nextOrganic = incrementBounded(nextOrganic, artist, MAX_ARTISTS)
            } else {
                nextAlgo = incrementBounded(nextAlgo, artist, MAX_ARTISTS)
            }
        }

        val cluster = resolveClusterKey(genres, releaseYear)
        val nextClusters = if (cluster != null) {
            incrementBounded(clusterCounts14d, cluster, MAX_CLUSTERS)
        } else {
            clusterCounts14d
        }

        return copy(
            organicArtistCounts = nextOrganic,
            algorithmicArtistCounts = nextAlgo,
            clusterCounts14d = nextClusters,
            lastDecayEpochMs = max(lastDecayEpochMs, signal.atEpochMs),
        )
    }

    /** Score in `[0f, 1f]` indicating how underrepresented this candidate's cluster is over 14d. */
    fun underrepresentedClusterScore(
        genres: List<String>,
        releaseYear: Int?,
    ): Float {
        val key = resolveClusterKey(genres, releaseYear) ?: return 0.5f
        val total = clusterCounts14d.values.sum().coerceAtLeast(1)
        val count = clusterCounts14d[key] ?: 0
        val share = count.toFloat() / total.toFloat()
        return (1f - share * 4f).coerceIn(0f, 1f)
    }

    fun effectiveBreadth(
        crossDomainBreadth: Float,
        modes: SituationalModeDistribution,
    ): Float {
        if (modes.cognitiveBandwidth < 0.35f || modes.weightOf(SituationalMode.BANDWIDTH_RECOVERY) >= 0.45f) {
            return 0f
        }
        if (modes.cognitiveBandwidth < 0.55f) {
            return (crossDomainBreadth * 0.5f).coerceIn(0f, 0.40f)
        }
        return (crossDomainBreadth + 0.35f * filterBubbleGap).coerceIn(0f, 0.85f)
    }

    private fun resolveClusterKey(genres: List<String>, releaseYear: Int?): String? {
        val g = genres.firstOrNull { it.isNotBlank() }?.trim()?.lowercase()
        val decade = releaseYear?.let { "${(it / 10) * 10}s" }
        return when {
            g != null && decade != null -> "$g:$decade"
            g != null -> g
            decade != null -> decade
            else -> null
        }
    }

    private fun incrementBounded(
        map: Map<String, Int>,
        key: String,
        maxKeys: Int,
    ): Map<String, Int> {
        val next = LinkedHashMap(map)
        next[key] = (next[key] ?: 0) + 1
        while (next.size > maxKeys) {
            val minKey = next.minByOrNull { it.value }?.key ?: break
            next.remove(minKey)
        }
        return next
    }

    private fun normalizedShannonEntropy(counts: Map<String, Int>): Float {
        if (counts.size <= 1) return 0f
        val total = counts.values.sum().toDouble()
        if (total <= 0.0) return 0f
        var h = 0.0
        for (c in counts.values) {
            if (c <= 0) continue
            val p = c.toDouble() / total
            h -= p * ln(p)
        }
        val maxH = ln(counts.size.toDouble()).coerceAtLeast(1e-9)
        return (h / maxH).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val MAX_ARTISTS = 64
        private const val MAX_CLUSTERS = 32
    }
}
