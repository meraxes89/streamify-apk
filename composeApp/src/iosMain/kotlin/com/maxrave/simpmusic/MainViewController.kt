package com.maxrave.simpmusic

import androidx.compose.ui.window.ComposeUIViewController
import com.maxrave.common.AppIdentity
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.simpmusic.di.viewModelModule
import com.streamify.graphics.di.streamifyGraphicsModule
import com.streamify.amazon.catalog.di.amazonCatalogModule
import com.streamify.lyrics.slyr.di.streamifyLyricsSlyrModule
import com.streamify.media.hal.di.mediaHalModule
import com.streamify.supabase.di.supabaseModule
import kotlinx.coroutines.launch
import org.koin.core.context.startKoin

fun initKoinIos(versionName: String = BuildKonfig.versionName) {
    runCatching {
        val audioSession = platform.AVFAudio.AVAudioSession.sharedInstance()
        audioSession.setCategory(platform.AVFAudio.AVAudioSessionCategoryPlayback, error = null)
        audioSession.setActive(true, error = null)
    }
    startKoin {
        loadAllModules(
            AppIdentity(
                applicationId = "com.maxrave.simpmusic",
                versionName = versionName,
                platform = "iOS",
            ),
        )
        modules(viewModelModule, com.maxrave.simpmusic.di.networkCoreModule)
        modules(
            mediaHalModule,
            streamifyLyricsSlyrModule,
            supabaseModule,
            streamifyGraphicsModule,
            amazonCatalogModule,
            com.streamify.sync.v5.di.syncV5Module,
            com.streamify.continuity.di.continuityModule,
            com.streamify.brain.di.homeBrainModule,
            com.streamify.analytics.di.analyticsModule,
            com.maxrave.simpmusic.di.vaultIntegrationModule,
        )
    }

    com.streamify.notifications.IosNotificationHealthCache.refreshAuthorizationStatus()
    val koin = org.koin.mp.KoinPlatform.getKoin()
    com.maxrave.common.PlaybackTelemetryBridge.attach(
        koin.get<com.streamify.analytics.StreamifyTelemetryMultiplexer>(),
    )
    kotlinx.coroutines.MainScope().launch {
        koin.get<com.streamify.analytics.PlaybackAnalyticsRecorder>().recoverPendingWal()
        runCatching {
            koin.get<com.streamify.telemetry.ListeningTelemetrySpine>()
                .seedFirstSeenFromRoomIfNeeded(koin.get())
        }
    }
    val coordinator = com.streamify.notifications.IosBackgroundSyncCoordinator(
        client = koin.get(),
        store = koin.get(),
        deviceContextProvider = {
            val installId = platform.UIKit.UIDevice.currentDevice.identifierForVendor?.UUIDString ?: "ios-install"
            val locale = platform.Foundation.NSLocale.currentLocale.localeIdentifier
            com.streamify.notifications.NotificationRuntimeConfig.buildDeviceContext(
                installId = installId,
                platform = "ios",
                locale = locale,
                appVersion = versionName,
            )
        },
    )
    coordinator.register()
}

fun registerIosNotificationCryptoBridge(
    verifier: (payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String) -> Boolean,
) {
    com.streamify.notifications.IosNotificationCryptoBridge.verifyEd25519 = verifier
}

fun MainViewController() = ComposeUIViewController { App() }

fun handleIosBack(): Boolean = com.maxrave.simpmusic.expect.ui.IosBackHandlerRegistry.handleBack()

fun handleIosAuthCallback(callbackUri: String) {
    kotlinx.coroutines.MainScope().launch {
        com.streamify.supabase.StreamifyAuthManager.handleAuthCallback(callbackUri)
    }
}
