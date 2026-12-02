package com.streamify.analytics.di

import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.streamify.analytics.AnalyticsEventLedger
import com.streamify.analytics.AnalyticsInvalidationBus
import com.streamify.analytics.PendingPlaybackWalStore
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.analytics.SegmentPendingPlaybackWalStore
import com.streamify.analytics.StreamifyAnalyticsEngine
import com.streamify.analytics.StreamifyTelemetryMultiplexer
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import com.streamify.sync.v5.planed.CatalogHydrationCoordinator
import com.streamify.sync.v5.planed.SongCatalogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import org.koin.dsl.module

val analyticsModule = module {
    single { AnalyticsInvalidationBus() }

    single {
        AnalyticsEventLedger(
            analyticsRepository = get<AnalyticsRepository>(),
        )
    }

    single {
        val songRepository = get<SongRepository>()
        val artistRepository = get<ArtistRepository>()
        val albumRepository = get<AlbumRepository>()
        val analyticsRepository = get<AnalyticsRepository>()
        val catalogHydrator = getOrNull<CatalogHydrationCoordinator>()
        val songCatalogStore = getOrNull<SongCatalogStore>()

        StreamifyAnalyticsEngine(
            ledger = get(),
            resolveSong = { videoId -> songRepository.getSongById(videoId).lastOrNull() },
            resolveArtist = { channelId ->
                artistRepository.getArtistById(channelId).lastOrNull()
                    ?: artistRepository
                        .getArtistData(channelId)
                        .lastOrNull()
                        ?.takeIf { it is Resource.Success && it.data != null }
                        ?.data
                        ?.let { yt ->
                            ArtistEntity(
                                channelId = channelId,
                                name = yt.name,
                                thumbnails = yt.thumbnails?.lastOrNull()?.url,
                                followed = false,
                                followedAt = null,
                                inLibrary = now(),
                            ).also { artistRepository.insertArtist(it) }
                        }
            },
            resolveAlbum = { browseId -> albumRepository.getAlbum(browseId).lastOrNull() },
            fetchRecentLocalEvents = { limit ->
                analyticsRepository.getPlaybackEventsByOffset(offset = 0, limit = limit).firstOrNull().orEmpty()
            },
            enqueueMissingTrackIds = { ids ->
                catalogHydrator?.let { hydrator ->
                    ids.forEach { hydrator.enqueueMissingId(it) }
                }
            },
            resolveCatalogArtistName = { videoId ->
                songCatalogStore?.getById(videoId)?.artistName?.takeIf { it.isNotBlank() }
            },
        )
    }

    single<PendingPlaybackWalStore> {
        SegmentPendingPlaybackWalStore(
            segmentWriter = createPlatformBrainSegmentWriter(),
        )
    }

    single {
        PlaybackAnalyticsRecorder(
            analyticsRepository = get(),
            songRepository = get(),
            dataStoreManager = get(),
            invalidationBus = get(),
            walStore = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    single {
        StreamifyTelemetryMultiplexer(
            analyticsRecorder = get(),
        )
    }
}
