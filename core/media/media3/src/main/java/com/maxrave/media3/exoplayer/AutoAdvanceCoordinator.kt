package com.maxrave.media3.exoplayer

import kotlin.math.abs

/**
 * Diagnostic snapshot emitted at track-end, late-append, crossfade-failure, EOS-stall, and
 * manual-next boundaries to pinpoint auto-advance failures in logcat.
 */
internal data class AutoAdvanceSnapshot(
    val event: String,
    val internalState: String,
    val exoState: Int,
    val playWhenReady: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val bufferedMs: Long,
    val currentIndex: Int,
    val playlistSize: Int,
    val isCrossfading: Boolean,
) {
    fun format(): String =
        "AutoAdvance[$event] state=$internalState exo=$exoState pwr=$playWhenReady " +
            "pos=$positionMs/$durationMs buf=$bufferedMs idx=$currentIndex/$playlistSize " +
            "xfade=$isCrossfading"
}

/**
 * Pure state-machine coordinator for auto-advance recovery:
 * 1. Late-append latch (`AWAITING_NEXT_ITEM`) when a track finishes before `loadMoreCatalog` appends.
 * 2. Bounded near-EOS stall watchdog for truncated adaptive streams or stalled decoders.
 */
internal class AutoAdvanceCoordinator(
    private val clockMs: () -> Long,
    private val latchTtlMs: Long = DEFAULT_LATCH_TTL_MS,
    private val eosWindowMs: Long = DEFAULT_EOS_WINDOW_MS,
    private val eosStallTimeoutMs: Long = DEFAULT_EOS_STALL_TIMEOUT_MS,
    private val minDurationForWatchdogMs: Long = DEFAULT_MIN_DURATION_MS,
    private val eosOvershootGraceMs: Long = DEFAULT_EOS_OVERSHOOT_GRACE_MS,
) {
    var awaitingAutoAdvanceAtMs: Long = 0L
        private set

    private var lastObservedPosMs: Long = -1L
    private var lastObservedBufferedMs: Long = -1L
    private var stuckNearEosSinceMs: Long = 0L

    fun clearLatch() {
        awaitingAutoAdvanceAtMs = 0L
    }

    fun resetStallWatchdog() {
        stuckNearEosSinceMs = 0L
        lastObservedPosMs = -1L
        lastObservedBufferedMs = -1L
    }

    fun clearAll() {
        clearLatch()
        resetStallWatchdog()
    }

    /**
     * Arms the late-append latch when playback reaches natural end-of-playlist while the user
     * still intended continuous playback (`playWhenReady == true`), so a subsequent queue append
     * within [latchTtlMs] resumes auto-advance automatically.
     */
    fun armLatchIfEligible(
        playWhenReady: Boolean,
        hasNext: Boolean,
        isRepeatOne: Boolean,
    ) {
        if (!hasNext && !isRepeatOne && playWhenReady) {
            awaitingAutoAdvanceAtMs = clockMs().coerceAtLeast(1L)
        } else {
            clearLatch()
        }
    }

    /**
     * Returns `true` (and consumes the latch) when a playlist append lands within [latchTtlMs] of
     * a natural end-of-playlist `ENDED` state.
     */
    fun shouldAdvanceOnAppend(
        isEnded: Boolean,
        previousSize: Int,
        newSize: Int,
        hasNext: Boolean,
    ): Boolean {
        val armedAt = awaitingAutoAdvanceAtMs
        if (armedAt <= 0L) return false
        val withinTtl = (clockMs() - armedAt) in 0L..latchTtlMs
        if (!withinTtl) {
            clearLatch()
            return false
        }
        if (isEnded && newSize > previousSize && hasNext) {
            clearLatch()
            return true
        }
        return false
    }

    /**
     * Evaluates whether playback has stalled near true EOS (`remaining <= eosWindowMs`) without
     * position progress or buffer growth for at least [eosStallTimeoutMs]. Never triggers mid-track.
     */
    fun evaluateNearEosStall(
        durationMs: Long,
        positionMs: Long,
        bufferedMs: Long,
        playWhenReady: Boolean,
        isReadyOrBuffering: Boolean,
    ): Boolean {
        val remaining = durationMs - positionMs
        val nearEos =
            durationMs > minDurationForWatchdogMs &&
                positionMs >= 0L &&
                remaining <= eosWindowMs &&
                playWhenReady &&
                isReadyOrBuffering

        if (!nearEos) {
            stuckNearEosSinceMs = 0L
            lastObservedPosMs = positionMs
            lastObservedBufferedMs = bufferedMs
            return false
        }

        // If playback has already overshot the container duration by >= eosOvershootGraceMs,
        // the underlying stream/sink is hung past EOS even if the position clock keeps advancing.
        if (positionMs >= durationMs + eosOvershootGraceMs) {
            resetStallWatchdog()
            return true
        }

        // If the buffer is still actively growing below EOS, let ExoPlayer finish buffering.
        val bufferGrowingBelowEos =
            bufferedMs >= 0L &&
                lastObservedBufferedMs >= 0L &&
                bufferedMs > lastObservedBufferedMs + BUFFER_GROWTH_THRESHOLD_MS &&
                bufferedMs < durationMs - eosWindowMs
        if (bufferGrowingBelowEos) {
            stuckNearEosSinceMs = 0L
            lastObservedPosMs = positionMs
            lastObservedBufferedMs = bufferedMs
            return false
        }

        val now = clockMs()
        if (lastObservedPosMs >= 0L && abs(positionMs - lastObservedPosMs) < POSITION_DELTA_EPSILON_MS) {
            if (stuckNearEosSinceMs == 0L) {
                stuckNearEosSinceMs = now
            } else if (now - stuckNearEosSinceMs >= eosStallTimeoutMs) {
                resetStallWatchdog()
                return true
            }
        } else {
            stuckNearEosSinceMs = 0L
            lastObservedPosMs = positionMs
        }
        lastObservedBufferedMs = bufferedMs
        return false
    }

    /**
     * Returns `true` when a playback error occurs at or past the near-EOS window while the user
     * intended continuous playback (`playWhenReady == true`) and a next track is available.
     */
    fun shouldTreatErrorAsEos(
        durationMs: Long,
        positionMs: Long,
        playWhenReady: Boolean,
        hasNext: Boolean,
        isRepeatOne: Boolean,
    ): Boolean =
        hasNext &&
            !isRepeatOne &&
            playWhenReady &&
            durationMs > minDurationForWatchdogMs &&
            positionMs >= 0L &&
            (durationMs - positionMs) <= eosWindowMs

    companion object {
        const val DEFAULT_LATCH_TTL_MS = 15_000L
        const val DEFAULT_EOS_WINDOW_MS = 1_500L
        const val DEFAULT_EOS_STALL_TIMEOUT_MS = 2_000L
        const val DEFAULT_MIN_DURATION_MS = 5_000L
        const val DEFAULT_EOS_OVERSHOOT_GRACE_MS = 2_000L
        private const val POSITION_DELTA_EPSILON_MS = 25L
        private const val BUFFER_GROWTH_THRESHOLD_MS = 100L
    }
}