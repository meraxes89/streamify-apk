package com.maxrave.simpmusic.ui.theme

import com.maxrave.domain.manager.DataStoreManager
import com.streamify.graphics.api.SovereignGraphicsDiagnostics
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SovereignGraphicsBetaControllerTest {

    @Test
    fun defaultsOffAndTogglesWithEngineCacheReset() = runBlocking {
        val stored = MutableStateFlow<String?>(null)
        var resetCount = 0
        val controller = SovereignGraphicsBetaController(
            readFlag = { stored },
            writeFlag = { value -> stored.value = value },
            onToggleChanged = { resetCount++ },
        )

        assertFalse(controller.sovereignGraphicsBeta.value)
        assertEquals(0, resetCount)

        controller.setEnabled(true)
        assertTrue(controller.sovereignGraphicsBeta.value)
        assertEquals(DataStoreManager.TRUE, stored.value)
        assertEquals(1, resetCount)

        // Setting the same state again does not fire spurious resets.
        controller.setEnabled(true)
        assertEquals(1, resetCount)

        controller.setEnabled(false)
        assertFalse(controller.sovereignGraphicsBeta.value)
        assertEquals(DataStoreManager.FALSE, stored.value)
        assertEquals(2, resetCount)
    }

    @Test
    fun remoteKillSwitchOverridesUserOptInAndRestoresOnClear() = runBlocking {
        var resetCount = 0
        val controller = SovereignGraphicsBetaController(
            onToggleChanged = { resetCount++ },
        )

        controller.setEnabled(true)
        assertTrue(controller.sovereignGraphicsBeta.value)
        assertEquals(1, resetCount)

        controller.setRemoteKillSwitch(true)
        assertTrue(controller.remoteKilled.value)
        assertFalse(controller.sovereignGraphicsBeta.value)
        assertEquals(2, resetCount)

        controller.setRemoteKillSwitch(false)
        assertFalse(controller.remoteKilled.value)
        assertTrue(controller.sovereignGraphicsBeta.value)
        assertEquals(3, resetCount)
    }

    @Test
    fun hydrateReadsStoredTrueAndBooleanStrings() = runBlocking {
        val stored = MutableStateFlow<String?>("true")
        var resetCount = 0
        val controller = SovereignGraphicsBetaController(
            readFlag = { stored },
            writeFlag = { stored.value = it },
            onToggleChanged = { resetCount++ },
        )

        controller.hydrate()
        assertTrue(controller.sovereignGraphicsBeta.value)
        assertEquals(1, resetCount)
    }

    @Test
    fun formatDiagnosticsSubtitleDistinguishesOffKilledGpuAndFallback() {
        val base = "Base description"

        val offText = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = base,
            diagnostics = null,
            betaEnabled = false,
            remoteKilled = false,
        )
        assertTrue(offText.contains("Off (standard Kyant/Compose renderer)"))

        val killedText = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = base,
            diagnostics = null,
            betaEnabled = false,
            remoteKilled = true,
        )
        assertTrue(killedText.contains("Disabled remotely"))

        val gpuDiag = SovereignGraphicsDiagnostics(
            currentTier = RenderTier.Tier1_Ultra,
            hardwareCeiling = RenderTier.Tier1_Ultra,
            shaderCapability = ShaderCapability.RUNTIME_SHADER,
            rendererDescription = "ANGLE Metal",
            runtimeShaderCompileSupported = true,
            compileProbeFailureReason = null,
            isEngineBound = true,
            isFallbackActive = false,
            totalTierTransitions = 2L,
            totalThermalAlerts = 0L,
        )
        val gpuText = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = base,
            diagnostics = gpuDiag,
            betaEnabled = true,
        )
        assertTrue(gpuText.contains("Tier1_Ultra"))
        assertTrue(gpuText.contains("GPU shader lane"))
        assertTrue(gpuText.contains("ANGLE Metal"))

        val fallbackDiag = gpuDiag.copy(
            currentTier = RenderTier.Tier4_Safe,
            isFallbackActive = true,
            compileProbeFailureReason = "AGSL rejected uniform",
        )
        val fallbackText = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = base,
            diagnostics = fallbackDiag,
            betaEnabled = true,
        )
        assertTrue(fallbackText.contains("Fallback active — AGSL rejected uniform"))
    }
}
