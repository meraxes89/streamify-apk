package com.streamify.graphics.telemetry

internal actual fun platformSovereignGpuLog(
    isWarn: Boolean,
    message: String,
    error: Throwable?,
) {
    // No-op on Skiko targets to keep headless/desktop test stdout clean.
}
