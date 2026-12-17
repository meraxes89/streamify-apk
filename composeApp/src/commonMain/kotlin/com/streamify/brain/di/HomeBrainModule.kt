package com.streamify.brain.di

import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.streamify.brain.adapter.BlendPlaylistRegistry
import com.streamify.brain.adapter.BufferedExposureStoreAdapter
import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.adapter.HybridCatalogAdapter
import com.streamify.brain.adapter.PlatformBrainClock
import com.streamify.brain.adapter.PlaybackBrainObserver
import com.streamify.brain.adapter.RoomBrainBootstrapMiner
import com.streamify.brain.adapter.RoomCapsuleMetadataAdapter
import com.streamify.brain.adapter.RoomLibraryAdapter
import com.streamify.brain.adapter.SegmentedAffectStoreAdapter
import com.streamify.brain.adapter.SegmentedCandidateCacheAdapter
import com.streamify.brain.adapter.SegmentedPropensityLedgerAdapter
import com.streamify.brain.adapter.SegmentedSignalLogAdapter
import com.streamify.brain.adapter.SpraPriorAssetAdapter
import com.streamify.brain.adapter.SegmentedTasteStoreAdapter
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import com.streamify.brain.adapter.migrateLegacyDataStoreBrainState
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.TasteCore
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.engine.DefaultHomeBrain
import com.streamify.brain.spi.AffectStorePort
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.spi.LibraryPort
import com.streamify.brain.spi.PriorAssetPort
import com.streamify.brain.spi.PropensityLedgerPort
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.TasteStorePort
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.firstOrNull
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose

internal val HOME_BRAIN_COMPUTE_DISPATCHER = named("homeBrainComputeDispatcher")
internal val HOME_BRAIN_SCOPE = named("homeBrainScope")

val homeBrainModule =
    module {
        single<CoroutineDispatcher>(HOME_BRAIN_COMPUTE_DISPATCHER) {
            Dispatchers.Default
        }
        single<CoroutineScope>(HOME_BRAIN_SCOPE) {
            CoroutineScope(SupervisorJob() + get<CoroutineDispatcher>(HOME_BRAIN_COMPUTE_DISPATCHER))
        } onClose { scope ->
            scope?.cancel()
        }
        single {
            DataStoreBrainConfigSource(dataStoreManager = get())
        }
        single<BrainClock> {
            PlatformBrainClock(
                dataStoreManager = get(),
                scope = get(HOME_BRAIN_SCOPE),
            )
        }
        single<SignalLogPort> {
            val dataStoreManager = get<DataStoreManager>()
            val analyticsRepository = get<AnalyticsRepository>()
            val songRepository = get<SongRepository>()
            val localPlaylistRepository = get<LocalPlaylistRepository>()
            SegmentedSignalLogAdapter(
                writer = createPlatformBrainSegmentWriter(),
                onBootstrapRequired = {
                    migrateLegacyDataStoreBrainState(
                        dataStoreManager = dataStoreManager,
                        analyticsRepository = analyticsRepository,
                        songRepository = songRepository,
                        localPlaylistRepository = localPlaylistRepository,
                    )
                },
                onRestoreBootstrapRequired = {
                    RoomBrainBootstrapMiner.mineFromRepositories(
                        analyticsRepository = analyticsRepository,
                        songRepository = songRepository,
                        localPlaylistRepository = localPlaylistRepository,
                    )
                },
            )
        }
        single<LibraryPort> {
            RoomLibraryAdapter(
                songRepository = get(),
                analyticsRepository = get(),
                localPlaylistRepository = get(),
                artistRepository = get(),
                streamRepository = get(),
            )
        }
        single { com.streamify.brain.adapter.HomeSingleFlightCache() }
        single<CatalogPort> {
            HybridCatalogAdapter(
                dataStoreManager = get(),
                artistRepository = get(),
                songRepository = get(),
                homeRepository = get(),
                searchRepository = get(),
                playlistRepository = get(),
                homeSingleFlight = getOrNull(),
            )
        }
        single<ExposureStorePort> {
            BufferedExposureStoreAdapter(
                writer = createPlatformBrainSegmentWriter(),
                flushScope = get(HOME_BRAIN_SCOPE),
            )
        }
        single<CandidateCachePort> {
            SegmentedCandidateCacheAdapter(createPlatformBrainSegmentWriter())
        }
        single<TasteStorePort> {
            SegmentedTasteStoreAdapter(createPlatformBrainSegmentWriter())
        }
        single<AffectStorePort> {
            SegmentedAffectStoreAdapter(createPlatformBrainSegmentWriter())
        }
        single<PropensityLedgerPort> {
            SegmentedPropensityLedgerAdapter(createPlatformBrainSegmentWriter())
        }
        single<PriorAssetPort> {
            val writer = createPlatformBrainSegmentWriter()
            SpraPriorAssetAdapter(
                readHighWaterMark = { writer.readSnapshot("prior_hwm")?.toLongOrNull() ?: 0L },
                writeHighWaterMark = { version -> writer.writeSnapshot("prior_hwm", version.toString()) },
            )
        }
        single<IdentityResolver> {
            DefaultIdentityResolver()
        }
        single<HomeBrain> {
            val configSource = get<DataStoreBrainConfigSource>()
            DefaultHomeBrain(
                signalLog = get(),
                library = get(),
                catalog = get(),
                exposureStore = get(),
                candidateCache = get(),
                tasteStore = get(),
                clock = get(),
                identityResolver = get(),
                scope = get(HOME_BRAIN_SCOPE),
                computeDispatcher = get(HOME_BRAIN_COMPUTE_DISPATCHER),
                configLoader = { configSource.loadConfig() },
                configSaver = { cfg -> configSource.saveConfig(cfg) },
                affectStore = get<AffectStorePort>(),
                propensityLedger = get<PropensityLedgerPort>(),
                priorAssetPort = get<PriorAssetPort>(),
            )
        } onClose { brain ->
            brain?.close()
        }
        single<TasteCore> {
            get<HomeBrain>().tasteCore
        }
        single {
            PlaybackBrainObserver(
                homeBrain = get(),
                clock = get(),
            )
        }
        single {
            BlendPlaylistRegistry()
        }
        single {
            val dataStoreManager = get<DataStoreManager>()
            com.streamify.brain.adapter.AcousticFeatureCache(
                readSnapshot = { dataStoreManager.getString(com.streamify.brain.adapter.AcousticFeatureCache.DATASTORE_KEY).firstOrNull() },
                writeSnapshot = { payload ->
                    dataStoreManager.putString(com.streamify.brain.adapter.AcousticFeatureCache.DATASTORE_KEY, payload)
                },
            )
        }
        single<CapsuleMetadataPort> {
            RoomCapsuleMetadataAdapter(
                songRepository = get(),
                streamRepository = get(),
                acousticCache = get(),
            )
        }
        single {
            val candidateCache = get<CandidateCachePort>()
            val tasteStore = get<TasteStorePort>()
            val brainClock = get<BrainClock>()
            CapsuleExportCoordinator(
                tasteCore = get(),
                metadataPort = get(),
                clock = brainClock,
                ringBufferProvider = {
                    candidateCache.read(Long.MAX_VALUE, brainClock.nowEpochMs())?.discoveryRingBuffer
                        ?: com.streamify.brain.candidate.DiscoveryRingBufferSnapshot()
                },
                persistedStateProvider = { tasteStore.read()?.state },
                uploadPort = getOrNull(),
            )
        }
    }
