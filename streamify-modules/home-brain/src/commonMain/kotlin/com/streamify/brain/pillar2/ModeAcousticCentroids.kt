package com.streamify.brain.pillar2

import com.streamify.brain.api.AcousticProfile
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.ModeAcousticCentroid
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.VocalMode
import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * Learned per-mode acoustic arousal centroids solving divergent focus/relaxation needs
 * (e.g. ADHD high-BPM rhythmic focus) via Empirical-Bayes blending with [CircadianProfile].
 */
@Serializable
data class ModeAcousticCentroids(
    val centroids: Map<SituationalMode, ModeAcousticCentroid> = emptyMap(),
) {
    fun recordObservation(
        mode: SituationalMode,
        features: AudioFeatures?,
        vocalMode: VocalMode,
    ): ModeAcousticCentroids {
        if (features == null) return this
        val bpm = features.bpm?.takeIf { it in 35..240 }?.toFloat()
        val loud = features.loudnessDb?.takeIf { it in -60f..12f }
        if (bpm == null && loud == null) return this

        val verbalLoad = when (vocalMode) {
            VocalMode.INSTRUMENTAL -> 0.05f
            VocalMode.SPARSE_VOCAL -> 0.35f
            VocalMode.VOCAL_DENSE -> 0.85f
            VocalMode.UNKNOWN -> 0.45f
        }

        val prev = centroids[mode]
        if (prev == null || prev.effectiveN <= 0f) {
            val next = ModeAcousticCentroid(
                meanBpm = bpm ?: 110f,
                stdBpm = 18f,
                meanLoudnessDb = loud ?: -10f,
                stdLoudnessDb = 4f,
                meanVerbalLoad = verbalLoad,
                effectiveN = 1f,
            )
            return copy(centroids = centroids + (mode to next))
        }

        val alpha = 1.0f / (prev.effectiveN.coerceAtMost(24f) + 1.0f)
        val nextBpm = if (bpm != null) prev.meanBpm + alpha * (bpm - prev.meanBpm) else prev.meanBpm
        val nextLoud = if (loud != null) prev.meanLoudnessDb + alpha * (loud - prev.meanLoudnessDb) else prev.meanLoudnessDb
        val nextVarBpm = if (bpm != null) {
            val d = bpm - nextBpm
            (1f - alpha) * (prev.stdBpm * prev.stdBpm) + alpha * (d * d)
        } else {
            prev.stdBpm * prev.stdBpm
        }
        val nextVarLoud = if (loud != null) {
            val d = loud - nextLoud
            (1f - alpha) * (prev.stdLoudnessDb * prev.stdLoudnessDb) + alpha * (d * d)
        } else {
            prev.stdLoudnessDb * prev.stdLoudnessDb
        }
        val nextVerbal = prev.meanVerbalLoad + alpha * (verbalLoad - prev.meanVerbalLoad)

        val updated = ModeAcousticCentroid(
            meanBpm = nextBpm,
            stdBpm = sqrt(nextVarBpm.toDouble()).toFloat().coerceIn(6f, 40f),
            meanLoudnessDb = nextLoud,
            stdLoudnessDb = sqrt(nextVarLoud.toDouble()).toFloat().coerceIn(1.5f, 12f),
            meanVerbalLoad = nextVerbal.coerceIn(0f, 1f),
            effectiveN = (prev.effectiveN + 1f).coerceAtMost(200f),
        )
        return copy(centroids = centroids + (mode to updated))
    }

    /**
     * Blends circadian baseline with learned mode centroid (`w = n / (n + 10)`) and
     * cold-start `focusBpmShift` from [SessionPolicyVector].
     */
    fun blendedTargetCentroid(
        mode: SituationalMode,
        circadian: AcousticProfile?,
        policy: SessionPolicyVector,
    ): AcousticProfile? {
        val modeCentroid = centroids[mode]
        val circBpm = circadian?.preferredBpmCenter?.toFloat()
        val circLoud = circadian?.preferredLoudnessDb?.toFloat()
        val hasMode = modeCentroid != null && modeCentroid.effectiveN > 0f

        if (!hasMode && circBpm == null && circLoud == null) {
            return if (policy.focusBpmShift != 0f) {
                AcousticProfile(
                    preferredBpmCenter = (110.0 + policy.focusBpmShift).coerceIn(50.0, 200.0),
                    sampleCount = 1,
                )
            } else {
                null
            }
        }

        val wMode = if (hasMode) {
            val n = modeCentroid!!.effectiveN
            n / (n + 10.0f)
        } else {
            0f
        }
        val baseBpm = when {
            hasMode && circBpm != null -> wMode * modeCentroid!!.meanBpm + (1f - wMode) * circBpm
            hasMode -> modeCentroid!!.meanBpm
            else -> circBpm
        }?.let { it + (1f - wMode) * policy.focusBpmShift }

        val baseLoud = when {
            hasMode && circLoud != null -> wMode * modeCentroid!!.meanLoudnessDb + (1f - wMode) * circLoud
            hasMode -> modeCentroid!!.meanLoudnessDb
            else -> circLoud
        }

        return AcousticProfile(
            preferredBpmCenter = baseBpm?.toDouble(),
            preferredLoudnessDb = baseLoud?.toDouble(),
            sampleCount = ((modeCentroid?.effectiveN ?: 0f) + (circadian?.sampleCount ?: 0)).toInt().coerceAtLeast(1),
        )
    }
}
