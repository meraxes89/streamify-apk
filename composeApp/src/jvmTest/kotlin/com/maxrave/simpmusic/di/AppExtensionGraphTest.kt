package com.maxrave.simpmusic.di

import DatabaseDao
import com.maxrave.common.AppIdentity
import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.data.listentogether.ListenTogetherPlaybackBridge
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.AutoEqRepository
import com.maxrave.domain.repository.BrowserLoginRepository
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.domain.repository.DiscordRepository
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.ImportRepository
import com.maxrave.domain.repository.LibrarySyncHostRepository
import com.maxrave.domain.repository.LibrarySyncPhoneRepository
import com.maxrave.domain.repository.LibrarySyncRepository
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.LoginSyncHostRepository
import com.maxrave.domain.repository.LoginSyncSenderRepository
import com.maxrave.domain.repository.LyricsCanvasRepository
import com.maxrave.domain.repository.LyricsRomanizerRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.PodcastRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.repository.TasteRepository
import com.maxrave.domain.repository.UpdateRepository
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.analytics.AnalyticsEventLedger
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.analytics.StreamifyAnalyticsEngine
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.adapter.HomeSingleFlightCache
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.LibraryPort
import com.streamify.continuity.arbiter.PlaybackCommandArbitrator
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.notifications.KeyRing
import com.streamify.playback.PlaybackOriginGate
import com.streamify.sdui.SduiScreenCoordinator
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector
import com.streamify.search.LocalSearchEngine
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.blend.BlendBridgeFetcher
import com.streamify.sync.blend.BlendOverlayStore
import com.streamify.sync.playlist.PlaylistSyncEngine
import com.streamify.sync.v5.planea.PlaneAEntityApplier
import com.streamify.telemetry.FrozenCatalogStore
import com.streamify.telemetry.MonthlyTelemetryLedger
import com.streamify.vault.api.VaultApi
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.di.VaultEndpointConfig
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultTransferScheduler
import com.streamify.wrapped.audio.MainPlaybackBridge
import com.streamify.wrapped.audio.WrappedSoundtrackBackend
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.module.flatten
import org.koin.test.verify.verify
import kotlin.coroutines.SuspendFunction1
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Whole-app extension-graph verification (Trap 2).
 *
 * [streamifyExtensionModules] is the exact ordered module list both platform
 * entry points load after core's `loadAllModules()` (`SimpMusicApplication`,
 * `runDesktopApp()` — shared since this test landed, so the two graphs cannot
 * drift). Every module (flattening `includes()`) must statically close
 * against the external surface below: core/ contracts provided by
 * `loadAllModules()`, platform modules, and primitive/infra types other
 * loaded modules provide. This is the static half of Trap 2; constructor
 * *execution* (init-order, native loads) is covered by construction tests
 * (C4/ANDROID-1 regression) and Tier 1 emulation, not by `verify()`.
 *
 * Limitations (explicit):
 * - `verify()` walks transitive constructor params via JVM reflection, so
 *   exact `Function{0,1,2,3,4,6}` + `CoroutineScope` entries are required
 *   for erased suspend/value lambda params in `syncV5Module`/`analyticsModule`.
 *   Avoid adding unused arities — each entry widens what `verify()` skips.
 * - `everyAppModuleLoadsIntoAStandaloneKoinConfig()` checks definition
 *   registration (duplicates) only, not resolution or `loadAllModules()`.
 *
 * Per-module tests (`ViewModelModuleGraphTest`, `VaultStorageModuleGraphTest`)
 * remain the fine-grained diagnostics; this test is the "whole app" net.
 */
@OptIn(KoinInternalApi::class)
class AppExtensionGraphTest {
    @Test
    fun everyAppModuleClosesAgainstTheExternalSurface() {
        assertTrue(streamifyExtensionModules.isNotEmpty(), "shared module list must not be empty")
        flatten(streamifyExtensionModules).forEach { module ->
            module.verify(extraTypes = externalDependencySurface)
        }
    }

    @Test
    fun everyAppModuleLoadsIntoAStandaloneKoinConfig() {
        // Runtime half: the combined list must at least *load* together the
        // way the apps load it (definition registration only — no singleton
        // instantiation beyond what Koin does at load). A duplicate
        // definition across modules fails here even if static closure passes.
        val koin =
            org.koin.dsl.koinApplication {
                modules(streamifyExtensionModules)
            }
        kotlin.test.assertNotNull(koin.koin)
    }

