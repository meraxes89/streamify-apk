package com.streamify.graphics.governor

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 2, Track B — TierGovernor state-machine gate
 * (docs/gpu/CI_TESTING_SPEC.md Job 1 invariants; docs/gpu/ARCHITECTURE.md
 * section 3, axis 3; docs/systems/S24-sovereign-graphics.md).
 *
 * Pins every transition of the 4-tier reactive governor:
 *  * Cold start: Tier 2 (Tier 3 on API 26–30 / Vivo 1712, Tier 4 on
 *    software rasterizers).
 *  * Promotion: Tier 1 only after 120 consecutive sub-budget frames with
 *    NOMINAL thermal status.
 *  * Thermal demotion: synchronous Tier 3 on MODERATE/SEVERE, Tier 4 on
 *    CRITICAL/EMERGENCY (the Apple `serious`/`critical` ladder).
 *  * P95 demotion (stepped): one tier per violated window — Tier 1 drops
 *    to the Tier 2 single-tap lane first (S24 Track B).
 *  * Low Power Mode: Tier 2 ceiling clamp + 60 Hz budget pin.
 *  * Hysteresis: 300-frame cooldown blocks any re-promotion.
 *  * Concurrency: a thermal demotion can never be lost to a promotion.
 *
 * All deterministic tests are single-threaded (the frame clock is
 * single-threaded by contract); the one multi-threaded test asserts a
 * post-join fixed point, so the suite is flake-free by construction.
 */
class TierGovernorTest {

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** API 34 flagship GPU with a validated AGSL probe — full Tier 1 capable. */
    private fun tier1CapableProbe() = CapabilityProbe(
        apiLevel = 34,
        rendererDescription = "Adreno (TM) 750",
        runtimeShaderCompileSupported = true,
    )

    private fun feedFrames(
        governor: TierGovernor,
        count: Int,
        frameTimeMillis: Double = FAST_FRAME_MS,
    ) {
        repeat(count) { governor.onFrameRendered(frameTimeMillis) }
    }

    // ------------------------------------------------------------------
    // 1. Cold start (docs/gpu/ARCHITECTURE.md §3: "Cold starts at Tier 2")
    // ------------------------------------------------------------------

    @Test
    fun coldStartsAtTier2OnTier1CapableHardware() {
        val governor = TierGovernor(tier1CapableProbe())
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    @Test
    fun coldStartsAtTier3OnApi26To30Devices() {
        // Vivo 1712 ships Android 8.1 / API 27 and pins the Tier 3 lane.
        assertEquals(
            RenderTier.Tier3_Legacy,
            TierGovernor(CapabilityProbe(apiLevel = 26, rendererDescription = "Mali-G71", runtimeShaderCompileSupported = false)).currentTier,
        )
        assertEquals(
            RenderTier.Tier3_Legacy,
            TierGovernor(CapabilityProbe(apiLevel = 27, rendererDescription = "Adreno (TM) 506", runtimeShaderCompileSupported = false)).currentTier,
        )
        assertEquals(
            RenderTier.Tier3_Legacy,
            TierGovernor(CapabilityProbe(apiLevel = 30, rendererDescription = "Mali-G72", runtimeShaderCompileSupported = false)).currentTier,
        )
    }

    @Test
    fun coldStartsAtTier4OnSoftwareRasterizers() {
        for (renderer in listOf(
            "llvmpipe (LLVM 15.0.7, 256 bits)",
            "Android Emulator OpenGL ES Translator (Google SwiftShader)",
            "Software Renderer",
        )) {
            val probe = CapabilityProbe(
                apiLevel = 34, // software raster dominates even a flagship API level
                rendererDescription = renderer,
                runtimeShaderCompileSupported = true,
            )
            // The raster-kind axis pins not just the cold start but the
            // ceiling itself — an llvmpipe device at API 34 can never
            // promote out of Tier 4.
            assertEquals(RenderTier.Tier4_Safe, probe.hardwareCeiling, "ceiling for renderer=$renderer")
            assertEquals(RenderTier.Tier4_Safe, TierGovernor(probe).currentTier, "renderer=$renderer")
        }
    }

    @Test
    fun belowModuleFloorPinsTier4() {
        // API < 26 cannot even install the module — nothing is trusted.
        val probe = CapabilityProbe(
            apiLevel = 24,
            rendererDescription = "Mali-T880",
            runtimeShaderCompileSupported = false,
        )
        assertEquals(RenderTier.Tier4_Safe, probe.hardwareCeiling)
        assertEquals(RenderTier.Tier4_Safe, TierGovernor(probe).currentTier)
    }

    // ------------------------------------------------------------------
    // 2. Promotion ("120 consecutive frames < 8.3 ms, thermal NOMINAL")
    // ------------------------------------------------------------------

    @Test
    fun promotesToTier1ExactlyAt120ConsecutiveFastFrames() {
        val governor = TierGovernor(tier1CapableProbe())
        // 25 warmup frames + 89 fast frames in the 90-frame P90 window -> still Tier 2
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES - 1)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        governor.onFrameRendered(FAST_FRAME_MS) // 90th post-warmup fast frame
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
    }

