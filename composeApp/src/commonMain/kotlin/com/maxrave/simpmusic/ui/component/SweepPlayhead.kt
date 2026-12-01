package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

// How the sweep's own clock tracks the reported position: the time it takes to close most of a
// gap, the largest gap it closes gradually rather than jumping, and how far past the last report
// it will run on its own.
internal const val SWEEP_CATCH_UP_MS = 150.0
internal const val SWEEP_SNAP_MS = 500.0
internal const val SWEEP_MAX_EXTRAPOLATION_MS = 250.0

/**
 * Advances the frame-clocked lyric playhead by one frame without restarting on every player tick.
 * Extrapolates up to [SWEEP_MAX_EXTRAPOLATION_MS] past [reported], closes small gaps over
 * [SWEEP_CATCH_UP_MS] without ever running backwards, and snaps immediately on seeks larger than
 * [SWEEP_SNAP_MS].
 */
internal fun advanceSweepPlayhead(
    position: Double,
    reported: Long,
    elapsedSinceReportMs: Double,
    stepMs: Double,
): Double {
    val target = reported + elapsedSinceReportMs.coerceIn(0.0, SWEEP_MAX_EXTRAPOLATION_MS)
    return if (abs(target - position) > SWEEP_SNAP_MS) {
        target
    } else {
        val advanced = position + stepMs.coerceAtLeast(0.0)
        max(
            position,
            advanced + (target - advanced) * (stepMs.coerceAtLeast(0.0) / SWEEP_CATCH_UP_MS).coerceAtMost(1.0),
        )
    }
}

/**
 * Frame-clocked playhead shared by the Classic and Apple Music word-synced lyrics renderers.
 * Positions arrive roughly every 50 ms, a frame or two late and never aligned to a display frame.
 * Rather than restarting from each tick, this keeps its own time on the frame clock and eases
 * toward the latest report so word wipes advance monotonically without stalling or skipping.
 */
@Composable
internal fun rememberSweepPlayhead(
    rawMs: Long,
    running: Boolean,
): State<Long> {
    val playhead = remember { mutableLongStateOf(rawMs) }
    val latestRaw by rememberUpdatedState(rawMs)
    LaunchedEffect(running) {
        if (!running) {
            snapshotFlow { latestRaw }.collect { playhead.longValue = it }
            return@LaunchedEffect
        }
        var reported = latestRaw
        var reportedAt = -1L
        var lastFrame = -1L
        var position = playhead.longValue.toDouble()
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                if (reportedAt < 0L || latestRaw != reported) {
                    reported = latestRaw
                    reportedAt = now
                }
                val stepMs = if (lastFrame < 0L) 0.0 else (now - lastFrame) / 1_000_000.0
                lastFrame = now
                position =
                    advanceSweepPlayhead(
                        position = position,
                        reported = reported,
                        elapsedSinceReportMs = (now - reportedAt) / 1_000_000.0,
                        stepMs = stepMs,
                    )
                playhead.longValue = position.roundToLong()
            }
        }
    }
    return playhead
}
