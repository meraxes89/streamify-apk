package com.streamify.sdui

import com.maxrave.simpmusic.BuildKonfig
import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiStringResPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.runtime.SduiRuntime
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SduiScreenUiState {
    object Fallback : SduiScreenUiState
    data class Ready(val runtime: SduiRuntime, val revision: Int) : SduiScreenUiState
}

/**
 * Coordinates loading, validating, circuit-breaker checking, and memoizing [SduiRuntime]
 * instances per `(screenId, revision)`. Falls back cleanly to native UI whenever no verified
 * bundle is ready, validation fails, the revision is poisoned, or a kill-switch is active.
 */
class SduiScreenCoordinator(
    private val bundleStore: SduiBundleStore,
    private val hotCache: HotBundleMemoryCache,
    private val storage: SduiStoragePort,
    private val stringRes: SduiStringResPort,
    private val telemetry: SduiTelemetryPort,
    private val clock: SduiClockPort,
    private val validator: SduiValidator,
    private val breaker: SduiCircuitBreaker,
    private val triggerEngine: SduiTriggerEngine,
    private val shellConfig: ShellConfig = SduiRuntimeConfig.DEFAULT_SHELL_CONFIG,
    private val appVersionCode: Int = BuildKonfig.versionCode,
) {
    private data class RuntimeKey(
        val screenId: String,
        val revision: Int,
        val locale: String,
        val subjectKey: String?,
    )

    private val mutex = Mutex()
    private val states = mutableMapOf<String, MutableStateFlow<SduiScreenUiState>>()
    private val runtimes = mutableMapOf<String, Pair<RuntimeKey, SduiRuntime>>()
    private var cacheEpoch: Long = 0L

    fun stateFor(screenId: String): StateFlow<SduiScreenUiState> {
        val existing = states[screenId]
        if (existing != null) return existing
        return MutableStateFlow<SduiScreenUiState>(SduiScreenUiState.Fallback).also {
            states[screenId] = it
        }
    }

    suspend fun loadScreen(
        screenId: String,
        locale: String = "en",
        subjectKey: String? = null,
        allowHotSwap: Boolean = true,
    ): SduiScreenUiState {
        val epochAtStart = mutex.withLock { cacheEpoch }
        val flow = states.getOrPut(screenId) { MutableStateFlow(SduiScreenUiState.Fallback) }
        if (!allowHotSwap && flow.value is SduiScreenUiState.Ready) {
            return flow.value
        }
        if (isKilled(screenId)) {
            flow.value = SduiScreenUiState.Fallback
            return SduiScreenUiState.Fallback
        }

        val document = hotCache.get(screenId)?.document
            ?: bundleStore.cachedDocument(screenId)?.first
        if (document == null) {
            flow.value = SduiScreenUiState.Fallback
            return SduiScreenUiState.Fallback
        }

        if (mutex.withLock { cacheEpoch != epochAtStart }) {
            return SduiScreenUiState.Fallback
        }

        if (breaker.isPoisoned(screenId, document.revision, appVersionCode)) {
            flow.value = SduiScreenUiState.Fallback
            return SduiScreenUiState.Fallback
        }

        val validation = validator.validateDocument(document, shellConfig)
        if (!validation.isValid) {
            breaker.onFailure(screenId, document.revision, appVersionCode)
            telemetry.emit(
                SduiDiagnosticEvent(
                    type = SduiDiagnosticEventType.VALIDATION_FAILED,
                    severity = SduiDiagnosticSeverity.WARN,
                    screenId = screenId,
                    message = "SDUI screen rejected by validator (${validation.errors.size} errors)",
                ),
            )
            flow.value = SduiScreenUiState.Fallback
            return SduiScreenUiState.Fallback
        }

        if (!breaker.armRenderAttempt(screenId, document.revision, appVersionCode)) {
            telemetry.emit(
                SduiDiagnosticEvent(
                    type = SduiDiagnosticEventType.CIRCUIT_OPENED,
                    severity = SduiDiagnosticSeverity.ERROR,
                    screenId = screenId,
                    message = "SDUI screen revision ${document.revision} poisoned by render-crash circuit breaker",
                ),
            )
            flow.value = SduiScreenUiState.Fallback
            return SduiScreenUiState.Fallback
        }

        val runtime = getOrCreateRuntime(document, locale, subjectKey)
        val ready = SduiScreenUiState.Ready(runtime = runtime, revision = document.revision)
        flow.value = ready
        return ready
    }

    suspend fun markRenderHealthy(screenId: String, revision: Int) {
        breaker.markRenderHealthy(screenId, revision, appVersionCode)
    }

    suspend fun resetCache() {
        mutex.withLock {
            cacheEpoch++
            runtimes.clear()
        }
        storage.clearBlobs("sdui.bundle.")
        for ((screenId, _) in hotCache.entries()) {
            hotCache.evict(screenId)
        }
        for (flow in states.values) {
            flow.value = SduiScreenUiState.Fallback
        }
    }

    suspend fun resetTriggers() {
        triggerEngine.reset()
    }

    private fun isKilled(screenId: String): Boolean =
        shellConfig.killSwitch.active

    private suspend fun getOrCreateRuntime(
        document: SduiScreenDocument,
        locale: String,
        subjectKey: String?,
    ): SduiRuntime {
        val key = RuntimeKey(document.screenId, document.revision, locale, subjectKey)
        mutex.withLock {
            val existing = runtimes[document.screenId]
            if (existing != null && existing.first == key) {
                return existing.second
            }
        }
        val created = SduiRuntime.create(
            document = document,
            shell = shellConfig,
            storage = storage,
            stringRes = stringRes,
            telemetry = telemetry,
            clock = clock,
            locale = locale,
            subjectKey = subjectKey,
        )
        return mutex.withLock {
            val existing = runtimes[document.screenId]
            if (existing != null && existing.first == key) {
                existing.second
            } else {
                runtimes[document.screenId] = key to created
                created
            }
        }
    }
}
