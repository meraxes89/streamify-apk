package com.streamify.blend.engine

import com.streamify.blend.math.EvaluatedPool
import com.streamify.blend.math.FixedPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Greedy stepwise acoustic + social interleaving sequencer for slots 0..49.
 */
object AcousticSequencer {
    fun sequence(
        selected: List<ScoredTrackSelection>,
        pool: EvaluatedPool,
    ): List<ScoredTrackSelection> {
        if (selected.size <= 1) return selected

        val k = max(1, pool.sortedMembers.size)
        val userMeanBpm =
            pool.sortedMembers.associate { m ->
                m.userId to (m.capsule?.acousticProfile?.meanBpm ?: 112f).toDouble()
            }
        val userMeanEnergy =
            pool.sortedMembers.associate { m ->
                m.userId to (m.capsule?.acousticProfile?.meanEnergy ?: 0.58f).toDouble()
            }

        fun bpmNorm(item: ScoredTrackSelection): Double {
            val primary = item.contributors.firstOrNull()
            val bpm =
                item.track.meta.bpm
                    ?.toDouble() ?: userMeanBpm[primary] ?: 112.0
            return ((bpm - 60.0) / 140.0).coerceIn(0.0, 1.0)
        }

        fun energyNorm(item: ScoredTrackSelection): Double {
            val primary = item.contributors.firstOrNull()
            return (
                item.track.meta.energy
                    ?.toDouble() ?: userMeanEnergy[primary] ?: 0.58
            ).coerceIn(0.0, 1.0)
        }

        fun artistKey(item: ScoredTrackSelection): String =
            item.track.meta.primaryArtistId
                ?.takeIf { it.isNotBlank() }
                ?: "name:${item.track.meta.artistName.trim().lowercase()}"

        // Slot 0: pin top-1 highest-consensus mutual track (or top overall if 0 mutual).
        val first =
            selected
                .filter { it.contributors.size >= 2 }
                .maxWithOrNull { a, b ->
                    val cmp = FixedPoint.quantize1e6(a.consensusScore).compareTo(FixedPoint.quantize1e6(b.consensusScore))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(b.track.videoId, a.track.videoId)
                }
                ?: selected.maxWithOrNull { a, b ->
                    val cmp = FixedPoint.quantize1e6(a.consensusScore).compareTo(FixedPoint.quantize1e6(b.consensusScore))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(b.track.videoId, a.track.videoId)
                }!!

        val remaining = selected.filterTo(ArrayList(selected.size)) { it.track.videoId != first.track.videoId }
        val ordered = ArrayList<ScoredTrackSelection>(selected.size)
        ordered.add(first)

        val lastSeenSlotByUser = HashMap<String, Int>()
        first.contributors.firstOrNull()?.let { lastSeenSlotByUser[it] = 0 }

        val maxRank = max(1, selected.size - 1).toDouble()

        for (slot in 1 until selected.size) {
            val prev = ordered.last()
            val prevBpm = bpmNorm(prev)
            val prevEnergy = energyNorm(prev)
            val prevArtist = artistKey(prev)

            var bestIdx = 0
            var bestScoreQ = Long.MIN_VALUE
            var bestVideoId = ""

            for (i in 0 until remaining.size) {
                val cand = remaining[i]
                val rankNorm = 1.0 - (cand.selectionRank.toDouble() / maxRank)
                val dAcoustic = 0.55 * abs(bpmNorm(cand) - prevBpm) + 0.45 * abs(energyNorm(cand) - prevEnergy)
                val primaryContributor = cand.contributors.firstOrNull()
                val lastSlot = primaryContributor?.let { lastSeenSlotByUser[it] } ?: -k
                val turnBonus = min(1.0, (slot - lastSlot).toDouble() / k.toDouble())
                val sameArtist =
                    if (prevArtist != "name:" && artistKey(cand) == prevArtist) 1.0 else 0.0

                val stepScore =
                    0.35 * rankNorm -
                        0.30 * dAcoustic +
                        0.25 * turnBonus -
                        1.50 * sameArtist
                val q = FixedPoint.quantize1e6(stepScore)
                val vid = cand.track.videoId

                if (i == 0 || q > bestScoreQ || (q == bestScoreQ && FixedPoint.compareAscii(vid, bestVideoId) < 0)) {
                    bestIdx = i
                    bestScoreQ = q
                    bestVideoId = vid
                }
            }

            val picked = remaining.removeAt(bestIdx)
            ordered.add(picked)
            picked.contributors.firstOrNull()?.let { lastSeenSlotByUser[it] = slot }
        }

        return ordered
    }
}