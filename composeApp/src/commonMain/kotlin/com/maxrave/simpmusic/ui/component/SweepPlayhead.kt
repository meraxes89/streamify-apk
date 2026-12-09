package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.time.TimeSource

/**
 * Whether the app is on screen (resumed). A composition outlives the activity
 * being stopped, so frame loops started from one keep running with the screen
 * off unless they ask. Gate continuous work on this, never playback itself.
 */
@Composable
internal fun rememberIsForeground(): State<Boolean> {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    return rememberUpdatedState(foreground)
}

/**
 * Turns consecutive raw position reports into an announced-jump sequence:
 * the value changes exactly when the playhead moved on purpose (a seek, a
 * skip, a restart) rather than drifting. Core's `TimeLine` carries no seek
 * stamp, so the jump is inferred from the reports themselves — backwards by
 * more than a reporting wobble, or forwards far beyond what the learned
 * rate explains. Printed lyrics offset changes (Bluetooth attach, manual
 * offset edits) move reports by far less than either threshold.
 */
private class RawJumpTracker {
    private var sequence = 0L
    private var previousRaw = Long.MIN_VALUE
    private var previousAtMs = Double.NaN
    private var rateEstimate = 1.0

    fun discontinuityFor(
        rawMs: Long,
        nowMs: Double,
        playing: Boolean,
    ): Long {
        if (previousRaw == Long.MIN_VALUE) {
            previousRaw = rawMs
            previousAtMs = nowMs
            return sequence
        }
        val dt = nowMs - previousAtMs
        if (dt > 0.0) {
            if (playing && dt >= MIN_RATE_PAIR_MS && dt <= MAX_RATE_PAIR_MS) {
                val measured = ((rawMs - previousRaw) / dt).coerceIn(MIN_RATE, MAX_RATE)
                rateEstimate += (measured - rateEstimate) * RATE_LEARNING
            }
            val expected = previousRaw + dt * rateEstimate
            if (rawMs < previousRaw - BACKWARD_JUMP_MS || rawMs - expected > FORWARD_JUMP_MS) {
                sequence++
            }
        }
        previousRaw = rawMs
        previousAtMs = nowMs
        return sequence
    }

    private companion object {
        const val BACKWARD_JUMP_MS = 250L
        const val FORWARD_JUMP_MS = 1_500.0
        const val MIN_RATE_PAIR_MS = 100.0
        const val MAX_RATE_PAIR_MS = 2_000.0
        const val RATE_LEARNING = 0.5
        const val MIN_RATE = 0.25
        const val MAX_RATE = 4.0
    }
}

private val MONOTONIC_ORIGIN = TimeSource.Monotonic.markNow()

private fun monotonicNowMs(): Double = MONOTONIC_ORIGIN.elapsedNow().inWholeNanoseconds / 1_000_000.0

/**
 * Frame-clocked lyric playhead shared by the Classic and Apple Music
 * word-synced renderers, driven by the steered [LyricClock]: player reports
 * (roughly every 50–200 ms, a frame or two late) only steer a clock that
 * runs on display frames in between, so word wipes advance monotonically,
 * a 1.25x song stays in step by itself, and nothing moves backwards except
 * an announced seek.
 *
 * The frame loop runs only while [running] intent holds — playing, [active],
 * and foreground — and asks for no frames otherwise. Paused, the display
 * holds; not running, the playhead follows each report outright, as before.
 *
 * The returned state is meant to be read in draw/derived contexts, not
 * composition: it changes every frame by design.
 */
@Composable
internal fun rememberSweepPlayhead(
    rawMs: Long,
    running: Boolean,
    isPlaying: Boolean = true,
    active: Boolean = true,
): State<Long> =
    rememberSweepPlayheadState(
        rawState = rememberUpdatedState(rawMs),
        running = running,
        isPlaying = isPlaying,
        active = active,
    )

/**
 * State-fed variant for panel-level clocks (#538 P3): the caller publishes raw
 * player reports into [rawState] from a collector (no composition read), and
 * this reads them only inside snapshot/frame contexts — so the panel body
 * never recomposes per report while the frame loop still publishes every frame.
 */
@Composable
internal fun rememberSweepPlayheadState(
    rawState: State<Long>,
    running: Boolean,
    isPlaying: Boolean = true,
    active: Boolean = true,
): State<Long> {
    val playhead = remember { mutableLongStateOf(Snapshot.withoutReadObservation { rawState.value }) }
    val engine = remember { LyricClock(Snapshot.withoutReadObservation { rawState.value }) }
    val tracker = remember { RawJumpTracker() }
    val latestPlaying by rememberUpdatedState(isPlaying)
    val foregroundState = rememberIsForeground()
    val foreground by foregroundState
    val effectiveActive = running && active

    fun readingAt(nowMs: Double): LyricClockReading =
        LyricClockReading(
            positionMs = rawState.value,
            sampledAtMs = nowMs,
            discontinuity = tracker.discontinuityFor(rawState.value, nowMs, latestPlaying),
            isPlaying = latestPlaying,
        )

    // Observe transport state with the reading, so a pause or seek lands even
    // where no frame loop is running, and a hidden surface keeps following
    // reports so it is right when shown again.
    LaunchedEffect(engine, isPlaying, effectiveActive, foreground) {
        snapshotFlow {
            val now = monotonicNowMs()
            readingAt(now) to now
        }.collect { (reading, now) ->
            engine.observe(reading, now, active = effectiveActive && foreground)?.let { held ->
                playhead.longValue = held
            }
        }
    }

    // One loop for the whole run, keyed on transport rather than on the
    // reading, so a new report never restarts it and spends a frame waiting
    // for its first frame time. Every start is a fresh run from the latest
    // reading, so a pause or background spell is not one very long frame.
    LaunchedEffect(engine, isPlaying, effectiveActive, foreground) {
        if (!isPlaying || !effectiveActive || !foreground) return@LaunchedEffect
        engine.restart()
        while (true) {
            withInfiniteAnimationFrameNanos {
                val now = monotonicNowMs()
                playhead.longValue = engine.frame(now, readingAt(now))
            }
        }
    }
    return playhead
}