package com.streamify.notifications

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotificationEvaluatorTest {
    private val baseCtx = DeviceContext(
        installId = "device-abc-123",
        platform = "android",
        appVersion = "1.5.0",
        locale = "en-US",
        releaseChannel = "stable",
        notificationsEnabledByOs = true,
    )

    private fun sampleItem(
        id: String = "n1",
        priority: Int = 100,
        channel: String = "releases",
        bypassQuietHours: Boolean = false,
        deliverAtEpochMs: Long = 0L,
        jitterWindowMs: Long = 0L,
        expiresAtEpochMs: Long = 9_999_999_999_999L,
        action: NotificationAction = NotificationAction("DeepLink", "https://github.com/meraxes89/streamify-apk"),
        image: NotificationImage? = null,
        targeting: NotificationTargeting = NotificationTargeting(),
    ) = NotificationItem(
        id = id,
        channel = channel,
        priority = priority,
        bypassQuietHours = bypassQuietHours,
        deliverAtEpochMs = deliverAtEpochMs,
        jitterWindowMs = jitterWindowMs,
        expiresAtEpochMs = expiresAtEpochMs,
        content = mapOf("en" to LocalizedNotificationContent("Title", "Body", image)),
        action = action,
        targeting = targeting,
    )

    @Test
    fun globalKillSwitchCancelsAndRetractsEverything() {
        val manifest = NotificationPayload(
            seq = 2,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            notificationsEnabled = false,
            notifications = listOf(sampleItem("n1")),
        )
        val state = NotificationState(
            scheduledIds = setOf("s1"),
            activeTrayIds = setOf("a1"),
        )
        val plan = NotificationEvaluator.evaluate(manifest, state, baseCtx, nowEpochMs = 2000L, localHour = 12)
        assertTrue(plan.fireNow.isEmpty())
        assertEquals(setOf("s1"), plan.cancelScheduledIds)
        assertEquals(setOf("a1"), plan.retractActiveIds)
        assertEquals(DropReason.DISABLED_GLOBALLY, plan.auditLog.single().reason)
    }

    @Test
    fun revokedIdsCancelScheduledAndRetractActive() {
        val manifest = NotificationPayload(
            seq = 3,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            revokedIds = listOf("n_bad"),
            notifications = listOf(sampleItem("n_bad"), sampleItem("n_good")),
        )
        val state = NotificationState(
            scheduledIds = setOf("n_bad", "n_removed"),
            activeTrayIds = setOf("n_bad"),
        )
        val plan = NotificationEvaluator.evaluate(manifest, state, baseCtx, nowEpochMs = 2000L, localHour = 14)
        assertEquals(setOf("n_bad", "n_removed"), plan.cancelScheduledIds)
        assertEquals(setOf("n_bad"), plan.retractActiveIds)
        assertEquals(listOf("n_good"), plan.fireNow.map { it.id })
    }

    @Test
    fun quietHoursDeferUnlessBypassed() {
        val manifest = NotificationPayload(
            seq = 4,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            governance = NotificationGovernance(maxNotificationsPerDay = 2),
            notifications = listOf(
                sampleItem("n_normal", priority = 100, bypassQuietHours = false),
                sampleItem("n_urgent", priority = 200, bypassQuietHours = true),
            ),
        )
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), baseCtx, nowEpochMs = 10_000L, localHour = 2)
        assertEquals(listOf("n_urgent"), plan.fireNow.map { it.id })
        assertEquals(listOf("n_normal"), plan.deferTo.map { it.item.id })
        // 2 AM -> 8 AM = 6 hours = 21_600_000 ms
        assertEquals(10_000L + 6 * 3_600_000L, plan.deferTo.single().targetEpochMs)
    }

    @Test
    fun mutedChannelDoesNotBurnDailyCap() {
        val manifest = NotificationPayload(
            seq = 5,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            governance = NotificationGovernance(maxNotificationsPerDay = 1),
            notifications = listOf(
                sampleItem("n_muted", priority = 200, channel = "promos"),
                sampleItem("n_ok", priority = 100, channel = "releases"),
            ),
        )
        val ctx = baseCtx.copy(mutedChannels = setOf("promos"))
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), ctx, nowEpochMs = 10_000L, localHour = 12)
        assertEquals(listOf("n_ok"), plan.fireNow.map { it.id })
        assertEquals(DropReason.CHANNEL_MUTED, plan.auditLog.first { it.id == "n_muted" }.reason)
    }

    @Test
    fun allowedActionAndImageUrlsIncludeSimpmusicStreamifyAndAnyValidHttps() {
        val manifest = NotificationPayload(
            seq = 6,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            governance = NotificationGovernance(maxNotificationsPerDay = 10, minGapMs = 0L),
            notifications = listOf(
                sampleItem("simpmusic_notif", priority = 600, action = NotificationAction("DeepLink", "simpmusic://notification")),
                sampleItem("simpmusic_watch", priority = 500, action = NotificationAction("DeepLink", "simpmusic://watch?v=abc123")),
                sampleItem("streamify_compat", priority = 400, action = NotificationAction("DeepLink", "streamify://jam")),
                sampleItem("any_https_action", priority = 300, action = NotificationAction("DeepLink", "https://any-site.example.org/release")),
                sampleItem("any_https_image", priority = 200, image = NotificationImage("https://cdn.example.org/banner.webp")),
            ),
        )
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), baseCtx, nowEpochMs = 10_000L, localHour = 12)
        assertEquals(5, plan.fireNow.size)
        assertTrue(plan.auditLog.all { it.accepted })
    }

    @Test
    fun unsafeActionAndImageUrlsAreRejected() {
        val manifest = NotificationPayload(
            seq = 6,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            notifications = listOf(
                sampleItem("http_action", action = NotificationAction("DeepLink", "http://example.com/insecure")),
                sampleItem("http_image", image = NotificationImage("http://example.com/pixel.png")),
                sampleItem("unknown_scheme", action = NotificationAction("DeepLink", "javascript:alert(1)")),
                sampleItem("empty_simpmusic", action = NotificationAction("DeepLink", "simpmusic://")),
                sampleItem("empty_streamify", action = NotificationAction("DeepLink", "streamify://")),
                sampleItem("space_simpmusic", action = NotificationAction("DeepLink", "simpmusic://watch?v=1 2")),
                sampleItem("userinfo_port_bypass", action = NotificationAction("DeepLink", "https://github.com:443@evil.com/phish")),
                sampleItem("userinfo_at_bypass", action = NotificationAction("DeepLink", "https://github.com@evil.com/phish")),
                sampleItem("userinfo_image_bypass", image = NotificationImage("https://github.com:443@evil.com/img.png")),
                sampleItem("backslash_bypass", action = NotificationAction("DeepLink", "https://github.com\\@evil.com/phish")),
                sampleItem("ipv6_host", action = NotificationAction("DeepLink", "https://[::1]/local")),
                sampleItem("bad_port", action = NotificationAction("DeepLink", "https://example.com:99999/badport")),
            ),
        )
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), baseCtx, nowEpochMs = 10_000L, localHour = 12)
        assertTrue(plan.fireNow.isEmpty())
        assertEquals(12, plan.auditLog.size)
        assertTrue(plan.auditLog.all { it.reason == DropReason.UNSAFE_URL })
    }

    @Test
    fun deterministicJitterIsBoundedAndStable() {
        val j1 = NotificationEvaluator.computeJitterMs("dev-1", "notif-1", 1_800_000L)
        val j2 = NotificationEvaluator.computeJitterMs("dev-1", "notif-1", 1_800_000L)
        assertEquals(j1, j2)
        assertTrue(j1 in 0L until 1_800_000L)
    }

    @Test
    fun osPermissionDeniedDropsWithReason() {
        val manifest = NotificationPayload(
            seq = 7,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            notifications = listOf(sampleItem("n1")),
        )
        val deniedCtx = baseCtx.copy(notificationsEnabledByOs = false)
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), deniedCtx, nowEpochMs = 2000L, localHour = 12)
        assertTrue(plan.fireNow.isEmpty())
        assertEquals(DropReason.OS_PERMISSION_DENIED, plan.auditLog.single().reason)
    }

    @Test
    fun dailyCapAndMinGapEnforced() {
        val manifest = NotificationPayload(
            seq = 8,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            governance = NotificationGovernance(maxNotificationsPerDay = 2, minGapMs = 60_000L),
            notifications = listOf(sampleItem("n1", priority = 200), sampleItem("n2", priority = 100)),
        )
        // Min gap active (last delivered 10_000ms ago < 60_000ms)
        val gapPlan = NotificationEvaluator.evaluate(
            manifest,
            NotificationState(deliveredTodayCount = 1, lastDeliveredAtEpochMs = 90_000L),
            baseCtx,
            nowEpochMs = 100_000L,
            localHour = 12,
        )
        assertTrue(gapPlan.fireNow.isEmpty())
        assertTrue(gapPlan.auditLog.all { it.reason == DropReason.MIN_GAP_ACTIVE })

        // Daily cap reached
        val capPlan = NotificationEvaluator.evaluate(
            manifest,
            NotificationState(deliveredTodayCount = 2, lastDeliveredAtEpochMs = 10_000L),
            baseCtx,
            nowEpochMs = 100_000L,
            localHour = 12,
        )
        assertTrue(capPlan.fireNow.isEmpty())
        assertTrue(capPlan.auditLog.all { it.reason == DropReason.DAILY_CAP_REACHED })
    }

    @Test
    fun targetingVersionPlatformLocaleChannelRolloutAndExpiry() {
        val manifest = NotificationPayload(
            seq = 9,
            issuedAtEpochMs = 1000L,
            manifestExpiresAtEpochMs = 9_999_999_999_999L,
            governance = NotificationGovernance(maxNotificationsPerDay = 10, minGapMs = 0L),
            notifications = listOf(
                sampleItem("expired", expiresAtEpochMs = 1500L),
                sampleItem("wrong_platform", targeting = NotificationTargeting(platforms = listOf("ios"))),
                sampleItem("too_old", targeting = NotificationTargeting(minVersion = "2.0.0")),
                sampleItem("too_new", targeting = NotificationTargeting(maxVersion = "1.4.9")),
                sampleItem("wrong_locale", targeting = NotificationTargeting(locales = listOf("ja"))),
                sampleItem("wrong_channel", targeting = NotificationTargeting(channels = listOf("beta"))),
                sampleItem("zero_rollout", targeting = NotificationTargeting(rolloutPercent = 0)),
                sampleItem("future_sched", deliverAtEpochMs = 50_000L),
                sampleItem(
                    "match_all",
                    targeting = NotificationTargeting(
                        platforms = listOf("android"),
                        minVersion = "1.0.0",
                        maxVersion = "1.5.0",
                        locales = listOf("en"),
                        channels = listOf("stable"),
                        rolloutPercent = 100,
                    ),
                ),
            ),
        )
        val plan = NotificationEvaluator.evaluate(manifest, NotificationState(), baseCtx, nowEpochMs = 2000L, localHour = 12)
        assertEquals(listOf("match_all"), plan.fireNow.map { it.id })
        assertEquals(listOf("future_sched"), plan.deferTo.map { it.item.id })
        val reasons = plan.auditLog.associate { it.id to it.reason }
        assertEquals(DropReason.EXPIRED, reasons["expired"])
        assertEquals(DropReason.PLATFORM_MISMATCH, reasons["wrong_platform"])
        assertEquals(DropReason.VERSION_MISMATCH, reasons["too_old"])
        assertEquals(DropReason.VERSION_MISMATCH, reasons["too_new"])
        assertEquals(DropReason.LOCALE_MISMATCH, reasons["wrong_locale"])
        assertEquals(DropReason.CHANNEL_MISMATCH, reasons["wrong_channel"])
        assertEquals(DropReason.ROLLOUT_EXCLUDED, reasons["zero_rollout"])
        assertEquals(DropReason.FUTURE_SCHEDULE, reasons["future_sched"])
    }

    @Test
    fun localeResolutionFallsBackToLanguageThenDefault() {
        val content = mapOf(
            "fr" to LocalizedNotificationContent("Bonjour", "Corps"),
            "en" to LocalizedNotificationContent("Hello", "Body"),
        )
        assertEquals("Hello", NotificationEvaluator.resolveContent(content, "en-GB")?.title)
        assertEquals("Hello", NotificationEvaluator.resolveContent(content, "de-DE")?.title)
    }
}
