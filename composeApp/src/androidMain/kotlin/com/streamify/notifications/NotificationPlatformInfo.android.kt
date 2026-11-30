package com.streamify.notifications

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

object AndroidNotificationContextHolder {
    @Volatile
    var appContext: Context? = null
}

actual fun readNotificationPlatformHealth(): NotificationPlatformHealth {
    val ctx = AndroidNotificationContextHolder.appContext
        ?: return NotificationPlatformHealth(platform = "android", osPermissionGranted = false, standbyBucket = "UNKNOWN")

    val enabled = AndroidNotificationDispatcher.areNotificationsEnabled(ctx)
    val muted = AndroidNotificationDispatcher.getMutedChannels(ctx)
    val bucket = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        when (usm?.appStandbyBucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "ACTIVE"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "WORKING_SET"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "FREQUENT"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "RARE"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "RESTRICTED"
            else -> "UNKNOWN"
        }
    } else {
        "PRE_API_28"
    }

    return NotificationPlatformHealth(
        platform = "android",
        osPermissionGranted = enabled,
        standbyBucket = bucket,
        mutedChannels = muted,
    )
}
