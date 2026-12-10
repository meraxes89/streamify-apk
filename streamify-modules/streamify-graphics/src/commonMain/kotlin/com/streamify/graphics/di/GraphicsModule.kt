package com.streamify.graphics.di

import androidx.compose.ui.graphics.drawscope.DrawScope
import com.streamify.graphics.api.EffectRenderRequest
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.api.SovereignGraphicsEngine
import com.streamify.graphics.api.SovereignGraphicsEngineLocator
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.api.resolveEffectiveRenderTier
import com.streamify.graphics.engine.ShaderProvider
import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.governor.platformDisplayRefreshRateHz
import com.streamify.graphics.telemetry.GraphicsTelemetry
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin wiring for the Sovereign GPU Engine (docs/systems/S24-sovereign-graphics.md,
 * docs/gpu/README.md).
 *
 * Phase 2 binds the [SovereignGraphicsEngine] port to the tier-governed
 * engine: a [TierGovernor] owns the live render tier, per-tier engine
 * selection delegates to the platform adapter ([ShaderProvider.engineFor] —
 * the Phase 2-A Track A seam), and every tier transition resets the
 * draw-phase engine cache ([SovereignGraphicsEngineLocator.reset]) so the
 * next frame re-resolves against the new tier.
 *
 * **Capability signals are real as of Phase 2-A**: the [CapabilityProbe]
 * binding resolves through [ShaderProvider.probe], whose platform actuals
 * feed `Build.VERSION.SDK_INT` plus a live minimal AGSL compile probe on
 * Android and Skia `RuntimeEffect` validation on the desktop / wasmJs
 * targets. The probe contract stays pure — classification only, no
 * platform state escapes the adapter.
 *
 * Registered through the suite's `loadKoinModules(...)` mechanism
 * (streamify-modules/README.md): this module defines only new
 * `com.streamify.graphics.*` types and never redefines an upstream bean.
 */
val streamifyGraphicsModule: Module = module {

    // The platform adapter (Phase 2-A, Track A) is the signal source: real
    // SDK_INT / renderer / compile-probe classification, cached per process
    // inside the actual. The governor consumes the same instance.
    single { ShaderProvider.probe() }

    single { GraphicsTelemetry() }

    single {
        val telemetry: GraphicsTelemetry = get()
        // S24 Track B: the governor budgets against the platform's real
        // display cadence (UIScreen.maximumFramesPerSecond on iOS, the AWT
        // display mode on desktop) instead of a static 16.6 ms assumption —
        // a 120 Hz ProMotion link budgets 4.16 ms fast / 8.33 ms P95.
        TierGovernor.forRefreshRate(
            probe = get(),
            refreshRateHz = platformDisplayRefreshRateHz(),
        ).apply {
            // Every tier transition invalidates the facade's cached engine
            // binding so the next draw pass re-resolves through Koin under
            // the new tier, and logs the event to GraphicsTelemetry.
            // SovereignGraphicsEngineLocator.reset() is a volatile null-out
            // and GraphicsTelemetry uses a lock-free spinlock, so both are
            // safe from any thread.
            onTierChanged = { from, to ->
                telemetry.onTierTransition(from, to)
                SovereignGraphicsEngineLocator.reset()
                SovereignGraphicsRuntime.publishTier(to)
            }

            // S24 Track A: the platform environment bridge attaches the
            // native thermal / Low Power Mode observers (Apple lane) —
            // synchronous demotions land straight in this governor.
            GraphicsEnvironmentBridge.attach(this)
            SovereignGraphicsRuntime.publishTier(currentTier)
        }
    }

    single<SovereignGraphicsEngine> { TierGovernedGlassEngine(governor = get()) }
}

/**
 * Resolves the tier a glass draw must dispatch to: the request's pinned
 * composition tier (`GlassRenderRequest.renderTier`, recorded alongside its
 * backdrop `cropScale`) wins over the governor's live tier, so the engine
 * strategy always matches the crop the request was recorded with. Only
 * unpinned requests follow the live tier (#552).
 */
internal fun resolveGlassDispatchTier(
    pinnedTier: RenderTier?,
    liveTier: RenderTier,
): RenderTier = resolveEffectiveRenderTier(pinnedTier, liveTier)

/**
 * [SovereignGraphicsEngine] adapter that delegates each draw to the engine
 * selected for the request's **pinned** tier (falling back to the governor's
 * live tier for unpinned requests), so a governor transition landing between
 * composition and draw can never mix two tier lanes in one frame (#552).
 *
 * Per-tier selection is the platform adapter's: [ShaderProvider.engineFor]
 * maps every tier through the common `ShaderTierLadder` onto the real
 * Phase 2-A providers — AGSL `RuntimeShader` / `RenderEffect` blur on
 * Android, Skia `RuntimeShaderBuilder` on the skiko targets (with the S24
 * Track C dynamic-resolution pass on Retina-density Tier 2 lanes), cached
 * acrylic scrim for the legacy lane and the Tier 4 failover. The default
 * stays overridable in the Koin binding for previews and tests.
 */
private class TierGovernedGlassEngine(
    private val governor: TierGovernor,
    private val engineForTier: (RenderTier) -> SovereignGraphicsEngine = { tier ->
        ShaderProvider.engineFor(tier)
    },
) : SovereignGraphicsEngine {

    override fun applyGlass(scope: DrawScope, request: GlassRenderRequest) {
        engineForTier(resolveGlassDispatchTier(request.renderTier, governor.currentTier))
            .applyGlass(scope, request)
    }

    override fun applyEffect(scope: DrawScope, request: EffectRenderRequest) {
        engineForTier(governor.currentTier).applyEffect(scope, request)
    }
}
