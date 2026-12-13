package com.streamify.supabase

import android.os.Build

actual fun resolvePlatformDeviceInfo(): PlatformDeviceInfo {
    val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    val os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    // androidHostTest uses the stub android.jar where SUPPORTED_ABIS is null; the
    // safe-call lets the os.arch fallback run instead of NPE-ing the host test.
    // TODO(#615): drop the safe-call once host tests run under Robolectric shadows.
    val arch = Build.SUPPORTED_ABIS?.firstOrNull() ?: System.getProperty("os.arch") ?: "unknown"
    return PlatformDeviceInfo(
        platform = "android",
        deviceModel = model,
        osVersion = os,
        architecture = arch,
        buildFlavor = "standard"
    )
}
