package com.streamify.graphics.governor

/**
 * Provenance of a frame timing measurement delivered to [TierGovernor] and
 * [com.streamify.graphics.telemetry.GraphicsTelemetry].
 *
 * Separating signal sources prevents synchronous CPU Compose draw-traversal
 * timing from being treated as GPU completion or actual frame presentation
 * timing (issue #405).
 */
enum class FrameTimingSource {
    /**
     * Platform frame-delivery metrics with stage breakdown (for example,
     * Android `Window.OnFrameMetricsAvailableListener` providing
     * `TOTAL_DURATION`, `DRAW_DURATION`, and `GPU_DURATION` on API 31+).
     * Eligible for promotion, stepped P95 demotion, and CPU-vs-GPU
     * bottleneck attribution.
     */
    PLATFORM_FRAME_METRICS,

    /**
     * Actual frame-presentation / vsync cadence timing without per-stage
     * CPU/GPU breakdown (for example, Choreographer / DisplayLink frame
     * completion or swap interval). Eligible for promotion and P95 demotion.
     */
    PRESENTATION_PACING,

    /**
     * Synchronous CPU-side Compose `drawWithContent` traversal timing only.
     * Does NOT measure GPU execution or frame presentation. When this is the
     * only available signal, [TierGovernor] enters
     * [TimingFallbackMode.CONSERVATIVE_HOLD]: it never promotes to
     * `Tier1_Ultra` and never falsely demotes GPU shaders on CPU spikes.
     */
    CPU_DRAW_TRAVERSAL_ONLY,
}

/**
 * Explicit governor fallback state when real presentation / GPU timing is
 * unavailable on the host target.
 */
enum class TimingFallbackMode {
    /** Real frame-pacing / presentation timing is driving tier decisions. */
    NONE,

    /**
     * Only CPU-side draw-traversal samples (or no pacing signals yet) have been
     * observed. The governor holds its conservative cold-start tier (capped by
     * hardware ceiling, thermal status, and Low Power Mode) instead of
     * promoting on fast CPU draw times.
     */
    CONSERVATIVE_HOLD,
}

/**
 * Bottleneck attribution derived from the most recent instrumented frame.
 */
enum class WorkloadBottleneck {
    /** Frame completed within live budgets (or no bottleneck identified). */
    NONE,

    /**
     * CPU draw traversal exceeded budget while measured GPU execution remained
     * within budget. GPU shader tiers retain headroom and are not demoted.
     */
    CPU_BOUND,

    /**
     * Actual frame presentation or GPU execution exceeded budget (regardless
     * of how fast CPU draw traversal was).
     */
    GPU_OR_PRESENTATION_BOUND,
}

/**
 * Structured timing sample separating actual frame presentation pacing,
 * synchronous CPU draw-traversal duration, and GPU execution duration.
 *
 * @property framePacingMs End-to-end frame delivery / presentation duration in
 * milliseconds, or `null` when only CPU draw traversal was measured.
 * @property cpuDrawDurationMs Synchronous CPU draw-traversal duration in
 * milliseconds, or `null` if not measured on this sample.
 * @property gpuExecutionMs GPU execution duration in milliseconds when the
 * platform API exposes it (e.g. Android API 31+ `FrameMetrics.GPU_DURATION`),
 * or `null` when unavailable.
 * @property source Provenance of the timing sample.
 */
data class FrameTimingSample(
    val framePacingMs: Double? = null,
    val cpuDrawDurationMs: Double? = null,
    val gpuExecutionMs: Double? = null,
    val source: FrameTimingSource = FrameTimingSource.PRESENTATION_PACING,
) {
    /**
     * True when this sample carries an actual finite, positive presentation /
     * frame-pacing measurement from a non-CPU-only source.
     */
    val hasReliableFramePacing: Boolean
        get() = source != FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY &&
            framePacingMs != null &&
            framePacingMs.isFinite() &&
            framePacingMs > 0.0
}
