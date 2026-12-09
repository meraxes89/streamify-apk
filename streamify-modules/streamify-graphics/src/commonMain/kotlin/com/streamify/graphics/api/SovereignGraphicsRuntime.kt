package com.streamify.graphics.api

import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.DisplayCadenceClass
import com.streamify.graphics.governor.FrameTimingSample
import com.streamify.graphics.governor.FrameTimingSource
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.governor.TimingFallbackMode
import com.streamify.graphics.governor.WorkloadBottleneck
import com.streamify.graphics.material.SovereignGlassTier
import com.streamify.graphics.telemetry.GraphicsTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile
import org.koin.mp.KoinPlatform.getKoin

/**
 * Immutable runtime diagnostics snapshot exposed to the beta toggle UI and
 * tests so beta testers can tell whether Sovereign GPU rendering is running on
 * a programmable shader tier or has silently fallen back to a legacy/safe lane.
 */
data class SovereignGraphicsDiagnostics(
    val currentTier: RenderTier,
    val hardwareCeiling: RenderTier,
    val shaderCapability: ShaderCapability,
    val rendererDescription: String,
    val runtimeShaderCompileSupported: Boolean,
    val compileProbeFailureReason: String?,
    val isEngineBound: Boolean,
    val isFallbackActive: Boolean,
    val totalTierTransitions: Long,
    val totalThermalAlerts: Long,
    val thermalStatus: ThermalStatus = ThermalStatus.NOMINAL,
    val fastFrameBudgetMs: Double = TierGovernor.FAST_FRAME_BUDGET_MS,
    val p95FrameBudgetMs: Double = TierGovernor.P95_FRAME_BUDGET_MS,
    val p50FrameTimeMs: Double = 0.0,
    val p90FrameTimeMs: Double = 0.0,
    val p99FrameTimeMs: Double = 0.0,
    val timingSource: FrameTimingSource = FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY,
    val fallbackMode: TimingFallbackMode = TimingFallbackMode.CONSERVATIVE_HOLD,
    val lastBottleneck: WorkloadBottleneck = WorkloadBottleneck.NONE,
    val cpuDrawP50Ms: Double = 0.0,
    val cpuDrawP90Ms: Double = 0.0,
    val cpuDrawP99Ms: Double = 0.0,
    val gpuP99Ms: Double = 0.0,
    val cadenceClass: DisplayCadenceClass = DisplayCadenceClass.HIGH_REFRESH_GPU,
    val tierLabel: String = currentTier.name,
)

/**
 * Manual GPU tier override for Admin/Settings live visual verification across all 5 optical paths.
 */
enum class ManualGlassTierOverride(val label: String) {
    AUTO("Auto (Governor)"),
    TIER_1("Tier 1 (Full Gaussian)"),
    TIER_2("Tier 2 (Scaled Gaussian)"),
    TIER_3_KAWASE("Tier 3 (8-Tap Kawase)"),
    TIER_3_ACRYLIC("Tier 3 (Acrylic Scrim)"),
    TIER_4("Tier 4 (Solid Tint)"),
}

/**
 * Public runtime control & diagnostics surface for `:streamify-modules:streamify-graphics`.
 * Keeps [SovereignGraphicsEngineLocator] internal while allowing the app shell's
 * beta-toggle controller to invalidate the cached draw-phase engine binding,
 * feed frame/thermal/refresh signals, and read live tier/telemetry status
 * without touching ViewModels or platform APIs.
 */
object SovereignGraphicsRuntime {

    private val _tierFlow = MutableStateFlow<RenderTier?>(null)

    /** Observable live [RenderTier] updated when [TierGovernor] promotes or demotes. */
    val tierFlow: StateFlow<RenderTier?> = _tierFlow.asStateFlow()

    private val _manualTierOverrideFlow = MutableStateFlow(ManualGlassTierOverride.AUTO)
    val manualTierOverrideFlow: StateFlow<ManualGlassTierOverride> = _manualTierOverrideFlow.asStateFlow()

    fun currentManualTierOverride(): ManualGlassTierOverride = _manualTierOverrideFlow.value

    fun setManualTierOverride(override: ManualGlassTierOverride) {
        _manualTierOverrideFlow.value = override
        publishTier(currentTier())
    }

