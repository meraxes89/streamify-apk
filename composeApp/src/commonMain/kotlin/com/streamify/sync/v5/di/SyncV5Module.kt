package com.streamify.sync.v5.di

import com.maxrave.domain.manager.DataStoreManager
import com.streamify.blend.contract.ExternalBridgeTrack
import com.streamify.brain.adapter.TasteCapsuleUploadPort
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.spi.CatalogPort
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.SupabaseWrappedSync
import com.streamify.supabase.v5.PlaneAStateSyncClient
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.PlaneDCatalogClient
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneGRealtimeClient
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.blend.BlendAssemblyCoordinator
import com.streamify.sync.blend.BlendBridgeFetcher
import com.streamify.sync.blend.BlendOverlayPersistence
import com.streamify.sync.blend.BlendOverlayStore
import com.streamify.sync.blend.BlendUploadPortAdapter
import com.streamify.sync.blend.DataStoreBlendOverlayPersistence
import com.streamify.sync.blend.GzipCodec
import com.streamify.sync.blend.InMemoryBlendOverlayPersistence
import com.streamify.sync.playlist.KtorPlaylistRealtimeDoorbell
import com.streamify.sync.playlist.PlaylistRealtimeDoorbell
import com.streamify.sync.playlist.PlaylistSyncEngine
import com.streamify.sync.playlist.PlaylistSyncStore
import com.streamify.sync.playlist.createPlatformPlaylistSyncStore
import com.streamify.sync.StreamifySyncEngine
import com.streamify.sync.SyncOutboxRepository
import com.streamify.sync.v5.CoreSyncBridge
import com.streamify.sync.v5.CoreSyncSource
import com.streamify.sync.v5.DataStoreSyncV5Store
import com.streamify.sync.v5.DefaultSyncSessionLifecycle
import com.streamify.sync.v5.LegacyV4DrainBarrier
import com.streamify.sync.v5.RealtimeSyncWakeupCoordinator
import com.streamify.sync.v5.SettingsSyncObserver
import com.streamify.sync.v5.StreamifySyncCoordinator
import com.streamify.sync.v5.SyncCoordinator
import com.streamify.sync.v5.SyncOutboxCoreSource
import com.streamify.sync.v5.SyncSessionLifecycle
import com.streamify.sync.v5.SyncV5Store
import com.streamify.sync.v5.SyncWriteGuard
import com.streamify.sync.v5.createPlatformSyncV5Store
import com.streamify.sync.v5.createPlatformSyncWriteGuard
import com.streamify.sync.v5.planea.BootstrapCoordinator
import com.streamify.sync.v5.planea.DeltaReplicator
import com.streamify.sync.v5.planea.EntityApplierRegistry
import com.streamify.sync.v5.planea.PlaneAStateSyncCoordinator
import com.streamify.sync.v5.planea.SyncOutboxProcessor
import com.streamify.sync.v5.planea.buildDefaultPlaneAAppliers
import com.streamify.sync.v5.planeb.InMemoryPlaybackEventStorage
import com.streamify.sync.v5.planeb.InMemorySearchHistoryStorage
import com.streamify.sync.v5.planeb.PersistentPlaybackEventStorage
import com.streamify.sync.v5.planeb.PlaybackEventPipeline
import com.streamify.sync.v5.planeb.PlaybackEventStorage
import com.streamify.sync.v5.planeb.SearchHistoryCoordinator
import com.streamify.sync.v5.planeb.SearchHistoryStorage
import com.streamify.sync.v5.planeb.WrappedSyncCoordinator
import com.streamify.sync.v5.planec.DeviceSessionRegistrar
import com.streamify.sync.v5.planec.PresenceLeaseClient
import com.streamify.sync.v5.planed.CatalogHydrationCoordinator
import com.streamify.sync.v5.planed.ClientMetadataFallbackResolver
import com.streamify.sync.v5.planed.LocalRepairBackoffStore
import com.streamify.sync.v5.planed.InMemorySongCatalogStore
import com.streamify.sync.v5.planed.RoomBackedSongCatalogStore
import com.streamify.sync.v5.planed.SongCatalogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import org.koin.dsl.module
import kotlin.time.Clock

/**
 * Constructor-injected Koin DI module for Sync v5 (Planes A–F).
 * Keeps zero global `KoinComponent` singletons in the sync layer.
 */
