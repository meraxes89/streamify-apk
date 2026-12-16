package com.maxrave.simpmusic.di

import com.maxrave.common.AppIdentity
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.vault.api.VaultApi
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
import com.maxrave.domain.repository.PodcastRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.repository.TasteRepository
import com.maxrave.domain.repository.UpdateRepository
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.analytics.AnalyticsEventLedger
import com.streamify.analytics.StreamifyAnalyticsEngine
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.adapter.HomeSingleFlightCache
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.LibraryPort
import com.streamify.search.LocalSearchEngine
import com.streamify.sdui.SduiScreenCoordinator
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector
import com.maxrave.data.db.PlaylistCollabDao
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.sync.playlist.PlaylistSyncEngine
import com.streamify.telemetry.FrozenCatalogStore
import com.streamify.telemetry.MonthlyTelemetryLedger
import com.streamify.wrapped.audio.MainPlaybackBridge
import com.streamify.wrapped.audio.WrappedSoundtrackBackend
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import kotlin.coroutines.SuspendFunction1
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineDispatcher
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.module.Module
import org.koin.core.module.flatten
import org.koin.test.verify.verify
import com.streamify.notifications.KeyRing
import kotlin.test.Test

/**
 * Static DI graph verification for [viewModelModule] (#618) via koin-test's
 * `Module.verify()`: every definition's constructor closure is checked
 * against the module's own index plus the [externalDependencySurface]
 * below. That surface is the app's *external* dependency boundary — the
 * `core/` submodule contracts (repositories, managers, media handlers),
 * streamify-modules ports, and infra types — which at runtime are provided
 * by `loadAllModules()` and the platform modules (`DesktopApp.kt`), and
 * here by the test-double allowlist, exactly as the issue prescribes
 * ("graph traversal with test doubles for platform/core dependencies").
 *
 * Nothing is instantiated: `verify()` is a constructor-closure check that
 * fails on any missing definition and reports circular injection between
 * module-internal types. It also covers the `includes()` modules
 * (`notificationModule`, `sduiModule`) through koin's `flatten`.
 */
@OptIn(KoinInternalApi::class)
class ViewModelModuleGraphTest {

    @Test
    fun viewModelModuleGraphClosesWithTheExternalDependencySurface() {
        viewModelModule.verify(extraTypes = externalDependencySurface)
    }

    @Test
    fun viewModelModuleIncludesAreVerifiedAsPartOfTheFlattenedGraph() {
        // verify() flattens includes() itself, so the module-under-test carries
        // notificationModule + sduiModule into the same closure check; this
        // second test makes that expectation explicit so a future edit that
        // drops an include changes exactly one test.
        val included: List<Module> = viewModelModule.includedModules
        kotlin.test.assertTrue(included.isNotEmpty(), "viewModelModule must keep its includes() wiring")
        flatten(listOf(viewModelModule)).forEach { module ->
            module.verify(extraTypes = externalDependencySurface)
        }
    }

    private companion object {
        /**
         * The full external surface `viewModelModule` (plus its includes)
         * consumes but does not itself define. Grouped: core data contracts,
         * media handlers + identity, brain/search/telemetry/SDUI/sync ports,
         * and infra types other loaded modules provide at runtime
         * (`HttpClient` via notificationModule, `CoroutineDispatcher` via
         * homeBrainModule).
         */
        val externalDependencySurface: List<KClass<*>> = listOf(
            // core: DataStoreManager + repositories
            DataStoreManager::class,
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
            // core: login / library-sync / listen-together
            LoginSyncHostRepository::class,
            LoginSyncSenderRepository::class,
            BrowserLoginRepository::class,
            LibrarySyncHostRepository::class,
            LibrarySyncPhoneRepository::class,
            LibrarySyncRepository::class,
            ListenTogetherRepository::class,
            ListenTogetherPlaybackBridge::class,
            // core: media handlers + identity
            MediaPlayerHandler::class,
            DownloadHandler::class,
            AppIdentity::class,
            // brain / search / telemetry / SDUI / sync ports from sibling modules
            HomeBrain::class,
            ExposureStorePort::class,
            BrainSegmentWriter::class,
            DataStoreBrainConfigSource::class,
            CatalogPort::class,
            LibraryPort::class,
            HomeSingleFlightCache::class,
            LocalSearchEngine::class,
            AmazonCatalogApi::class,
            PlaneFCompanionClient::class,
            StreamifyAnalyticsEngine::class,
            AnalyticsEventLedger::class,
            MonthlyTelemetryLedger::class,
            FrozenCatalogStore::class,
            PlaneBEventClient::class,
            SduiDiagnosticsCollector::class,
            SduiScreenCoordinator::class,
            // infra types provided by other loaded modules
            HttpClient::class,
            HttpClientEngine::class,
            CoroutineDispatcher::class,
            // notificationModule closure extras: the SignedManifestClient
            // constructor takes the app's KeyRing; koin-test's verify()
            // checks untyped List/Map params against their first type argument
            // (String), but the KeyRing data class and the Ktor engine type
            // need explicit allowlist entries. Map and the function shapes
            // cover non-optional value params like SduiEnvelopeVerifier's
            // trustedKeys and the wrapped-soundtrack coordinator's lambdas,
            // which verify() has no special case for.
            KeyRing::class,
            Map::class,
            SuspendFunction1::class,
            // WrappedSoundtrackCoordinator's primary constructor (bound via
            // factory<WrappedSoundtrackEngine> in viewModelModule) takes the
            // backend/bridge/lambda triple before createDefault adapts them.
            WrappedSoundtrackBackend::class,
            MainPlaybackBridge::class,
            VaultApi::class,
            ConnectPlaybackBridge::class,
            SupabaseRealtimeClient::class,
            PlaneGPlaylistClient::class,
            PlaylistSyncEngine::class,
            PlaylistCollabDao::class,
        )
    }
}
