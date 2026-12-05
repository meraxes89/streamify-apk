package com.streamify.sdui

import com.maxrave.logger.Logger
import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.bundle.SduiPreloader
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector
import com.streamify.sdui.core.patch.SduiPatchEngine
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiCryptoPort
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiStringResPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.telemetry.RateLimitedSduiTelemetry
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import org.koin.core.qualifier.named
import org.koin.dsl.module

private const val SDUI_LOG_TAG = "StreamifySDUI"

private class LoggerSduiTelemetrySink : SduiTelemetryPort {
    override fun emit(event: SduiDiagnosticEvent) {
        val summary = "[${event.type}] screen=${event.screenId ?: "-"} ${event.message}"
        when (event.severity) {
            SduiDiagnosticSeverity.ERROR -> Logger.e(SDUI_LOG_TAG, summary)
            SduiDiagnosticSeverity.WARN -> Logger.w(SDUI_LOG_TAG, summary)
            SduiDiagnosticSeverity.INFO -> Logger.d(SDUI_LOG_TAG, summary)
        }
    }
}

val sduiModule = module {
    single(named("sdui")) {
        HttpClient {
            followRedirects = false
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000L
                connectTimeoutMillis = 5_000L
                socketTimeoutMillis = 15_000L
            }
        }
    }

    single<SduiCryptoPort> { SduiCryptoAdapter() }
    single<SduiClockPort> { SystemSduiClockAdapter() }
    single<SduiStringResPort> { ComposeStringResAdapter() }
    single<SduiPlaybackStatePort> { DefaultSduiPlaybackStatePort() }
    single<SduiStoragePort> { DataStoreSduiStorageAdapter(dataStoreManager = getOrNull()) }
    single<SduiNetworkPort> { KtorSduiNetworkAdapter(httpClient = get(named("sdui"))) }

    single { HotBundleMemoryCache() }
    single { SduiValidator() }
    single { SduiPatchEngine(validator = get()) }

    single {
        SduiEnvelopeVerifier(
            crypto = get(),
            clock = get(),
            trustedKeys = SduiRuntimeConfig.DEFAULT_TRUSTED_KEYS,
        )
    }

    single {
        SduiBundleStore(
            network = get(),
            verifier = get(),
            hotCache = get(),
            storage = get(),
            clock = get(),
        )
    }

    single {
        SduiCircuitBreaker(
            storage = get(),
            clock = get(),
            failureThreshold = SduiRuntimeConfig.DEFAULT_SHELL_CONFIG.circuitBreakerFailureThreshold,
        )
    }

    single {
        RateLimitedSduiTelemetry(
            inner = LoggerSduiTelemetrySink(),
            clock = get(),
            capacityPerMinute = SduiRuntimeConfig.DEFAULT_SHELL_CONFIG.telemetryCapacityPerMinute,
        )
    }

    single {
        SduiDiagnosticsCollector(
            hotCache = get(),
            bundleStore = get(),
            telemetry = get(),
            breaker = get(),
        )
    }

    single<SduiTelemetryPort> { get<SduiDiagnosticsCollector>() }

    single {
        SduiTriggerEngine(
            storage = get(),
            clock = get(),
        )
    }

    single {
        SduiPreloader(
            storage = get(),
            bundleStore = get(),
            hotCache = get(),
            verifier = get(),
            clock = get(),
            telemetry = get(),
        )
    }

    single {
        SduiScreenCoordinator(
            bundleStore = get(),
            hotCache = get(),
            storage = get(),
            stringRes = get(),
            telemetry = get(),
            clock = get(),
            validator = get(),
            breaker = get(),
            triggerEngine = get(),
        )
    }
}
