package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import com.maxrave.simpmusic.expect.ui.BindSovereignGraphicsEnvironment
import com.streamify.graphics.api.SovereignGraphicsRuntime
import kotlin.time.TimeSource

/**
 * Attaches platform thermal, Low Power Mode, and display refresh listeners when the
 * Sovereign GPU beta is enabled. Detached immediately when the toggle turns off.
 */
@Composable
fun SovereignGraphicsFrameMonitor(enabled: Boolean) {
    if (!enabled) return
    BindSovereignGraphicsEnvironment(enabled = true)
}

/**
 * Measures real Compose draw-pass duration via [Modifier.drawWithContent] only when a frame
 * actually renders (zero idle animation wakeups and zero conflict with `DesktopFrameGovernor`),
 * feeding [SovereignGraphicsRuntime.recordFrame].
 */
fun Modifier.sovereignFrameTiming(enabled: Boolean): Modifier {
    if (!enabled) return this
    return this.drawWithContent {
        val mark = TimeSource.Monotonic.markNow()
        drawContent()
        val elapsedNanos = mark.elapsedNow().inWholeNanoseconds
        recordMeasuredDrawDurationNanos(elapsedNanos)
    }
}

private const val MIN_SAMPLE_DRAW_MS = 0.05
private const val MAX_SAMPLE_DRAW_MS = 150.0

internal fun recordMeasuredDrawDurationNanos(
    durationNanos: Long,
    sink: (Double) -> Unit = SovereignGraphicsRuntime::recordFrame,
): Boolean {
    if (durationNanos <= 0L) return false
    val ms = durationNanos / 1_000_000.0
    if (!ms.isFinite() || ms < MIN_SAMPLE_DRAW_MS || ms > MAX_SAMPLE_DRAW_MS) {
        return false
    }
    sink(ms)
    return true
}
