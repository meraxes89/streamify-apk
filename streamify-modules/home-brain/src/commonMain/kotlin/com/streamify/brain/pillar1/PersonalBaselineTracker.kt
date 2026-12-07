package com.streamify.brain.pillar1

import com.streamify.brain.api.DeviceFormFactor
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.sqrt

@Serializable
enum class FormFactorClass {
    MOBILE,
    DESKTOP_TABLET,
}

fun DeviceFormFactor.toFormFactorClass(): FormFactorClass = when (this) {
    DeviceFormFactor.DESKTOP,
    DeviceFormFactor.TABLET,
    DeviceFormFactor.TV,
    DeviceFormFactor.WEB_DESKTOP,
    -> FormFactorClass.DESKTOP_TABLET
    DeviceFormFactor.PHONE,
    DeviceFormFactor.WEB_MOBILE,
    DeviceFormFactor.UNKNOWN,
    -> FormFactorClass.MOBILE
}

/**
 * Exponentially weighted moving average + variance tracker with Empirical-Bayes shrinkage.
 */
@Serializable
data class DecayedScalarStat(
    val mean: Float = 0f,
    val variance: Float = 0.04f,
    val effectiveN: Float = 0f,
) {
    fun update(
        value: Float,
        alpha: Float = 0.04f,
    ): DecayedScalarStat {
        if (!value.isFinite()) return this
        val nextN = effectiveN * (1f - alpha) + 1f
        if (effectiveN <= 0f) {
            return DecayedScalarStat(mean = value, variance = 0.04f, effectiveN = 1f)
        }
        val diff = value - mean
        val nextMean = mean + alpha * diff
        val nextVar = ((1f - alpha) * variance + alpha * diff * diff).coerceAtLeast(1e-4f)
        return DecayedScalarStat(mean = nextMean, variance = nextVar, effectiveN = nextN)
    }

    fun shrunkEstimate(
        priorMean: Float,
        kappa: Float,
    ): Float = (effectiveN * mean + kappa * priorMean) / (effectiveN + kappa)

    fun zScore(
        value: Float,
        priorMean: Float,
        kappa: Float,
    ): Float {
        val m = shrunkEstimate(priorMean, kappa)
        val sd = sqrt(variance.coerceAtLeast(1e-4f))
        return ((value - m) / sd).coerceIn(-3.0f, 3.0f)
    }
}

/**
 * Fixed 12-bucket exponential-width histogram with multiplicative decay (`gamma = 0.985`).
 * Zero sorting, zero ring-buffer allocations, O(12) percentile extraction.
 */
@Serializable
data class DecayedLogHistogram(
    val buckets: List<Float> = List(BUCKET_COUNT) { 0f },
    val effectiveN: Float = 0f,
) {
    fun update(
        valueMs: Long,
        gamma: Float = 0.985f,
    ): DecayedLogHistogram {
        val v = max(0L, valueMs)
        val idx = bucketIndexFor(v)
        val next = FloatArray(BUCKET_COUNT) { i ->
            val prev = buckets.getOrElse(i) { 0f }
            prev * gamma + if (i == idx) 1f else 0f
        }
        return DecayedLogHistogram(
            buckets = next.toList(),
            effectiveN = effectiveN * gamma + 1f,
        )
    }

    fun percentileValueMs(
        p: Float,
        priorValueMs: Long,
        kappa: Float,
    ): Long {
        val total = buckets.sum()
        if (total <= 0f) return priorValueMs
        val target = p.coerceIn(0f, 1f) * total
        var cum = 0f
        var obsMs = priorValueMs.toFloat()
        for (i in 0 until BUCKET_COUNT) {
            val w = buckets.getOrElse(i) { 0f }
            if (cum + w >= target && w > 0f) {
                val lo = if (i == 0) 0f else EDGES_MS[i - 1].toFloat()
                val hi = EDGES_MS.getOrElse(i) { 360_000L }.toFloat()
                val frac = ((target - cum) / w).coerceIn(0f, 1f)
                obsMs = lo + frac * (hi - lo)
                break
            }
            cum += w
        }
        return ((effectiveN * obsMs + kappa * priorValueMs.toFloat()) / (effectiveN + kappa)).toLong()
    }

    fun percentileRank(valueMs: Long): Float {
        val total = buckets.sum()
        if (total <= 0f) return 0.5f
        val idx = bucketIndexFor(max(0L, valueMs))
        var cum = 0f
        for (i in 0 until idx) {
            cum += buckets.getOrElse(i) { 0f }
        }
        val inBucket = buckets.getOrElse(idx) { 0f }
        return ((cum + 0.5f * inBucket) / total).coerceIn(0f, 1f)
    }

    companion object {
        const val BUCKET_COUNT = 12
        val EDGES_MS = longArrayOf(
            2_000L,
            4_000L,
            7_000L,
            12_000L,
            20_000L,
            35_000L,
            60_000L,
            90_000L,
            140_000L,
            210_000L,
            300_000L,
        )

        private fun bucketIndexFor(valueMs: Long): Int {
            for (i in EDGES_MS.indices) {
                if (valueMs < EDGES_MS[i]) return i
            }
            return BUCKET_COUNT - 1
        }
    }
}

@Serializable
data class FormFactorBaseline(
    val skipRate: DecayedScalarStat = DecayedScalarStat(),
    val skipLatencyMs: DecayedLogHistogram = DecayedLogHistogram(),
    val outroSkipRatio: DecayedScalarStat = DecayedScalarStat(),
    val lyricsDwellMs: DecayedLogHistogram = DecayedLogHistogram(),
    val sessionDurationMs: DecayedLogHistogram = DecayedLogHistogram(),
    val repeatPlayRatio: DecayedScalarStat = DecayedScalarStat(),
)

