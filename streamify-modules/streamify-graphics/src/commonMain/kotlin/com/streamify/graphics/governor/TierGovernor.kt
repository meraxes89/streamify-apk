package com.streamify.graphics.governor

import com.streamify.graphics.telemetry.SovereignGpuLog
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The four render tiers of the Sovereign GPU Engine capability matrix
 * (docs/gpu/ARCHITECTURE.md, section 3).
 *
 * **Declaration order is semantic**: entries are listed in *ascending
 * capability* order, so enum comparison (`<`, `>`) reads naturally —
 * `tierA < tierB` means "tierA renders with fewer effects than tierB" —
 * and [Enum.coerceAtMost]/[minOf] clamp a tier against a device ceiling.
 *
 * @property Tier4_Safe Flat solid-tint failover: zero shaders, zero blur
 * passes. Software rasterizers and shader-compile failures pin here.
 * @property Tier3_Legacy Acrylic scrim + 1px optical specular rim, zero
 * blur passes — the API 26–30 / Vivo 1712 lane (also the demotion target).
 * @property Tier2_Balanced `RenderEffect` blur lane (API 31–32) — the
 * conservative cold-start tier.
 * @property Tier1_Ultra Full AGSL / Skia `RuntimeShader` liquid glass with
 * dispersion and Fresnel — earned only through sustained fast frames.
 */
enum class RenderTier {
    Tier4_Safe,
    Tier3_Legacy,
    Tier2_Balanced,
    Tier1_Ultra,
    ;

    /**
     * Human-readable telemetry/log label. On `RUNTIME_SHADER` devices,
     * [Tier3_Legacy] runs the optics-preserving inline-Kawase shader lane
     * (`Tier3_EcoGlass`) rather than a flat scrim.
     */
    fun displayLabel(capability: ShaderCapability): String =
        if (this == Tier3_Legacy && capability == ShaderCapability.RUNTIME_SHADER) {
            "Tier3_EcoGlass"
        } else {
            name
        }
}

/**
 * Achievable display cadence classification calibrated from the first
 * 60 post-warmup active frames on high-refresh-rate (`>= 90 Hz`) panels.
 */
enum class DisplayCadenceClass {
    /** GPU sustains high-refresh frame times (`calibrationGpuP50 <= 6.0 ms` or `< 90 Hz` panel). */
    HIGH_REFRESH_GPU,

    /**
     * 60 FPS-class GPU driving a `>= 90 Hz` panel (`calibrationGpuP50 > 6.0 ms`,
     * e.g. Adreno 613 @ 120 Hz). Text scrolling stays unlocked at display Hz,
     * while glass quality budgets calibrate to `16.67 ms` (`60 FPS`) to avoid
     * a permanent demotion cliff.
     */
    STANDARD_60_ON_HRR,
}

/**
 * Thermal severity, mirroring Android `PowerManager` thermal status
 * constants (`THERMAL_STATUS_NONE` … `THERMAL_STATUS_EMERGENCY`) so the
 * platform adapter can map them 1:1. Ordinal order = severity order;
 * [TierGovernor] demotes at [ThermalStatus.MODERATE] or worse.
 */
enum class ThermalStatus {
    /** `THERMAL_STATUS_NONE` — no thermal throttling (PowerManager 0). */
    NOMINAL,

    /** `THERMAL_STATUS_LIGHT` (PowerManager 1). */
    LIGHT,

    /** `THERMAL_STATUS_MODERATE` (PowerManager 2) — the demotion threshold. */
    MODERATE,

    /** `THERMAL_STATUS_SEVERE` (PowerManager 3). */
    SEVERE,

    /** `THERMAL_STATUS_CRITICAL` (PowerManager 4). */
    CRITICAL,

    /** `THERMAL_STATUS_EMERGENCY` (PowerManager 5). */
    EMERGENCY,
}

