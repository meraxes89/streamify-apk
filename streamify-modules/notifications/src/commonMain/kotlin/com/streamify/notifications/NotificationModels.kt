package com.streamify.notifications

import kotlinx.serialization.Serializable

@Serializable
data class TufEnvelope(
    val schema: Int,
    val keyId: String,
    val sigHex: String,
    val payloadBase64: String,
)

@Serializable
data class QuietHours(
    val startHour: Int = 22,
    val endHour: Int = 8,
)

@Serializable
data class NotificationGovernance(
    val maxNotificationsPerDay: Int = 1,
    val minGapMs: Long = 6L * 60 * 60 * 1000L,
    val defaultQuietHoursLocal: QuietHours = QuietHours(),
    val allowedExtraDomains: List<String> = emptyList(),
)

@Serializable
data class NotificationImage(
    val url: String,
    val sha256: String? = null,
    val maxBytes: Int = 262_144,
)

@Serializable
data class LocalizedNotificationContent(
    val title: String,
    val body: String,
    val image: NotificationImage? = null,
)

@Serializable
data class NotificationAction(
    val type: String = "None",
    val url: String? = null,
)

@Serializable
data class NotificationTargeting(
    val platforms: List<String> = emptyList(),
    val minVersion: String? = null,
    val maxVersion: String? = null,
    val locales: List<String> = emptyList(),
    val channels: List<String> = emptyList(),
    val rolloutPercent: Int = 100,
)

@Serializable
data class NotificationItem(
    val id: String,
    val channel: String,
    val priority: Int = 100,
    val bypassQuietHours: Boolean = false,
    val deliverAtEpochMs: Long = 0L,
    val jitterWindowMs: Long = 0L,
    val expiresAtEpochMs: Long = Long.MAX_VALUE,
    val content: Map<String, LocalizedNotificationContent> = emptyMap(),
    val action: NotificationAction = NotificationAction(),
    val targeting: NotificationTargeting = NotificationTargeting(),
)

@Serializable
data class NotificationPayload(
    val seq: Long,
    val issuedAtEpochMs: Long,
    val manifestExpiresAtEpochMs: Long,
    val notificationsEnabled: Boolean = true,
    val pollIntervalHours: Int = 12,
    val revokedIds: List<String> = emptyList(),
    val governance: NotificationGovernance = NotificationGovernance(),
    val notifications: List<NotificationItem> = emptyList(),
)

data class NotificationState(
    val lastAcceptedSeq: Long = 0L,
    val deliveredIds: Set<String> = emptySet(),
    val scheduledIds: Set<String> = emptySet(),
    val activeTrayIds: Set<String> = emptySet(),
    val deliveredTodayCount: Int = 0,
    val lastDeliveredAtEpochMs: Long = 0L,
)

data class DeviceContext(
    val installId: String,
    val platform: String,
    val appVersion: String,
    val locale: String,
    val releaseChannel: String = "stable",
    val notificationsEnabledByOs: Boolean = false,
    val mutedChannels: Set<String> = emptySet(),
)

enum class DropReason {
    DISABLED_GLOBALLY,
    OS_PERMISSION_DENIED,
    REVOKED,
    ALREADY_DELIVERED,
    EXPIRED,
    VERSION_MISMATCH,
    PLATFORM_MISMATCH,
    LOCALE_MISMATCH,
    CHANNEL_MISMATCH,
    ROLLOUT_EXCLUDED,
    UNSAFE_URL,
    MISSING_CONTENT,
    CHANNEL_MUTED,
    DAILY_CAP_REACHED,
    MIN_GAP_ACTIVE,
    QUIET_HOURS_DEFERRED,
    FUTURE_SCHEDULE,
}

data class AuditEntry(
    val id: String,
    val accepted: Boolean,
    val reason: DropReason? = null,
    val scheduledAtEpochMs: Long? = null,
)

data class ScheduledNotification(
    val item: NotificationItem,
    val targetEpochMs: Long,
)

data class EvaluationPlan(
    val cancelScheduledIds: Set<String> = emptySet(),
    val retractActiveIds: Set<String> = emptySet(),
    val fireNow: List<NotificationItem> = emptyList(),
    val deferTo: List<ScheduledNotification> = emptyList(),
    val auditLog: List<AuditEntry> = emptyList(),
)
