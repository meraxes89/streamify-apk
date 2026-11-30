package com.streamify.notifications

/**
 * 100% pure-functional evaluator for OS notifications (RFC-007).
 * Zero I/O, zero wall-clock calls — trivially unit-tested across all edge cases.
 */
object NotificationEvaluator {
    private val baseAllowedHosts = setOf(
        "github.com",
        "discord.gg",
        "x.com",
        "streamify.app",
    )

    fun evaluate(
        manifest: NotificationPayload,
        state: NotificationState,
        ctx: DeviceContext,
        nowEpochMs: Long,
        localHour: Int,
    ): EvaluationPlan {
        val revokedSet = manifest.revokedIds.toSet()
        val manifestIds = manifest.notifications.map { it.id }.toSet()

        val cancelScheduled = (state.scheduledIds intersect revokedSet) +
            (state.scheduledIds - manifestIds)
        val retractActive = state.activeTrayIds intersect revokedSet

        if (!manifest.notificationsEnabled) {
            val audit = manifest.notifications.map {
                AuditEntry(it.id, accepted = false, reason = DropReason.DISABLED_GLOBALLY)
            }
            return EvaluationPlan(
                cancelScheduledIds = state.scheduledIds,
                retractActiveIds = state.activeTrayIds,
                auditLog = audit,
            )
        }

        if (!ctx.notificationsEnabledByOs) {
            val audit = manifest.notifications.map {
                AuditEntry(it.id, accepted = false, reason = DropReason.OS_PERMISSION_DENIED)
            }
            return EvaluationPlan(
                cancelScheduledIds = cancelScheduled,
                retractActiveIds = retractActive,
                auditLog = audit,
            )
        }

        val fireNow = mutableListOf<NotificationItem>()
        val deferTo = mutableListOf<ScheduledNotification>()
        val auditLog = mutableListOf<AuditEntry>()

        var deliveredToday = state.deliveredTodayCount
        var lastDeliveredAt = state.lastDeliveredAtEpochMs
        val extraHosts = manifest.governance.allowedExtraDomains
            .map { it.lowercase().trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val ordered = manifest.notifications.sortedByDescending { it.priority }
        for (item in ordered) {
            val dropReason = checkEligibility(item, revokedSet, state, ctx, nowEpochMs, extraHosts)
            if (dropReason != null) {
                auditLog += AuditEntry(item.id, accepted = false, reason = dropReason)
                continue
            }

            if (item.channel in ctx.mutedChannels) {
                // Channel muted: do not burn daily cap
                auditLog += AuditEntry(item.id, accepted = false, reason = DropReason.CHANNEL_MUTED)
                continue
            }

            if (deliveredToday >= manifest.governance.maxNotificationsPerDay) {
                auditLog += AuditEntry(item.id, accepted = false, reason = DropReason.DAILY_CAP_REACHED)
                continue
            }

            if (lastDeliveredAt > 0L && (nowEpochMs - lastDeliveredAt) < manifest.governance.minGapMs) {
                auditLog += AuditEntry(item.id, accepted = false, reason = DropReason.MIN_GAP_ACTIVE)
                continue
            }

            val jitterMs = computeJitterMs(ctx.installId, item.id, item.jitterWindowMs)

            if (item.deliverAtEpochMs > nowEpochMs) {
                val targetMs = item.deliverAtEpochMs + jitterMs
                deferTo += ScheduledNotification(item, targetMs)
                auditLog += AuditEntry(item.id, accepted = true, reason = DropReason.FUTURE_SCHEDULE, scheduledAtEpochMs = targetMs)
                continue
            }

            val quiet = manifest.governance.defaultQuietHoursLocal
            if (!item.bypassQuietHours && isQuietHour(localHour, quiet)) {
                val targetMs = computeNextWakeEpochMs(nowEpochMs, localHour, quiet.endHour) + jitterMs
                deferTo += ScheduledNotification(item, targetMs)
                auditLog += AuditEntry(item.id, accepted = true, reason = DropReason.QUIET_HOURS_DEFERRED, scheduledAtEpochMs = targetMs)
                continue
            }

            fireNow += item
            deliveredToday++
            lastDeliveredAt = nowEpochMs
            auditLog += AuditEntry(item.id, accepted = true)
        }

        return EvaluationPlan(
            cancelScheduledIds = cancelScheduled,
            retractActiveIds = retractActive,
            fireNow = fireNow,
            deferTo = deferTo,
            auditLog = auditLog,
        )
    }

    private fun checkEligibility(
        item: NotificationItem,
        revokedSet: Set<String>,
        state: NotificationState,
        ctx: DeviceContext,
        nowEpochMs: Long,
        extraHosts: Set<String>,
    ): DropReason? {
        if (item.id in revokedSet) return DropReason.REVOKED
        if (item.id in state.deliveredIds) return DropReason.ALREADY_DELIVERED
        if (nowEpochMs >= item.expiresAtEpochMs) return DropReason.EXPIRED

        val content = resolveContent(item.content, ctx.locale) ?: return DropReason.MISSING_CONTENT
        val t = item.targeting
        if (t.platforms.isNotEmpty() && t.platforms.none { it.equals(ctx.platform, ignoreCase = true) }) {
            return DropReason.PLATFORM_MISMATCH
        }
        if (!matchesVersionBounds(ctx.appVersion, t.minVersion, t.maxVersion)) {
            return DropReason.VERSION_MISMATCH
        }
        val lang = ctx.locale.substringBefore('-').substringBefore('_').lowercase()
        if (t.locales.isNotEmpty() && t.locales.none { it.lowercase() == lang }) {
            return DropReason.LOCALE_MISMATCH
        }
        if (t.channels.isNotEmpty() && t.channels.none { it.equals(ctx.releaseChannel, ignoreCase = true) }) {
            return DropReason.CHANNEL_MISMATCH
        }
        if (t.rolloutPercent < 100) {
            val bucket = (fnv1a32("${ctx.installId}:${item.id}") % 100u).toInt()
            if (bucket >= t.rolloutPercent.coerceAtLeast(0)) return DropReason.ROLLOUT_EXCLUDED
        }
        if (item.action.type == "DeepLink" && !isAllowedUrl(item.action.url, extraHosts)) {
            return DropReason.UNSAFE_URL
        }
        if (content.image != null && !isAllowedUrl(content.image.url, extraHosts)) {
            return DropReason.UNSAFE_URL
        }
        return null
    }

    fun resolveContent(
        map: Map<String, LocalizedNotificationContent>,
        locale: String,
    ): LocalizedNotificationContent? {
        val exact = map[locale]
        if (exact != null) return exact
        val lang = locale.substringBefore('-').substringBefore('_').lowercase()
        return map[lang] ?: map["en"] ?: map.values.firstOrNull()
    }

    internal fun isQuietHour(localHour: Int, quiet: QuietHours): Boolean {
        val h = ((localHour % 24) + 24) % 24
        return if (quiet.startHour <= quiet.endHour) {
            h in quiet.startHour until quiet.endHour
        } else {
            h >= quiet.startHour || h < quiet.endHour
        }
    }

    internal fun computeNextWakeEpochMs(nowEpochMs: Long, localHour: Int, endHour: Int): Long {
        val h = ((localHour % 24) + 24) % 24
        val hoursUntilWake = ((endHour - h + 24) % 24).let { if (it == 0) 24 else it }
        return nowEpochMs + hoursUntilWake * 3_600_000L
    }

    internal fun computeJitterMs(installId: String, notifId: String, jitterWindowMs: Long): Long {
        if (jitterWindowMs <= 0L) return 0L
        return (fnv1a32("$installId:$notifId").toLong() % jitterWindowMs)
    }

    internal fun fnv1a32(input: String): UInt {
        var hash = 0x811c9dc5u
        for (ch in input) {
            hash = hash xor ch.code.toUInt()
            hash *= 0x01000193u
        }
        return hash
    }

    internal fun isAllowedUrl(rawUrl: String?, extraHosts: Set<String>): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        if (rawUrl.any { it <= ' ' }) return false
        if (rawUrl.startsWith("streamify://")) {
            return rawUrl.length > "streamify://".length
        }
        if (!rawUrl.startsWith("https://")) return false
        val authority = rawUrl
            .removePrefix("https://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if (authority.isEmpty() || '@' in authority || '\\' in authority) return false

        val colonCount = authority.count { it == ':' }
        if (colonCount > 1) return false
        val host = if (colonCount == 1) {
            val portStr = authority.substringAfter(':')
            val port = portStr.toIntOrNull() ?: return false
            if (port !in 1..65535) return false
            authority.substringBefore(':')
        } else {
            authority
        }.lowercase()

        if (host.isEmpty() || host.startsWith('.') || host.endsWith('.') || ".." in host) return false
        if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return false
        return host in baseAllowedHosts || host in extraHosts
    }

    private fun matchesVersionBounds(current: String, min: String?, max: String?): Boolean {
        val cur = parseSemver(current) ?: return false
        if (min != null) {
            val minV = parseSemver(min) ?: return false
            if (compareSemver(cur, minV) < 0) return false
        }
        if (max != null) {
            val maxV = parseSemver(max) ?: return false
            if (compareSemver(cur, maxV) > 0) return false
        }
        return true
    }

    private fun parseSemver(raw: String): List<Int>? {
        val clean = raw.trim().removePrefix("v").substringBefore('-')
        val parts = clean.split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        return listOf(nums.getOrElse(0) { 0 }, nums.getOrElse(1) { 0 }, nums.getOrElse(2) { 0 })
    }

    private fun compareSemver(a: List<Int>, b: List<Int>): Int {
        for (i in 0..2) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return 0
    }
}
