package com.streamify.brain.di

import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.adapter.DataStoreCandidateCacheAdapter
import com.streamify.brain.adapter.DataStoreExposureAdapter
import com.streamify.brain.adapter.DataStoreSignalLogAdapter
import com.streamify.brain.adapter.DataStoreTasteStoreAdapter
import com.streamify.brain.adapter.HybridCatalogAdapter
import com.streamify.brain.adapter.PlatformBrainClock
import com.streamify.brain.adapter.PlaybackBrainObserver
import com.streamify.brain.adapter.RoomLibraryAdapter
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.TasteCore
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.engine.DefaultHomeBrain
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.spi.LibraryPort
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.TasteStorePort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.dsl.bind
import org.koin.dsl.module

val homeBrainModule =
    module {
        single {
            DataStoreBrainConfigSource(dataStoreManager = get())
        }
        single<BrainClock> {
            PlatformBrainClock(dataStoreManager = get())
        }
        single {
            DataStoreSignalLogAdapter(
                dataStoreManager = get(),
                analyticsRepository = get(),
                songRepository = get(),
                localPlaylistRepository = get(),
            )
        } bind SignalLogPort::class
        single<LibraryPort> {
            RoomLibraryAdapter(
                songRepository = get(),
                analyticsRepository = get(),
                localPlaylistRepository = get(),
                artistRepository = get(),
                streamRepository = get(),
            )
        }
        single<CatalogPort> {
            HybridCatalogAdapter(
                dataStoreManager = get(),
                artistRepository = get(),
                songRepository = get(),
                homeRepository = get(),
                searchRepository = get(),
                playlistRepository = get(),
            )
        }
        single<ExposureStorePort> {
            DataStoreExposureAdapter(dataStoreManager = get())
        }
        single<CandidateCachePort> {
            DataStoreCandidateCacheAdapter(dataStoreManager = get())
        }
        single<TasteStorePort> {
            DataStoreTasteStoreAdapter(dataStoreManager = get())
        }
        single<IdentityResolver> {
            DefaultIdentityResolver()
        }
        single<HomeBrain> {
            DefaultHomeBrain(
                signalLog = get(),
                library = get(),
                catalog = get(),
                exposureStore = get(),
                candidateCache = get(),
                tasteStore = get(),
                clock = get(),
                identityResolver = get(),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            )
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
    }