    fun effectiveGlassTier(resolvedTier: SovereignGlassTier): SovereignGlassTier =
        when (_manualTierOverrideFlow.value) {
            ManualGlassTierOverride.AUTO -> resolvedTier
            ManualGlassTierOverride.TIER_1 -> SovereignGlassTier.TIER_1_FULL_GAUSSIAN
            ManualGlassTierOverride.TIER_2 -> SovereignGlassTier.TIER_2_SCALED_GAUSSIAN
            ManualGlassTierOverride.TIER_3_KAWASE -> SovereignGlassTier.TIER_3_KAWASE_INLINE
            ManualGlassTierOverride.TIER_3_ACRYLIC -> SovereignGlassTier.TIER_3_ACRYLIC_SCRIM
            ManualGlassTierOverride.TIER_4 -> SovereignGlassTier.TIER_4_SOLID_TINT
        }

    @Volatile
    private var cachedTier: RenderTier? = null

    @Volatile
    private var cachedRefreshRateHz: Double = -1.0

    /** True while a platform FrameMetrics observer (e.g. Android API 24+) is attached. */
    @Volatile
    var hasPlatformFrameMetricsBridge: Boolean = false

    internal fun publishTier(tier: RenderTier?) {
        cachedTier = tier
        _tierFlow.value = tier
    }

    /** Drops the cached draw-phase [SovereignGraphicsEngine] so the next draw re-resolves. */
    fun resetEngineCache() {
        cachedTier = null
        cachedRefreshRateHz = -1.0
        SovereignGraphicsEngineLocator.reset()
        publishTier(currentTier())
    }

    /**
     * Live [RenderTier] from the Koin-bound [TierGovernor], or `null` when Koin
     * is not yet started / `streamifyGraphicsModule` is absent.
     */
    fun currentTier(): RenderTier? {
        cachedTier?.let { return it }
        return runCatching { getKoin().getOrNull<TierGovernor>()?.currentTier }.getOrNull()
            .also { resolved ->
                if (resolved != null) {
                    cachedTier = resolved
                }
                if (resolved != _tierFlow.value) _tierFlow.value = resolved
            }
    }

    /** Pure tier predicate matching [allowsBlurEffects]. */
    fun allowsBlurFor(tier: RenderTier?): Boolean =
        (tier ?: RenderTier.Tier4_Safe) >= RenderTier.Tier2_Balanced

    /**
     * Whether governed blur passes (`Modifier.blur`, `BlurEffect`, Haze bar blur)
     * are allowed under the active tier (`Tier1_Ultra` / `Tier2_Balanced`).
     * Tier 3/4 (API 26–30, thermal demotion, software rasterizer) or unbound Koin
     * returns `false` so callers degrade cleanly without GPU/RenderScript stalls.
     */
    fun allowsBlurEffects(): Boolean = allowsBlurFor(currentTier())

    /** True when the live governor is pinned to [RenderTier.Tier4_Safe]. */
    fun isTier4Safe(): Boolean = currentTier() == RenderTier.Tier4_Safe

    /**
     * Records a synchronous CPU-side Compose draw-traversal duration (ms).
     *
     * Exposed separately from [recordFramePacing] so CPU draw time is surfaced
     * in diagnostics (`cpuDrawP99Ms`) without being mistaken for GPU execution
     * or actual frame presentation timing. When no reliable frame-pacing
     * instrumentation is active, [TierGovernor] holds its conservative fallback
     * tier and never promotes on CPU draw duration alone.
     */
    fun recordCpuDrawDuration(cpuDrawDurationMs: Double) {
        if (!cpuDrawDurationMs.isFinite() || cpuDrawDurationMs <= 0.0) return
        runCatching {
            val koin = getKoin()
            val governor = koin.getOrNull<TierGovernor>()
            governor?.onCpuDrawDuration(cpuDrawDurationMs)
            koin.getOrNull<GraphicsTelemetry>()?.onCpuDrawObserved(cpuDrawDurationMs)
            if (governor != null && governor.currentTier != _tierFlow.value) {
                publishTier(governor.currentTier)
            }
        }
    }

    /**
     * Records a structured [FrameTimingSample] carrying actual presentation /
     * frame-pacing metrics (and optional CPU draw / GPU execution breakdown).
     * Non-finite or non-positive values are ignored; never throws when Koin is absent.
     */
    fun recordFramePacing(sample: FrameTimingSample) {
        if (!sample.hasReliableFramePacing) {
            sample.cpuDrawDurationMs
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?.let(::recordCpuDrawDuration)
            return
        }
        runCatching {
            val koin = getKoin()
            val governor = koin.getOrNull<TierGovernor>()
            governor?.onFrameTiming(sample)
            val bottleneck = governor?.lastBottleneck ?: WorkloadBottleneck.NONE
            koin.getOrNull<GraphicsTelemetry>()?.onFrameTiming(sample, bottleneck)
            if (governor != null && governor.currentTier != _tierFlow.value) {
                publishTier(governor.currentTier)
            }
        }
    }

