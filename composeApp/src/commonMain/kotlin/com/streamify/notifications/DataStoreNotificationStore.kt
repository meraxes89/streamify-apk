package com.streamify.notifications

import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class PersistedNotificationState(
    val lastAcceptedSeq: Long = 0L,
    val deliveredIds: Set<String> = emptySet(),
    val scheduledIds: Set<String> = emptySet(),
    val activeTrayIds: Set<String> = emptySet(),
    val deliveredTodayCount: Int = 0,
    val deliveredDayEpoch: Long = 0L,
    val lastDeliveredAtEpochMs: Long = 0L,
)

/**
 * DataStore-backed NotificationStore implementation for composeApp.
 */
class DataStoreNotificationStore(
    private val dataStoreManager: DataStoreManager? = null,
) : NotificationStore {
    private val mutex = Mutex()
    private val memory = mutableMapOf<String, String>()
    private val json = Json { ignoreUnknownKeys = true }

    private companion object {
        const val PREF_ETAGS = "notif_v1_etags"
        const val PREF_STATE = "notif_v1_state"
        const val PREF_PAYLOAD = "notif_v1_payload"
        const val PREF_POLL_HOURS = "notif_v1_poll_hours"
        const val PREF_DIAGNOSTICS = "notif_v1_diagnostics"
    }

    override suspend fun getEtags(): Map<String, String> = mutex.withLock {
        val raw = readString(PREF_ETAGS) ?: return@withLock emptyMap()
        runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
    }

    override suspend fun getState(todayEpochDay: Long): NotificationState = mutex.withLock {
        val p = readStateLocked()
        val todayCount = if (p.deliveredDayEpoch == todayEpochDay) p.deliveredTodayCount else 0
        NotificationState(
            lastAcceptedSeq = p.lastAcceptedSeq,
            deliveredIds = p.deliveredIds,
            scheduledIds = p.scheduledIds,
            activeTrayIds = p.activeTrayIds,
            deliveredTodayCount = todayCount,
            lastDeliveredAtEpochMs = p.lastDeliveredAtEpochMs,
        )
    }

    override suspend fun commitSyncSuccess(
        origin: String,
        etag: String?,
        seq: Long,
        payloadJson: String,
        pollIntervalHours: Int,
        diagnostics: NotificationDiagnosticsSnapshot,
    ) = mutex.withLock {
        // Persist payload, seq, poll interval, and diagnostics BEFORE ETag so a crash
        // mid-commit cannot create a 304 NotModified hole where the payload is skipped.
        writeString(PREF_PAYLOAD, payloadJson)
        val p = readStateLocked()
        if (seq > p.lastAcceptedSeq) {
            writeStateLocked(p.copy(lastAcceptedSeq = seq))
        }
        writeString(PREF_POLL_HOURS, pollIntervalHours.coerceIn(4, 72).toString())
        writeString(PREF_DIAGNOSTICS, json.encodeToString(diagnostics))

        val currentEtags = runCatching {
            readString(PREF_ETAGS)?.let { json.decodeFromString<Map<String, String>>(it) }
        }.getOrNull()?.toMutableMap() ?: mutableMapOf()
        if (etag.isNullOrBlank()) {
            currentEtags.remove(origin)
        } else {
            currentEtags[origin] = etag
        }
        writeString(PREF_ETAGS, json.encodeToString(currentEtags))
    }

    override suspend fun markDelivered(id: String, nowEpochMs: Long, todayEpochDay: Long) = mutex.withLock {
        val p = readStateLocked()
        val count = if (p.deliveredDayEpoch == todayEpochDay) p.deliveredTodayCount + 1 else 1
        writeStateLocked(
            p.copy(
                deliveredIds = p.deliveredIds + id,
                deliveredTodayCount = count,
                deliveredDayEpoch = todayEpochDay,
                lastDeliveredAtEpochMs = nowEpochMs,
            ),
        )
    }

    override suspend fun updateActiveAndScheduled(
        removeActiveIds: Set<String>,
        addActiveIds: Set<String>,
        removeScheduledIds: Set<String>,
        addScheduledIds: Set<String>,
    ) = mutex.withLock {
        val p = readStateLocked()
        writeStateLocked(
            p.copy(
                activeTrayIds = (p.activeTrayIds - removeActiveIds) + addActiveIds,
                scheduledIds = (p.scheduledIds - removeScheduledIds) + addScheduledIds,
            ),
        )
    }

    override suspend fun getLatestPayloadJson(): String? = mutex.withLock { readString(PREF_PAYLOAD) }

    override suspend fun getPollIntervalHours(): Int = mutex.withLock {
        readString(PREF_POLL_HOURS)?.toIntOrNull()?.coerceIn(4, 72) ?: 12
    }

    override suspend fun getDiagnostics(): NotificationDiagnosticsSnapshot = mutex.withLock {
        val raw = readString(PREF_DIAGNOSTICS) ?: return@withLock NotificationDiagnosticsSnapshot()
        runCatching { json.decodeFromString<NotificationDiagnosticsSnapshot>(raw) }
            .getOrDefault(NotificationDiagnosticsSnapshot())
    }

    override suspend fun saveDiagnostics(snapshot: NotificationDiagnosticsSnapshot) = mutex.withLock {
        writeString(PREF_DIAGNOSTICS, json.encodeToString(snapshot))
    }

    private suspend fun readStateLocked(): PersistedNotificationState {
        val raw = readString(PREF_STATE) ?: return PersistedNotificationState()
        return runCatching { json.decodeFromString<PersistedNotificationState>(raw) }
            .getOrDefault(PersistedNotificationState())
    }

    private suspend fun writeStateLocked(state: PersistedNotificationState) {
        writeString(PREF_STATE, json.encodeToString(state))
    }

    private suspend fun readString(key: String): String? {
        val raw = dataStoreManager?.getString(key)?.first() ?: memory[key]
        return raw?.takeIf { it.isNotBlank() }
    }

    private suspend fun writeString(key: String, value: String) {
        if (dataStoreManager != null) {
            dataStoreManager.putString(key, value)
        } else {
            memory[key] = value
        }
    }
}
