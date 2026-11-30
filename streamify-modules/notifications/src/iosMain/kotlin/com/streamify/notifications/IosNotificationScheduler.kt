package com.streamify.notifications

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.BackgroundTasks.BGAppRefreshTask
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

object IosNotificationDispatcher {
    fun schedule(item: NotificationItem, locale: String, delaySeconds: Double = 1.0) {
        val localized = NotificationEvaluator.resolveContent(item.content, locale) ?: return
        val content = UNMutableNotificationContent().apply {
            setTitle(localized.title)
            setBody(localized.body)
            setSound(UNNotificationSound.defaultSound())
            if (item.action.type == "DeepLink" && !item.action.url.isNullOrBlank()) {
                setUserInfo(mapOf("url" to item.action.url))
            }
        }
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(
            timeInterval = delaySeconds.coerceAtLeast(1.0),
            repeats = false,
        )
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = item.id,
            content = content,
            trigger = trigger,
        )
        UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(request, withCompletionHandler = null)
    }

    fun retractAndCancel(ids: Set<String>) {
        if (ids.isEmpty()) return
        val idList = ids.toList()
        val center = UNUserNotificationCenter.currentNotificationCenter()
        center.removePendingNotificationRequestsWithIdentifiers(idList)
        center.removeDeliveredNotificationsWithIdentifiers(idList)
    }
}

class IosBackgroundSyncCoordinator(
    private val client: SignedManifestClient,
    private val store: NotificationStore,
    private val deviceContextProvider: () -> DeviceContext,
) {
    companion object {
        const val TASK_IDENTIFIER = "com.streamify.notifications.sync"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    fun register() {
        BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(
            identifier = TASK_IDENTIFIER,
            usingQueue = null,
        ) { task ->
            val refreshTask = task as? BGAppRefreshTask ?: run {
                task?.setTaskCompletedWithSuccess(false)
                return@registerForTaskWithIdentifier
            }
            val job = scope.launch {
                val ok = syncOnce()
                scheduleNextRefresh(store.getPollIntervalHours())
                refreshTask.setTaskCompletedWithSuccess(ok)
            }
            refreshTask.expirationHandler = {
                job.cancel()
            }
        }
    }

    fun scheduleNextRefresh(pollHours: Int = 12) {
        val clamped = pollHours.coerceIn(4, 72)
        val request = BGAppRefreshTaskRequest(identifier = TASK_IDENTIFIER).apply {
            earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(clamped * 3600.0)
        }
        runCatching {
            BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
        }
    }

    suspend fun syncOnce(): Boolean {
        val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
        val todayDay = localEpochDay(nowMs)
        val localHour = localHourOfDay(nowMs)
        val prevEtags = store.getEtags()
        val state = store.getState(todayDay)

        return when (val fetch = client.fetch(prevEtags, state.lastAcceptedSeq, nowMs)) {
            is ManifestFetchResult.NotModified -> {
                val prevDiag = store.getDiagnostics()
                store.saveDiagnostics(prevDiag.copy(lastSyncAtEpochMs = nowMs, lastSyncOrigin = fetch.origin, lastHttpStatus = 304, lastError = null))
                true
            }

            is ManifestFetchResult.Error -> {
                val prevDiag = store.getDiagnostics()
                store.saveDiagnostics(prevDiag.copy(lastSyncAtEpochMs = nowMs, lastSyncOrigin = fetch.origin, lastHttpStatus = null, lastError = fetch.reason))
                false
            }

            is ManifestFetchResult.Success -> {
                val payload = fetch.payload
                val newPollHours = payload.pollIntervalHours.coerceIn(4, 72)
                val ctx = deviceContextProvider()
                val plan = NotificationEvaluator.evaluate(payload, state, ctx, nowMs, localHour)

                store.commitSyncSuccess(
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

                IosNotificationDispatcher.retractAndCancel(plan.cancelScheduledIds + plan.retractActiveIds)
                val addedActive = mutableSetOf<String>()
                for (item in plan.fireNow) {
                    IosNotificationDispatcher.schedule(item, ctx.locale, delaySeconds = 1.0)
                    store.markDelivered(item.id, nowMs, todayDay)
                    addedActive += item.id
                }
                for (deferred in plan.deferTo) {
                    val delaySec = ((deferred.targetEpochMs - nowMs) / 1000.0).coerceAtLeast(1.0)
                    IosNotificationDispatcher.schedule(deferred.item, ctx.locale, delaySeconds = delaySec)
                }
                store.updateActiveAndScheduled(
                    removeActiveIds = plan.retractActiveIds,
                    addActiveIds = addedActive,
                    removeScheduledIds = plan.cancelScheduledIds,
                    addScheduledIds = plan.deferTo.map { it.item.id }.toSet(),
                )
                true
            }
        }
    }
}
