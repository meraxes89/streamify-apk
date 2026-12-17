package com.streamify.sync.v5

import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.TelemetryPullEventDto
import com.streamify.supabase.realtime.RealtimeConnectionState
import com.streamify.supabase.realtime.RealtimeEvent
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Universal O(1) Doorbell & 3-Tier Resilience Coordinator:
 * - Tier 1 (Realtime connected): Subscribes to `user_sync_state` `postgres_changes` and triggers
 *   instant `sync_pull_v5` / `telemetry_pull_v5` only when remote `head_rev` / `activity_head_rev`
 *   exceeds local cursors.
 * - Tier 2 (Realtime disconnected): Runs 30s foreground fallback polling.
 * - Tier 3 (Offline): Mutations remain safely coalesced in local durable storage until recovery.
 */
class RealtimeSyncWakeupCoordinator(
    private val realtimeClient: SupabaseRealtimeClient,
    private val store: SyncV5Store,
    private val planeBClient: PlaneBEventClient,
    private val triggerPlaneASync: suspend (deviceId: String) -> Unit,
    private val onTelemetryPulled: suspend (List<TelemetryPullEventDto>) -> Unit = {},
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val pullMutex = Mutex()
    private var eventJob: Job? = null
    private var fallbackJob: Job? = null
    private var activeUserId: String? = null
    private var activeDeviceId: String? = null

    fun start(userId: String, deviceId: String, accessToken: String) {
        if (activeUserId == userId && activeDeviceId == deviceId && eventJob?.isActive == true) {
            realtimeClient.start(userId = userId, deviceId = deviceId, accessToken = accessToken)
            return
        }
        stop()
        activeUserId = userId
        activeDeviceId = deviceId
        realtimeClient.start(userId = userId, deviceId = deviceId, accessToken = accessToken)

        eventJob = scope.launch {
            realtimeClient.events.collect { ev ->
                when (ev) {
                    is RealtimeEvent.Connected -> {
                        if (ev.resumed) {
                            reconcileBothPlanes(userId, deviceId)
                        }
                    }
                    is RealtimeEvent.PostgresChange -> {
                        if (ev.table == "user_sync_state") {
                            val remoteLibRev = ev.record["head_rev"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                                ?: ev.record["head_rev"]?.jsonPrimitive?.longOrNull
                                ?: 0L
                            val remoteActRev = ev.record["activity_head_rev"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                                ?: ev.record["activity_head_rev"]?.jsonPrimitive?.longOrNull
                                ?: 0L
                            handleDoorbell(userId, deviceId, remoteLibRev, remoteActRev)
                        }
                    }
                    else -> Unit
                }
            }
        }

        fallbackJob = scope.launch {
            while (isActive) {
                delay(FALLBACK_POLL_INTERVAL_MS)
                if (realtimeClient.connectionState.value != RealtimeConnectionState.CONNECTED) {
                    reconcileBothPlanes(userId, deviceId)
                }
            }
        }
    }

    fun updateAccessToken(newJwt: String) {
        realtimeClient.updateAccessToken(newJwt)
    }

    fun stop() {
        activeUserId = null
        activeDeviceId = null
        eventJob?.cancel()
        eventJob = null
        fallbackJob?.cancel()
        fallbackJob = null
        realtimeClient.stop()
    }

    internal suspend fun handleDoorbell(
        userId: String,
        deviceId: String,
        remoteLibraryRev: Long,
        remoteActivityRev: Long,
    ) = pullMutex.withLock {
        val cp = store.getCheckpoint(userId)
        val localLibRev = cp?.pullCursorRev ?: 0L
        val localActRev = cp?.activityCursorRev ?: 0L

        if (remoteLibraryRev > localLibRev) {
            runCatching { triggerPlaneASync(deviceId) }
        }
        if (remoteActivityRev > localActRev) {
            pullTelemetrySinceLocked(userId, deviceId, localActRev)
        }
    }

    internal suspend fun reconcileBothPlanes(userId: String, deviceId: String) = pullMutex.withLock {
        runCatching { triggerPlaneASync(deviceId) }
        val localActRev = store.getCheckpoint(userId)?.activityCursorRev ?: 0L
        pullTelemetrySinceLocked(userId, deviceId, localActRev)
    }

    private suspend fun pullTelemetrySinceLocked(
        userId: String,
        deviceId: String,
        initialSinceRev: Long,
    ) {
        var cursor = initialSinceRev
        var pages = 0
        while (pages < MAX_TELEMETRY_PULL_PAGES) {
            pages++
            val res = planeBClient.telemetryPullV5(sinceRev = cursor, limit = 200)
            if (res !is RpcResult.Ok || res.data.status != "ok") break
            val events = res.data.events
            if (events.isNotEmpty()) {
                runCatching { onTelemetryPulled(events) }
                cursor = maxOf(cursor, events.maxOf { it.rev })
            } else {
                cursor = maxOf(cursor, res.data.headRev)
            }
            val cp = store.getCheckpoint(userId) ?: SyncCheckpointRow(userId = userId, deviceId = deviceId)
            store.saveCheckpoint(cp.copy(activityCursorRev = cursor))
            if (!res.data.hasMore) break
        }
    }

    companion object {
        const val FALLBACK_POLL_INTERVAL_MS = 30_000L
        private const val MAX_TELEMETRY_PULL_PAGES = 20
    }
}
