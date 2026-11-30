package com.streamify.notifications

import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.concurrent.Volatile

object IosNotificationHealthCache {
    @Volatile
    var osPermissionGranted: Boolean = false

    fun refreshAuthorizationStatus() {
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            osPermissionGranted = status == UNAuthorizationStatusAuthorized ||
                status == UNAuthorizationStatusProvisional
        }
    }
}

actual fun readNotificationPlatformHealth(): NotificationPlatformHealth =
    NotificationPlatformHealth(
        platform = "ios",
        osPermissionGranted = IosNotificationHealthCache.osPermissionGranted,
    )
