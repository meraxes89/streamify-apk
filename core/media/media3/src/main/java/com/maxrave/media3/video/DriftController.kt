package com.maxrave.media3.video

import kotlin.math.abs

/** Pure hysteresis drift action produced by [DriftController]. */
sealed interface DriftAction {
    /** Within deadband; keep video at nominal audio speed. */
    data class Locked(
        val speed: Float,
    ) : DriftAction

    /** Gentle rate nudge to converge without seeking or keyframe stutter. */
    data class RateNudge(
        val speed: Float,
    ) : DriftAction

    /** Immediate snap seek (gated by cooldown) to recover from large drift. */
    data class HardSnap(
        val targetPositionMs: Long,
        val resetSpeed: Float,
    ) : DriftAction
}

/**
 * Pure Kotlin hysteresis drift controller with closed-loop adaptive EWMA seek lead
 * for a silent companion video player following a sovereign
 * [com.maxrave.domain.mediaservice.version.AudioMasterClock].
 *
 * - Deadband: enters soft-lock when `|drift| > 80 ms`, exits back to locked when `|drift| <= 40 ms`.
 * - Soft-lock: nudges silent video playback speed by ±4% (`1.04x` / `0.96x` relative to audio speed).
 * - Hard-snap: seeks when `|drift| > 450 ms` with a `1_200 ms` cooldown to prevent GOP seek-thrashing.
 * - Adaptive `seekLeadMs`: EWMA initialized at `250 ms` (`(old * 7 + land * 3) / 10`), clamped to
 *   `[50 ms, 1_500 ms]`. When exact decode exceeds `600 ms`, flips [preferForwardBiasedSeek] so
 *   callers can fall back to forward-biased `SeekParameters(0L, 250_000L)`.
 */
class DriftController(
    private val deadbandExitMs: Long = DEFAULT_DEADBAND_EXIT_MS,
    private val deadbandEnterMs: Long = DEFAULT_DEADBAND_ENTER_MS,
    private val hardSnapThresholdMs: Long = DEFAULT_HARD_SNAP_THRESHOLD_MS,
    private val hardSnapCooldownMs: Long = DEFAULT_HARD_SNAP_COOLDOWN_MS,
    private val initialSeekLeadMs: Long = DEFAULT_INITIAL_SEEK_LEAD_MS,
    private val nudgeFactor: Float = DEFAULT_NUDGE_FACTOR,
    private val exactSeekFallbackLatencyMs: Long = EXACT_SEEK_FALLBACK_LATENCY_MS,
) {
    private var softLockActive = false
    private var lastHardSnapElapsedMs = Long.MIN_VALUE

    var seekLeadMs: Long = initialSeekLeadMs.coerceIn(MIN_SEEK_LEAD_MS, MAX_SEEK_LEAD_MS)
        private set

    var preferForwardBiasedSeek: Boolean = false
        private set

    fun reset() {
        softLockActive = false
        lastHardSnapElapsedMs = Long.MIN_VALUE
        seekLeadMs = initialSeekLeadMs.coerceIn(MIN_SEEK_LEAD_MS, MAX_SEEK_LEAD_MS)
        preferForwardBiasedSeek = false
    }

    /** Records observed seek landing latency and updates the EWMA [seekLeadMs]. */
    fun recordSeekLanded(landLatencyMs: Long) {
        val clampedLatency = landLatencyMs.coerceAtLeast(0L)
        seekLeadMs = ((seekLeadMs * 7L + clampedLatency * 3L) / 10L).coerceIn(MIN_SEEK_LEAD_MS, MAX_SEEK_LEAD_MS)
        preferForwardBiasedSeek = clampedLatency > exactSeekFallbackLatencyMs
    }

    /**
     * Evaluates the next sync action for [videoPositionMs] against [targetPositionMs].
     *
     * @param forceImmediateSnap bypasses the deadband/soft-lock zone (e.g. user seek), while still
     * respecting the hard-snap cooldown unless [bypassCooldown] is true.
     */
    fun evaluate(
        videoPositionMs: Long,
        targetPositionMs: Long,
        baseSpeed: Float,
        nowElapsedMs: Long,
        videoDurationMs: Long? = null,
        forceImmediateSnap: Boolean = false,
        bypassCooldown: Boolean = false,
    ): DriftAction {
        val driftMs = videoPositionMs - targetPositionMs
        val absDriftMs = abs(driftMs)
        val cooldownReady =
            bypassCooldown ||
                lastHardSnapElapsedMs == Long.MIN_VALUE ||
                (nowElapsedMs - lastHardSnapElapsedMs) >= hardSnapCooldownMs

        if ((absDriftMs > hardSnapThresholdMs || forceImmediateSnap) && cooldownReady) {
            softLockActive = false
            lastHardSnapElapsedMs = nowElapsedMs
            val leadTarget = (targetPositionMs + seekLeadMs).coerceAtLeast(0L)
            val clamped =
                if (videoDurationMs != null && videoDurationMs > 0L) {
                    leadTarget.coerceAtMost((videoDurationMs - 1L).coerceAtLeast(0L))
                } else {
                    leadTarget
                }
            return DriftAction.HardSnap(
                targetPositionMs = clamped,
                resetSpeed = baseSpeed,
            )
        }

        val threshold = if (softLockActive) deadbandExitMs else deadbandEnterMs
        if (absDriftMs <= threshold) {
            softLockActive = false
            return DriftAction.Locked(speed = baseSpeed)
        }

        softLockActive = true
        val adjustedSpeed =
            if (driftMs < 0L) {
                baseSpeed * (1f + nudgeFactor)
            } else {
                baseSpeed * (1f - nudgeFactor)
            }
        return DriftAction.RateNudge(speed = adjustedSpeed)
    }

    companion object {
        const val DEFAULT_DEADBAND_EXIT_MS = 40L
        const val DEFAULT_DEADBAND_ENTER_MS = 80L
        const val DEFAULT_HARD_SNAP_THRESHOLD_MS = 450L
        const val DEFAULT_HARD_SNAP_COOLDOWN_MS = 1_200L
        const val DEFAULT_INITIAL_SEEK_LEAD_MS = 250L
        const val MIN_SEEK_LEAD_MS = 50L
        const val MAX_SEEK_LEAD_MS = 1_500L
        const val DEFAULT_NUDGE_FACTOR = 0.04f
        const val EXACT_SEEK_FALLBACK_LATENCY_MS = 600L
        const val FORWARD_BIASED_TOLERANCE_AFTER_US = 250_000L
    }
}