val syncV5Module = module {
    single<SyncWriteGuard> { createPlatformSyncWriteGuard() }
    single<SyncV5Store> {
        val ds = getOrNull<DataStoreManager>()
        if (ds != null) {
            DataStoreSyncV5Store(
                readSnapshot = { ds.getString("streamify_sync_v5_store_v1").firstOrNull() },
                writeSnapshot = { payload -> ds.putString("streamify_sync_v5_store_v1", payload) },
            )
        } else {
            createPlatformSyncV5Store()
        }
    }

    single<SupabaseRpcExecutor> { SupabaseRpcExecutor.default() }
    single { PlaneAStateSyncClient(get()) }
    single { PlaneBEventClient(get()) }
    single { PlaneCPresenceClient(get()) }
    single { PlaneDCatalogClient(get()) }
    single { PlaneFCompanionClient(get()) }
    single { PlaneGPlaylistClient(get()) }
    single { PlaneGRealtimeClient(realtimeClient = getOrNull()) }
    single { PlaneHBlendClient(executor = get()) }
    single<TasteCapsuleUploadPort> {
        BlendUploadPortAdapter(
            client = get(),
            currentUserIdProvider = { SupabaseClient.currentUser.value?.id },
            gzipCompress = { raw -> GzipCodec.compress(raw) },
        )
    }
    single<BlendOverlayPersistence> {
        val ds = getOrNull<DataStoreManager>()
        if (ds != null) {
            val overlayKey = {
                val uid = SupabaseClient.currentUser.value?.id?.takeIf { it.isNotBlank() } ?: "anon"
                "streamify_blend_overlays_v1_$uid"
            }
            DataStoreBlendOverlayPersistence(
                readSnapshot = { ds.getString(overlayKey()).firstOrNull() },
                writeSnapshot = { payload -> ds.putString(overlayKey(), payload) },
            )
        } else {
            InMemoryBlendOverlayPersistence()
        }
    }
    single {
        BlendOverlayStore(
            client = get(),
            registry = get(),
            persistence = get(),
        )
    }
    single {
        val syncEngine = get<PlaylistSyncEngine>()
        val catalogAdapter = getOrNull<CatalogPort>()
        BlendAssemblyCoordinator(
            client = get(),
            capsuleCoordinator = get(),
            overlayStore = get(),
            currentUserIdProvider = { SupabaseClient.currentUser.value?.id },
            nowEpochMsProvider = { Clock.System.now().toEpochMilliseconds() },
            bridgeFetcher =
                BlendBridgeFetcher { query ->
                    if (catalogAdapter == null || query.seedVideoId.isBlank()) {
                        return@BlendBridgeFetcher emptyList()
                    }
                    val outcome =
                        catalogAdapter.fetchTrackRadio(
                            seedTrackIds = listOf(TrackKey(query.seedVideoId)),
                            perSeed = 15,
                        )
                    val items =
                        when (outcome) {
                            is ProviderOutcome.Ok -> outcome.data
                            is ProviderOutcome.Partial -> outcome.data
                            else -> emptyList()
                        }
                    items.mapNotNull { cand ->
                        val title = cand.title.trim()
                        if (cand.videoId.length != 11 || title.isBlank() || cand.durationSeconds <= 0) {
                            return@mapNotNull null
                        }
                        ExternalBridgeTrack(
                            videoId = cand.videoId,
                            seedOwnerUserId = query.seedOwnerUserId,
                            meta =
                                TrackSeedMeta(
                                    title = title,
                                    artistName = cand.artistNames.joinToString(", ").ifBlank { "Unknown Artist" },
                                    primaryArtistId = cand.artistIds.firstOrNull()?.value,
                                    albumName = cand.albumName,
                                    durationSec = cand.durationSeconds,
                                    thumbUrl = cand.thumbnailUrl,
                                    isExplicit = cand.isExplicit,
                                ),
                        )
                    }
                },
            gzipDecompress = { gz -> GzipCodec.decompress(gz) },
            onSlateCommitted = { playlistId -> syncEngine.syncPlaylist(playlistId) },
        )
    }
    single<PlaylistRealtimeDoorbell> { KtorPlaylistRealtimeDoorbell(get()) }
    single<PlaylistSyncStore> { createPlatformPlaylistSyncStore() }
    single {
        val overlayStore = get<BlendOverlayStore>()
        val hydrator = getOrNull<CatalogHydrationCoordinator>()
        val songRepo = getOrNull<com.maxrave.domain.repository.SongRepository>()
        val hydrationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        PlaylistSyncEngine(
            client = get(),
            store = get(),
            doorbell = get(),
            deviceIdProvider = {
                getOrNull<StreamifySyncEngine>()?.getOrCreateDeviceId() ?: "kmp_device"
            },
            isReadOnlyBlend = { syncId ->
                val status = overlayStore.overlays.value[syncId]?.status
                status == "pending" || status == "active"
            },
            onHydrateMissingTracks = { trackIds ->
                if (hydrator != null && trackIds.isNotEmpty()) {
                    hydrationScope.launch {
                        val backoffsMs = longArrayOf(1_000L, 2_000L, 4_000L)
                        for (attempt in 0..backoffsMs.size) {
                            try {
                                hydrator.hydratePlaylistTracks(trackIds, songRepository = songRepo)
                                break
                            } catch (ce: kotlinx.coroutines.CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                co.touchlab.kermit.Logger.w("SyncV5Module", t) {
                                    "Playlist track hydration failed (attempt ${attempt + 1}) for ${trackIds.size} tracks"
                                }
                                if (attempt < backoffsMs.size) {
                                    kotlinx.coroutines.delay(backoffsMs[attempt])
                                }
                            }
                        }
                    }
                }
            },
            onBlendSnapshotApplied = { snapshot ->
                val pid = snapshot.playlist?.id
                if (!pid.isNullOrBlank()) {
                    overlayStore.refreshFromServer(listOf(pid))
                }
            },
        )
    }

    single<PlaybackEventStorage> {
        val ds = getOrNull<DataStoreManager>()
        if (ds != null) {
            PersistentPlaybackEventStorage(
                readSnapshot = { ds.getString("streamify_sync_v5_playback_events_v1").firstOrNull() },
                writeSnapshot = { payload -> ds.putString("streamify_sync_v5_playback_events_v1", payload) },
            )
        } else {
            InMemoryPlaybackEventStorage()
        }
    }
    single<SearchHistoryStorage> { InMemorySearchHistoryStorage() }
    single<SongCatalogStore> { RoomBackedSongCatalogStore(songRepository = getOrNull(), l1Cache = InMemorySongCatalogStore()) }

    single { PlaybackEventPipeline(get(), get()) { Clock.System.now().toEpochMilliseconds() } }
    single { SearchHistoryCoordinator(get(), get()) }
    single { WrappedSyncCoordinator(get()) }
    single { PresenceLeaseClient(get()) { Clock.System.now().toEpochMilliseconds() } }
    single { DeviceSessionRegistrar(get()) { Clock.System.now().toEpochMilliseconds() } }
    single { LocalRepairBackoffStore() }
    single {
        val httpClient = getOrNull<io.ktor.client.HttpClient>() ?: io.ktor.client.HttpClient {
            install(io.ktor.client.plugins.HttpTimeout) {
                requestTimeoutMillis = 15_000L
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 15_000L
            }
        }
        ClientMetadataFallbackResolver(
            store = get(),
            backoffStore = get(),
            nowMs = { Clock.System.now().toEpochMilliseconds() },
            saavnFetcher = ClientMetadataFallbackResolver.createSaavnFetcher(httpClient),
            fetcher = ClientMetadataFallbackResolver.createOEmbedFetcher(httpClient),
        )
    }
    single {
        CatalogHydrationCoordinator(
            store = get(),
            client = get(),
            fallbackResolver = getOrNull(),
        ) { Clock.System.now().toEpochMilliseconds() }
    }

    single { SettingsSyncObserver(get()) { getOrNull<StreamifySyncEngine>()?.getOrCreateDeviceId() ?: "kmp_device" } }

    single<CoreSyncSource?> {
        getOrNull<SyncOutboxRepository>()?.let { SyncOutboxCoreSource(it, songRepository = getOrNull()) }
    }
    single<CoreSyncBridge?> {
        val src = getOrNull<CoreSyncSource>() ?: return@single null
        CoreSyncBridge(
            coreSource = src,
            store = get(),
            deviceIdProvider = { getOrNull<StreamifySyncEngine>()?.getOrCreateDeviceId() ?: "kmp_device" },
        )
    }

    single {
        EntityApplierRegistry(
            buildDefaultPlaneAAppliers(
                songRepository = getOrNull(),
                artistRepository = getOrNull(),
                albumRepository = getOrNull(),
                playlistRepository = getOrNull(),
                podcastRepository = getOrNull(),
                localPlaylistRepository = getOrNull(),
                dataStoreManager = getOrNull(),
                settingsObserver = getOrNull(),
                songCatalogStore = getOrNull(),
                onTrackNeedsHydration = { id -> get<CatalogHydrationCoordinator>().enqueueMissingId(id) },
            )
        )
    }

    single {
        val bridge = getOrNull<CoreSyncBridge>()
        SyncOutboxProcessor(
            store = get(),
            client = get(),
            onMutationsAcked = { ids -> bridge?.onMutationsAcked(ids) },
        )
    }
    single {
        DeltaReplicator(
            store = get(),
            client = get(),
            appliers = get(),
            writeGuard = get(),
            onSidecarCatalog = { catalog -> get<CatalogHydrationCoordinator>().applySidecarCatalogJson(catalog) },
        )
    }
    single {
        BootstrapCoordinator(
            store = get(),
            client = get(),
            appliers = get(),
            writeGuard = get(),
            onSidecarCatalog = { catalog -> get<CatalogHydrationCoordinator>().applySidecarCatalogJson(catalog) },
        )
    }
    single {
        PlaneAStateSyncCoordinator(
            store = get(),
            outboxProcessor = get(),
            deltaReplicator = get(),
            bootstrapCoordinator = get(),
        )
    }

    single<SyncSessionLifecycle> {
        DefaultSyncSessionLifecycle(
            store = get(),
            writeGuard = get(),
            clearLegacyCoreOutbox = { getOrNull<CoreSyncBridge>()?.clearAll() },
        )
    }

    single { LegacyV4DrainBarrier(store = get(), coreBridge = getOrNull()) }

    single<SyncCoordinator> {
        StreamifySyncCoordinator(
            lifecycle = get(),
            store = get(),
            planeA = get(),
            playbackPipeline = get(),
            searchCoordinator = get(),
            presenceClient = get(),
            deviceRegistrar = get(),
            catalogHydrator = get(),
            coreBridge = getOrNull(),
            v4DrainBarrier = getOrNull(),
            rpcExecutor = get(),
            songRepository = getOrNull(),
            onRevokedTeardown = { SupabaseClient.clearSession() },
        )
    }

    single {
        RealtimeSyncWakeupCoordinator(
            realtimeClient = get(),
            store = get(),
            planeBClient = get(),
            triggerPlaneASync = { deviceId -> get<SyncCoordinator>().triggerPlaneASync(deviceId) },
            onTelemetryPulled = { events ->
                val ledger = getOrNull<com.streamify.telemetry.MonthlyTelemetryLedger>()
                if (ledger != null && events.isNotEmpty()) {
                    var recordedAny = false
                    for (ev in events) {
                        val ym = com.streamify.telemetry.MonthlyTelemetryLedger.yearMonthForUtc(ev.utcMs)
                        val existing = ledger.readMonth(ym)
                        if (existing.none { it.eventId == ev.eventId }) {
                            val outcome = runCatching {
                                com.streamify.telemetry.PlayOutcome.valueOf(ev.outcome)
                            }.getOrDefault(com.streamify.telemetry.PlayOutcome.COMPLETED)
                            val platform = com.streamify.telemetry.DevicePlatform.entries.firstOrNull {
                                it.name.equals(ev.platform, ignoreCase = true)
                            } ?: com.streamify.telemetry.DevicePlatform.UNKNOWN
                            val recorded = ledger.record(
                                com.streamify.telemetry.WrappedPlaybackEvent(
                                    eventId = ev.eventId,
                                    utcMs = ev.utcMs,
                                    tzOffsetMin = ev.tzOffsetMin.toShort(),
                                    deviceId = "",
                                    platform = platform,
                                    videoId = ev.videoId,
                                    sessionId = ev.eventId,
                                    sessionSeq = 0,
                                    outcome = outcome,
                                    exitReason = com.streamify.telemetry.ExitReason.UNKNOWN,
                                    listenedMs = ev.listenedMs,
                                    durationMs = ev.listenedMs,
                                    qualifiedForCore = ev.qualifiedForCore,
                                ),
                            )
                            if (recorded) recordedAny = true
                        }
                    }
                    if (recordedAny) {
                        getOrNull<com.streamify.analytics.AnalyticsInvalidationBus>()
                            ?.notifyChanged(com.streamify.analytics.AnalyticsInvalidationReason.SYNC_APPLIED)
                    }
                }
            },
        )
    }

    single { SupabaseWrappedSync }
}
