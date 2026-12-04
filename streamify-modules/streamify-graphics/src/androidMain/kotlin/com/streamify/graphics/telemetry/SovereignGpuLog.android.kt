package com.streamify.graphics.telemetry

import android.util.Log

private const val TAG = "SovereignGPU"

internal actual fun platformSovereignGpuLog(
    isWarn: Boolean,
    message: String,
    error: Throwable?,
) {
    if (isWarn) {
        if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
    } else {
        Log.d(TAG, message)
    }
}
