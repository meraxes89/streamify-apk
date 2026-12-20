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
 * Pure Kotlin hysteresis drift controller for a silent companion video player
 * following a sovereign [com.maxrave.domain.mediaservice.version.AudioMasterClock].
 *
 * - Deadband: enters soft-lock when `|drift| > 80 ms`, exits back to locked when `|drift| <= 40 ms`.
 * - Soft-lock: nudges silent video playback speed by ±5% (`1.05x` / `0.95x` relative to audio speed).
 * - Hard-snap: seeks when `|drift| > 450 ms` with a `1_500 ms` cooldown to prevent GOP seek-thrashing.
 */
class DriftController(
    private val deadbandExitMs: Long = DEFAULT_DEADBAND_EXIT_MS,
    private val deadbandEnterMs: Long = DEFAULT_DEADBAND_ENTER_MS,
    private val hardSnapThresholdMs: Long = DEFAULT_HARD_SNAP_THRESHOLD_MS,
    private val hardSnapCooldownMs: Long = DEFAULT_HARD_SNAP_COOLDOWN_MS,
    private val decodeLeadMs: Long = DEFAULT_DECODE_LEAD_MS,
    private val nudgeFactor: Float = DEFAULT_NUDGE_FACTOR,
) {
    private var softLockActive = false
    private var lastHardSnapElapsedMs = Long.MIN_VALUE

    fun reset() {
        softLockActive = false
        lastHardSnapElapsedMs = Long.MIN_VALUE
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
            val leadTarget = (targetPositionMs + decodeLeadMs).coerceAtLeast(0L)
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
        const val DEFAULT_HARD_SNAP_COOLDOWN_MS = 1_500L
        const val DEFAULT_DECODE_LEAD_MS = 50L
        const val DEFAULT_NUDGE_FACTOR = 0.05f
    }
}