@Serializable
data class PersonalBaselineState(
    val mobile: FormFactorBaseline = FormFactorBaseline(),
    val desktopTablet: FormFactorBaseline = FormFactorBaseline(),
) {
    fun forClass(cls: FormFactorClass): FormFactorBaseline = when (cls) {
        FormFactorClass.MOBILE -> mobile
        FormFactorClass.DESKTOP_TABLET -> desktopTablet
    }

    fun updateClass(
        cls: FormFactorClass,
        transform: (FormFactorBaseline) -> FormFactorBaseline,
    ): PersonalBaselineState = when (cls) {
        FormFactorClass.MOBILE -> copy(mobile = transform(mobile))
        FormFactorClass.DESKTOP_TABLET -> copy(desktopTablet = transform(desktopTablet))
    }
}

data class UserBaselineSnapshot(
    val skipRate: Float,
    val skipLatencyP15Ms: Long,
    val skipLatencyP25Ms: Long,
    val skipLatencyP35Ms: Long,
    val skipLatencyP55Ms: Long,
    val outroSkipRatio: Float,
    val lyricsDwellP25Ms: Long,
    val lyricsDwellP50Ms: Long,
    val lyricsDwellP65Ms: Long,
    val repeatPlayRatio: Float,
    private val skipLatencyHist: DecayedLogHistogram,
    private val skipRateStat: DecayedScalarStat,
    private val formFactorClass: FormFactorClass,
) {
    fun skipLatencyPercentile(playedMs: Long): Float =
        skipLatencyHist.percentileRank(playedMs)

    fun skipZ(isSkip: Boolean): Float {
        val prior = if (formFactorClass == FormFactorClass.MOBILE) 0.45f else 0.38f
        return skipRateStat.zScore(if (isSkip) 1f else 0f, prior, 20f)
    }
}

object PersonalBaselineTracker {
    fun snapshot(
        state: PersonalBaselineState,
        formFactor: DeviceFormFactor,
    ): UserBaselineSnapshot {
        val cls = formFactor.toFormFactorClass()
        val b = state.forClass(cls)
        val skipPrior = if (cls == FormFactorClass.MOBILE) 0.45f else 0.38f
        return UserBaselineSnapshot(
            skipRate = b.skipRate.shrunkEstimate(skipPrior, 20f).coerceIn(0.10f, 0.90f),
            skipLatencyP15Ms = b.skipLatencyMs.percentileValueMs(0.15f, 4_500L, 15f),
            skipLatencyP25Ms = b.skipLatencyMs.percentileValueMs(0.25f, 10_000L, 15f),
            skipLatencyP35Ms = b.skipLatencyMs.percentileValueMs(0.35f, 16_000L, 15f),
            skipLatencyP55Ms = b.skipLatencyMs.percentileValueMs(0.55f, 28_000L, 15f),
            outroSkipRatio = b.outroSkipRatio.shrunkEstimate(0.84f, 15f).coerceIn(0.65f, 0.95f),
            lyricsDwellP25Ms = b.lyricsDwellMs.percentileValueMs(0.25f, 7_000L, 10f),
            lyricsDwellP50Ms = b.lyricsDwellMs.percentileValueMs(0.50f, 18_000L, 10f),
            lyricsDwellP65Ms = b.lyricsDwellMs.percentileValueMs(0.65f, 28_000L, 10f),
            repeatPlayRatio = b.repeatPlayRatio.shrunkEstimate(0.15f, 25f).coerceIn(0.0f, 0.90f),
            skipLatencyHist = b.skipLatencyMs,
            skipRateStat = b.skipRate,
            formFactorClass = cls,
        )
    }

    /**
     * Updates within-person baselines strictly from non-quarantined, non-private plays.
     */
    fun updateOnPlay(
        state: PersonalBaselineState,
        formFactor: DeviceFormFactor,
        isQuarantined: Boolean,
        isSkip: Boolean,
        playedMs: Long,
        durationMs: Long,
        isOutroImpatience: Boolean,
        isSocialOrOfflineSkip: Boolean,
        lyricsDwellMs: Long?,
        isRepeat: Boolean,
    ): PersonalBaselineState {
        if (isQuarantined || isSocialOrOfflineSkip) return state
        val cls = formFactor.toFormFactorClass()
        return state.updateClass(cls) { b ->
            var next = b.copy(
                skipRate = b.skipRate.update(if (isSkip) 1f else 0f),
                repeatPlayRatio = b.repeatPlayRatio.update(if (isRepeat) 1f else 0f),
            )
            if (isSkip && !isOutroImpatience && playedMs >= 0L) {
                next = next.copy(skipLatencyMs = next.skipLatencyMs.update(playedMs))
            }
            if (isOutroImpatience && durationMs > 0L) {
                val ratio = (playedMs.toFloat() / durationMs.toFloat()).coerceIn(0.5f, 1f)
                next = next.copy(outroSkipRatio = next.outroSkipRatio.update(ratio))
            }
            if (lyricsDwellMs != null && lyricsDwellMs > 0L) {
                next = next.copy(lyricsDwellMs = next.lyricsDwellMs.update(lyricsDwellMs))
            }
            next
        }
    }

    fun updateSessionDuration(
        state: PersonalBaselineState,
        formFactor: DeviceFormFactor,
        isQuarantined: Boolean,
        sessionDurationMs: Long,
    ): PersonalBaselineState {
        if (isQuarantined || sessionDurationMs <= 0L) return state
        return state.updateClass(formFactor.toFormFactorClass()) { b ->
            b.copy(sessionDurationMs = b.sessionDurationMs.update(sessionDurationMs))
        }
    }
}
