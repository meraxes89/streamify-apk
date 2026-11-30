package com.streamify.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar

class NotificationSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun doWork(): Result {
        val rt = NotificationRuntimeRegistry.runtime ?: return Result.success()
        if (!AndroidNotificationDispatcher.areNotificationsEnabled(applicationContext)) {
            NotificationWorkScheduler.syncPeriodicSchedule(applicationContext, 12)
            return Result.success()
        }

        val nowMs = System.currentTimeMillis()
        val todayDay = localEpochDay(nowMs)
        val localHour = localHourOfDay(nowMs)

        val prevEtags = rt.store.getEtags()
        val state = rt.store.getState(todayDay)
        val prevPollHours = rt.store.getPollIntervalHours()

        when (val fetch = rt.client.fetch(prevEtags, state.lastAcceptedSeq, nowMs)) {
            is ManifestFetchResult.NotModified -> {
                val prevDiag = rt.store.getDiagnostics()
                rt.store.saveDiagnostics(
                    prevDiag.copy(
                        lastSyncAtEpochMs = nowMs,
                        lastSyncOrigin = fetch.origin,
                        lastHttpStatus = 304,
                        lastError = null,
                    ),
                )
            }

            is ManifestFetchResult.Error -> {
                val prevDiag = rt.store.getDiagnostics()
                rt.store.saveDiagnostics(
                    prevDiag.copy(
                        lastSyncAtEpochMs = nowMs,
                        lastSyncOrigin = fetch.origin,
                        lastHttpStatus = null,
                        lastError = fetch.reason,
                    ),
                )
                return Result.retry()
            }

            is ManifestFetchResult.Success -> {
                val payload = fetch.payload
                val newPollHours = payload.pollIntervalHours.coerceIn(4, 72)
                val ctx = rt.deviceContextProvider().copy(
                    notificationsEnabledByOs = AndroidNotificationDispatcher.areNotificationsEnabled(applicationContext),
                    mutedChannels = AndroidNotificationDispatcher.getMutedChannels(applicationContext),
                )

                val plan = NotificationEvaluator.evaluate(payload, state, ctx, nowMs, localHour)
                rt.store.commitSyncSuccess(
                    origin = fetch.origin,
                    etag = fetch.etag,
                    seq = payload.seq,
                    payloadJson = json.encodeToString(payload),
                    pollIntervalHours = newPollHours,
                    diagnostics = NotificationDiagnosticsSnapshot(
                        lastSyncAtEpochMs = nowMs,
                        lastSyncOrigin = fetch.origin,
                        lastHttpStatus = 200,
                        lastError = null,
                        verifiedKeyId = fetch.keyId,
                        currentSeq = payload.seq,
                        pollIntervalHours = newPollHours,
                        lastAuditLog = plan.auditLog.map {
                            PersistedAuditEntry(it.id, it.accepted, it.reason?.name, it.scheduledAtEpochMs)
                        },
                    ),
                )

                if (newPollHours != prevPollHours) {
                    NotificationWorkScheduler.syncPeriodicSchedule(applicationContext, newPollHours, replaceIfChanged = true)
                }

                applyPlan(rt, plan, ctx.locale, nowMs, todayDay)
            }
        }
        return Result.success()
    }

    private suspend fun applyPlan(
        rt: NotificationRuntime,
        plan: EvaluationPlan,
        locale: String,
        nowMs: Long,
        todayDay: Long,
    ) {
        if (plan.cancelScheduledIds.isNotEmpty()) {
            NotificationWorkScheduler.cancelScheduled(applicationContext, plan.cancelScheduledIds)
        }
        if (plan.retractActiveIds.isNotEmpty()) {
            AndroidNotificationDispatcher.retract(applicationContext, plan.retractActiveIds)
        }

        val addedActive = mutableSetOf<String>()
        for (item in plan.fireNow) {
            if (AndroidNotificationDispatcher.post(applicationContext, item, locale, rt.httpClient, rt.smallIconResId)) {
                rt.store.markDelivered(item.id, nowMs, todayDay)
                addedActive += item.id
            }
        }

        val addedScheduled = mutableSetOf<String>()
        for (deferred in plan.deferTo) {
            NotificationWorkScheduler.scheduleDeferred(applicationContext, deferred, nowMs)
            addedScheduled += deferred.item.id
        }

        rt.store.updateActiveAndScheduled(
            removeActiveIds = plan.retractActiveIds,
            addActiveIds = addedActive,
            removeScheduledIds = plan.cancelScheduledIds,
            addScheduledIds = addedScheduled,
        )
    }
}

class ScheduledNotificationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun doWork(): Result {
        val notifId = inputData.getString(NotificationWorkScheduler.KEY_NOTIF_ID) ?: return Result.success()
        val rt = NotificationRuntimeRegistry.runtime ?: return Result.success()
        val rawPayload = rt.store.getLatestPayloadJson() ?: return Result.success()
        val payload = runCatching { json.decodeFromString<NotificationPayload>(rawPayload) }.getOrNull()
            ?: return Result.success()

        val nowMs = System.currentTimeMillis()
        if (nowMs > payload.manifestExpiresAtEpochMs) return Result.success()

        val todayDay = localEpochDay(nowMs)
        val localHour = localHourOfDay(nowMs)
        val state = rt.store.getState(todayDay)
        val ctx = rt.deviceContextProvider().copy(
            notificationsEnabledByOs = AndroidNotificationDispatcher.areNotificationsEnabled(applicationContext),
            mutedChannels = AndroidNotificationDispatcher.getMutedChannels(applicationContext),
        )

        // Two-stage re-validation: verify not revoked, expired, muted, or in quiet hours before firing
        val plan = NotificationEvaluator.evaluate(payload, state, ctx, nowMs, localHour)
        val target = plan.fireNow.firstOrNull { it.id == notifId }
        if (target != null) {
            if (AndroidNotificationDispatcher.post(applicationContext, target, ctx.locale, rt.httpClient, rt.smallIconResId)) {
                rt.store.markDelivered(target.id, nowMs, todayDay)
                rt.store.updateActiveAndScheduled(
                    addActiveIds = setOf(target.id),
                    removeScheduledIds = setOf(target.id),
                )
            }
        } else {
            val reDeferred = plan.deferTo.firstOrNull { it.item.id == notifId }
            if (reDeferred != null) {
                NotificationWorkScheduler.scheduleDeferred(applicationContext, reDeferred, nowMs)
            } else {
                rt.store.updateActiveAndScheduled(removeScheduledIds = setOf(notifId))
            }
        }
        return Result.success()
    }
}
