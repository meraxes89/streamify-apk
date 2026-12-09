package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/**
 * True while media playback is actively playing. Idle animations (`AudioPlayingIndicator`,
 * `SireenBrandingBadge`, `WrappedHomeCard`) gate on this to park at 0 Hz when paused.
 */
val LocalPlaybackActive = staticCompositionLocalOf { false }

/**
 * Zero-recomposition playhead clock updated by [com.maxrave.simpmusic.viewModel.SharedViewModel]
 * on media state transitions and read inside draw-phase scopes (`Canvas` / `drawBehind`) to
 * extrapolate 20 Hz player ticks smoothly to 120 Hz while playing.
 */
@Stable
class NativePlayheadClock(
    private val nanoClock: () -> Long = { TimeSource.Monotonic.markNow().elapsedNow().inWholeNanoseconds },
) {
    @Volatile
    var positionMs: Long = 0L
        private set

    @Volatile
    var durationMs: Long = 0L
        private set

    @Volatile
    var isPlaying: Boolean = false
        private set

    @Volatile
    var isBuffering: Boolean = false
        private set

    @Volatile
    private var sampleAnchorNanos: Long = nanoClock()

    fun update(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        nowNanos: Long = nanoClock(),
    ) {
        this.positionMs = positionMs.coerceAtLeast(0L)
        this.durationMs = durationMs.coerceAtLeast(0L)
        this.isPlaying = isPlaying
        this.isBuffering = isBuffering
        this.sampleAnchorNanos = nowNanos
    }

    fun extrapolatedPositionMs(nowNanos: Long = nanoClock()): Long {
        val base = positionMs
        if (!isPlaying || isBuffering) return base
        val elapsedMs = ((nowNanos - sampleAnchorNanos) / 1_000_000L).coerceAtLeast(0L)
        val extrapolated = base + elapsedMs
        val cap = durationMs
        return if (cap > 0L) extrapolated.coerceAtMost(cap) else extrapolated
    }
}

/**
 * Binary-searches sorted [timestampsMs] for the active lyric line index at [positionMs],
 * returning `-1` when [positionMs] precedes the first timestamp or [timestampsMs] is empty.
 */
internal fun findActiveLyricIndex(
    timestampsMs: LongArray,
    positionMs: Long,
): Int {
    if (timestampsMs.isEmpty() || positionMs < timestampsMs[0]) return -1
    var low = 0
    var high = timestampsMs.lastIndex
    var best = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (timestampsMs[mid] <= positionMs) {
            best = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return best
}
