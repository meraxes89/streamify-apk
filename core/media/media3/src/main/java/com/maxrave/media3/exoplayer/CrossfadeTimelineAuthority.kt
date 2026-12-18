package com.maxrave.media3.exoplayer

import kotlin.math.abs

/** First-class hot-swap state read by [CrossfadeTriggerPolicy] (P1-7). */
internal enum class CrossfadeHotSwapState {
    IDLE,
    PENDING_SWAP,
    SWAPPED,
    FAILED,
}

/** Immutable timeline snapshot passed into [CrossfadeTriggerPolicy.evaluate]. */
internal data class CrossfadeTimelineSnapshot(
    val canonicalDurationMs: Long,
    val playerDurationMs: Long,
    val positionMs: Long,
    val hotSwapState: CrossfadeHotSwapState,
    val configuredCrossfadeMs: Long,
)

/** Outcome of evaluating whether a track should trigger, wait for, or suspend crossfade. */
internal sealed interface CrossfadeTriggerDecision {
    data class Suspended(
        val reason: String,
    ) : CrossfadeTriggerDecision

    data class Wait(
        val effectiveDurationMs: Long,
        val effectiveFadeWindowMs: Long,
        val triggerPositionMs: Long,
        val remainingMs: Long,
    ) : CrossfadeTriggerDecision

    data class Trigger(
        val effectiveDurationMs: Long,
        val effectiveFadeWindowMs: Long,
        val triggerPositionMs: Long,
        val remainingMs: Long,
    ) : CrossfadeTriggerDecision
}

/**
 * Single timeline authority resolving effective track duration and fade window
 * so truncated preview headers or pending hot-swaps never mis-time crossfades.
 */
internal object CrossfadeTimelineAuthority {
    const val DURATION_DRIFT_TOLERANCE_MS: Long = 10_000L

    fun resolveEffectiveDurationMs(
        canonicalDurationMs: Long,
        playerDurationMs: Long,
    ): Long =
        when {
            playerDurationMs > 0L &&
                (canonicalDurationMs <= 0L || abs(playerDurationMs - canonicalDurationMs) <= DURATION_DRIFT_TOLERANCE_MS) -> {
                playerDurationMs
            }
            canonicalDurationMs > 0L -> canonicalDurationMs
            else -> 0L
        }

    fun resolveEffectiveFadeWindowMs(
        configuredCrossfadeMs: Long,
        effectiveDurationMs: Long,
    ): Long {
        if (configuredCrossfadeMs <= 0L || effectiveDurationMs <= 0L) return 0L
        return minOf(configuredCrossfadeMs, effectiveDurationMs / 3L)
    }
}

/** Pure trigger evaluator replacing external crossfade holds with explicit state gating. */
internal object CrossfadeTriggerPolicy {
    fun evaluate(snapshot: CrossfadeTimelineSnapshot): CrossfadeTriggerDecision {
        if (snapshot.hotSwapState == CrossfadeHotSwapState.PENDING_SWAP) {
            return CrossfadeTriggerDecision.Suspended("hot_swap_pending")
        }
        val effectiveDurationMs =
            CrossfadeTimelineAuthority.resolveEffectiveDurationMs(
                canonicalDurationMs = snapshot.canonicalDurationMs,
                playerDurationMs = snapshot.playerDurationMs,
            )
        if (effectiveDurationMs <= 0L) {
            return CrossfadeTriggerDecision.Suspended("duration_unknown")
        }
        val effectiveFadeMs =
            CrossfadeTimelineAuthority.resolveEffectiveFadeWindowMs(
                configuredCrossfadeMs = snapshot.configuredCrossfadeMs,
                effectiveDurationMs = effectiveDurationMs,
            )
        if (effectiveFadeMs <= 0L) {
            return CrossfadeTriggerDecision.Suspended("fade_disabled")
        }
        val positionMs = snapshot.positionMs.coerceAtLeast(0L)
        val remainingMs = (effectiveDurationMs - positionMs).coerceAtLeast(0L)
        val triggerPosMs = (effectiveDurationMs - effectiveFadeMs).coerceAtLeast(1_000L)

        return if (positionMs >= triggerPosMs) {
            CrossfadeTriggerDecision.Trigger(
                effectiveDurationMs = effectiveDurationMs,
                effectiveFadeWindowMs = effectiveFadeMs,
                triggerPositionMs = triggerPosMs,
                remainingMs = remainingMs,
            )
        } else {
            CrossfadeTriggerDecision.Wait(
                effectiveDurationMs = effectiveDurationMs,
                effectiveFadeWindowMs = effectiveFadeMs,
                triggerPositionMs = triggerPosMs,
                remainingMs = remainingMs,
            )
        }
    }
}
