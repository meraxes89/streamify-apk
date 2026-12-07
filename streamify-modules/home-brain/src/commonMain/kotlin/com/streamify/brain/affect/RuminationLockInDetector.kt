package com.streamify.brain.affect

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.UtilityScope
import kotlin.math.ln

internal data class RuminationTrackSample(
    val trackId: String,
    val artistId: String,
    val verbalLoad: Float,
    val valence: Float?,
    val affectiveConfidence: Float,
    val atEpochMs: Long,
    val isAbruptSkipOrRestart: Boolean = false,
)

/**
 * Sparse-valence-safe rumination lock-in detector.
 *
 * Strictly enforces precondition gates (`PRIVATE_BUBBLE`, non-utility, non-focus/explore, depth)
 * and guarantees zero false sadness hallucination when `valence == null` (slow/quiet instrumentals
 * and ambient audio always score `0.0f`).
 */
internal class RuminationLockInDetector {
    private val window = ArrayDeque<RuminationTrackSample>()
    private var sessionStartMs: Long = 0L

    fun clear() {
        window.clear()
        sessionStartMs = 0L
    }

    fun record(sample: RuminationTrackSample) {
        if (window.isEmpty()) sessionStartMs = sample.atEpochMs
        window.addLast(sample)
        while (window.size > MAX_WINDOW) window.removeFirst()
    }

    fun assess(
        acousticSpace: AcousticSpace,
        utilityScope: UtilityScope,
        modes: SituationalModeDistribution?,
        localHourOfDay: Int,
        nowEpochMs: Long,
        stormCount: Int,
        enableCeiling: Boolean = true,
    ): RuminationAssessment {
        if (!enableCeiling || window.isEmpty()) return RuminationAssessment()

        // Mandatory precondition gate
        if (acousticSpace != AcousticSpace.PRIVATE_BUBBLE) return RuminationAssessment()
        if (utilityScope == UtilityScope.SLEEP ||
            utilityScope == UtilityScope.FOCUS_WALLPAPER ||
            utilityScope == UtilityScope.HOUSEHOLD_SHARED
        ) {
            return RuminationAssessment()
        }
        val mCognitive = modes?.weightOf(SituationalMode.COGNITIVE_SHIELD) ?: 0f
        val mExplore = modes?.weightOf(SituationalMode.ACTIVE_EXPLORATION) ?: 0f
        if (mCognitive >= 0.45f || mExplore >= 0.45f) return RuminationAssessment()

        val sessionMin = ((nowEpochMs - sessionStartMs).coerceAtLeast(0L).toFloat() / 60_000f)
        if (sessionMin < 25f && window.size < 6) return RuminationAssessment()

        val tail8 = window.takeLast(8)
        val verbalShare = window.count { it.verbalLoad >= 0.55f }.toFloat() / window.size.toFloat()
        val entropy = normalizedEntityEntropy(tail8)
        val nocturnal = if (localHourOfDay >= 22 || localHourOfDay <= 5) 1.0f else 0.0f
        val abruptRestarts = window.count { it.isAbruptSkipOrRestart }
        val maxSameTrackCount = tail8.groupingBy { it.trackId }.eachCount().values.maxOrNull() ?: 1
        val rinseLoop = if (maxSameTrackCount >= 3 && nocturnal > 0f && sessionMin >= 35f) 0.5f else 0.0f
        val stormPart = ((stormCount.coerceAtLeast(0) + abruptRestarts).toFloat() / 4.0f).coerceIn(0f, 1f) * 0.5f
        val distressIndex = (rinseLoop + stormPart).coerceIn(0f, 1f)

        val catalogHighSamples = window.filter { it.valence != null && it.affectiveConfidence >= 0.60f }
        val tier = availabilityTier(window.lastOrNull())

        var risk = if (catalogHighSamples.size >= (window.size / 2).coerceAtLeast(1)) {
            val lowValenceShare = catalogHighSamples.count { (it.valence ?: 1f) <= 0.35f }.toFloat() /
                catalogHighSamples.size.toFloat()
            0.35f * lowValenceShare +
                0.25f * nocturnal +
                0.20f * (1f - entropy) +
                0.20f * distressIndex
        } else {
            // Tier B (valence == null): requires comprehended vocal lock-in (verbalShare >= 0.65f)
            if (verbalShare < 0.65f) {
                0.0f
            } else {
                val durationEscalation = ((sessionMin - 25f) / 40f).coerceIn(0f, 1f)
                0.30f * nocturnal +
                    0.30f * (1f - entropy) +
                    0.20f * durationEscalation +
                    0.20f * distressIndex
            }
        }

        // Healthy solace attenuation for varied reflective browsing with zero storm
        if (entropy >= 0.65f && stormCount == 0 && sessionMin < 50f) {
            risk *= 0.55f
        }
        val clamped = risk.coerceIn(0f, 1f)
        val rumTier = when {
            clamped >= 0.72f -> RuminationTier.PROTECTIVE_CEILING
            clamped >= 0.45f -> RuminationTier.SOFT_LATERAL_OFFER
            else -> RuminationTier.NONE
        }
        val reasonMask = (if (nocturnal > 0f) 1 else 0) or
            (if (verbalShare >= 0.65f) 2 else 0) or
            (if (entropy < 0.40f) 4 else 0) or
            (if (tier == ValenceAvailabilityTier.CATALOG_HIGH) 8 else 0)
        return RuminationAssessment(risk = clamped, tier = rumTier, reasonMask = reasonMask)
    }

    fun availabilityTier(sample: RuminationTrackSample?): ValenceAvailabilityTier = when {
        sample == null -> ValenceAvailabilityTier.METADATA_ABSENT
        sample.valence != null && sample.affectiveConfidence >= 0.60f -> ValenceAvailabilityTier.CATALOG_HIGH
        else -> ValenceAvailabilityTier.HEURISTIC_ENERGY_ONLY
    }

    fun availabilityTier(features: AudioFeatures?): ValenceAvailabilityTier = when {
        features == null -> ValenceAvailabilityTier.METADATA_ABSENT
        features.valence != null && features.affectiveConfidence >= 0.60f -> ValenceAvailabilityTier.CATALOG_HIGH
        features.energy != null -> ValenceAvailabilityTier.HEURISTIC_ENERGY_ONLY
        else -> ValenceAvailabilityTier.METADATA_ABSENT
    }

    /** Hard anti-hallucination invariant: never infer sadness from slow BPM or quiet loudness. */
    fun inferredSadnessWhenValenceAbsent(): Float = 0.0f

    private fun normalizedEntityEntropy(samples: List<RuminationTrackSample>): Float {
        if (samples.size <= 1) return 0f
        val counts = HashMap<String, Int>()
        for (s in samples) {
            val key = s.artistId.ifBlank { s.trackId }
            counts[key] = (counts[key] ?: 0) + 1
        }
        if (counts.size <= 1) return 0f
        val total = samples.size.toDouble()
        var h = 0.0
        for (c in counts.values) {
            val p = c.toDouble() / total
            h -= p * ln(p)
        }
        val maxH = ln(samples.size.toDouble()).coerceAtLeast(1e-9)
        return (h / maxH).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val MAX_WINDOW = 12
    }
}
