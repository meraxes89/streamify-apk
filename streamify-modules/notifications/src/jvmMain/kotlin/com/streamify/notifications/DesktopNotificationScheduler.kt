package com.streamify.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar
import kotlin.time.Duration.Companion.minutes

/**
 * Sleep-proof Desktop notification scheduler (RFC-007).
 * Uses a 15-minute wall-clock heartbeat comparing System.currentTimeMillis()
 * against persisted lastSyncAtEpochMs + pollIntervalHours so OS sleep/hibernate
 * never stalls delivery.
 */
class DesktopNotificationScheduler(
    private val client: SignedManifestClient,
    private val store: NotificationStore,
    private val deviceContextProvider: () -> DeviceContext,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var heartbeatJob: Job? = null
    private val pendingDeferred = mutableMapOf<String, ScheduledNotification>()

    fun start(scope: CoroutineScope) {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive) {
                try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort heartbeat: retry on next 15-minute tick
                }
                delay(15.minutes)
            }
        }
    }

    fun stop() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    suspend fun tick(nowMs: Long = System.currentTimeMillis()) {
        val diag = store.getDiagnostics()
        val pollHours = store.getPollIntervalHours().coerceIn(4, 72)
        val syncDue = (nowMs - diag.lastSyncAtEpochMs) >= pollHours * 3_600_000L

        if (syncDue) {
            syncOnce(nowMs)
        }
        processDueDeferred(nowMs)
    }

    private suspend fun syncOnce(nowMs: Long) {
        val todayDay = localEpochDay(nowMs)
        val localHour = localHourOfDay(nowMs)
        val prevEtags = store.getEtags()
        val state = store.getState(todayDay)

        when (val fetch = client.fetch(prevEtags, state.lastAcceptedSeq, nowMs)) {
            is ManifestFetchResult.NotModified -> {
                val prevDiag = store.getDiagnostics()
                store.saveDiagnostics(
                    prevDiag.copy(lastSyncAtEpochMs = nowMs, lastSyncOrigin = fetch.origin, lastHttpStatus = 304, lastError = null),
                )
            }

            is ManifestFetchResult.Error -> {
                val prevDiag = store.getDiagnostics()
                store.saveDiagnostics(
                    prevDiag.copy(lastSyncAtEpochMs = nowMs, lastSyncOrigin = fetch.origin, lastHttpStatus = null, lastError = fetch.reason),
                )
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

                plan.cancelScheduledIds.forEach { pendingDeferred.remove(it) }
                for (item in plan.fireNow) {
                    if (DesktopNotificationDispatcher.post(item, ctx.locale)) {
                        store.markDelivered(item.id, nowMs, todayDay)
                    }
                }
                for (deferred in plan.deferTo) {
                    pendingDeferred[deferred.item.id] = deferred
                }
                store.updateActiveAndScheduled(
                    removeScheduledIds = plan.cancelScheduledIds,
                    addScheduledIds = plan.deferTo.map { it.item.id }.toSet(),
                )
            }
        }
    }

    private suspend fun processDueDeferred(nowMs: Long) {
        val dueIds = pendingDeferred.values.filter { it.targetEpochMs <= nowMs }.map { it.item.id }
        if (dueIds.isEmpty()) return

        val rawPayload = store.getLatestPayloadJson() ?: return
        val payload = runCatching { json.decodeFromString<NotificationPayload>(rawPayload) }.getOrNull() ?: return
        if (nowMs > payload.manifestExpiresAtEpochMs) return

        val todayDay = localEpochDay(nowMs)
        val localHour = localHourOfDay(nowMs)
        val state = store.getState(todayDay)
        val ctx = deviceContextProvider()
        val plan = NotificationEvaluator.evaluate(payload, state, ctx, nowMs, localHour)

        val removed = mutableSetOf<String>()
        for (id in dueIds) {
            val target = plan.fireNow.firstOrNull { it.id == id }
            if (target != null && DesktopNotificationDispatcher.post(target, ctx.locale)) {
                store.markDelivered(target.id, nowMs, todayDay)
                pendingDeferred.remove(id)
                removed += id
            } else if (plan.deferTo.none { it.item.id == id }) {
                pendingDeferred.remove(id)
                removed += id
            }
        }
        if (removed.isNotEmpty()) {
            store.updateActiveAndScheduled(removeScheduledIds = removed)
        }
    }
}
