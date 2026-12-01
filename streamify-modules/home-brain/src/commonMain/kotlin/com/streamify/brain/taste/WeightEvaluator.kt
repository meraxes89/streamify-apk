package com.streamify.brain.taste

import com.streamify.brain.api.Signal
import com.streamify.brain.config.DecayPolicy
import com.streamify.brain.config.WeightPolicy
import kotlin.math.pow

internal enum class WeightChannel {
    PLAY_POSITIVE,
    SKIP_PENALTY,
    FAVORITE,
    NONE,
}

internal data class EvaluatedSignalWeight(
    val channel: WeightChannel,
    val delta: Double,
    val effectivePlayMassDelta: Double,
)

internal object WeightEvaluator {
    private const val MS_PER_DAY = 86_400_000.0
    private const val MS_PER_HOUR = 3_600_000.0

    fun evaluate(
        signal: Signal,
        weights: WeightPolicy,
        lastTrackPlayEpochMs: Long?,
    ): EvaluatedSignalWeight = when (signal) {
        is Signal.Played -> {
            val ratio = completionRatio(signal.playedMs, signal.durationMs)
            val isRepeat = lastTrackPlayEpochMs != null &&
                signal.atEpochMs >= lastTrackPlayEpochMs &&
                (signal.atEpochMs - lastTrackPlayEpochMs) <= weights.repeatWindowHours * MS_PER_HOUR

            when {
                ratio >= weights.fullPlayThresholdRatio -> EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = if (isRepeat) weights.repeatPlayWeight else weights.fullPlayWeight,
                    effectivePlayMassDelta = ratio.coerceIn(0.75, 1.5),
                )
                ratio >= weights.partialPlayMinRatio -> EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = weights.partialPlayWeight,
                    effectivePlayMassDelta = ratio,
                )
                else -> EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = weights.minPlaybackWeight,
                    effectivePlayMassDelta = 0.0,
                )
            }
        }

        is Signal.Skipped -> {
            val ratio = if (signal.durationMs <= 0L) {
                0.0
            } else {
                completionRatio(signal.playedMs, signal.durationMs)
            }
            when {
                ratio >= weights.outroSkipMinRatio -> EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = weights.outroSkipWeight,
                    effectivePlayMassDelta = ratio.coerceIn(0.85, 1.0),
                )
                ratio < weights.earlySkipMaxRatio && signal.playedMs < weights.earlySkipMaxPlayedMs -> EvaluatedSignalWeight(
                    channel = WeightChannel.SKIP_PENALTY,
                    delta = weights.earlySkipPenalty,
                    effectivePlayMassDelta = 0.0,
                )
                ratio >= weights.partialPlayMinRatio -> EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = weights.partialPlayWeight * 0.5,
                    effectivePlayMassDelta = ratio * 0.5,
                )
                else -> EvaluatedSignalWeight(
                    channel = WeightChannel.SKIP_PENALTY,
                    delta = weights.earlySkipPenalty * 0.25,
                    effectivePlayMassDelta = 0.0,
                )
            }
        }

        is Signal.Liked -> EvaluatedSignalWeight(
            channel = WeightChannel.FAVORITE,
            delta = if (signal.isLiked) weights.likedWeight else weights.unlikedPenalty,
            effectivePlayMassDelta = 0.0,
        )

        is Signal.PlaylistAdded -> EvaluatedSignalWeight(
            channel = WeightChannel.FAVORITE,
            delta = weights.playlistAddedWeight,
            effectivePlayMassDelta = 0.0,
        )

        is Signal.PlaylistRemoved -> EvaluatedSignalWeight(
            channel = WeightChannel.FAVORITE,
            delta = weights.playlistRemovedPenalty,
            effectivePlayMassDelta = 0.0,
        )

        is Signal.SearchIntent -> EvaluatedSignalWeight(
            channel = WeightChannel.PLAY_POSITIVE,
            delta = weights.searchIntentWeight,
            effectivePlayMassDelta = 0.0,
        )

        is Signal.Impressed -> {
            if (signal.dwellMs >= weights.impressionDwellMinMs && signal.visibleFraction >= 0.5f) {
                EvaluatedSignalWeight(
                    channel = WeightChannel.PLAY_POSITIVE,
                    delta = weights.impressionDwellWeight * signal.visibleFraction.coerceIn(0.5f, 1.0f),
                    effectivePlayMassDelta = 0.0,
                )
            } else {
                EvaluatedSignalWeight(
                    channel = WeightChannel.NONE,
                    delta = 0.0,
                    effectivePlayMassDelta = 0.0,
                )
            }
        }

        is Signal.Anchor,
        is Signal.Vetoed,
        is Signal.Unvetoed,
        -> EvaluatedSignalWeight(
            channel = WeightChannel.NONE,
            delta = 0.0,
            effectivePlayMassDelta = 0.0,
        )
    }

    fun decayFactor(deltaMs: Long, halfLifeDays: Double): Double {
        if (deltaMs <= 0L || halfLifeDays <= 0.0) return 1.0
        val days = deltaMs.toDouble() / MS_PER_DAY
        return 0.5.pow(days / halfLifeDays)
    }

    fun anchorShrinkage(totalEffectivePlayMass: Double, decay: DecayPolicy): Double {
        val prior = decay.anchorPriorMass.coerceAtLeast(1.0)
        return (prior / (prior + totalEffectivePlayMass.coerceAtLeast(0.0))).coerceIn(0.0, 1.0)
    }

    private fun completionRatio(playedMs: Long, durationMs: Long): Double {
        if (playedMs <= 0L) return 0.0
        if (durationMs <= 0L) return 1.0
        return (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5)
    }
}