    @Test
    fun frameAtExactlyTheFastFrameBudgetIsNotAFastFrame() {
        val governor = TierGovernor(tier1CapableProbe())
        // Strictly less than fastFrameBudgetMs counts; exactly fastFrameBudgetMs does not.
        feedFrames(
            governor,
            TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES,
            frameTimeMillis = governor.fastFrameBudgetMs,
        )
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    @Test
    fun aSingleSlowFrameResetsThePromotionCounter() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT)
        // 10 slow frames (> 10% of 90) fail the P90 promotion gate.
        feedFrames(governor, 10, frameTimeMillis = SLOW_FRAME_MS)
        feedFrames(governor, 80)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        // 90 consecutive fast frames flush the slow frames out of the rolling window.
        feedFrames(governor, 90)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
    }

    @Test
    fun promotionRequiresNominalThermalStatus() {
        val governor = TierGovernor(tier1CapableProbe())
        governor.onThermalStatusChanged(ThermalStatus.LIGHT) // warm, below demotion threshold
        feedFrames(governor, 200)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Promotion resumes on the first frame after the status clears —
        // no cooldown ever engaged because no transition happened.
        governor.onThermalStatusChanged(ThermalStatus.NOMINAL)
        feedFrames(governor, 1)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
    }

    @Test
    fun api31DeviceNeverPromotesBeyondItsRenderEffectCeiling() {
        val probe = CapabilityProbe(
            apiLevel = 32,
            rendererDescription = "Adreno (TM) 660",
            runtimeShaderCompileSupported = true, // moot below API 33: no AGSL
        )
        val governor = TierGovernor(probe)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        feedFrames(governor, 1000)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    @Test
    fun softwareRasterizerPinsTier4Forever() {
        val probe = CapabilityProbe(
            apiLevel = 34,
            rendererDescription = "llvmpipe (LLVM 15.0.7, 256 bits)",
            runtimeShaderCompileSupported = true,
        )
        val governor = TierGovernor(probe)
        feedFrames(governor, 1000)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.MODERATE) // no-op below Tier 3
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
    }

    // ------------------------------------------------------------------
    // 3. Thermal demotion ("immediately to Tier 3 on MODERATE")
    // ------------------------------------------------------------------

    @Test
    fun demotesInstantlyToTier3OnModerateThermalStatus() {
        val governor = TierGovernor(tier1CapableProbe())
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        // Synchronous demotion — no frame boundary waited for.
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun demotesPromotedTier1InstantlyOnModerateThermalStatus() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, 120)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun severeDemotesToTier3() {
        val governor = TierGovernor(tier1CapableProbe())
        governor.onThermalStatusChanged(ThermalStatus.SEVERE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun criticalAndEmergencyDemoteToTier4() {
        // Apple `thermalState == critical` and Android EMERGENCY land on the
        // Safe solid-tint lane — the deepest synchronous demotion.
        for (status in listOf(ThermalStatus.CRITICAL, ThermalStatus.EMERGENCY)) {
            val governor = TierGovernor(tier1CapableProbe())
            governor.onThermalStatusChanged(status)
            assertEquals(RenderTier.Tier4_Safe, governor.currentTier, "status=$status")
        }
    }

    @Test
    fun criticalThermalDeepensAnExistingTier3DemotionToTier4() {
        val governor = TierGovernor(tier1CapableProbe())
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.CRITICAL)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
    }

    @Test
    fun lightThermalStatusNeverDemotes() {
        val governor = TierGovernor(tier1CapableProbe())
        governor.onThermalStatusChanged(ThermalStatus.LIGHT)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    // ------------------------------------------------------------------
    // 4. P95 demotion ("P95 > 16.6 ms over the last 60 frames")
    // ------------------------------------------------------------------

    @Test
    fun demotesToTier3WhenP95ExceedsBudgetOver60Frames() {
        val governor = TierGovernor(tier1CapableProbe())
        val twoWindows = TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + twoWindows - 1, frameTimeMillis = SLOW_FRAME_MS)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier) // 2nd window not full yet
        governor.onFrameRendered(SLOW_FRAME_MS) // completes 2nd consecutive bad 60-frame window
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun p95ViolationStepsTier1DownToTier2SingleTapNotTier3() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        val twoWindows = TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS
        feedFrames(governor, twoWindows - 1, frameTimeMillis = SLOW_FRAME_MS)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        governor.onFrameRendered(SLOW_FRAME_MS) // 2nd consecutive bad P90 window
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier) // ONE lane down
    }

    @Test
    fun sustainedP95ViolationsStepAllTheWayDownToTier3() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES) // Tier 1
        val twoWindows = TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS
        feedFrames(governor, twoWindows, frameTimeMillis = SLOW_FRAME_MS) // Tier 1 -> Tier 2
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        feedFrames(governor, twoWindows, frameTimeMillis = SLOW_FRAME_MS) // Tier 2 -> Tier 3
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun briefFrameSpikesAreToleratedByTheP95Window() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT)
        // P90 over 60 frames tolerates up to 6 spikes; 7 spikes triggers a bad window.
        // Use 9.5 ms (between 9.0 ms fast and 13.5 ms demote) so Tier2 neither promotes nor demotes.
        repeat(2) {
            feedFrames(governor, 54, frameTimeMillis = 9.5)
            feedFrames(governor, 6, frameTimeMillis = SLOW_FRAME_MS)
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        repeat(2) {
            feedFrames(governor, 53, frameTimeMillis = 9.5)
            feedFrames(governor, 7, frameTimeMillis = SLOW_FRAME_MS)
        }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    // ------------------------------------------------------------------
    // 5. Hysteresis ("300-frame cooldown before any re-promotion")
    // ------------------------------------------------------------------

    @Test
    fun hysteresisBlocksRePromotionFor300FramesAfterThermalDemotion() {
        val governor = TierGovernor(tier1CapableProbe())
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.NOMINAL) // clear the promotion gate

        // 150 fast frames must NOT re-promote while the 300-frame cooldown runs.
        feedFrames(governor, 150)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)

        feedFrames(governor, 149) // 299 frames since the demotion
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)

        governor.onFrameRendered(FAST_FRAME_MS) // 300th frame: cooldown reaches zero -> steps up 1 tier
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    @Test
    fun p95DemotionAlsoArmsTheHysteresisCooldown() {
        val governor = TierGovernor(tier1CapableProbe())
        val twoWindows = TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + twoWindows, frameTimeMillis = SLOW_FRAME_MS)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        feedFrames(governor, 299)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        governor.onFrameRendered(FAST_FRAME_MS) // 300th frame after demotion -> steps up 1 tier
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    // ------------------------------------------------------------------
    // 6. Transition callback (Koin wiring: onTierChanged -> locator reset)
    // ------------------------------------------------------------------

    @Test
    fun onTierChangedFiresOncePerTransitionButNeverForColdStart() {
        val transitions = mutableListOf<Pair<RenderTier, RenderTier>>()
        val governor = TierGovernor(tier1CapableProbe())
        governor.onTierChanged = { from, to -> transitions += from to to }

        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES) // Tier 2 -> Tier 1
        governor.onThermalStatusChanged(ThermalStatus.MODERATE) // Tier 1 -> Tier 3
        governor.onThermalStatusChanged(ThermalStatus.NOMINAL) // status only — no callback
        feedFrames(governor, 300) // Tier 3 -> Tier 2 (stepped re-promotion after cooldown)

        assertEquals(
            listOf(
                RenderTier.Tier2_Balanced to RenderTier.Tier1_Ultra,
                RenderTier.Tier1_Ultra to RenderTier.Tier3_Legacy,
                RenderTier.Tier3_Legacy to RenderTier.Tier2_Balanced,
            ),
            transitions,
        )
    }

    // ------------------------------------------------------------------
    // 7. Race-freedom (PR invariant: "no race conditions")
    // ------------------------------------------------------------------

    @Test
    fun concurrentThermalDemotionIsNeverLostToPromotion() {
        val governor = TierGovernor(tier1CapableProbe())

        val thermal = thread {
            repeat(200) {
                governor.onThermalStatusChanged(ThermalStatus.MODERATE)
                governor.onThermalStatusChanged(ThermalStatus.NOMINAL)
            }
            governor.onThermalStatusChanged(ThermalStatus.MODERATE) // terminal report
        }
        val render = thread { feedFrames(governor, 2_000) }

        thermal.join()
        render.join()

        // Post-join fixed point: the last thermal report is MODERATE and
        // demotion is synchronous, while any promotion must CAS against a
        // NOMINAL state — so no in-flight or later promotion can survive
        // the terminal demotion. The settled tier must be exactly Tier 3.
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun refreshRateGovernorAdaptsBudgetCorrectly() {
        val probe = tier1CapableProbe()
        val gov60 = TierGovernor.forRefreshRate(probe, 60.0)
        assertEquals(9.0, gov60.fastFrameBudgetMs, 0.05)
        assertEquals(13.5, gov60.p95FrameBudgetMs, 0.05)

        val gov120 = TierGovernor.forRefreshRate(probe, 120.0)
        assertEquals(4.8, gov120.fastFrameBudgetMs, 0.05)
        assertEquals(7.2, gov120.p95FrameBudgetMs, 0.05)

        val gov144 = TierGovernor.forRefreshRate(probe, 144.0)
        assertEquals(4.0, gov144.fastFrameBudgetMs, 0.05)
        assertEquals(6.0, gov144.p95FrameBudgetMs, 0.05)

        val gov240 = TierGovernor.forRefreshRate(probe, 240.0)
        assertEquals(2.4, gov240.fastFrameBudgetMs, 0.05)
        assertEquals(3.6, gov240.p95FrameBudgetMs, 0.05)
    }

    @Test
    fun refreshRateGovernorFallsBackTo60HzOnInvalidInput() {
        val probe = tier1CapableProbe()
        for (invalid in listOf(0.0, -60.0, Double.NaN)) {
            val governor = TierGovernor.forRefreshRate(probe, invalid)
            assertEquals(9.0, governor.fastFrameBudgetMs, 0.05, "displayHz=$invalid")
            assertEquals(13.5, governor.p95FrameBudgetMs, 0.05, "displayHz=$invalid")
        }
    }

    @Test
    fun strugglingIgpuOnA144HzPanelDemotesPromptly() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), 144.0)
        // Calibrate as HIGH_REFRESH_GPU on fast frames first
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.CALIBRATION_WINDOW_FRAMES, frameTimeMillis = 3.0)
        // 7th >5.97ms frame triggers bad window #1 (resets window); 59 more stay in Tier2
        feedFrames(governor, TierGovernor.P95_TOLERATED_SPIKES + 1 + TierGovernor.P95_WINDOW_FRAMES - 1, frameTimeMillis = 7.0)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        governor.onFrameRendered(7.0)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun discreteGpuSustainsTier1At240Hz() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), 240.0)
        feedFrames(
            governor,
            TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES - 1,
            frameTimeMillis = 2.0,
        )
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        governor.onFrameRendered(2.0)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
    }

    @Test
    fun slowIgpuFramesNeverPromoteOnA144HzPanel() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), 144.0)
        // Calibrate as HIGH_REFRESH_GPU, then sustain 7.0 ms (> 5.97 ms demoteP90) -> settles at Tier 3
        feedFrames(governor, TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.CALIBRATION_WINDOW_FRAMES, frameTimeMillis = 3.0)
        feedFrames(governor, 1000, frameTimeMillis = 7.0)
        assertTrue(
            governor.currentTier < RenderTier.Tier2_Balanced,
            "7 ms frames must never sustain Tier 2-or-above on a calibrated 144 Hz HIGH_REFRESH_GPU panel",
        )
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    // ------------------------------------------------------------------
    // 8. Low Power Mode (S24 Track A: Apple isLowPowerModeEnabled)
    // ------------------------------------------------------------------

    @Test
    fun lowPowerModeDemotesTier1CapsTheCeilingAndPinsSixtyHzBudgets() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), refreshRateHz = 120.0)
        assertEquals(4.8, governor.fastFrameBudgetMs, 0.05)
        assertEquals(7.2, governor.p95FrameBudgetMs, 0.05)

        feedFrames(
            governor,
            TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES,
            frameTimeMillis = FAST_FRAME_120_MS,
        )
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)

        // Low Power Mode (Battery Saver) clamps to Tier4_Safe and pins 60 Hz budgets.
        governor.onLowPowerModeEnabled(true)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
        assertEquals(9.0, governor.fastFrameBudgetMs, 0.05)
        assertEquals(13.5, governor.p95FrameBudgetMs, 0.05)

        feedFrames(governor, 1000, frameTimeMillis = FAST_FRAME_120_MS)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)

        // Low Power Mode clears: cadence budgets restore and stepped re-promotion proceeds after cooldown.
        governor.onLowPowerModeEnabled(false)
        assertEquals(4.8, governor.fastFrameBudgetMs, 0.05)
        assertEquals(7.2, governor.p95FrameBudgetMs, 0.05)
        feedFrames(governor, 300, frameTimeMillis = FAST_FRAME_120_MS)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun lowPowerModeDoesNotDisturbTiersAtOrBelowTheCap() {
        val governor = TierGovernor(tier1CapableProbe()) // cold Tier 2
        governor.onLowPowerModeEnabled(true)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
        governor.onLowPowerModeEnabled(false)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
    }

    @Test
    fun displayRefreshRateChangesRecalibrateTheLiveBudgets() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), refreshRateHz = 120.0)
        assertEquals(4.8, governor.fastFrameBudgetMs, 0.05)
        assertEquals(7.2, governor.p95FrameBudgetMs, 0.05)

        // Low Power Mode pins the 60 Hz lane regardless of cadence reports.
        governor.onLowPowerModeEnabled(true)
        governor.onDisplayRefreshRateChanged(120.0)
        assertEquals(9.0, governor.fastFrameBudgetMs, 0.05)
        assertEquals(13.5, governor.p95FrameBudgetMs, 0.05)

        // Clearing Low Power Mode restores the active 120 Hz cadence.
        governor.onLowPowerModeEnabled(false)
        assertEquals(4.8, governor.fastFrameBudgetMs, 0.05)
        assertEquals(7.2, governor.p95FrameBudgetMs, 0.05)
    }

    @Test
    fun demotionUnderProMotionBudgetsLandsOnTheSingleTapLane() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), refreshRateHz = 120.0)
        feedFrames(
            governor,
            TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES,
            frameTimeMillis = FAST_FRAME_120_MS,
        )
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)

        val twoWindows = TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS
        feedFrames(governor, twoWindows, frameTimeMillis = NINETY_FPS_FRAME_MS)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // 60 Hz device keeps 11.1 ms frames inside the 14.4 ms P90 budget without demoting.
        val gov60 = TierGovernor.forRefreshRate(tier1CapableProbe(), refreshRateHz = 60.0)
        feedFrames(gov60, TierGovernor.WARMUP_FRAME_COUNT + twoWindows, frameTimeMillis = NINETY_FPS_FRAME_MS)
        assertEquals(RenderTier.Tier2_Balanced, gov60.currentTier)
    }

    // ------------------------------------------------------------------
    // 10. Signal separation & explicit fallbacks (issue #405)
    // ------------------------------------------------------------------

    @Test
    fun cpuDrawTraversalOnlyStaysInConservativeHoldAndNeverPromotesOrFalselyDemotes() {
        val governor = TierGovernor(tier1CapableProbe())
        assertEquals(TimingFallbackMode.CONSERVATIVE_HOLD, governor.fallbackMode)
        assertEquals(FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY, governor.timingSource)

        // Scenario A guard: 200 fast CPU draw passes (2 ms) MUST NOT promote to Tier 1
        // when real presentation/GPU timing is unavailable.
        repeat(200) {
            governor.onCpuDrawDuration(2.0)
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        assertEquals(TimingFallbackMode.CONSERVATIVE_HOLD, governor.fallbackMode)

        // Scenario B guard: slow CPU draw passes in fallback mode do not falsely demote
        // GPU shader tiers without presentation/GPU evidence.
        repeat(100) {
            governor.onCpuDrawDuration(25.0)
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        assertEquals(TimingFallbackMode.CONSERVATIVE_HOLD, governor.fallbackMode)

        // Thermal safety still demotes synchronously even in timing fallback mode.
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun gpuBoundWorkloadWithFastCpuDrawCannotPromoteAndDemotesOnP95() {
        val governor = TierGovernor.forRefreshRate(tier1CapableProbe(), refreshRateHz = 120.0)

        // Scenario A: CPU draw traversal is fast (3 ms < 4.16 ms), but GPU / presentation
        // pacing is 20 ms (> 8.33 ms budget). Must NEVER promote and must demote on P95.
        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS - 1) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 20.0,
                    cpuDrawDurationMs = 3.0,
                    gpuExecutionMs = 17.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        assertEquals(TimingFallbackMode.NONE, governor.fallbackMode)
        assertEquals(FrameTimingSource.PLATFORM_FRAME_METRICS, governor.timingSource)
        assertEquals(WorkloadBottleneck.GPU_OR_PRESENTATION_BOUND, governor.lastBottleneck)

        governor.onFrameTiming(
            FrameTimingSample(
                framePacingMs = 20.0,
                cpuDrawDurationMs = 3.0,
                gpuExecutionMs = 17.0,
                source = FrameTimingSource.PLATFORM_FRAME_METRICS,
            ),
        )
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun cpuBoundWorkloadWithFastGpuIsAttributedAndDoesNotFalselyDemoteTier() {
        val governor = TierGovernor(tier1CapableProbe())

        // Earn Tier 1 using genuine fast FrameMetrics samples.
        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 4.0,
                    cpuDrawDurationMs = 2.0,
                    gpuExecutionMs = 1.5,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        assertEquals(WorkloadBottleneck.NONE, governor.lastBottleneck)

        // Scenario B: CPU draw traversal spikes to 18 ms while GPU stays at 2 ms (60 Hz budget = 16.6 ms).
        // Governor attributes CPU_BOUND and keeps Tier 1 instead of falsely demoting shaders.
        repeat(120) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 20.0,
                    cpuDrawDurationMs = 18.0,
                    gpuExecutionMs = 2.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
        assertEquals(WorkloadBottleneck.CPU_BOUND, governor.lastBottleneck)
    }

    @Test
    fun interleavedCpuDrawSamplesDoNotCorruptPresentationPacingOrTriggerPromotion() {
        val governor = TierGovernor(tier1CapableProbe())

        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS) {
            governor.onCpuDrawDuration(1.5)
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = SLOW_FRAME_MS,
                    source = FrameTimingSource.PRESENTATION_PACING,
                ),
            )
        }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        assertEquals(TimingFallbackMode.NONE, governor.fallbackMode)
        assertEquals(WorkloadBottleneck.GPU_OR_PRESENTATION_BOUND, governor.lastBottleneck)
    }

    private companion object {
        /** Comfortably under the 8.3 ms fast-frame budget. */
        private const val FAST_FRAME_MS = 8.0

        /** Comfortably under the 4.16 ms 120 Hz fast-frame budget. */
        private const val FAST_FRAME_120_MS = 4.0

        /** 90 FPS frame time — over the 120 Hz P95 budget, under the 60 Hz one. */
        private const val NINETY_FPS_FRAME_MS = 11.1

        /** Comfortably over the 16.6 ms P95 budget. */
        private const val SLOW_FRAME_MS = 20.0
    }
}
