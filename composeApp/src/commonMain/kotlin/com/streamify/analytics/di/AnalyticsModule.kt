package com.streamify.analytics.di

import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.getPlatform
import com.streamify.analytics.AnalyticsEventLedger
import com.streamify.analytics.AnalyticsInvalidationBus
import com.streamify.analytics.PendingPlaybackWalStore
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.analytics.SegmentPendingPlaybackWalStore
import com.streamify.analytics.StreamifyAnalyticsEngine
import com.streamify.analytics.StreamifyTelemetryMultiplexer
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.StreamifySyncEngine
import com.streamify.sync.v5.planed.CatalogHydrationCoordinator
import com.streamify.sync.v5.planed.SongCatalogStore
import com.streamify.telemetry.DevicePlatform
import com.streamify.telemetry.FirstSeenIndex
import com.streamify.telemetry.FrozenCatalogStore
import com.streamify.telemetry.ListeningTelemetrySpine
import com.streamify.telemetry.MonthlyRollupEngine
import com.streamify.telemetry.MonthlyTelemetryLedger
import com.streamify.telemetry.PlaybackContextTracker
import com.streamify.telemetry.TelemetrySyncCoordinator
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

    single<BrainSegmentWriter> { createPlatformBrainSegmentWriter() }

    single { MonthlyTelemetryLedger(segmentWriter = get()) }

    single { FrozenCatalogStore(segmentWriter = get()) }

    single { FirstSeenIndex(segmentWriter = get()) }

    single {
        MonthlyRollupEngine(
            ledger = get(),
            frozenCatalog = get(),
            firstSeen = get(),
            segmentWriter = get(),
        )
    }

    single {
        val rpcExecutor = getOrNull<SupabaseRpcExecutor>()
        val planeBClient = getOrNull<PlaneBEventClient>()
        TelemetrySyncCoordinator(
            ledger = get(),
            rollupEngine = get(),
            segmentWriter = get(),
            pushEventsBatch = { batch ->
                val exec = rpcExecutor ?: return@TelemetrySyncCoordinator false
                val body = TelemetrySyncCoordinator.encodeTelemetryBatchRpcBody(batch)
                exec.invoke("sync_push_telemetry_v5", body) { it } is RpcResult.Success
            },
            upsertRollup = { rollup ->
                val client = planeBClient ?: return@TelemetrySyncCoordinator false
                val summary = TelemetrySyncCoordinator.rollupToSummaryJson(rollup)
                client.upsertWrappedSnapshot(
                    periodKey = rollup.yearMonth,
                    schemaVersion = rollup.v,
                    sourceEventCount = (rollup.playCount + rollup.skipCount).toInt(),
                    totalListeningSec = rollup.totalListenedMs / 1000L,
                    checksum = "v${rollup.v}:${rollup.playCount}:${rollup.totalListenedMs}",
                    isFinalized = true,
                    summaryJson = summary,
                ) is RpcResult.Success
            },
            pullRemoteRollups = {
                val client = planeBClient ?: return@TelemetrySyncCoordinator emptyList()
                val res = client.fetchWrappedSnapshots()
                if (res is RpcResult.Success) {
                    res.data.snapshots.mapNotNull { dto ->
                        TelemetrySyncCoordinator.rollupFromSummaryJson(dto.summaryJson)
                    }
                } else {
                    emptyList()
                }
            },
        )
    }

    single { PlaybackContextTracker() }

    single {
        val songRepository = get<SongRepository>()
        val albumRepository = get<AlbumRepository>()
        ListeningTelemetrySpine(
            ledger = get(),
            frozenCatalog = get(),
            firstSeen = get(),
            contextTracker = get(),
            lookupSong = { videoId -> songRepository.getSongById(videoId).firstOrNull() },
            lookupAlbum = { browseId -> albumRepository.getAlbum(browseId).firstOrNull() },
            deviceIdProvider = { getOrNull<StreamifySyncEngine>()?.getOrCreateDeviceId() ?: "kmp_device" },
            platformProvider = {
                when (getPlatform()) {
                    Platform.Android -> DevicePlatform.ANDROID
                    Platform.Desktop -> DevicePlatform.DESKTOP
                    Platform.iOS -> DevicePlatform.IOS
                    Platform.Web -> DevicePlatform.WEB
                }
            },
        )
    }

    single<PendingPlaybackWalStore> {
        SegmentPendingPlaybackWalStore(
            segmentWriter = get(),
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
            telemetrySpine = get(),
        )
    }

    single {
        StreamifyTelemetryMultiplexer(
            analyticsRecorder = get(),
        )
    }
}
