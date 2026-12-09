package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import com.maxrave.simpmusic.expect.ui.BindSovereignGraphicsEnvironment
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.FrameTimingSample
import com.streamify.graphics.governor.FrameTimingSource
import kotlin.time.TimeSource

/**
 * Attaches platform thermal, Low Power Mode, display refresh, and (where
 * supported, e.g. Android `Window.FrameMetrics`) real frame-pacing observers
 * when the Sovereign GPU beta is enabled. Detached immediately when the toggle
 * turns off.
 */
@Composable
fun SovereignGraphicsFrameMonitor(enabled: Boolean) {
    if (!enabled) return
    BindSovereignGraphicsEnvironment(enabled = true)
}

/**
 * Measures synchronous **CPU-side Compose draw-traversal duration** via
 * [Modifier.drawWithContent] only when a frame actually draws (zero idle
 * animation wakeups and zero conflict with `DesktopFrameGovernor`), feeding
 * [SovereignGraphicsRuntime.recordCpuDrawDuration].
 *
 * This explicitly does **not** measure GPU execution completion or frame
 * presentation pacing; [com.streamify.graphics.governor.TierGovernor] never
 * uses CPU draw duration to promote tiers or substitute for frame-pacing
 * metrics (issue #405).
 */
fun Modifier.sovereignFrameTiming(enabled: Boolean): Modifier {
    if (!enabled || SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge) return this
    return this.drawWithContent {
        val mark = TimeSource.Monotonic.markNow()
        drawContent()
        val elapsedNanos = mark.elapsedNow().inWholeNanoseconds
        recordMeasuredCpuDrawDurationNanos(elapsedNanos)
    }
}

private const val MAX_SAMPLE_FRAME_MS = 150.0

internal fun nanosToBoundedMs(durationNanos: Long): Double? {
    if (durationNanos <= 0L) return null
    val ms = durationNanos / 1_000_000.0
    return if (ms.isFinite() && ms > 0.0 && ms <= MAX_SAMPLE_FRAME_MS) ms else null
}

internal fun recordMeasuredCpuDrawDurationNanos(
    durationNanos: Long,
    sink: (Double) -> Unit = SovereignGraphicsRuntime::recordCpuDrawDuration,
): Boolean {
    val ms = nanosToBoundedMs(durationNanos) ?: return false
    sink(ms)
    return true
}

internal fun buildPlatformFrameMetricsSample(
    totalDurationNanos: Long,
    cpuDrawDurationNanos: Long,
    gpuDurationNanos: Long?,
    isFirstDrawFrame: Boolean = false,
): FrameTimingSample? {
    if (isFirstDrawFrame) return null
    val totalMs = nanosToBoundedMs(totalDurationNanos) ?: return null
    val cpuDrawMs = nanosToBoundedMs(cpuDrawDurationNanos)
    val gpuMs = gpuDurationNanos?.let(::nanosToBoundedMs)
    return FrameTimingSample(
        framePacingMs = totalMs,
        cpuDrawDurationMs = cpuDrawMs,
        gpuExecutionMs = gpuMs,
        source = FrameTimingSource.PLATFORM_FRAME_METRICS,
    )
}
