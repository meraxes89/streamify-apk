package com.streamify.notifications

data class NotificationPlatformHealth(
    val platform: String,
    val osPermissionGranted: Boolean,
    val standbyBucket: String = "N/A",
    val mutedChannels: Set<String> = emptySet(),
)

expect fun readNotificationPlatformHealth(): NotificationPlatformHealth
