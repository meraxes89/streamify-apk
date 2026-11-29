package com.streamify.graphics.api

import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.telemetry.GraphicsTelemetry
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
)

/**
 * Public runtime control & diagnostics surface for `:streamify-modules:streamify-graphics`.
 * Keeps [SovereignGraphicsEngineLocator] internal while allowing the app shell's
 * beta-toggle controller to invalidate the cached draw-phase engine binding and
 * read live tier/telemetry status without touching ViewModels or platform APIs.
 */
object SovereignGraphicsRuntime {

    /** Drops the cached draw-phase [SovereignGraphicsEngine] so the next draw re-resolves. */
    fun resetEngineCache() {
        SovereignGraphicsEngineLocator.reset()
    }

    /**
     * Live [RenderTier] from the Koin-bound [TierGovernor], or `null` when Koin
     * is not yet started / `streamifyGraphicsModule` is absent.
     */
    fun currentTier(): RenderTier? =
        runCatching { getKoin().getOrNull<TierGovernor>()?.currentTier }.getOrNull()

    /**
     * Whether governed blur passes (`Modifier.blur`, `BlurEffect`, Haze bar blur)
     * are allowed under the active tier (`Tier1_Ultra` / `Tier2_Balanced`).
     * Tier 3/4 (API 26–30, thermal demotion, software rasterizer) or unbound Koin
     * returns `false` so callers degrade cleanly without GPU/RenderScript stalls.
     */
    fun allowsBlurEffects(): Boolean =
        (currentTier() ?: RenderTier.Tier4_Safe) >= RenderTier.Tier2_Balanced

    /** True when the live governor is pinned to [RenderTier.Tier4_Safe]. */
    fun isTier4Safe(): Boolean = currentTier() == RenderTier.Tier4_Safe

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
            tier == RenderTier.Tier3_Legacy ||
            tier == RenderTier.Tier4_Safe
        return SovereignGraphicsDiagnostics(
            currentTier = tier,
            hardwareCeiling = probe.hardwareCeiling,
            shaderCapability = probe.shaderCapability,
            rendererDescription = probe.rendererDescription,
            runtimeShaderCompileSupported = probe.runtimeShaderCompileSupported,
            compileProbeFailureReason = probe.compileProbeFailureReason,
            isEngineBound = isEngineBound,
            isFallbackActive = fallback,
            totalTierTransitions = snapshot?.totalTierTransitions ?: 0L,
            totalThermalAlerts = snapshot?.totalThermalAlerts ?: 0L,
        )
    }
}
