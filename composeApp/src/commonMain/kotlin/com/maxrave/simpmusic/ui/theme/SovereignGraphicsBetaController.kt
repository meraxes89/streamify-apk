package com.maxrave.simpmusic.ui.theme

import com.maxrave.domain.manager.DataStoreManager
import com.streamify.graphics.api.SovereignGraphicsDiagnostics
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.TimingFallbackMode
import com.streamify.graphics.governor.WorkloadBottleneck
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns the `sovereignGraphicsBeta` opt-in state (default **off**) backed by
 * [DataStoreManager] generic key-value storage so `core/` remains untouched.
 *
 * Combines the persisted user toggle with an in-memory [remoteKilled] override:
 * toggling either flips [sovereignGraphicsBeta] atomically and calls
 * [onToggleChanged] (defaulting to [SovereignGraphicsRuntime.resetEngineCache]).
 */
class SovereignGraphicsBetaController(
    private val readFlag: () -> Flow<String?> = { emptyFlow() },
    private val writeFlag: suspend (String) -> Unit = {},
    private val onToggleChanged: () -> Unit = { SovereignGraphicsRuntime.resetEngineCache() },
) {
    constructor(
        dataStoreManager: DataStoreManager?,
        onToggleChanged: () -> Unit = { SovereignGraphicsRuntime.resetEngineCache() },
    ) : this(
        readFlag = {
            dataStoreManager?.getString(PREF_KEY_SOVEREIGN_GRAPHICS_BETA) ?: emptyFlow()
        },
        writeFlag = { value ->
            dataStoreManager?.putString(PREF_KEY_SOVEREIGN_GRAPHICS_BETA, value)
        },
        onToggleChanged = onToggleChanged,
    )

    private val writeMutex = Mutex()
    private val _userEnabled = MutableStateFlow(false)
    private val _remoteKilled = MutableStateFlow(false)
    private val _sovereignGraphicsBeta = MutableStateFlow(false)

    /** Effective beta flag: true only when user opted in AND remote kill-switch is false. */
    val sovereignGraphicsBeta: StateFlow<Boolean> = _sovereignGraphicsBeta.asStateFlow()

    /** Current remote kill-switch state (false = allowed, true = force-disabled). */
    val remoteKilled: StateFlow<Boolean> = _remoteKilled.asStateFlow()

    /** One-shot hydration from persistence; safe no-op when unprovided. */
    suspend fun hydrate() {
        val raw = readFlag().firstOrNull() ?: return
        updateUserEnabled(parseStoredBool(raw))
    }

    /** Continuously observes persisted changes for this flag. */
    suspend fun observeDataStore() {
        readFlag().collect { raw ->
            if (raw != null) {
                updateUserEnabled(parseStoredBool(raw))
            }
        }
    }

    /** Updates the user's opt-in preference and persists it. */
    suspend fun setEnabled(enabled: Boolean) {
        updateUserEnabled(enabled)
        writeMutex.withLock {
            writeFlag(if (enabled) DataStoreManager.TRUE else DataStoreManager.FALSE)
        }
    }

    /** Applies or clears the remote kill-switch synchronously from remote config. */
    fun setRemoteKillSwitch(killed: Boolean) {
        _remoteKilled.value = killed
        recomputeEffectiveFlag()
    }

    private fun updateUserEnabled(enabled: Boolean) {
        _userEnabled.value = enabled
        recomputeEffectiveFlag()
    }

    private fun recomputeEffectiveFlag() {
        val next = _userEnabled.value && !_remoteKilled.value
        val previous = _sovereignGraphicsBeta.getAndUpdate { next }
        if (previous != next) {
            onToggleChanged()
        }
    }

    companion object {
        const val PREF_KEY_SOVEREIGN_GRAPHICS_BETA = "sovereign_graphics_beta"

        internal fun parseStoredBool(raw: String): Boolean =
            raw == DataStoreManager.TRUE || raw.equals("true", ignoreCase = true)

        /**
         * Formats a concise read-only status line for the Settings toggle so beta
         * testers can immediately verify whether Tier 1/2 GPU shaders are active
         * or a silent fallback (`LegacyRedirect` / `Tier3_Legacy` / `Tier4_Safe`) fired.
         */
        fun formatDiagnosticsSubtitle(
            baseDescription: String,
            diagnostics: SovereignGraphicsDiagnostics?,
            betaEnabled: Boolean,
            remoteKilled: Boolean = false,
        ): String {
            if (remoteKilled) {
                return "$baseDescription\nStatus: Disabled remotely (kill-switch active)"
            }
            if (!betaEnabled) {
                return "$baseDescription\nStatus: Off (standard Kyant/Compose renderer)"
            }
            if (diagnostics == null) {
                return "$baseDescription\nStatus: On (diagnostics unavailable — Koin graphics module not bound)"
            }
            val renderer = diagnostics.rendererDescription.ifBlank { "default" }
            val lane = if (diagnostics.isFallbackActive) {
                val reason = diagnostics.compileProbeFailureReason?.let { " — $it" } ?: ""
                "Fallback active$reason"
            } else {
                "GPU shader lane (${diagnostics.shaderCapability.name})"
            }
            val timingParts = buildList {
                if (diagnostics.p99FrameTimeMs > 0.0) {
                    add("frame-p99=${formatTenthMs(diagnostics.p99FrameTimeMs)}ms")
                }
                if (diagnostics.cpuDrawP99Ms > 0.0) {
                    add("cpu-draw-p99=${formatTenthMs(diagnostics.cpuDrawP99Ms)}ms")
                }
                if (diagnostics.gpuP99Ms > 0.0) {
                    add("gpu-p99=${formatTenthMs(diagnostics.gpuP99Ms)}ms")
                }
                if (diagnostics.fallbackMode == TimingFallbackMode.CONSERVATIVE_HOLD) {
                    add("timing=cpu-fallback-hold")
                } else {
                    add("timing=${diagnostics.timingSource.name}")
                }
                if (diagnostics.lastBottleneck != WorkloadBottleneck.NONE) {
                    add("bottleneck=${diagnostics.lastBottleneck.name}")
                }
            }
            val timingSuffix = if (timingParts.isNotEmpty()) " · ${timingParts.joinToString(" · ")}" else ""
            return "$baseDescription\nActive: ${diagnostics.currentTier.name} (ceiling ${diagnostics.hardwareCeiling.name}) · $lane · $renderer · thermal=${diagnostics.thermalStatus.name} · transitions=${diagnostics.totalTierTransitions}$timingSuffix"
        }

        private fun formatTenthMs(valueMs: Double): Double =
            (valueMs * 10.0).toInt() / 10.0
    }
}