    /**
     * Convenience overload of [recordFramePacing] for callers forwarding raw
     * presentation / FrameMetrics durations.
     */
    fun recordFramePacing(
        framePacingMs: Double,
        cpuDrawDurationMs: Double? = null,
        gpuExecutionMs: Double? = null,
        source: FrameTimingSource = FrameTimingSource.PRESENTATION_PACING,
    ) {
        recordFramePacing(
            FrameTimingSample(
                framePacingMs = framePacingMs,
                cpuDrawDurationMs = cpuDrawDurationMs,
                gpuExecutionMs = gpuExecutionMs,
                source = source,
            ),
        )
    }

    /**
     * Records an actual presented frame duration (milliseconds).
     *
     * @deprecated Use [recordFramePacing] for actual presentation / frame-pacing
     * metrics or [recordCpuDrawDuration] for synchronous CPU Compose draw
     * traversal.
     */
    @Deprecated(
        message = "Use recordFramePacing for actual presentation timing or recordCpuDrawDuration for CPU draw traversal.",
        replaceWith = ReplaceWith("recordFramePacing(frameTimeMs)"),
    )
    fun recordFrame(frameTimeMs: Double) {
        recordFramePacing(
            framePacingMs = frameTimeMs,
            source = FrameTimingSource.PRESENTATION_PACING,
        )
    }

    @Volatile
    private var detectedRendererDescription: String = ""

    /** Reports an AGSL runtime fault to latch [TierGovernor] at `Tier3_Legacy` (`BLUR_RENDER_EFFECT`). */
    fun reportAgslFault(reason: String) {
        runCatching {
            val governor = getKoin().getOrNull<TierGovernor>()
            governor?.onAgslFault(reason)
            if (governor != null && governor.currentTier != _tierFlow.value) {
                publishTier(governor.currentTier)
            }
        }
    }

    /** Records the async-probed `GL_RENDERER` string for diagnostics and software-rasterizer clamping. */
    fun reportRendererDescription(renderer: String) {
        if (renderer.isBlank()) return
        detectedRendererDescription = renderer
        runCatching {
            val governor = getKoin().getOrNull<TierGovernor>()
            if (governor != null) {
                val probe = CapabilityProbe(
                    apiLevel = governor.probe.apiLevel,
                    rendererDescription = renderer,
                    runtimeShaderCompileSupported = governor.probe.runtimeShaderCompileSupported,
                    compileProbeFailureReason = governor.probe.compileProbeFailureReason,
                )
                if (probe.isSoftwareRasterizer || probe.matchedDriverQuirk != null) {
                    governor.onSoftwareRasterizerDetected(renderer)
                } else {
                    governor.onGpuRendererDetected(renderer)
                }
                if (governor.currentTier != _tierFlow.value) {
                    _tierFlow.value = governor.currentTier
                }
            }
        }
    }

    /** Forwards a platform thermal update into [TierGovernor] and [GraphicsTelemetry]. */
    fun reportThermalStatus(status: ThermalStatus) {
        runCatching {
            val koin = getKoin()
            val governor = koin.getOrNull<TierGovernor>()
            governor?.onThermalStatusChanged(status)
            koin.getOrNull<GraphicsTelemetry>()?.onThermalStatusChanged(status)
            if (governor != null && governor.currentTier != _tierFlow.value) {
                publishTier(governor.currentTier)
            }
        }
    }

    /** Forwards a platform Low Power Mode toggle into [TierGovernor]. */
    fun reportLowPowerMode(enabled: Boolean) {
        runCatching {
            val governor = getKoin().getOrNull<TierGovernor>()
            governor?.onLowPowerModeEnabled(enabled)
            if (governor != null && governor.currentTier != _tierFlow.value) {
                publishTier(governor.currentTier)
            }
        }
    }

    /** Forwards display pixel count and refresh rate (Hz) into [TierGovernor]. */
    fun reportDisplayMetrics(pixelCount: Long, refreshRateHz: Double) {
        if (!refreshRateHz.isFinite() || refreshRateHz < 1.0) return
        runCatching {
            val governor = getKoin().getOrNull<TierGovernor>()
            governor?.onDisplayWorkloadChanged(pixelCount, refreshRateHz)
            if (governor != null) {
                cachedRefreshRateHz = governor.refreshRateHz
                publishTier(governor.currentTier)
            }
        }
    }

