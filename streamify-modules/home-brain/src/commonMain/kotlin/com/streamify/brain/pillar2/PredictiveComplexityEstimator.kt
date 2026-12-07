package com.streamify.brain.pillar2

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.VocalMode
import kotlin.math.abs
import kotlin.math.exp

/**
 * Zero-DSP predictive complexity proxy `H(t)` and personalized Wundt inverted-U
 * `predictiveFluencyFit(t)` score.
 */
object PredictiveComplexityEstimator {
    private const val W_GRAPH = 0.40f
    private const val W_ACOUSTIC = 0.25f
    private const val W_STRUCT = 0.20f
    private const val W_LANG = 0.15f

    /**
     * Computes prior predictive complexity `H(t)` in `[0f, 1f]`, mask-renormalizing over
     * available signals so missing metadata never produces `NaN`.
     */
    fun priorComplexity(
        graphDiffusionScore: Float,
        audioFeatures: AudioFeatures?,
        targetBpm: Float?,
        targetLoudnessDb: Float?,
        durationMs: Long?,
        vocalMode: VocalMode,
        firstLyricCueMs: Long?,
        trackDomain: LinguisticDomain?,
        linguisticProfile: UserLinguisticProfile,
        dominantMode: SituationalMode,
    ): Float {
        var weightedSum = 0f
        var weightSum = 0f

        // 1. Graph novelty
        val safeDiffusion = if (graphDiffusionScore.isFinite()) graphDiffusionScore.coerceIn(0f, 1f) else 0.0f
        val dGraph = (1f - safeDiffusion).coerceIn(0f, 1f)
        weightedSum += W_GRAPH * dGraph
        weightSum += W_GRAPH

        // 2. Acoustic divergence (mask-omitted if missing)
        val dAcoustic = computeAcousticDivergence(audioFeatures, targetBpm, targetLoudnessDb)
        if (dAcoustic != null) {
            weightedSum += W_ACOUSTIC * dAcoustic
            weightSum += W_ACOUSTIC
        }

        // 3. Structural complexity proxy
        val dStruct = computeStructuralComplexity(durationMs, vocalMode, firstLyricCueMs)
        if (dStruct != null) {
            weightedSum += W_STRUCT * dStruct
            weightSum += W_STRUCT
        }

        // 4. Linguistic distance (zeroed for INSTRUMENTAL or during COGNITIVE_SHIELD)
        val dLang = if (vocalMode == VocalMode.INSTRUMENTAL || dominantMode == SituationalMode.COGNITIVE_SHIELD) {
            0f
        } else if (trackDomain != null && trackDomain != LinguisticDomain.UNKNOWN) {
            (1f - linguisticProfile.comprehensionOf(trackDomain)).coerceIn(0f, 1f)
        } else {
            null
        }
        if (dLang != null) {
            weightedSum += W_LANG * dLang
            weightSum += W_LANG
        }

        if (weightSum <= 0f) return 0.50f
        return (weightedSum / weightSum).coerceIn(0f, 1f)
    }

    /** Structural complexity component in `[0f, 1f]`, used cleanly without sensory shock. */
    fun computeStructuralComplexity(
        durationMs: Long?,
        vocalMode: VocalMode,
        firstLyricCueMs: Long?,
    ): Float? {
        if (durationMs == null && vocalMode == VocalMode.UNKNOWN && firstLyricCueMs == null) return null
        var parts = 0f
        var count = 0f
        if (durationMs != null && durationMs > 0L) {
            val durSec = durationMs / 1000f
            parts += ((durSec - 170f) / 180f).coerceIn(0f, 1f)
            count += 1f
        }
        if (firstLyricCueMs != null && firstLyricCueMs > 25_000L) {
            parts += 0.85f
            count += 1f
        } else if (vocalMode == VocalMode.INSTRUMENTAL || vocalMode == VocalMode.SPARSE_VOCAL) {
            parts += 0.70f
            count += 1f
        }
        return if (count > 0f) (parts / count).coerceIn(0f, 1f) else null
    }

    fun predictiveFluencyFit(
        priorComplexityH: Float,
        exposureCount: Int,
        traits: TraitTendencyProfile,
        modes: SituationalModeDistribution,
        policy: SessionPolicyVector,
    ): Float {
        val u = traits.centeredVector()
        val uStruct = u[1]
        val uNov = u[2]

        val lambdaLearn = (0.24f + 0.12f * uNov - 0.08f * uStruct).coerceIn(0.16f, 0.34f)
        val e = exposureCount.coerceAtLeast(0).toFloat()
        val hEff = (priorComplexityH.coerceIn(0f, 1f) * exp((-lambdaLearn * e).toDouble())).toFloat()

        val hStar = (
            0.08f +
                0.85f * policy.noveltyBudget +
                0.22f * uStruct * modes.weightOf(SituationalMode.ACTIVE_EXPLORATION)
            ).coerceIn(0.05f, 0.78f)

        val sigmaUnder = 0.30f
        val sigmaOver = (0.30f - 0.16f * (1f - modes.cognitiveBandwidth)).coerceIn(0.14f, 0.30f)
        val sigmaDir = if (hEff > hStar) sigmaOver else sigmaUnder
        val diff = hEff - hStar
        return exp(-((diff * diff) / (2.0 * sigmaDir * sigmaDir))).toFloat().coerceIn(0f, 1f)
    }

    private fun computeAcousticDivergence(
        audioFeatures: AudioFeatures?,
        targetBpm: Float?,
        targetLoudnessDb: Float?,
    ): Float? {
        if (audioFeatures == null) return null
        var sum = 0f
        var count = 0
        val bpm = audioFeatures.bpm?.toFloat()?.takeIf { it.isFinite() }
        if (bpm != null && targetBpm != null && targetBpm.isFinite()) {
            sum += (abs(bpm - targetBpm) / 60f).coerceIn(0f, 1f)
            count++
        }
        val loud = audioFeatures.loudnessDb?.takeIf { it.isFinite() }
        if (loud != null && targetLoudnessDb != null && targetLoudnessDb.isFinite()) {
            sum += (abs(loud - targetLoudnessDb) / 14f).coerceIn(0f, 1f)
            count++
        }
        return if (count == 0) null else (sum / count).coerceIn(0f, 1f)
    }
}
