package com.maxrave.simpmusic.di

import com.streamify.analytics.di.analyticsModule
import com.streamify.amazon.catalog.di.amazonCatalogModule
import com.streamify.brain.di.homeBrainModule
import com.streamify.continuity.di.continuityModule
import com.streamify.graphics.di.streamifyGraphicsModule
import com.streamify.lyrics.slyr.di.slyrModule
import com.streamify.media.hal.di.mediaHalModule
import com.streamify.supabase.di.supabaseModule
import com.streamify.sync.v5.di.syncV5Module
import org.koin.core.module.Module

/**
 * The single ordered list of Koin modules loaded after `loadAllModules()`
 * (core/) by both platform entry points — Android `SimpMusicApplication` and
 * Desktop `runDesktopApp()`. Previously each entry point hand-listed these,
 * so the two graphs could silently drift (a module added on one platform
 * only). Add new app modules here, once.
 *
 * Platform-only registrations stay at the entry points and are NOT in this
 * list: Android's `androidContext()` + inline `WidgetStateBridge` module,
 * core's `loadMediaService()`/`loadLoginSyncModule()` expect/actual loaders.
 *
 * Verified as a whole by `AppExtensionGraphTest` (jvmTest).
 */
val streamifyExtensionModules: List<Module> =
    listOf(
        viewModelModule,
        networkCoreModule,
        mediaHalModule,
        slyrModule,
        supabaseModule,
        streamifyGraphicsModule,
        amazonCatalogModule,
        syncV5Module,
        continuityModule,
        homeBrainModule,
        analyticsModule,
        vaultIntegrationModule,
    )