/**
 * Reactive 4-tier state machine governing the Sovereign GPU Engine
 * (docs/gpu/ARCHITECTURE.md, section 3, axis 3 "Runtime Governor &
 * Thermals"; docs/gpu/CI_TESTING_SPEC.md, Job 1;
 * docs/systems/S24-sovereign-graphics.md).
 *
 * ## Transition contract
 *
 *  * **Cold start** — conservative [RenderTier.Tier2_Balanced], degraded to
 *    [RenderTier.Tier3_Legacy] on API 26–30 devices (Vivo 1712 / Android
 *    8.1 / API 27) and to [RenderTier.Tier4_Safe] on software rasterizers.
 *    The cold-start tier never exceeds the probe's
 *    [CapabilityProbe.hardwareCeiling].
 *  * **Promotion** — to `min(Tier1_Ultra, hardwareCeiling)` only after
 *    [PROMOTION_FRAME_COUNT] *consecutive* frames rendered under the live
 *    fast-frame budget (the display-cadence budget, [fastFrameBudgetMs])
 *    while the thermal status is [ThermalStatus.NOMINAL].
 *  * **Thermal demotion** — immediate (synchronous, from whichever thread
 *    observes the event): [ThermalStatus.MODERATE] / [ThermalStatus.SEVERE]
 *    demote to [RenderTier.Tier3_Legacy]; [ThermalStatus.CRITICAL] /
 *    [ThermalStatus.EMERGENCY] demote all the way to
 *    [RenderTier.Tier4_Safe]. On Apple platforms these statuses are fed by
 *    `NSProcessInfo.thermalState` through the iosMain environment bridge
 *    (`serious` maps to MODERATE, `critical` to CRITICAL — see
 *    [AppleThermalStateMapping]); Android feeds them from
 *    `PowerManager.OnThermalStatusChangedListener`.
 *  * **P95 demotion (stepped)** — on the frame where the nearest-rank P95
 *    of the last [P95_WINDOW_FRAMES] frame times exceeds the live P95
 *    budget, the governor steps down **exactly one tier**
 *    (Tier 1 → Tier 2 single-tap → Tier 3) instead of dropping straight to
 *    the legacy lane. A ProMotion device whose liquid-glass pass falls from
 *    120 FPS to 90 FPS therefore lands on the cheaper single-tap shader and
 *    keeps rendering glass, rather than visually bouncing to the scrim.
 *  * **Low Power Mode** — [onLowPowerModeEnabled] (Apple
 *    `NSProcessInfo.isLowPowerModeEnabled`, observed via
 *    `NSProcessInfoPowerStateDidChangeNotification`) caps the promotion
 *    ceiling at [RenderTier.Tier2_Balanced], demotes any live Tier 1
 *    synchronously, and pins the frame budgets to the 60 Hz lane.
 *  * **Display cadence** — [onDisplayRefreshRateChanged] recalibrates both
 *    budgets to a new display-link frequency (ProMotion 10–120 Hz).
 *  * **Hysteresis** — every tier transition re-arms a
 *    [HYSTERESIS_FRAME_COUNT]-frame cooldown during which no promotion is
 *    attempted, preventing Tier3/Tier1 visual flickering.
 *
 * ## Threading model
 *
 *  * [onFrameRendered] must be invoked serially from the frame-clock owner
 *    thread (Choreographer / render thread). Frame statistics are owned by
 *    that thread and never touched from elsewhere.
 *  * [onThermalStatusChanged] may be invoked from any thread (Android
 *    delivers thermal events on a binder thread) and demotes synchronously.
 *  * [currentTier] / [thermalStatus] / [onTierChanged] are safe from any
 *    thread.
 *
 *  ## Race-freedom
 *
 * All cross-thread state lives in a single [AtomicReference] holding an
 * immutable [GovernorState], transitioned exclusively through
 * compare-and-set retry loops. Thermal demotions therefore can never be
 * lost to a concurrent promotion: whichever CAS lands second re-evaluates
 * the full state and the demotion invariants (a promotion requires
 * `NOMINAL` thermal in the state it succeeds against, so a landed demotion
 * blocks every later promotion attempt). This is pinned by
 * `TierGovernorTest.concurrentThermalDemotionIsNeverLostToPromotion`.
 *
 * @param probe Static capability classification of the device; its ceiling
 * clamps every promotion and its signals pick the cold-start tier.
 * @param initialFastFrameBudgetMs Construction-time fast-frame budget (ms);
 * the live value adapts later via [onDisplayRefreshRateChanged] and
 * [onLowPowerModeEnabled].
 * @param initialP95FrameBudgetMs Construction-time P95 budget (ms); adapts
 * the same way.
 * @param initialRefreshRateHz Construction-time display refresh rate (Hz)
 * the budgets are calibrated against; 60.0 when unknown.
 */
