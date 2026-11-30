package com.streamify.notifications

import java.io.File

actual fun readNotificationPlatformHealth(): NotificationPlatformHealth {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val supported = when {
        "win" in os -> hasExecutable("powershell.exe") ||
            File(System.getenv("SystemRoot").orEmpty(), "System32\\WindowsPowerShell\\v1.0\\powershell.exe").isFile
        "mac" in os || "darwin" in os -> File("/usr/bin/osascript").canExecute() || hasExecutable("osascript")
        "nux" in os || "nix" in os -> hasExecutable("notify-send")
        else -> false
    }
    return NotificationPlatformHealth(platform = "desktop", osPermissionGranted = supported)
}

private fun hasExecutable(name: String): Boolean {
    val path = System.getenv("PATH").orEmpty()
    if (path.isEmpty()) return false
    return path.split(File.pathSeparatorChar).any { dir ->
        dir.isNotEmpty() && File(dir, name).let { it.isFile && it.canExecute() }
    }
}