    /** True when the GPU/display profile recommends throttling or simplifying live glass during scroll. */
    fun preferScrollFastPath(): Boolean =
        runCatching { getKoin().getOrNull<TierGovernor>()?.preferScrollFastPath }.getOrNull() ?: false

    /** Forwards a display refresh rate update (Hz) into [TierGovernor]. */
    fun reportDisplayRefreshRate(refreshRateHz: Double) {
        if (!refreshRateHz.isFinite() || refreshRateHz < 1.0) return
        runCatching {
            val governor = getKoin().getOrNull<TierGovernor>()
            governor?.onDisplayRefreshRateChanged(refreshRateHz)
            if (governor != null) {
                cachedRefreshRateHz = governor.refreshRateHz
            }
        }
    }

    /** Live display refresh rate (Hz) reported to [TierGovernor], or 60.0 when unbound. */
    fun currentRefreshRateHz(): Double {
        val cached = cachedRefreshRateHz
        if (cached > 0.0) return cached
        val resolved = runCatching { getKoin().getOrNull<TierGovernor>()?.refreshRateHz }.getOrNull()
        if (resolved != null && resolved > 0.0) {
            cachedRefreshRateHz = resolved
            return resolved
        }
        return TierGovernor.DEFAULT_REFRESH_RATE_HZ
    }

    /**
     * Collects a point-in-time diagnostics snapshot from Koin (`streamifyGraphicsModule`),
     * returning `null` if Koin is not yet started or the graphics bindings are absent.
     */
    fun diagnostics(): SovereignGraphicsDiagnostics? =
        runCatching {
            val koin = getKoin()
            val probe = koin.getOrNull<CapabilityProbe>() ?: return@runCatching null
            val governor = koin.getOrNull<TierGovernor>() ?: return@runCatching null
            val telemetry = koin.getOrNull<GraphicsTelemetry>()
            val engineBound = koin.getOrNull<SovereignGraphicsEngine>() != null
            diagnosticsFrom(
                probe = probe,
                governor = governor,
                telemetry = telemetry,
                isEngineBound = engineBound,
            )
        }.getOrNull()

    /** Pure builder for tests and callers holding direct references. */
    fun diagnosticsFrom(
        probe: CapabilityProbe,
        governor: TierGovernor,
        telemetry: GraphicsTelemetry?,
        isEngineBound: Boolean = true,
    ): SovereignGraphicsDiagnostics {
        val tier = governor.currentTier
        val snapshot = telemetry?.snapshot()
        val fallback = !isEngineBound ||
            tier == RenderTier.Tier4_Safe ||
            (tier == RenderTier.Tier3_Legacy && probe.shaderCapability != ShaderCapability.RUNTIME_SHADER)
        return SovereignGraphicsDiagnostics(
            currentTier = tier,
            hardwareCeiling = probe.hardwareCeiling,
            shaderCapability = probe.shaderCapability,
            rendererDescription = probe.rendererDescription.ifBlank { detectedRendererDescription },
            runtimeShaderCompileSupported = probe.runtimeShaderCompileSupported,
            compileProbeFailureReason = probe.compileProbeFailureReason,
            isEngineBound = isEngineBound,
            isFallbackActive = fallback,
            totalTierTransitions = snapshot?.totalTierTransitions ?: 0L,
            totalThermalAlerts = snapshot?.totalThermalAlerts ?: 0L,
            thermalStatus = governor.thermalStatus,
            fastFrameBudgetMs = governor.fastFrameBudgetMs,
            p95FrameBudgetMs = governor.p95FrameBudgetMs,
            p50FrameTimeMs = snapshot?.p50FrameTimeMillis ?: 0.0,
            p90FrameTimeMs = snapshot?.p90FrameTimeMillis ?: 0.0,
            p99FrameTimeMs = snapshot?.p99FrameTimeMillis ?: 0.0,
            timingSource = governor.timingSource,
            fallbackMode = governor.fallbackMode,
            lastBottleneck = governor.lastBottleneck,
            cpuDrawP50Ms = snapshot?.cpuDrawP50Millis ?: 0.0,
            cpuDrawP90Ms = snapshot?.cpuDrawP90Millis ?: 0.0,
            cpuDrawP99Ms = snapshot?.cpuDrawP99Millis ?: 0.0,
            gpuP99Ms = snapshot?.gpuExecutionP99Millis ?: 0.0,
            cadenceClass = governor.cadenceClass,
            tierLabel = tier.displayLabel(probe.shaderCapability),
        )
    }
}
