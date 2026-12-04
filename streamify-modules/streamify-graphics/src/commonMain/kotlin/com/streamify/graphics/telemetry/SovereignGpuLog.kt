package com.streamify.graphics.telemetry

/**
 * Lightweight, read-only diagnostics logger for the Sovereign GPU Engine.
 *
 * Emits structured single-line events under the `SovereignGPU` tag on Android
 * (`adb logcat -s SovereignGPU`) on lifecycle transitions (startup probe,
 * pyramid refcounts, tier transitions, faults) — never per-frame in hot draw
 * paths.
 */
object SovereignGpuLog {

    fun d(message: String) {
        platformSovereignGpuLog(isWarn = false, message = message, error = null)
    }

    fun w(message: String, error: Throwable? = null) {
        platformSovereignGpuLog(isWarn = true, message = message, error = error)
    }
}

internal expect fun platformSovereignGpuLog(
    isWarn: Boolean,
    message: String,
    error: Throwable?,
)
