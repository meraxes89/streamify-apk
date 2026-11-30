package com.streamify.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.ktor.client.HttpClient
import java.util.concurrent.TimeUnit

data class NotificationRuntime(
    val client: SignedManifestClient,
    val store: NotificationStore,
    val httpClient: HttpClient,
    val deviceContextProvider: () -> DeviceContext,
    val smallIconResId: Int = android.R.drawable.ic_dialog_info,
)

object NotificationRuntimeRegistry {
    @Volatile
    var runtime: NotificationRuntime? = null
}

object NotificationWorkScheduler {
    const val PERIODIC_WORK_NAME = "streamify_notif_periodic_sync"
    const val FOREGROUND_WORK_NAME = "streamify_notif_fg_sync"
    const val KEY_NOTIF_ID = "notif_id"
    private const val FOREGROUND_DEBOUNCE_MS = 6L * 3_600_000L

    fun syncPeriodicSchedule(context: Context, pollIntervalHours: Int, replaceIfChanged: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        if (!AndroidNotificationDispatcher.areNotificationsEnabled(context)) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }

        val clampedHours = pollIntervalHours.coerceIn(4, 72).toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<NotificationSyncWorker>(clampedHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        val policy = if (replaceIfChanged) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
        wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, policy, request)
    }

    suspend fun triggerForegroundSyncIfDue(context: Context, nowEpochMs: Long) {
        val rt = NotificationRuntimeRegistry.runtime ?: return
        if (!AndroidNotificationDispatcher.areNotificationsEnabled(context)) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val diag = rt.store.getDiagnostics()
        if (nowEpochMs - diag.lastSyncAtEpochMs < FOREGROUND_DEBOUNCE_MS) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<NotificationSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(FOREGROUND_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    fun scheduleDeferred(context: Context, scheduled: ScheduledNotification, nowEpochMs: Long) {
        val delayMs = (scheduled.targetEpochMs - nowEpochMs).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<ScheduledNotificationWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_NOTIF_ID to scheduled.item.id))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "notif_fire_${scheduled.item.id}",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun cancelScheduled(context: Context, ids: Set<String>) {
        val wm = WorkManager.getInstance(context)
        for (id in ids) {
            wm.cancelUniqueWork("notif_fire_$id")
        }
    }
}
