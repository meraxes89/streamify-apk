package com.streamify.notifications

actual fun readNotificationPlatformHealth(): NotificationPlatformHealth =
    NotificationPlatformHealth(platform = "wasm", osPermissionGranted = false)