    private companion object {
        /** Union of the ViewModel/Vault graph surfaces + core DAOs + infra. */
        val externalDependencySurface: List<KClass<*>> =
            listOf(
                // primitives / value types other modules provide as params
                Boolean::class,
                Int::class,
                Long::class,
                String::class,
                Set::class,
                Map::class,
                List::class,
                Function0::class,
                SuspendFunction1::class,
                java.io.File::class,
                okio.FileSystem::class,
                Json::class,
                // core identity + DataStore
                AppIdentity::class,
                DataStoreManager::class,
                // core DAOs (databaseModule surface)
                DatabaseDao::class,
                PlaylistCollabDao::class,
                // core repositories
                SongRepository::class,
                AlbumRepository::class,
                ArtistRepository::class,
                PlaylistRepository::class,
                LocalPlaylistRepository::class,
                PodcastRepository::class,
                CommonRepository::class,
                HomeRepository::class,
                SearchRepository::class,
                CacheRepository::class,
                DiscordRepository::class,
                StreamRepository::class,
                LyricsCanvasRepository::class,
                UpdateRepository::class,
                ImportRepository::class,
                AutoEqRepository::class,
                TasteRepository::class,
                AnalyticsRepository::class,
                LyricsRomanizerRepository::class,
                AccountRepository::class,
                LoginSyncHostRepository::class,
                LoginSyncSenderRepository::class,
                BrowserLoginRepository::class,
                LibrarySyncHostRepository::class,
                LibrarySyncPhoneRepository::class,
                LibrarySyncRepository::class,
                ListenTogetherRepository::class,
                ListenTogetherPlaybackBridge::class,
                // core media handlers
                MediaPlayerHandler::class,
                DownloadHandler::class,
                // brain / search / telemetry / SDUI / sync ports
                HomeBrain::class,
                CapsuleExportCoordinator::class,
                ExposureStorePort::class,
                BrainSegmentWriter::class,
                DataStoreBrainConfigSource::class,
                CatalogPort::class,
                LibraryPort::class,
                HomeSingleFlightCache::class,
                LocalSearchEngine::class,
                AmazonCatalogApi::class,
                PlaneFCompanionClient::class,
                PlaneBEventClient::class,
                PlaneGPlaylistClient::class,
                PlaneHBlendClient::class,
                BlendOverlayStore::class,
                BlendBridgeFetcher::class,
                Function1::class,
                // Suspend lambdas surface on the JVM as Function{n+1} (continuation
                // last). Keep ONLY the exact arities required by current modules:
                //   Function2: lookupSong/resolve* (1 arg + continuation)
                //   Function3: BootstrapCoordinator.pruneMissingAfterBootstrap (2 + cont)
                //   Function4: AnalyticsEventLedger.fetchPageAfter (3 + cont)
                //   Function6: PlaybackAnalyticsRecorder.insertEvent (5 + cont)
                Function2::class,
                Function3::class,
                Function4::class,
                Function6::class,
                CoroutineScope::class,
                StreamifyAnalyticsEngine::class,
                AnalyticsEventLedger::class,
                MonthlyTelemetryLedger::class,
                FrozenCatalogStore::class,
                SduiDiagnosticsCollector::class,
                SduiScreenCoordinator::class,
                ConnectPlaybackBridge::class,
                PlaybackCommandArbitrator::class,
                PlaneAEntityApplier::class,
                PlaylistSyncEngine::class,
                // supabase / vault
                SupabaseClient::class,
                SupabaseRealtimeClient::class,
                PlaneCPresenceClient::class,
                PlatformDeviceInfo::class,
                SupabaseRpcExecutor::class,
                VaultApi::class,
                VaultDatabase::class,
                VaultEndpointConfig::class,
                VaultAuthTokenPort::class,
                VaultLocalFileStore::class,
                VaultTransferScheduler::class,
                PlaybackOriginGate::class,
                PlaybackAnalyticsRecorder::class,
                // wrapped soundtrack + notifications
                WrappedSoundtrackBackend::class,
                MainPlaybackBridge::class,
                KeyRing::class,
                // infra
                HttpClient::class,
                HttpClientEngine::class,
                HttpClientConfig::class,
                OkHttpClient::class,
                // OkHttpClient (defined by networkCoreModule) constructor closure:
                // verify() walks its ~19 primary-constructor params.
                okhttp3.Dispatcher::class,
                okhttp3.ConnectionPool::class,
                okhttp3.Protocol::class,
                okhttp3.Interceptor::class,
                okhttp3.EventListener::class,
                okhttp3.Cache::class,
                okhttp3.CertificatePinner::class,
                okhttp3.Authenticator::class,
                okhttp3.ConnectionSpec::class,
                javax.net.SocketFactory::class,
                javax.net.ssl.SSLSocketFactory::class,
                javax.net.ssl.HostnameVerifier::class,
                java.net.ProxySelector::class,
                CoroutineDispatcher::class,
            )
    }
}