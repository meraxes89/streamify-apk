package com.streamify.notifications

import kotlinx.serialization.Serializable

@Serializable
data class PersistedAuditEntry(
    val id: String,
    val accepted: Boolean,
    val reason: String? = null,
    val scheduledAtEpochMs: Long? = null,
)

@Serializable
data class NotificationDiagnosticsSnapshot(
    val lastSyncAtEpochMs: Long = 0L,
    val lastSyncOrigin: String? = null,
    val lastHttpStatus: Int? = null,
    val lastError: String? = null,
    val verifiedKeyId: String? = null,
    val currentSeq: Long = 0L,
    val pollIntervalHours: Int = 12,
    val lastAuditLog: List<PersistedAuditEntry> = emptyList(),
)

/**
 * Persistence contract for notification sync state, anti-rollback sequence,
 * annoyance budget, and diagnostics observability.
 */
interface NotificationStore {
    suspend fun getEtags(): Map<String, String>

    suspend fun getState(todayEpochDay: Long): NotificationState
    suspend fun commitSyncSuccess(
        origin: String,
        etag: String?,
        seq: Long,
        payloadJson: String,
        pollIntervalHours: Int,
        diagnostics: NotificationDiagnosticsSnapshot,
    )
    suspend fun markDelivered(id: String, nowEpochMs: Long, todayEpochDay: Long)
    suspend fun updateActiveAndScheduled(
        removeActiveIds: Set<String> = emptySet(),
        addActiveIds: Set<String> = emptySet(),
        removeScheduledIds: Set<String> = emptySet(),
        addScheduledIds: Set<String> = emptySet(),
    )

    suspend fun getLatestPayloadJson(): String?
    suspend fun getPollIntervalHours(): Int

    suspend fun getDiagnostics(): NotificationDiagnosticsSnapshot
    suspend fun saveDiagnostics(snapshot: NotificationDiagnosticsSnapshot)
}
