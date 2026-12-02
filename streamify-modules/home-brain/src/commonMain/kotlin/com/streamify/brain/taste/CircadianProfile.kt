package com.streamify.brain.taste

import com.streamify.brain.api.AcousticProfile
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreId
import com.streamify.brain.config.DecayPolicy
import com.streamify.brain.config.GraphPolicy
import com.streamify.brain.spi.PersistedAcousticAccumulator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object CircadianProfile {
    fun computeBoost(
        artistIds: List<ArtistId>,
        genres: List<GenreId>,
        hourOfDay: Int,
        circadianArtistScores: Map<CircadianBucket, Map<ArtistId, Double>>,
        circadianGenreScores: Map<CircadianBucket, Map<GenreId, Double>>,
        decay: DecayPolicy,
        graph: GraphPolicy,
    ): Double {
        if (decay.circadianBoostMax <= 0.0) return 0.0
        val bucket = CircadianBucket.fromHour(hourOfDay)

        val artistLift = channelLift(
            keys = artistIds,
            targetBucket = bucket,
            bucketMap = circadianArtistScores,
        )
        val normalizedGenres = genres.map { GenreId(it.value.trim().lowercase()) }.filter { it.value.isNotEmpty() }
        val genreLift = channelLift(
            keys = normalizedGenres,
            targetBucket = bucket,
            bucketMap = circadianGenreScores,
        )

        val combined = when {
            artistIds.isNotEmpty() && normalizedGenres.isNotEmpty() ->
                artistLift * graph.artistChannelAlpha + genreLift * graph.genreChannelAlpha
            artistIds.isNotEmpty() -> artistLift
            normalizedGenres.isNotEmpty() -> genreLift
            else -> 0.0
        }

        return (combined * decay.circadianBoostMax).coerceIn(0.0, decay.circadianBoostMax)
    }

    private fun <K> channelLift(
        keys: List<K>,
        targetBucket: CircadianBucket,
        bucketMap: Map<CircadianBucket, Map<K, Double>>,
    ): Double {
        if (keys.isEmpty()) return 0.0
        var targetSum = 0.0
        var totalSum = 0.0
        for (b in CircadianBucket.entries) {
            val weights = bucketMap[b] ?: continue
            for (k in keys) {
                val w = (weights[k] ?: 0.0).coerceAtLeast(0.0)
                totalSum += w
                if (b == targetBucket) {
                    targetSum += w
                }
            }
        }
        if (totalSum <= 0.0 || targetSum <= 0.0) return 0.0
        val share = targetSum / totalSum
        // Uniform baseline across 4 buckets is 0.25; excess above 0.25 represents genuine time-of-day affinity.
        val excess = ((share - 0.25) / 0.75).coerceIn(0.0, 1.0)
        val confidence = targetSum / (targetSum + 3.0)
        return (excess * confidence).coerceIn(0.0, 1.0)
    }

    fun accumulateAudioFeatures(
        acc: PersistedAcousticAccumulator,
        features: AudioFeatures,
    ): PersistedAcousticAccumulator {
        val bpm = features.bpm?.takeIf { it in 35..240 }
        val loudness = features.loudnessDb?.toDouble()?.takeIf { it in -60.0..12.0 }
        val keyLabel = buildKeyLabel(features.musicKey, features.keyScale)

        return acc.copy(
            bpmSum = acc.bpmSum + (bpm?.toDouble() ?: 0.0),
            bpmCount = acc.bpmCount + if (bpm != null) 1 else 0,
            bpmMin = when {
                bpm == null -> acc.bpmMin
                acc.bpmMin == null -> bpm
                else -> min(acc.bpmMin, bpm)
            },
            bpmMax = when {
                bpm == null -> acc.bpmMax
                acc.bpmMax == null -> bpm
                else -> max(acc.bpmMax, bpm)
            },
            loudnessSum = acc.loudnessSum + (loudness ?: 0.0),
            loudnessCount = acc.loudnessCount + if (loudness != null) 1 else 0,
            keyCounts = if (keyLabel != null) {
                acc.keyCounts + (keyLabel to ((acc.keyCounts[keyLabel] ?: 0) + 1))
            } else {
                acc.keyCounts
            },
        )
    }

    fun toProfile(acc: PersistedAcousticAccumulator): AcousticProfile {
        val sampleCount = max(acc.bpmCount, acc.loudnessCount)
        return AcousticProfile(
            preferredBpmMin = acc.bpmMin,
            preferredBpmMax = acc.bpmMax,
            preferredBpmCenter = if (acc.bpmCount > 0) acc.bpmSum / acc.bpmCount else null,
            preferredLoudnessDb = if (acc.loudnessCount > 0) acc.loudnessSum / acc.loudnessCount else null,
            dominantKeys = acc.keyCounts.entries
                .sortedByDescending { it.value }
                .take(4)
                .map { it.key },
            sampleCount = sampleCount,
        )
    }

    private fun buildKeyLabel(musicKey: String?, keyScale: String?): String? {
        val key = musicKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val scale = keyScale?.trim()?.takeIf { it.isNotEmpty() }
        return if (scale != null) "$key $scale" else key
    }

    fun clusterKey(dayType: DayType, bucket: CircadianBucket): String =
        "${dayType.name}_${bucket.name}"

    /**
     * Maintains up to [maxClusters] (K=3) deterministic online acoustic centroids per
     * `(DayType, CircadianBucket)` in `[0, 1]`-normalized `(bpm, loudnessDb)` space so
     * bimodal tastes (e.g. 70 BPM ambient vs. 145 BPM electronic) never collapse into an
     * unwanted midpoint and BPM never dominates loudness.
     */
    fun accumulateAcousticCluster(
        clusters: List<PersistedAcousticAccumulator>,
        features: AudioFeatures,
        maxClusters: Int = 3,
        mergeNormalizedThreshold: Double = 0.12,
    ): List<PersistedAcousticAccumulator> {
        val bpm = features.bpm?.takeIf { it in 35..240 }?.toDouble()
        val loud = features.loudnessDb?.toDouble()?.takeIf { it in -60.0..12.0 }
        if (bpm == null && loud == null) return clusters
        if (clusters.isEmpty()) {
            return listOf(accumulateAudioFeatures(PersistedAcousticAccumulator(), features))
        }

        val normBpm = bpm?.let { (it - 35.0) / 205.0 }
        val normLoud = loud?.let { (it + 60.0) / 72.0 }

        var bestIdx = -1
        var bestDist = Double.MAX_VALUE
        for (i in clusters.indices) {
            val c = clusters[i]
            val cNormBpm = if (c.bpmCount > 0) ((c.bpmSum / c.bpmCount) - 35.0) / 205.0 else null
            val cNormLoud = if (c.loudnessCount > 0) ((c.loudnessSum / c.loudnessCount) + 60.0) / 72.0 else null
            var distSum = 0.0
            var dims = 0
            if (normBpm != null && cNormBpm != null) {
                distSum += abs(normBpm - cNormBpm)
                dims++
            }
            if (normLoud != null && cNormLoud != null) {
                distSum += abs(normLoud - cNormLoud)
                dims++
            }
            val dist = if (dims > 0) distSum / dims else 0.0
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
            }
        }

        val shouldMerge = bestIdx >= 0 && (bestDist <= mergeNormalizedThreshold || clusters.size >= maxClusters)
        return if (shouldMerge) {
            clusters.mapIndexed { idx, acc ->
                if (idx == bestIdx) accumulateAudioFeatures(acc, features) else acc
            }
        } else {
            clusters + accumulateAudioFeatures(PersistedAcousticAccumulator(), features)
        }
    }
}
