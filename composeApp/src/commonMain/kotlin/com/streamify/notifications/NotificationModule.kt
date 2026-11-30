package com.streamify.notifications

import com.maxrave.simpmusic.BuildKonfig
import com.streamify.announcements.PinnedManifestSignatureVerifier
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import org.koin.core.qualifier.named
import org.koin.dsl.module

object NotificationRuntimeConfig {
    val DEFAULT_ORIGINS: List<String> = listOf(
        "https://notifications.streamify.app/v1/notification.json",
        "https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/announcement/notification.json",
    )

    val DEFAULT_KEY_RING: KeyRing = KeyRing(
        keysById = mapOf(
            "notif-2026-primary" to PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX,
        ),
    )

    fun buildDeviceContext(
        installId: String,
        platform: String,
        locale: String,
        appVersion: String = BuildKonfig.versionName,
    ): DeviceContext {
        val health = readNotificationPlatformHealth()
        return DeviceContext(
            installId = installId,
            platform = platform,
            appVersion = appVersion,
            locale = locale,
            releaseChannel = "stable",
            notificationsEnabledByOs = health.osPermissionGranted,
            mutedChannels = health.mutedChannels,
        )
    }
}

val notificationModule = module {
    single(named("notifications")) {
        HttpClient {
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000L
                connectTimeoutMillis = 5_000L
                socketTimeoutMillis = 15_000L
            }
        }
    }

    single<NotificationStore> {
        DataStoreNotificationStore(dataStoreManager = get())
    }

    single {
        SignedManifestClient(
            httpClient = get(named("notifications")),
            origins = NotificationRuntimeConfig.DEFAULT_ORIGINS,
            keyRing = NotificationRuntimeConfig.DEFAULT_KEY_RING,
        )
    }
}