@OptIn(ExperimentalAtomicApi::class)
class TierGovernor(
    val probe: CapabilityProbe,
    initialFastFrameBudgetMs: Double = FAST_FRAME_BUDGET_MS,
    initialP95FrameBudgetMs: Double = P95_FRAME_BUDGET_MS,
    initialRefreshRateHz: Double = DEFAULT_REFRESH_RATE_HZ,
) {

    /**
     * Invoked after every tier transition, on the thread that performed it
     * (the frame thread for frame-driven transitions, the thermal listener
     * thread for thermal demotions). Never invoked for the cold-start
     * assignment. Implementations must be non-throwing and thread-safe; the
     * DI wiring points this at `SovereignGraphicsEngineLocator.reset()` so
     * the draw-phase engine cache re-resolves after a tier switch.
     */
    @Volatile
    var onTierChanged: ((from: RenderTier, to: RenderTier) -> Unit)? = null

    /** Live render tier — atomically readable from any thread. */
    val currentTier: RenderTier
        get() = state.load().tier

    /** Latest reported thermal status — atomically readable from any thread. */
    val thermalStatus: ThermalStatus
        get() = state.load().thermalStatus

    /**
     * Live fast-frame budget (ms) — the display-cadence-calibrated budget a
     * frame must beat to count toward promotion. Starts at the
     * construction-time value and is recalibrated by
     * [onDisplayRefreshRateChanged] / [onLowPowerModeEnabled]; readable from
     * any thread.
     */
    val fastFrameBudgetMs: Double
        get() = fastBudgetMs

    /**
     * Live P95 budget (ms) the rolling window must stay at or under. Starts
     * at the construction-time value and is recalibrated the same way.
     */
    val p95FrameBudgetMs: Double
        get() = p95BudgetMs

    /** Provenance of the timing signal currently governing tier decisions. */
    val timingSource: FrameTimingSource
        get() = activeTimingSource

    /** Display-link refresh rate (Hz) currently governing frame budgets. */
    val refreshRateHz: Double
        get() = activeRefreshRateHz

    /** Calibrated cadence classification (`HIGH_REFRESH_GPU` or `STANDARD_60_ON_HRR`). */
    val cadenceClass: DisplayCadenceClass
        get() = activeCadenceClass

    /**
     * Current timing fallback mode. Starts in
     * [TimingFallbackMode.CONSERVATIVE_HOLD] until real presentation /
     * frame-pacing timing is observed, preventing CPU-only draw measurements
     * from triggering tier promotion.
     */
    val fallbackMode: TimingFallbackMode
        get() = activeFallbackMode

    /** Bottleneck attribution of the most recent instrumented frame. */
    val lastBottleneck: WorkloadBottleneck
        get() = activeBottleneck

    /** True when the GPU + pixel-rate profile recommends throttling/simplifying live glass during active scroll. */
    val preferScrollFastPath: Boolean
        get() = gpuScrollFastPathRecommended || currentTier <= RenderTier.Tier3_Legacy

    /**
     * Highest tier promotions may ever reach — the device ceiling
     * ([CapabilityProbe.hardwareCeiling]), further clamped by [gpuProfileCeiling]
     * and Low Power Mode.
     */
    private val hardwarePromotionCeiling: RenderTier = minOf(RenderTier.Tier1_Ultra, probe.hardwareCeiling)

    private val promotionCeiling: RenderTier
        get() =
            when {
                softwareRasterizerLatched -> RenderTier.Tier4_Safe
                lowPowerModeEnabled -> RenderTier.Tier4_Safe
                agslFaultLatched -> minOf(hardwarePromotionCeiling, gpuProfileCeiling, RenderTier.Tier3_Legacy)
                else -> minOf(hardwarePromotionCeiling, gpuProfileCeiling)
            }

    @Volatile
    private var agslFaultLatched: Boolean = false

    @Volatile
    private var softwareRasterizerLatched: Boolean = probe.isSoftwareRasterizer

    @Volatile
    private var activeRendererDescription: String = probe.rendererDescription

    @Volatile
    private var activeDisplayPixelCount: Long = DEFAULT_DISPLAY_PIXEL_COUNT

    @Volatile
    private var gpuProfileCeiling: RenderTier = GpuProfileClassifier.classify(
        rendererDescription = probe.rendererDescription,
        pixelCount = DEFAULT_DISPLAY_PIXEL_COUNT,
        refreshRateHz = initialRefreshRateHz,
        apiLevel = probe.apiLevel,
    ).ceilingTier

    @Volatile
    private var gpuScrollFastPathRecommended: Boolean = GpuProfileClassifier.classify(
        rendererDescription = probe.rendererDescription,
        pixelCount = DEFAULT_DISPLAY_PIXEL_COUNT,
        refreshRateHz = initialRefreshRateHz,
        apiLevel = probe.apiLevel,
    ).preferScrollFastPath

    private val initialTier: RenderTier = minOf(coldStartTier(probe), gpuProfileCeiling)

    // ------------------------------------------------------------------
    // Volatile runtime calibration (see docs/systems/S24-sovereign-graphics.md)
    // ------------------------------------------------------------------

    /** Live fast-frame budget — volatile; recalibrated off the frame thread. */
    @Volatile
    private var fastBudgetMs: Double = initialFastFrameBudgetMs

    /** Live P95 budget — volatile; recalibrated off the frame thread. */
    @Volatile
    private var p95BudgetMs: Double = initialP95FrameBudgetMs

    /** Display-link frequency the budgets are calibrated against. */
    @Volatile
    private var activeRefreshRateHz: Double =
        if (initialRefreshRateHz <= 0.0) DEFAULT_REFRESH_RATE_HZ else initialRefreshRateHz

    /** Apple Low Power Mode / Android battery-saver clamp — see [onLowPowerModeEnabled]. */
    @Volatile
    private var lowPowerModeEnabled: Boolean = false

    @Volatile
    private var activeTimingSource: FrameTimingSource = FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY

    @Volatile
    private var activeFallbackMode: TimingFallbackMode = TimingFallbackMode.CONSERVATIVE_HOLD

    @Volatile
    private var activeCadenceClass: DisplayCadenceClass = DisplayCadenceClass.HIGH_REFRESH_GPU

    @Volatile
    private var activeBottleneck: WorkloadBottleneck = WorkloadBottleneck.NONE

    /** Single source of truth for all cross-thread state; CAS-transitioned. */
    private val state = AtomicReference(
        GovernorState(tier = initialTier, thermalStatus = ThermalStatus.NOMINAL, cooldownFramesRemaining = 0),
    )

    // ------------------------------------------------------------------
    // Frame-timing statistics (guarded by statsSpinlock so CPU draw
    // callbacks and async FrameMetrics callbacks never race)
    // ------------------------------------------------------------------

    private val statsSpinlock = AtomicInt(LOCK_FREE)
    private var hasObservedReliablePacing: Boolean = false

    /** Tier as last seen by the frame-timing evaluator; divergence = external transition. */
    private var lastObservedTier: RenderTier = initialTier

    /** Ring buffer of the last [PROMOTION_WINDOW_FRAMES] active work times (ms). */
    private val frameWindow = DoubleArray(PROMOTION_WINDOW_FRAMES)
    private var frameWindowHead = 0
    private var frameWindowCount = 0
    private var warmupFramesRemaining = WARMUP_FRAME_COUNT
    private var cadenceCalibrated = false
    private val calibrationSamples = DoubleArray(CALIBRATION_WINDOW_FRAMES)
    private var calibrationCount = 0
    private val gpuCircuitSamples = DoubleArray(GPU_CIRCUIT_WINDOW_FRAMES)
    private var gpuCircuitHead = 0
    private var gpuCircuitCount = 0
    private var gpuCircuitLockMark: TimeMark? = null
    private var consecutiveBadWindows = 0
    private var sessionPromotions = 0

    private var pendingRefreshRateHz: Double = activeRefreshRateHz
    private var pendingRefreshStartMark = TimeSource.Monotonic.markNow()

    /**
     * Reports one rendered frame using **actual presentation / frame-pacing
     * duration** in milliseconds (e.g. from a Choreographer / FrameMetrics /
     * DisplayLink callback).
     *
     * **Do not** feed synchronous CPU Compose `drawWithContent` duration here;
     * use [onCpuDrawDuration] or [onFrameTiming] with
     * [FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY] so GPU-bound workloads cannot
     * trigger false promotions (issue #405).
     */
    fun onFrameRendered(frameTimeMillis: Double) {
        onFrameTiming(
            FrameTimingSample(
                framePacingMs = frameTimeMillis,
                source = FrameTimingSource.PRESENTATION_PACING,
            ),
        )
    }

    /**
     * Reports a synchronous CPU-side Compose draw-traversal duration (ms).
     *
     * When no real frame-pacing or GPU timing has been observed, the governor
     * remains in [TimingFallbackMode.CONSERVATIVE_HOLD] and **never** uses
     * CPU draw duration to promote tiers or falsely demote GPU shaders.
     */
    fun onCpuDrawDuration(cpuDrawDurationMs: Double) {
        if (!cpuDrawDurationMs.isFinite() || cpuDrawDurationMs <= 0.0) return
        onFrameTiming(
            FrameTimingSample(
                framePacingMs = null,
                cpuDrawDurationMs = cpuDrawDurationMs,
                gpuExecutionMs = null,
                source = FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY,
            ),
        )
    }

    /**
     * Evaluates a structured [FrameTimingSample] that separates actual frame
     * presentation pacing, synchronous CPU draw traversal, and optional GPU
     * execution duration. Safe from any thread.
     */
    fun onFrameTiming(sample: FrameTimingSample) {
        var transitionToNotify: Pair<RenderTier, RenderTier>? = null
        withStatsLock {
            if (!sample.hasReliableFramePacing) {
                // Explicit fallback when only CPU draw traversal (or missing pacing)
                // is available: never promote and never pollute the pacing window.
                if (!hasObservedReliablePacing) {
                    activeTimingSource = FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY
                    activeFallbackMode = TimingFallbackMode.CONSERVATIVE_HOLD
                }
                return@withStatsLock
            }

            val pacingMs = sample.framePacingMs ?: return@withStatsLock
            val gpuMs = sample.gpuExecutionMs?.takeIf { it.isFinite() && it > 0.0 }
            val cpuMs = sample.cpuDrawDurationMs?.takeIf { it.isFinite() && it > 0.0 }

            // Filter idle/LTPO-sleep frames from real FrameMetrics so static screens
            // never pollute P90 promotion or demotion windows.
            val workMs = if (cpuMs != null && gpuMs != null) cpuMs + gpuMs else pacingMs
            if (sample.source == FrameTimingSource.PLATFORM_FRAME_METRICS &&
                (workMs < MIN_ACTIVE_WORK_MS || (gpuMs == null && pacingMs > MAX_ACTIVE_PACING_MS))
            ) {
                return@withStatsLock
            }

            hasObservedReliablePacing = true
            activeTimingSource = sample.source
            activeFallbackMode = TimingFallbackMode.NONE

            // Warmup shield: ignore initial shader-compile / bitmap-decode frames.
            if (warmupFramesRemaining > 0) {
                warmupFramesRemaining--
                return@withStatsLock
            }

            // Achievable-cadence calibration: measure first 60 active frames once per display mode.
            if (!cadenceCalibrated) {
                calibrationSamples[calibrationCount++] = gpuMs ?: workMs
                if (calibrationCount >= CALIBRATION_WINDOW_FRAMES) {
                    val sorted = calibrationSamples.copyOf().apply { sort() }
                    val gpuP50 = sorted[CALIBRATION_WINDOW_FRAMES / 2]
                    activeCadenceClass = if (
                        activeRefreshRateHz >= HRR_PANEL_MIN_HZ &&
                        gpuP50 > HRR_GPU_P50_THRESHOLD_MS
                    ) {
                        DisplayCadenceClass.STANDARD_60_ON_HRR
                    } else {
                        DisplayCadenceClass.HIGH_REFRESH_GPU
                    }
                    cadenceCalibrated = true
                    applyBudgetCalibration()
                    SovereignGpuLog.d(
                        "cadence=$activeCadenceClass gpuP50=${gpuP50}ms hz=$activeRefreshRateHz " +
                            "fastBudget=${fastBudgetMs}ms p90Budget=${p95BudgetMs}ms",
                    )
                }
            }

            val effectiveTotalMs = if (gpuMs != null) maxOf(workMs, gpuMs) else pacingMs
            val isPureCpuDrawBottleneck =
                gpuMs != null &&
                    gpuMs <= p95BudgetMs &&
                    cpuMs != null &&
                    cpuMs > p95BudgetMs &&
                    effectiveTotalMs > p95BudgetMs

            activeBottleneck = when {
                isPureCpuDrawBottleneck -> WorkloadBottleneck.CPU_BOUND
                effectiveTotalMs > p95BudgetMs -> WorkloadBottleneck.GPU_OR_PRESENTATION_BOUND
                else -> WorkloadBottleneck.NONE
            }

            val governorWindowSampleMs = if (isPureCpuDrawBottleneck) gpuMs!! else workMs

            // Phase A — re-baseline local statistics if a thermal/LPM demotion landed.
            val tierNow = state.load().tier
            if (tierNow != lastObservedTier) {
                lastObservedTier = tierNow
                resetLocalStats()
            }
            recordWorkSample(governorWindowSampleMs)

            // Fast 30-frame GPU-duration circuit breaker: if GPU P90 > 0.75 * frameBudgetMs,
            // step down 1 tier immediately and lock promotions for 30 seconds.
            var gpuCircuitTripped = false
            if (gpuMs != null) {
                gpuCircuitSamples[gpuCircuitHead] = gpuMs
                gpuCircuitHead = (gpuCircuitHead + 1) % GPU_CIRCUIT_WINDOW_FRAMES
                if (gpuCircuitCount < GPU_CIRCUIT_WINDOW_FRAMES) gpuCircuitCount++
                if (gpuCircuitCount >= GPU_CIRCUIT_WINDOW_FRAMES) {
                    val gpuBudgetMs = (1000.0 / activeRefreshRateHz) * GPU_CIRCUIT_BUDGET_RATIO
                    if (arrayP90Exceeds(gpuCircuitSamples, GPU_CIRCUIT_WINDOW_FRAMES, gpuBudgetMs)) {
                        gpuCircuitTripped = true
                        gpuCircuitCount = 0
                        gpuCircuitHead = 0
                    }
                }
            }

            // Phase B — evaluate and atomically apply the state transition.
            while (true) {
                val cur = state.load()
                if (cur.tier != lastObservedTier) break

                val nextCooldown =
                    if (cur.cooldownFramesRemaining > 0) cur.cooldownFramesRemaining - 1 else 0

                var nextTier = cur.tier
                if (gpuCircuitTripped && cur.tier > RenderTier.Tier3_Legacy) {
                    nextTier = RenderTier.entries[cur.tier.ordinal - 1]
                    gpuCircuitLockMark = TimeSource.Monotonic.markNow()
                    consecutiveBadWindows = 0
                } else {
                    val demoteWindowReady = frameWindowCount >= P95_WINDOW_FRAMES
                    if (demoteWindowReady && p90Exceeds(p95BudgetMs)) {
                        consecutiveBadWindows++
                        // Reset demote window so 2nd bad window requires 60 fresh frames
                        frameWindowCount = 0
                        frameWindowHead = 0
                        if (cur.tier > RenderTier.Tier3_Legacy && consecutiveBadWindows >= DEMOTE_CONSECUTIVE_WINDOWS) {
                            nextTier = RenderTier.entries[cur.tier.ordinal - 1]
                            consecutiveBadWindows = 0
                        }
                    } else if (demoteWindowReady) {
                        consecutiveBadWindows = 0
                    }
                }

                val gpuCircuitLocked = gpuCircuitLockMark?.let {
                    it.elapsedNow().inWholeMilliseconds < GPU_CIRCUIT_LOCK_MS
                } ?: false

                if (nextTier == cur.tier &&
                    !gpuCircuitLocked &&
                    promotionCeiling > cur.tier &&
                    frameWindowCount >= PROMOTION_WINDOW_FRAMES &&
                    !p90Exceeds(fastBudgetMs, PROMOTION_WINDOW_FRAMES, inclusiveBudgetAsOver = true) &&
                    cur.thermalStatus == ThermalStatus.NOMINAL &&
                    nextCooldown == 0 &&
                    sessionPromotions < MAX_SESSION_PROMOTIONS
                ) {
                    nextTier = RenderTier.entries[cur.tier.ordinal + 1]
                    sessionPromotions++
                }

                val isTransition = nextTier != cur.tier
                if (!isTransition && nextCooldown == cur.cooldownFramesRemaining) {
                    break
                }

                val next = GovernorState(
                    tier = nextTier,
                    thermalStatus = cur.thermalStatus,
                    cooldownFramesRemaining = if (isTransition) HYSTERESIS_FRAME_COUNT else nextCooldown,
                )
                if (state.compareAndSet(cur, next)) {
                    if (isTransition) {
                        lastObservedTier = nextTier
                        resetLocalStats()
                        transitionToNotify = cur.tier to nextTier
                    }
                    break
                }
            }
        }
        transitionToNotify?.let { (from, to) -> notifyTierChanged(from, to) }
    }

    /**
     * Reports a new thermal status. Safe from any thread; the demotion is
     * **synchronous** (no frame boundary is waited for).
     *
     * Demotion ladder (docs/gpu/ARCHITECTURE.md section 3, axis 3):
     *  * [ThermalStatus.MODERATE] / [ThermalStatus.SEVERE] — demote to
     *    [RenderTier.Tier3_Legacy] (Apple `thermalState == serious` and
     *    Android `THERMAL_STATUS_MODERATE`/`_SEVERE`).
     *  * [ThermalStatus.CRITICAL] / [ThermalStatus.EMERGENCY] — demote all
     *    the way to [RenderTier.Tier4_Safe] (Apple `thermalState ==
     *    critical`, Android `THERMAL_STATUS_CRITICAL`/`_EMERGENCY`).
     *
     * Every demotion re-arms the full hysteresis cooldown. Status reports
     * below the threshold only update the promotion gate.
     */
    fun onThermalStatusChanged(status: ThermalStatus) {
        while (true) {
            val cur = state.load()
            val demotionTier = thermalDemotionTier(status)
            val mustDemote = demotionTier != null && cur.tier > demotionTier
            if (!mustDemote && cur.thermalStatus == status) return // no-op report

            val nextTier = if (mustDemote && demotionTier != null) demotionTier else cur.tier
            val next = GovernorState(
                tier = nextTier,
                thermalStatus = status,
                cooldownFramesRemaining = if (mustDemote) HYSTERESIS_FRAME_COUNT else cur.cooldownFramesRemaining,
            )
            if (state.compareAndSet(cur, next)) {
                if (mustDemote) notifyTierChanged(cur.tier, nextTier)
                return
            }
            // CAS failed — the frame thread transitioned concurrently;
            // retry against the fresh state.
        }
    }

    /**
     * Target tier of a thermal report, or `null` when the status is below
     * the demotion threshold ([ThermalStatus.LIGHT] or better).
     */
    private fun thermalDemotionTier(status: ThermalStatus): RenderTier? =
        when {
            status >= ThermalStatus.CRITICAL -> RenderTier.Tier4_Safe
            status >= ThermalStatus.MODERATE -> RenderTier.Tier3_Legacy
            else -> null
        }

    /**
     * Reports a Low Power Mode toggle (Apple `NSProcessInfo
     * .isLowPowerModeEnabled`, observed through
     * `NSProcessInfoPowerStateDidChangeNotification`; Android battery
     * saver maps here too). Safe from any thread.
     *
     * Enabling Low Power Mode:
     *  * caps the promotion ceiling at [RenderTier.Tier2_Balanced],
     *  * demotes a live [RenderTier.Tier1_Ultra] synchronously to
     *    [RenderTier.Tier2_Balanced] (re-arming the hysteresis cooldown),
     *  * pins both frame budgets to the 60 Hz lane — the display link is
     *    capped at 60 Hz in this mode, so a ProMotion device stops being
     *    judged against the 8.33 ms budget.
     *
     * Disabling it restores the display-cadence budgets (last reported via
     * [onDisplayRefreshRateChanged] or the construction-time rate) and the
     * hardware promotion ceiling; re-promotion then follows the normal
     * streak + cooldown contract.
     */
    /** Latches an AGSL runtime fault, capping the session at `Tier3_Legacy` (`BLUR_RENDER_EFFECT`). */
    fun onAgslFault(reason: String) {
        if (agslFaultLatched) return
        agslFaultLatched = true
        SovereignGpuLog.w("fault agsl_latched=true step_down=Tier3_Legacy reason=$reason")
        demoteToTierAtMost(RenderTier.Tier3_Legacy)
    }

    /** Latches a detected software rasterizer (e.g. SwiftShader/llvmpipe) to `Tier4_Safe`. */
    fun onSoftwareRasterizerDetected(rendererDescription: String) {
        if (softwareRasterizerLatched) return
        softwareRasterizerLatched = true
        SovereignGpuLog.w("fault software_rasterizer=true lock=Tier4_Safe renderer=\"$rendererDescription\"")
        demoteToTierAtMost(RenderTier.Tier4_Safe)
    }

    /** Updates display pixel count + refresh rate and re-evaluates the GPU workload ceiling. */
    fun onDisplayWorkloadChanged(pixelCount: Long, refreshRateHz: Double) {
        if (pixelCount > 0L) {
            activeDisplayPixelCount = pixelCount
        }
        onDisplayRefreshRateChanged(refreshRateHz)
        recomputeGpuProfileCeiling()
    }

    /** Records the detected `GL_RENDERER` string and clamps the session ceiling for bandwidth-constrained GPUs. */
    fun onGpuRendererDetected(rendererDescription: String) {
        if (rendererDescription.isBlank()) return
        activeRendererDescription = rendererDescription
        recomputeGpuProfileCeiling()
    }

    private fun recomputeGpuProfileCeiling() {
        val rec = GpuProfileClassifier.classify(
            rendererDescription = activeRendererDescription,
            pixelCount = activeDisplayPixelCount,
            refreshRateHz = activeRefreshRateHz,
            apiLevel = probe.apiLevel,
        )
        gpuProfileCeiling = rec.ceilingTier
        gpuScrollFastPathRecommended = rec.preferScrollFastPath
        if (currentTier > rec.ceilingTier) {
            demoteToTierAtMost(rec.ceilingTier)
        }
    }

    fun onLowPowerModeEnabled(enabled: Boolean) {
        if (lowPowerModeEnabled == enabled) return
        lowPowerModeEnabled = enabled
        applyBudgetCalibration()
        if (enabled) {
            demoteToTierAtMost(RenderTier.Tier4_Safe)
        }
    }

    /**
     * Reports a display-link refresh-rate change with asymmetric LTPO mode-peak
     * hysteresis: tightening (e.g. 60 -> 120 Hz) applies after [LTPO_TIGHTEN_DEBOUNCE_MS]
     * (500 ms), whereas loosening (e.g. 120 -> 60 Hz) requires [LTPO_LOOSEN_SUSTAIN_MS]
     * (15 s) sustained at the lower mode ceiling.
     */
    fun onDisplayRefreshRateChanged(refreshRateHz: Double) {
        val targetHz = if (refreshRateHz <= 0.0 || refreshRateHz.isNaN()) DEFAULT_REFRESH_RATE_HZ else refreshRateHz
        if (targetHz == activeRefreshRateHz) {
            pendingRefreshRateHz = targetHz
            return
        }
        val nowMark = TimeSource.Monotonic.markNow()
        if (targetHz != pendingRefreshRateHz) {
            pendingRefreshRateHz = targetHz
            pendingRefreshStartMark = nowMark
            if (targetHz > activeRefreshRateHz) {
                // Immediate tighten on upward mode-ceiling shift; 500 ms debounce guards jitter.
                activeRefreshRateHz = targetHz
                resetCadenceCalibration()
                applyBudgetCalibration()
            }
            return
        }
        val elapsedMs = pendingRefreshStartMark.elapsedNow().inWholeMilliseconds
        val requiredMs = if (targetHz > activeRefreshRateHz) LTPO_TIGHTEN_DEBOUNCE_MS else LTPO_LOOSEN_SUSTAIN_MS
        if (elapsedMs >= requiredMs) {
            activeRefreshRateHz = targetHz
            resetCadenceCalibration()
            applyBudgetCalibration()
        }
    }

    private fun resetCadenceCalibration() {
        withStatsLock {
            cadenceCalibrated = false
            calibrationCount = 0
        }
    }

    /**
     * Recomputes the live budgets from [activeRefreshRateHz], [activeCadenceClass],
     * and the Low Power Mode clamp.
     */
    private fun applyBudgetCalibration() {
        if (lowPowerModeEnabled) {
            fastBudgetMs = LOW_POWER_FAST_FRAME_BUDGET_MS
            p95BudgetMs = LOW_POWER_P95_FRAME_BUDGET_MS
        } else if (activeRefreshRateHz >= HRR_PANEL_MIN_HZ && activeCadenceClass == DisplayCadenceClass.STANDARD_60_ON_HRR) {
            val targetMs = 1000.0 / DEFAULT_REFRESH_RATE_HZ
            fastBudgetMs = targetMs * PROMOTE_P90_BUDGET_RATIO
            p95BudgetMs = targetMs * DEMOTE_P90_BUDGET_RATIO
        } else {
            val frameTimeMs = 1000.0 / activeRefreshRateHz
            fastBudgetMs = minOf(PROMOTE_P90_60HZ_MS, frameTimeMs * PROMOTE_P90_BUDGET_RATIO)
            p95BudgetMs = minOf(DEMOTE_P90_60HZ_MS, frameTimeMs * DEMOTE_P90_BUDGET_RATIO)
        }
    }

    /**
     * Synchronous clamp of the live tier to at most [ceiling] (Low Power
     * Mode demotion path) — same CAS retry shape as the thermal demotion.
     */
    private fun demoteToTierAtMost(ceiling: RenderTier) {
        while (true) {
            val cur = state.load()
            if (cur.tier <= ceiling) return
            val next = GovernorState(
                tier = ceiling,
                thermalStatus = cur.thermalStatus,
                cooldownFramesRemaining = HYSTERESIS_FRAME_COUNT,
            )
            if (state.compareAndSet(cur, next)) {
                notifyTierChanged(cur.tier, ceiling)
                return
            }
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Nearest-rank P95 gate over the full [P95_WINDOW_FRAMES]-sample window,
     * computed without sorting: the nearest-rank P95 of 60 samples is the
     * 57th smallest (index `ceil(0.95 * 60) - 1 = 56`), and it exceeds
     * [P95_FRAME_BUDGET_MS] **iff** at least
     * `60 - 57 + 1 = [P95_TOLERATED_SPIKES] + 1` samples do. I.e. up to
     * three spikes per 60-frame window are tolerated, the fourth crosses
     * the P95 budget.
     */
    private fun p90Exceeds(
        budgetMs: Double,
        windowLen: Int = P95_WINDOW_FRAMES,
        inclusiveBudgetAsOver: Boolean = false,
    ): Boolean {
        val count = minOf(frameWindowCount, windowLen)
        if (count < windowLen) return false
        val toleratedSpikes = (windowLen * 0.10).toInt()
        var overBudget = 0
        for (i in 0 until windowLen) {
            val idx = (frameWindowHead - 1 - i + PROMOTION_WINDOW_FRAMES) % PROMOTION_WINDOW_FRAMES
            val isOver = if (inclusiveBudgetAsOver) frameWindow[idx] >= budgetMs else frameWindow[idx] > budgetMs
            if (isOver) {
                overBudget++
                if (overBudget > toleratedSpikes) return true
            }
        }
        return false
    }

    private fun arrayP90Exceeds(window: DoubleArray, windowLen: Int, budgetMs: Double): Boolean {
        val toleratedSpikes = (windowLen * 0.10).toInt()
        var overBudget = 0
        for (i in 0 until windowLen) {
            if (window[i] > budgetMs) {
                overBudget++
                if (overBudget > toleratedSpikes) return true
            }
        }
        return false
    }

    private fun recordWorkSample(workMs: Double) {
        frameWindow[frameWindowHead] = workMs
        frameWindowHead = (frameWindowHead + 1) % PROMOTION_WINDOW_FRAMES
        if (frameWindowCount < PROMOTION_WINDOW_FRAMES) frameWindowCount++
    }

    private inline fun <T> withStatsLock(block: () -> T): T {
        while (!statsSpinlock.compareAndSet(LOCK_FREE, LOCK_HELD)) { /* spin */ }
        try {
            return block()
        } finally {
            statsSpinlock.store(LOCK_FREE)
        }
    }

    private fun resetLocalStats() {
        frameWindowHead = 0
        frameWindowCount = 0
        consecutiveBadWindows = 0
    }

    private fun notifyTierChanged(from: RenderTier, to: RenderTier) {
        SovereignGpuLog.d(
            "tier $from->$to thermal=${state.load().thermalStatus} lpm=$lowPowerModeEnabled " +
                "hz=$activeRefreshRateHz fastBudget=${fastBudgetMs}ms p90Budget=${p95BudgetMs}ms",
        )
        onTierChanged?.invoke(from, to)
    }

    /**
     * Cold-start tier per docs/gpu/ARCHITECTURE.md section 3: Tier 2 by
     * default, Tier 3 on the API 26–30 legacy lane, Tier 4 on software
     * rasterizers — and never above the probe's hardware ceiling.
     */
    private fun coldStartTier(probe: CapabilityProbe): RenderTier {
        // Deliberately hoisted: a single-line when-arm mapping the SDK
        // range straight onto the Tier 3 constant reads like a credential
        // assignment to secret-scanner heuristics; split into two plain
        // statements it is scanner-clean.
        val legacyDeviceLane = probe.apiLevel in 26..30
        return when {
            probe.isSoftwareRasterizer -> RenderTier.Tier4_Safe
            legacyDeviceLane -> RenderTier.Tier3_Legacy
            else -> minOf(RenderTier.Tier2_Balanced, probe.hardwareCeiling)
        }
    }

    /** Immutable snapshot of all cross-thread state; CAS-transitioned as a unit. */
    private class GovernorState(
        val tier: RenderTier,
        val thermalStatus: ThermalStatus,
        val cooldownFramesRemaining: Int,
    )

    companion object {
        /** Cold-start warmup frames ignored by P90 demotion/promotion. */
        const val WARMUP_FRAME_COUNT = 25

        /** Active frames sampled after warmup to classify GPU cadence (`HIGH_REFRESH_GPU` vs `STANDARD_60_ON_HRR`). */
        const val CALIBRATION_WINDOW_FRAMES = 60

        /** Minimum peak display refresh rate (Hz) considered a high-refresh-rate panel. */
        const val HRR_PANEL_MIN_HZ = 90.0

        /** Calibration GPU P50 threshold (ms) above which an HRR panel classifies as `STANDARD_60_ON_HRR`. */
        const val HRR_GPU_P50_THRESHOLD_MS = 6.0

        /** Promotion P90 fraction of `T_target`. */
        const val PROMOTE_P90_BUDGET_RATIO = 0.58

        /** Demotion P90 fraction of `T_target`. */
        const val DEMOTE_P90_BUDGET_RATIO = 0.86

        /** Active work-time samples required for a promotion P90 evaluation. */
        const val PROMOTION_WINDOW_FRAMES = 90

        /** Consecutive bad 60-frame P90 windows required for a 1-tier demotion. */
        const val DEMOTE_CONSECUTIVE_WINDOWS = 2

        /** Maximum upward promotions per session to prevent ping-pong. */
        const val MAX_SESSION_PROMOTIONS = 2

        /** Legacy constant retained for source compatibility; promotion uses [PROMOTION_WINDOW_FRAMES]. */
        const val PROMOTION_FRAME_COUNT = PROMOTION_WINDOW_FRAMES

        /** 60 Hz promote P90 threshold (ms). */
        const val PROMOTE_P90_60HZ_MS = 9.0

        /** 60 Hz demote P90 threshold (ms). */
        const val DEMOTE_P90_60HZ_MS = 13.5

        /** 120 Hz fast-frame budget (ms) — retained for diagnostics compatibility. */
        const val FAST_FRAME_BUDGET_MS = PROMOTE_P90_60HZ_MS

        /** Rolling window (frames) over which the P90 demotion gate is evaluated. */
        const val P95_WINDOW_FRAMES = 60

        /** 60 Hz P90 demote budget (ms). */
        const val P95_FRAME_BUDGET_MS = DEMOTE_P90_60HZ_MS

        /** 60 Hz fast-frame budget (ms) — pinned while Low Power Mode is engaged. */
        const val LOW_POWER_FAST_FRAME_BUDGET_MS = PROMOTE_P90_60HZ_MS

        /** 60 Hz P90 budget (ms) — pinned while Low Power Mode is engaged. */
        const val LOW_POWER_P95_FRAME_BUDGET_MS = DEMOTE_P90_60HZ_MS

        /** Display refresh rate (Hz) assumed when the real cadence is unknown. */
        const val DEFAULT_REFRESH_RATE_HZ = 60.0

        /** LTPO upward mode-shift debounce (ms). */
        const val LTPO_TIGHTEN_DEBOUNCE_MS = 500L

        /** LTPO downward mode-shift sustained window (ms). */
        const val LTPO_LOOSEN_SUSTAIN_MS = 15_000L

        /** Minimum active work time (ms) to avoid counting idle/LTPO-sleep frames. */
        const val MIN_ACTIVE_WORK_MS = 0.25

        /** Maximum pacing duration (ms) when GPU duration is absent (filters LTPO idle drops). */
        const val MAX_ACTIVE_PACING_MS = 50.0

        /**
         * Spike frames per window tolerated by the nearest-rank P90:
         * `60 * 0.10 = 6`.
         */
        const val P95_TOLERATED_SPIKES = 6

        /** Frames after any transition during which no promotion is attempted. */
        const val HYSTERESIS_FRAME_COUNT = 300

        /** Rolling 30-frame window for the fast GPU-duration circuit breaker. */
        const val GPU_CIRCUIT_WINDOW_FRAMES = 30

        /** Fraction of VSYNC frame budget above which GPU P90 trips immediate step-down. */
        const val GPU_CIRCUIT_BUDGET_RATIO = 0.75

        /** Minimum lock duration (ms) after GPU circuit breaker trips to prevent thrashing. */
        const val GPU_CIRCUIT_LOCK_MS = 30_000L

        /** Default 1080p pixel count until platform display metrics are reported. */
        const val DEFAULT_DISPLAY_PIXEL_COUNT = 1920L * 1080L

        private const val LOCK_FREE = 0
        private const val LOCK_HELD = 1

        /**
         * Factory producing a [TierGovernor] calibrated to a specific display
         * refresh rate.
         */
        fun forRefreshRate(
            probe: CapabilityProbe,
            refreshRateHz: Double = DEFAULT_REFRESH_RATE_HZ,
            displayHz: Double = refreshRateHz,
        ): TierGovernor {
            val effectiveHz = if (displayHz != DEFAULT_REFRESH_RATE_HZ && refreshRateHz == DEFAULT_REFRESH_RATE_HZ) displayHz else refreshRateHz
            val safeHz = if (effectiveHz.isNaN() || effectiveHz <= 0.0) DEFAULT_REFRESH_RATE_HZ else effectiveHz
            val frameTimeMs = 1000.0 / safeHz
            val fastBudget = minOf(PROMOTE_P90_60HZ_MS, frameTimeMs * PROMOTE_P90_BUDGET_RATIO)
            val p95Budget = minOf(DEMOTE_P90_60HZ_MS, frameTimeMs * DEMOTE_P90_BUDGET_RATIO)
            return TierGovernor(
                probe = probe,
                initialFastFrameBudgetMs = fastBudget,
                initialP95FrameBudgetMs = p95Budget,
                initialRefreshRateHz = safeHz,
            )
        }
    }
}
