package com.maxrave.simpmusic.ui.theme

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import com.maxrave.simpmusic.expect.ui.BindSovereignGraphicsEnvironment
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.FrameTimingSample
import com.streamify.graphics.governor.FrameTimingSource
import kotlin.concurrent.Volatile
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
 * On targets without a platform frame-metrics bridge this probe also pokes
 * [PresentationPacingProbe] so [PresentationPacingFeedEffect] can tell
 * cadence-held animated frames from idle ticks. CPU draw duration alone still
 * never promotes a tier (issue #405); promotion off-Android requires the
 * pacing feed's cadence evidence (see [buildPresentationPacingSample]).
 */
fun Modifier.sovereignFrameTiming(enabled: Boolean): Modifier {
    if (!enabled || SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge) return this
    return this.drawWithContent {
        val mark = TimeSource.Monotonic.markNow()
        drawContent()
        val elapsedNanos = mark.elapsedNow().inWholeNanoseconds
        if (recordMeasuredCpuDrawDurationNanos(elapsedNanos)) {
            PresentationPacingProbe.noteDraw(elapsedNanos / 1_000_000.0)
        }
    }
}

/**
 * Draw-activity hand-off between [Modifier.sovereignFrameTiming] (render thread)
 * and [PresentationPacingFeedEffect] (composition thread). Written only by actual
 * draws; the feed reads it once per display tick. No frame-clock domain mixing:
 * tick deltas come from the animation frame clock, draw durations from
 * `TimeSource.Monotonic`, and only the counters/durations cross between them.
 */
internal object PresentationPacingProbe {
    @Volatile
    var drawCount: Long = 0L
        private set

    @Volatile
    var lastCpuDrawMs: Double = 0.0
        private set

    fun noteDraw(cpuDrawMs: Double) {
        lastCpuDrawMs = cpuDrawMs
        drawCount++
    }
}

/** Ticks further than this after a hidden/background gap are rejected, never fed as work. */
internal const val MAX_PRESENTATION_PACING_GAP_MS = 100.0

/** Tick deltas beyond this multiple of the frame period count as dropped frame(s). */
internal const val PRESENTATION_DROP_FACTOR = 1.5

/**
 * Builds one `PRESENTATION_PACING` sample from a display-clock tick.
 *
 * A raw vsync delta can never be pacing *work* (it equals the frame period even
 * for zero work, which exceeds every governor budget), so the sample is only
 * meaningful together with draw activity:
 *  * no draw since the previous tick (idle/static screen) → `null`, feed nothing;
 *  * cadence held (delta ≤ [PRESENTATION_DROP_FACTOR] × period) → pacing is the
 *    measured CPU draw duration. GPU-bound work cannot hold cadence for long:
 *    sustained overload breaks cadence and lands in the next branch;
 *  * cadence broken → pacing is the raw delta, i.e. dropped-frame evidence that
 *    demotes even when CPU draw was fast.
 *
 * [periodMs] is the *effective* frame period (display period normally; the
 * Desktop governor's unfocused quantization when it applies, so 30 fps ticks
 * there never read as dropped frames). Non-positive/non-finite falls back to 60 Hz.
 */
internal fun buildPresentationPacingSample(
    tickDeltaMs: Double,
    drewSinceLastTick: Boolean,
    lastCpuDrawMs: Double?,
    periodMs: Double,
): FrameTimingSample? {
    if (!drewSinceLastTick) return null
    if (!tickDeltaMs.isFinite() || tickDeltaMs <= 0.0 || tickDeltaMs > MAX_PRESENTATION_PACING_GAP_MS) return null
    val cpuMs = lastCpuDrawMs?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val safePeriodMs = if (periodMs.isFinite() && periodMs > 0.0) periodMs else 1000.0 / 60.0
    val pacingMs = if (tickDeltaMs > PRESENTATION_DROP_FACTOR * safePeriodMs) tickDeltaMs else cpuMs
    return FrameTimingSample(
        framePacingMs = pacingMs,
        cpuDrawDurationMs = cpuMs,
        gpuExecutionMs = null,
        source = FrameTimingSource.PRESENTATION_PACING,
    )
}

/**
 * Display-linked pacing feed for targets without platform frame metrics
 * (iOS / Desktop / Web): every animation-frame clock tick (CADisplayLink on iOS,
 * Skiko vsync under `DesktopFrameGovernor` on Desktop, rAF on Web) forwards one
 * [buildPresentationPacingSample] into [SovereignGraphicsRuntime.recordFramePacing]
 * — but only when the root draw actually happened since the previous tick, so
 * idle screens cost zero samples. Ticks suspend entirely while the platform
 * policy suspends the frame clock (backgrounded / minimized / hidden tab).
 *
 * [periodMsProvider] overrides the display period when a platform governor
 * quantizes the frame clock below display rate (Desktop unfocused 30 fps);
 * `null` means "use the reported display refresh rate".
 */
@Composable
internal fun PresentationPacingFeedEffect(periodMsProvider: () -> Double? = { null }) {
    LaunchedEffect(Unit) {
        var previousTickNanos: Long? = null
        var previousDrawCount = PresentationPacingProbe.drawCount
        while (true) {
            var tickNanos = 0L
            withInfiniteAnimationFrameNanos { frameTimeNanos -> tickNanos = frameTimeNanos }
            val previous = previousTickNanos
            previousTickNanos = tickNanos
            val drawCount = PresentationPacingProbe.drawCount
            val drewSinceLastTick = drawCount != previousDrawCount
            previousDrawCount = drawCount
            if (previous == null) continue
            val tickDeltaMs = (tickNanos - previous) / 1_000_000.0
            val periodMs = periodMsProvider() ?: 1000.0 / SovereignGraphicsRuntime.currentRefreshRateHz()
            buildPresentationPacingSample(
                tickDeltaMs = tickDeltaMs,
                drewSinceLastTick = drewSinceLastTick,
                lastCpuDrawMs = PresentationPacingProbe.lastCpuDrawMs,
                periodMs = periodMs,
            )?.let { sample -> SovereignGraphicsRuntime.recordFramePacing(sample) }
        }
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
