package com.maxrave.media3.di

import android.app.Activity
import android.content.Context
import android.content.Context.BIND_AUTO_CREATE
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MAX_BUFFER_MS
import androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MIN_BUFFER_MS
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import com.maxrave.common.Config.CANVAS_CACHE
import com.maxrave.common.Config.DOWNLOAD_CACHE
import com.maxrave.common.Config.MAIN_PLAYER
import com.maxrave.common.Config.PLAYER_CACHE
import com.maxrave.common.Config.PROCESS_SCOPE
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.MediaStreamKey
import com.maxrave.domain.data.model.network.DefaultNetworkArbitrator
import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.domain.data.model.network.NetworkTier
import com.maxrave.domain.data.model.network.PlayerRole
import com.maxrave.domain.data.model.network.TrafficClass
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.domain.extension.now
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaybackServiceStarter
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.mediaservice.version.VideoCompanionController
import com.maxrave.domain.mediaservice.version.VideoQualityPreference
import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.QualityUpgradePhase
import com.maxrave.domain.repository.SaavnCacheKeys
import com.maxrave.domain.repository.SaavnUpgradeBudgets
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.repository.UpgradeOrigin
import com.maxrave.domain.repository.UpgradeResult
import com.maxrave.logger.Logger
import com.maxrave.media3.audio.LimiterAudioProcessor
import com.maxrave.media3.cast.CastHandoffManager
import com.maxrave.media3.cast.CastPlaybackPort
import com.maxrave.media3.waveform.WaveformReader
import com.maxrave.media3.cast.CastStreamResolver
import com.maxrave.media3.video.AudioMasterClockAdapter
import com.maxrave.media3.video.SingleFlightVideoResolver
import com.maxrave.media3.video.VideoCompanionEngine
import com.maxrave.media3.exoplayer.CrossfadeExoPlayerAdapter
import com.maxrave.media3.extension.isFullyCached
import com.maxrave.media3.network.AdaptiveLoadControl
import com.maxrave.media3.network.ArbitratedDataSource
import com.maxrave.media3.network.ArbitrationInterceptor
import com.maxrave.media3.repository.CacheRepositoryImpl
import com.maxrave.media3.service.MediaSessionCallbackFactory
import com.maxrave.media3.service.SimpleMediaService
import com.maxrave.media3.service.callback.SimpleMediaSessionCallback
import com.maxrave.media3.service.download.DownloadUtils
import com.maxrave.media3.service.mediasourcefactory.LiveStreamAwareLoadErrorHandlingPolicy
import com.maxrave.media3.service.mediasourcefactory.LiveStreamDetectedException
import com.maxrave.media3.service.mediasourcefactory.MergingMediaSourceFactory
import com.maxrave.media3.service.mediasourcefactory.liveStreamDataSourceFactory
import com.maxrave.media3.session.PlaybackPreferencesCache
import com.maxrave.media3.session.PlaybackSessionHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.android.ext.koin.androidApplication
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module
import org.simpmusic.cast.initCast
import org.simpmusic.cast.wrapWithCastPlayer
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * Required repository first initialization
 */
@UnstableApi
private const val USE_COMPANION_VIDEO_ENGINE = true

private val mediaServiceModule =
    module {
        // Non-cancellable process-lived scope for caches, Cast discovery, preference hydration,
        // widgets, and bounded persistence snapshots that must survive PlaybackSession teardown.
        // Never call .cancel() on PROCESS_SCOPE.
        single<CoroutineScope>(
            qualifier = named(PROCESS_SCOPE),
        ) {
            CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        }
        single<PlaybackPreferencesCache> {
            PlaybackPreferencesCache.fromDataStore(
                dataStoreManager = get(),
                scope = get(named(PROCESS_SCOPE)),
            )
        }
        // Cache
        single<DatabaseProvider> {
            provideDatabaseProvider(androidContext())
        }
        // Player Cache
        single<SimpleCache>(qualifier = named(PLAYER_CACHE)) {
            val cacheSize: Int =
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        withTimeoutOrNull(500) {
                            get<DataStoreManager>().maxSongCacheSize.first()
                        }
                    }
                }.getOrNull() ?: 512
            provideSimpleCache(
                context = androidContext(),
                cacheName = "exoplayer",
                cacheSize = cacheSize,
                databaseProvider = get<DatabaseProvider>(),
            )
        }
        // Download Cache
        single<SimpleCache>(qualifier = named(DOWNLOAD_CACHE)) {
            provideSimpleCache(
                context = androidContext(),
                cacheName = "download",
                cacheSize = -1,
                databaseProvider = get<DatabaseProvider>(),
            )
        }
        // Spotify Canvas Cache
        single<SimpleCache>(qualifier = named(CANVAS_CACHE)) {
            provideSimpleCache(
                context = androidContext(),
                cacheName = "spotifyCanvas",
                cacheSize = -1,
                databaseProvider = get<DatabaseProvider>(),
            )
        }
        // DownloadUtils
        single<DownloadHandler> {
            DownloadUtils(
                context = androidContext(),
                playerCache = get(named(PLAYER_CACHE)),
                downloadCache = get(named(DOWNLOAD_CACHE)),
                dataStoreManager = get(),
                databaseProvider = get(),
                streamRepository = get(),
                songRepository = get(),
            )
        }

        // AudioAttributes
        single<AudioAttributes> {
            provideAudioAttributes()
        }

        single { SaavnSessionPins() }

        single<NetworkArbitrator> { DefaultNetworkArbitrator() }

        single<MergingMediaSourceFactory> {
            provideMergingMediaSource(
                androidContext(),
                get(named(DOWNLOAD_CACHE)),
                get(named(PLAYER_CACHE)),
                get(),
                get(named(PROCESS_SCOPE)),
                get(),
                sessionPins = get(),
            )
        }

        single<DefaultRenderersFactory> {
            provideRendererFactory(androidContext())
        }

        // Player exposed for MediaSession + UI (video rendering via PlayerView/PlayerSurface).
        // The adapter's ForwardingPlayer (delegating to the active ExoPlayer) is wrapped with
        // Cast support in the full build; org.simpmusic.cast no-ops back to the same instance
        // in the FOSS build, so this stays the stable session-level player either way.
        single<Player>(qualifier = named(MAIN_PLAYER)) {
            val castPort = get<CastPlaybackPort>()
            initCast(androidContext())
            wrapWithCastPlayer(androidContext(), castPort.forwardingPlayerRef)
        }

        // Reads a track's audio through the player's own resolving, cache-backed chain, so the
        // waveform costs no second download of what the player streams anyway.
        single<WaveformReader> {
            WaveformReader(
                context = androidContext(),
                dataSourceFactory =
                    ArbitratedDataSource.Factory(
                        upstream =
                            provideResolvingDataSourceFactory(
                                androidContext(),
                                provideCacheDataSource(get(named(DOWNLOAD_CACHE)), get(named(PLAYER_CACHE)), androidContext(), provideProxy(get())),
                                get(named(DOWNLOAD_CACHE)),
                                get(named(PLAYER_CACHE)),
                                get(),
                                get(),
                                get(named(PROCESS_SCOPE)),
                            ),
                        trafficClass = TrafficClass.P3_PRECACHE,
                        arbitrator = get(),
                    ),
                streamRepository = get(),
            )
        }

        single<MediaPlayerInterface> {
            CrossfadeExoPlayerAdapter(
                context = androidContext(),
                coroutineScope = get(named(PROCESS_SCOPE)),
                dataStoreManager = get(),
                mediaSourceFactory = get(),
                audioAttributes = get(),
                streamRepository = get(),
                waveformReader = get(),
                sessionPins = get(),
                cacheRepository = get(),
                commandArbiter = get<PlaybackCommandArbiter>(),
                networkArbitrator = get(),
            )
        } binds arrayOf(CastPlaybackPort::class)

        // Local ↔ Cast receiver handoff. No-op when wrapWithCastPlayer returned the plain
        // ForwardingPlayer (FOSS build or no GMS on the device). Process-scoped so Cast
        // discovery survives PlaybackSession teardown.
        single<CastHandoffManager> {
            CastHandoffManager(
                adapter = get<CastPlaybackPort>(),
                sessionPlayer = get(qualifier = named(MAIN_PLAYER)),
                resolver = CastStreamResolver(get(), get()),
                coroutineScope = get(qualifier = named(PROCESS_SCOPE)),
            ).also { it.start() }
        }

        // Single kill-switch for the two-plane silent companion video engine.
        // Flip to false to revert immediately to the legacy path with zero audio impact.
        if (USE_COMPANION_VIDEO_ENGINE) {
            single<AudioMasterClockAdapter> {
                AudioMasterClockAdapter(
                    playerProvider = { get<Player>(qualifier = named(MAIN_PLAYER)) },
                ).also { it.attach() }
            }

            single<SingleFlightVideoResolver> {
                val streamRepository = get<StreamRepository>()
                val dataStoreManager = get<DataStoreManager>()
                SingleFlightVideoResolver(
                    parentScope = get(qualifier = named(PROCESS_SCOPE)),
                    nowEpochSec = { System.currentTimeMillis() / 1_000L },
                    fetcher = { request ->
                        streamRepository.getVideoManifest(
                            dataStoreManager = dataStoreManager,
                            videoId = request.assetId,
                            skipClients = request.skipClients,
                            ageRestricted = request.ageRestricted,
                        )
                    },
                    ioDispatcher = Dispatchers.IO,
                )
            }

            single<OkHttpClient>(named(VIDEO_EXTRACTOR_OKHTTP_NAME)) {
                provideVideoOkHttpClient(proxy = getOrNull<Proxy>())
            }

            single<VideoCompanionEngine> {
                val appContext = androidContext()
                val processScope = get<CoroutineScope>(qualifier = named(PROCESS_SCOPE))
                val dataStoreManager = get<DataStoreManager>()
                val connectivityManager =
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val videoOkHttpClient = get<OkHttpClient>(named(VIDEO_EXTRACTOR_OKHTTP_NAME))
                VideoCompanionEngine(
                    context = appContext,
                    scope = processScope,
                    audioMasterClock = get<AudioMasterClockAdapter>(),
                    resolver = get<SingleFlightVideoResolver>(),
                    isBlockedByPlatform = { trackId -> LiveStreamRegistry.isLive(trackId) },
                    okHttpClient = videoOkHttpClient,
                    isMeteredProvider = { connectivityManager?.isActiveNetworkMetered == true },
                    initialQualityPreference = VideoQualityPreference.Auto,
                    onQualityPreferenceChanged = { preference ->
                        processScope.launch {
                            dataStoreManager.setVideoQuality(preference.toStorageValue())
                        }
                    },
                    onClientRejected = { assetId, clientProfile ->
                        getOrNull<(String, String?) -> Unit>(named(VIDEO_CLIENT_REFUSAL_HOOK))
                            ?.invoke(assetId, clientProfile)
                    },
                )
            } binds arrayOf(VideoCompanionController::class)
        }

        // Unidirectional bridge resolved by SimpleMediaService and implemented by
        // MediaServiceHandlerImpl in core/data (zero commonMain churn).
        single<PlaybackSessionHost> {
            get<MediaPlayerHandler>() as PlaybackSessionHost
        }

        // Builds a fresh SimpleMediaSessionCallback per PlaybackSession generation so
        // cached browse/search lists and callback coroutines reset cleanly on reopen.
        single<MediaSessionCallbackFactory> {
            MediaSessionCallbackFactory { sessionScope ->
                SimpleMediaSessionCallback(
                    androidApplication(),
                    sessionScope,
                    get<MediaPlayerHandler>(),
                    get<SearchRepository>(),
                    get<SongRepository>(),
                    get<LocalPlaylistRepository>(),
                    get<PlaylistRepository>(),
                    get<HomeRepository>(),
                    get<StreamRepository>(),
                    get<PlaybackCommandArbiter>(),
                )
            }
        }

        single<CacheRepository> {
            CacheRepositoryImpl(
                playerCache = get(named(PLAYER_CACHE)),
                downloadCache = get(named(DOWNLOAD_CACHE)),
                canvasCache = get(named(CANVAS_CACHE)),
            )
        }

        single<PlaybackServiceStarter> {
            val ctx = androidContext()
            PlaybackServiceStarter {
                val intent = Intent(ctx, SimpleMediaService::class.java)
                try {
                    ctx.startService(intent)
                } catch (_: IllegalStateException) {
                    try {
                        ContextCompat.startForegroundService(ctx, intent)
                    } catch (e: IllegalStateException) {
                        Logger.w("Service", "Cannot start SimpleMediaService from background: ${e.message}")
                    }
                }
            }
        }
    }

/** Provider a track session is pinned to (#557): written at track start, never flipped mid-track. */
internal enum class SaavnSessionProvider {
    SAAVN,
    YOUTUBE,
}

/**
 * Bounded LRU of per-session provider pins (#557). A pin is written only when a track
 * starts (or on cold resume at the first observed chunk) and guarantees every chunk of
 * that playback — including non-fast-start M4A re-opens at position 0 — resolves to the
 * same provider namespace, so Opus and AAC bytes can never mix inside one playback.
 *
 * First pin wins (#564, hardened in #573 review): [pin] never overwrites an existing
 * entry, so a position-0 re-open or a second loader thread resolving the same mediaId
 * cannot flip the provider after chunks were already served under it. A fresh playback
 * session (an adapter load or precache starting at 0) clears the entry via [clear] so a
 * repeat play re-decides; re-opens inside a load keep the pin.
 */
internal class SaavnSessionPins(
    private val maxEntries: Int = 16,
) {
    /** A pin plus the playback-epoch (ADR-027) it was written for. */
    private data class PinEntry(
        val provider: SaavnSessionProvider,
        val epoch: Long,
    )

    private val pins =
        object : LinkedHashMap<String, PinEntry>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PinEntry>): Boolean =
                size > maxEntries
        }

    // Per-mediaId epoch counters, bounded exactly like [pins] (review #576
    // class): an unbounded map would grow one entry per distinct track for
    // the process lifetime. An evicted registration reads as epoch 0, so its
    // pins simply re-decide — same contract as pin eviction.
    private val epochs =
        object : LinkedHashMap<String, Long>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean =
                size > maxEntries
        }

    @Synchronized
    private fun currentEpochLocked(mediaId: String): Long = epochs[mediaId] ?: 0L

    /**
     * Begins a new playback epoch for [mediaId] (ADR-027): bumps its counter
     * and drops any pin from the previous play, so repeat-one, stop→replay
     * and fresh loads re-decide their provider instead of inheriting a prior
     * play's pin. Called by the adapter at fresh-load/precache boundaries;
     * crossfade commits continue the precache's epoch (no bump).
     */
    // Kind of each mediaId's current epoch (ADR-030 review #5): precache-rolled
    // epochs launch upgrades as background speculation, fresh-load epochs as
    // foreground plays. Bounded alongside [epochs] by hand-trimming eldest.
    private val precacheEpochKinds = LinkedHashMap<String, Boolean>()

    @Synchronized
    fun nextEpoch(
        mediaId: String,
        isPrecache: Boolean = false,
    ): Long {
        val epoch = currentEpochLocked(mediaId) + 1L
        epochs[mediaId] = epoch
        precacheEpochKinds.remove(mediaId)
        precacheEpochKinds[mediaId] = isPrecache
        while (precacheEpochKinds.size > maxEntries) {
            precacheEpochKinds.remove(precacheEpochKinds.keys.first())
        }
        pins.remove(mediaId)
        return epoch
    }

    /** True when [mediaId]'s current epoch began as a precache load (ADR-030 #5). */
    @Synchronized
    fun isPrecacheEpoch(mediaId: String): Boolean = precacheEpochKinds[mediaId] == true

    @Synchronized
    fun pin(
        mediaId: String,
        provider: SaavnSessionProvider,
    ) {
        val epoch = currentEpochLocked(mediaId)
        val existing = pins[mediaId]
        // First-writer-wins within an epoch; a stale-epoch entry is replaced.
        if (existing == null || existing.epoch != epoch) {
            pins[mediaId] = PinEntry(provider, epoch)
        }
    }

    /** The pin for [mediaId]'s current epoch, or null when none/stale (re-decide). */
    @Synchronized
    fun pinOf(mediaId: String): SaavnSessionProvider? {
        val entry = pins[mediaId] ?: return null
        return entry.takeIf { it.epoch == currentEpochLocked(mediaId) }?.provider
    }

    /**
     * Overwrites any existing pin (#575 hot-swap): the mid-playback provider
     * handoff is the one deliberate exception to first-writer-wins, taken only
     * when the adapter promotes the upgraded player (or restores YouTube on
     * revert) — never by the resolver while chunks are being served.
     */
    @Synchronized
    fun forcePin(
        mediaId: String,
        provider: SaavnSessionProvider,
    ) {
        pins[mediaId] = PinEntry(provider, currentEpochLocked(mediaId))
    }

}

/** What track-start resolution decided (#575), split out so every branch is unit-testable. */
internal enum class SaavnTrackStartDecision {
    SERVE_SAAVN_CACHE,
    SERVE_SAAVN_ROW,
    LAUNCH_DETACHED_SERVE_YOUTUBE,
    SERVE_YOUTUBE,
}

/**
 * Zero-stall track-start decision (#575): complete Saavn bytes and a live
 * Saavn row serve direct at 0ms; any other warm YouTube presence (full,
 * partial, or a resume whose position already has bytes) launches ONE
 * detached upgrade and serves YouTube now. Downloads, premium rows Saavn
 * can never beat, and cold tracks (no player bytes at all — the cold
 * resolve below owns those) never launch; the synchronous pin written by
 * the launch dedupes repeat chunk opens within the epoch.
 */
internal fun saavnTrackStartDecision(
    completeSaavnCache: Boolean,
    liveSaavnRow: Boolean,
    hasDownloadBytes: Boolean,
    hasPlayerBytes: Boolean,
    isPremiumYouTubeRow: Boolean,
): SaavnTrackStartDecision =
    when {
        completeSaavnCache -> {
            SaavnTrackStartDecision.SERVE_SAAVN_CACHE
        }
        liveSaavnRow -> {
            SaavnTrackStartDecision.SERVE_SAAVN_ROW
        }
        hasDownloadBytes || isPremiumYouTubeRow || !hasPlayerBytes -> {
            SaavnTrackStartDecision.SERVE_YOUTUBE
        }
        else -> {
            SaavnTrackStartDecision.LAUNCH_DETACHED_SERVE_YOUTUBE
        }
    }

/** True when the device has an internet-capable network right now; unknown reads as online. */
internal fun isOnlineNow(context: Context): Boolean {
    val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
    val activeNetwork = connectivity.activeNetwork ?: return false
    val capabilities = connectivity.getNetworkCapabilities(activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/**
 * Whether a network open serves a Saavn row unbounded (ADR-024 follow-up):
 * only for a provider-native row (itag 0) while the cached-track upgrade pass
 * is on. Toggle-off keeps the legacy capped serve byte-identical.
 */
internal fun servesSaavnUncapped(
    upgradeOn: Boolean,
    itag: Int?,
): Boolean = upgradeOn && itag == 0

/**
 * Provenance guard for the plain-key legacy serve (ADR-026): while this
 * playback instance is pinned to YouTube, an itag-0 Saavn row must never be
 * served under the plain videoId key — a detached win's row insert replaces
 * the YouTube row mid-session, and serving it past the cached span would
 * write Saavn bytes into the YouTube cache namespace (byte mixing the pins
 * exist to prevent). The row is skipped and the cold resolve re-fetches a
 * YouTube stream instead; only the adapter's hot-swap may flip the pin.
 */
internal fun pinnedYouTubeMayServeRow(
    pin: SaavnSessionProvider?,
    itag: Int,
): Boolean = pin != SaavnSessionProvider.YOUTUBE || itag > 0

/**
 * The DataSpec for a Saavn *network* open: uri+key swapped, length deliberately
 * NOT capped to the resolver chunk. A capped length reports a false total to
 * CacheDataSource and the parser (media3 `CacheDataSource.open` returns the spec
 * length), so on a ~10MiB MP4 the loader hits a fake EOF mid-file and stalls/
 * retries — seconds of silence on weak networks, cured by any seek. Uncapped,
 * the parser sees the true length and a stall is a pause inside one continuous
 * stream (BitChord's passthrough for non-googlevideo opens). Cache-hit opens
 * keep their chunk cap (eviction re-check), and YouTube opens keep theirs
 * (googlevideo paces unbounded reads; bounded ranges run at line rate).
 */
@UnstableApi
internal fun DataSpec.withSaavnNetworkUriAndKey(
    key: String,
    url: String,
): DataSpec = buildUpon().setKey(key).setUri(url.toUri()).build()

/** Synthetic mediaId prefix for Streamify Vault private (decrypted local) playback. */
private const val VAULT_PRIVATE_MEDIA_ID_PREFIX = "vault_private://"

@UnstableApi
private fun provideResolvingDataSourceFactory(
    context: Context,
    cacheDataSourceFactory: CacheDataSource.Factory,
    downloadCache: SimpleCache,
    playerCache: SimpleCache,
    dataStoreManager: DataStoreManager,
    streamRepository: StreamRepository,
    coroutineScope: CoroutineScope,
    sessionPins: SaavnSessionPins = SaavnSessionPins(),
): DataSource.Factory {
    val chunkLength = 10 * 512 * 1024L
    // Striped locks serializing position-0 provider decisions per mediaId (#573
    // review): two chunk-0 opens racing (main + precache loaders) must not both
    // pass the no-pin check and re-decide concurrently.
    val trackStartLocks = Array(64) { Any() }

    fun trackStartLock(mediaId: String): Any = trackStartLocks[(mediaId.hashCode() and Int.MAX_VALUE) % trackStartLocks.size]

    fun DataSpec.withCacheKey(key: String): DataSpec = buildUpon().setKey(key).build()

    /**
     * One detached upgrade launch per session (#575): pins YouTube synchronously
     * BEFORE returning, because the fall-through serves YouTube bytes for this
     * chunk — the pin is session-scoped (the adapter clears it at the next
     * fresh load), so it is the anti-#564 guard, not a permanent verdict. The
     * detached attempt emits `SaavnUpgradeEvent` on a win (repository-owned,
     * exactly once per single-flight leader); the adapter's hot-swap is the
     * only writer allowed to flip the pin mid-track afterwards.
     */
    fun launchSaavnUpgradeDetached(
        mediaId: String,
        videoId: String,
    ) {
        // No launched-once marker (ADR-027): the synchronous pin below is the
        // dedupe — later chunk opens route by it (resolveByPin YOUTUBE) and
        // never re-enter track-start until a new epoch drops the pin.
        sessionPins.pin(mediaId, SaavnSessionProvider.YOUTUBE)
        // ADR-028: the badge authority enters RESOLVING for this instance.
        ActivePlaybackQualityState.publishFromResolver(
            mediaId = videoId,
            source = ActiveAudioSource.YOUTUBE,
            phase = QualityUpgradePhase.RESOLVING,
            verifiedBitrateBps = null,
        )
        coroutineScope.launch(Dispatchers.IO) {
            runCatching {
                streamRepository.upgradeCachedFormatForOrigin(
                    dataStoreManager,
                    videoId,
                    SaavnUpgradeBudgets.FULL_MS,
                    isOnlineNow(context),
                    origin =
                        if (sessionPins.isPrecacheEpoch(mediaId)) {
                            UpgradeOrigin.NEXT_PREFETCH
                        } else {
                            UpgradeOrigin.FOREGROUND_PLAY
                        },
                )
            }
        }
    }

    fun hasDownloadBytesAt(mediaId: String): Boolean = runCatching { downloadCache.isCached(mediaId, 0L, 1L) }.getOrDefault(false)

    /**
     * Track-start Saavn resolution (#557): returns the DataSpec to serve this chunk from,
     * or null to fall through to the legacy flow below (toggle off, cold miss, or a
     * kept-YouTube outcome whose warm cache the legacy path then serves).
     */
    fun resolveSaavnTrackStart(
        dataSpec: DataSpec,
        mediaId: String,
        videoId: String,
    ): DataSpec? {
        val upgradeOn =
            runBlocking(Dispatchers.IO) {
                dataStoreManager.jioSaavnEnabled.first() == TRUE &&
                    dataStoreManager.jioSaavnCacheUpgradeEnabled.first() == TRUE
            }
        if (!upgradeOn) return null
        val saavnKey = SaavnCacheKeys.of(mediaId)
        // 4a: complete Saavn copy on disk — provenance is in the key, no DB row needed.
        if (playerCache.isFullyCached(saavnKey, 0L)) {
            sessionPins.pin(mediaId, SaavnSessionProvider.SAAVN)
            ActivePlaybackQualityState.publishFromResolver(
                mediaId = videoId,
                source = ActiveAudioSource.SAAVN,
                phase = QualityUpgradePhase.IDLE,
                verifiedBitrateBps = null,
            )
            coroutineScope.launch(Dispatchers.IO) {
                runCatching { playerCache.removeResource(mediaId) }
            }
            Logger.i("Stream", "upgrade videoId=$videoId path=saavn_cache outcome=saavn_won waitMs=0 kbps=- key=saavn")
            return dataSpec.withCacheKey(saavnKey).subrange(dataSpec.uriPositionOffset, chunkLength)
        }
        // 4b: live Saavn row (prefetched or partially cached resume).
        val row = runBlocking(Dispatchers.IO) { streamRepository.getNewFormat(videoId).lastOrNull() }
        val saavnUrl = row?.audioUrl
        if (row != null && row.itag == 0 && !saavnUrl.isNullOrBlank() && row.expiredTime > now()) {
            val is403Url =
                runBlocking(Dispatchers.IO) {
                    streamRepository.is403Url(saavnUrl).firstOrNull() != false
                }
            if (!is403Url) {
                sessionPins.pin(mediaId, SaavnSessionProvider.SAAVN)
                ActivePlaybackQualityState.publishFromResolver(
                    mediaId = videoId,
                    source = ActiveAudioSource.SAAVN,
                    phase = QualityUpgradePhase.IDLE,
                    verifiedBitrateBps = null,
                )
                Logger.i("Stream", "upgrade videoId=$videoId path=saavn_row_prefetch outcome=saavn_won waitMs=0 kbps=${row.bitrate?.div(1000)} key=saavn")
                return dataSpec.withSaavnNetworkUriAndKey(saavnKey, saavnUrl)
            }
        }
        // 4c: warm YouTube presence — zero-stall detached launch (#575). Any
        // player-cache bytes (full or partial) now launch one detached upgrade
        // and serve YouTube immediately; a win hot-swaps mid-track via the
        // adapter. No resolution verdict gates this any more: a stored WON
        // identity takes the same detached by-id attempt inside upgradeCachedFormat,
        // and 0ms here simply never waits for its round-trip.
        val hasDownloadBytes = hasDownloadBytesAt(mediaId)
        val hasPlayerBytes =
            runCatching { playerCache.isCached(mediaId, 0L, 1L) }.getOrDefault(false)
        val isPremiumYouTubeRow =
            row != null && row.itag > 0 &&
                (row.bitrate ?: 0) >= SaavnUpgradeBudgets.PREMIUM_YOUTUBE_BITRATE_BPS
        return when (
            saavnTrackStartDecision(
                completeSaavnCache = false,
                liveSaavnRow = false,
                hasDownloadBytes = hasDownloadBytes,
                hasPlayerBytes = hasPlayerBytes,
                isPremiumYouTubeRow = isPremiumYouTubeRow,
            )
        ) {
            SaavnTrackStartDecision.LAUNCH_DETACHED_SERVE_YOUTUBE -> {
                launchSaavnUpgradeDetached(mediaId, videoId)
                Logger.i("Stream", "upgrade videoId=$videoId path=yt_cache_race outcome=detached_launched waitMs=0 kbps=- key=yt")
                null
            }
            SaavnTrackStartDecision.SERVE_YOUTUBE -> {
                // Pin the served provider whenever YouTube/download bytes are
                // about to serve (session-scoped; cleared at the next fresh
                // load) so later chunks cannot flip encoding mid-stream. A
                // cold track with no bytes stays unpinned for the cold resolve.
                if (hasPlayerBytes || hasDownloadBytes || isPremiumYouTubeRow) {
                    sessionPins.pin(mediaId, SaavnSessionProvider.YOUTUBE)
                    ActivePlaybackQualityState.publishFromResolver(
                        mediaId = videoId,
                        source =
                            if (hasDownloadBytes) {
                                ActiveAudioSource.LOCAL_DOWNLOAD
                            } else {
                                ActiveAudioSource.YOUTUBE
                            },
                        phase = QualityUpgradePhase.IDLE,
                        verifiedBitrateBps = null,
                    )
                }
                Logger.i("Stream", "upgrade videoId=$videoId path=yt_cache_race outcome=serve_youtube waitMs=0 kbps=- key=yt")
                null
            }
            // Unreachable: complete-cache and live-row already returned above.
            SaavnTrackStartDecision.SERVE_SAAVN_CACHE, SaavnTrackStartDecision.SERVE_SAAVN_ROW -> null
        }
    }

    /** Mid-track chunk for a session pinned to Saavn (#557): same namespace or a hard failure. */
    fun resolveSaavnPinnedChunk(
        dataSpec: DataSpec,
        mediaId: String,
        videoId: String,
    ): DataSpec {
        val saavnKey = SaavnCacheKeys.of(mediaId)
        if (playerCache.isCached(saavnKey, dataSpec.position, chunkLength)) {
            return dataSpec.withCacheKey(saavnKey).subrange(dataSpec.uriPositionOffset, chunkLength)
        }
        val row = runBlocking(Dispatchers.IO) { streamRepository.getNewFormat(videoId).lastOrNull() }
        val saavnUrl = row?.audioUrl
        if (row != null && row.itag == 0 && !saavnUrl.isNullOrBlank() && row.expiredTime > now()) {
            val is403Url =
                runBlocking(Dispatchers.IO) {
                    streamRepository.is403Url(saavnUrl).firstOrNull() != false
                }
            if (!is403Url) {
                return dataSpec.withSaavnNetworkUriAndKey(saavnKey, saavnUrl)
            }
        }
        val result =
            runBlocking(Dispatchers.IO) {
                streamRepository.upgradeCachedFormat(
                    dataStoreManager,
                    videoId,
                    SaavnUpgradeBudgets.FULL_MS,
                    isOnlineNow(context),
                )
            }
        return when (result) {
            is UpgradeResult.SaavnWon -> {
                ActivePlaybackQualityState.publishFromResolver(
                    mediaId = videoId,
                    source = ActiveAudioSource.SAAVN,
                    phase = QualityUpgradePhase.IDLE,
                    verifiedBitrateBps = null,
                )
                dataSpec.withSaavnNetworkUriAndKey(saavnKey, result.audioUrl)
            }
            else ->
                throw java.io.IOException("JioSaavn session refresh failed for $mediaId")
        }
    }

    /**
     * Routes a chunk by the session pin: SAAVN-pinned sessions refresh through the
     * Saavn path, YOUTUBE-pinned sessions fall through to the legacy flow, and an
     * unpinned chunk (cold resume) infers the provider from what is actually cached
     * at its position — preferring YouTube when both namespaces have bytes there,
     * since chunk 0 may already have served from the warm YouTube cache and a
     * mid-stream encoding switch would corrupt the stream (#573 review).
     */
    fun resolveByPin(
        dataSpec: DataSpec,
        mediaId: String,
        videoId: String,
    ): DataSpec? =
        when (sessionPins.pinOf(mediaId)) {
            SaavnSessionProvider.SAAVN -> {
                resolveSaavnPinnedChunk(dataSpec, mediaId, videoId)
            }
            SaavnSessionProvider.YOUTUBE -> {
                null
            }
            null -> {
                val saavnKey = SaavnCacheKeys.of(mediaId)
                // Fresh preference read (#564): the removed global flag was shared
                // across tracks, so another track's toggle state decided this one.
                val upgradeOn =
                    runBlocking(Dispatchers.IO) {
                        dataStoreManager.jioSaavnEnabled.first() == TRUE &&
                            dataStoreManager.jioSaavnCacheUpgradeEnabled.first() == TRUE
                    }
                val fullyCachedYouTube = playerCache.isFullyCached(mediaId, dataSpec.position)
                when {
                    upgradeOn &&
                        !fullyCachedYouTube &&
                        playerCache.isFullyCached(saavnKey, dataSpec.position) -> {
                        sessionPins.pin(mediaId, SaavnSessionProvider.SAAVN)
                        dataSpec.withCacheKey(saavnKey).subrange(dataSpec.uriPositionOffset, chunkLength)
                    }
                    else -> {
                        val hasBytesAtPosition =
                            fullyCachedYouTube ||
                                runCatching { playerCache.isCached(mediaId, dataSpec.position, 1L) }
                                    .getOrDefault(false)
                        // Mid-track resume trigger (#575): a cold resume (null pin,
                        // position > 0) with YouTube bytes at the landing position
                        // launches the same one detached upgrade as track start and
                        // pins YouTube synchronously before serving — same-session
                        // seeks never reach this branch (their pin already exists).
                        if (
                            upgradeOn &&
                            hasBytesAtPosition &&
                            !hasDownloadBytesAt(mediaId)
                        ) {
                            val row =
                                runBlocking(Dispatchers.IO) {
                                    streamRepository.getNewFormat(videoId).lastOrNull()
                                }
                            val isPremiumYouTubeRow =
                                row != null && row.itag > 0 &&
                                    (row.bitrate ?: 0) >= SaavnUpgradeBudgets.PREMIUM_YOUTUBE_BITRATE_BPS
                            if (!isPremiumYouTubeRow) {
                                launchSaavnUpgradeDetached(mediaId, videoId)
                                Logger.i("Stream", "upgrade videoId=$videoId path=yt_resume_race outcome=detached_launched waitMs=0 kbps=- key=yt")
                            }
                        }
                        if (fullyCachedYouTube) {
                            sessionPins.pin(mediaId, SaavnSessionProvider.YOUTUBE)
                        }
                        null
                    }
                }
            }
        }

    return ResolvingDataSource.Factory(cacheDataSourceFactory) { dataSpec ->
        val rawUri = dataSpec.uri.toString()
        val rawKey =
            rawUri.takeIf { MediaStreamKey.isTypedStreamUri(it) }
                ?: dataSpec.key
                ?: rawUri.takeIf { it.isNotBlank() }
                ?: error("No media id")
        val streamKey = MediaStreamKey.parse(rawKey)
        val mediaId = streamKey.cacheKey
        val videoId = streamKey.cleanId
        // Streamify Vault private playback: the item already points at a decrypted
        // local file (file:// uri under a synthetic vault_private:// mediaId, which
        // must never be resolved as a catalog/YouTube id). Serve it direct; the
        // "Video" merge prefix is already stripped into videoId above.
        if (videoId.startsWith(VAULT_PRIVATE_MEDIA_ID_PREFIX)) {
            return@Factory dataSpec.subrange(dataSpec.uriPositionOffset, chunkLength)
        }
        // A live broadcast reached a progressive source that was built before it was known to be
        // live; failing it is what gets the track rebuilt as HLS — see LiveStreamDetectedException.
        if (LiveStreamRegistry.isLive(videoId)) throw LiveStreamDetectedException(videoId)
        Logger.d("Stream", mediaId)
        Logger.d("Stream", streamKey.isVideo.toString())
        if (downloadCache.isFullyCached(mediaId, dataSpec.position)) {
            // Only on the first chunk: the subrange below makes the resolver run once per
            // chunk, and updateFormat is a fire-and-forget youTube.player() call with no
            // in-flight dedup, so leaving it ungated would fan out one request per 5 MiB.
            if (dataSpec.position == 0L) {
                coroutineScope.launch(Dispatchers.IO) {
                    streamRepository.updateFormat(streamKey.cleanId)
                }
            }
            Logger.d("Stream", "Downloaded $mediaId")
            return@Factory dataSpec.subrange(dataSpec.uriPositionOffset, chunkLength)
        }
        // Saavn-first upgrade (#557 phase 2): audio items only. Toggle-off, video
        // items and kept-YouTube outcomes fall through to the legacy flow below.
        val isAudioItem = !streamKey.isVideo
        if (isAudioItem) {
            try {
                val upgradedSpec =
                    if (dataSpec.position == 0L) {
                        // Serialized per mediaId (#573 review): a second chunk-0 open
                        // waits, then routes by the winner's pin instead of re-deciding.
                        synchronized(trackStartLock(mediaId)) {
                            if (sessionPins.pinOf(mediaId) == null) {
                                resolveSaavnTrackStart(dataSpec, mediaId, videoId)
                            } else {
                                // Re-open inside the same session (non-fast-start M4A,
                                // seek-to-start, retry): route by the pin (#564).
                                resolveByPin(dataSpec, mediaId, videoId)
                            }
                        }
                    } else {
                        resolveByPin(dataSpec, mediaId, videoId)
                    }
                if (upgradedSpec != null) return@Factory upgradedSpec
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("Saavn upgrade interrupted for $mediaId")
            }
        }
        if (playerCache.isFullyCached(mediaId, dataSpec.position)) {
            // See the note above: once per track, not once per chunk.
            if (dataSpec.position == 0L) {
                coroutineScope.launch(Dispatchers.IO) {
                    streamRepository.updateFormat(streamKey.cleanId)
                }
            }
            Logger.d("Stream", "Cached $mediaId")
            // Every byte is on disk right now, so CacheDataSource can serve this chunk
            // without ever reaching upstream, and the bare media id is safe as the URI.
            //
            // It is only safe for ONE chunk though. A bare id has no scheme, so
            // DefaultDataSource routes it to FileDataSource, not to OkHttp — the failure
            // is FileNotFoundException (ERROR_CODE_IO_FILE_NOT_FOUND), which Media3 lists
            // as non-retriable and which CrossfadeExoPlayerAdapter does not recover from
            // either. Meanwhile CacheDataSource.read() walks span to span inside a single
            // open() without consulting this resolver again, so an unbounded DataSpec
            // would stake the whole remaining track on a snapshot taken here: one LRU
            // eviction (precache and downloads write to playerCache concurrently) or one
            // "clear cache" tap mid-song and playback dies with no way back.
            // Capping to chunkLength forces a re-check at every chunk boundary, so a
            // cache that shrinks under us falls back to resolving a real URL.
            return@Factory dataSpec.subrange(dataSpec.uriPositionOffset, chunkLength)
        }
        var dataSpecReturn: DataSpec = dataSpec
        var resolved = false
        runBlocking(Dispatchers.IO) {
            if (streamKey.isVideo) {
                val id = streamKey.cleanId
                streamRepository.getNewFormat(id).lastOrNull()?.let {
                    val videoUrl = it.videoUrl
                    if (videoUrl != null && it.expiredTime > now()) {
                        Logger.d("Stream", videoUrl)
                        Logger.d("Stream", "Video from format")
                        val is403Url = streamRepository.is403Url(videoUrl).firstOrNull() != false
                        Logger.d("Stream", "is 403 $is403Url")
                        if (!is403Url) {
                            dataSpecReturn = dataSpec.withUri(videoUrl.toUri()).subrange(dataSpec.uriPositionOffset, chunkLength)
                            resolved = true
                            return@runBlocking
                        }
                    }
                }
                streamRepository
                    .getStream(
                        dataStoreManager,
                        id,
                        isDownloading = false,
                        isVideo = true,
                    ).lastOrNull()
                    ?.let {
                        Logger.d("Stream", it)
                        Logger.d("Stream", "Video")
                        dataSpecReturn = dataSpec.withUri(it.toUri()).subrange(dataSpec.uriPositionOffset, chunkLength)
                        resolved = true
                    }
            } else {
                // Cold-miss key adjustment (#557): with the upgrade pass on, a winning
                // Saavn row (itag 0) must serve under the saavn: namespace and pin the
                // session; toggle-off keeps the legacy plain-key serve untouched.
                val saavnUpgradeOn =
                    dataStoreManager.jioSaavnEnabled.first() == TRUE &&
                        dataStoreManager.jioSaavnCacheUpgradeEnabled.first() == TRUE
                streamRepository.getNewFormat(mediaId).lastOrNull()?.let { row ->
                    val audioUrl = row.audioUrl
                    // Strict provenance (ADR-026): a YouTube-pinned session never
                    // serves an itag-0 Saavn row under the plain key — skip the
                    // row and let the cold resolve below fetch YouTube bytes.
                    val pinnedYouTubeRowBlocked =
                        !pinnedYouTubeMayServeRow(sessionPins.pinOf(mediaId), row.itag)
                    if (pinnedYouTubeRowBlocked) {
                        Logger.d("Stream", "Pinned YouTube session ignores Saavn row for $mediaId")
                    }
                    if (!pinnedYouTubeRowBlocked && audioUrl != null && row.expiredTime > now()) {
                        Logger.d("Stream", audioUrl)
                        Logger.d("Stream", "Audio from format")
                        val is403Url = streamRepository.is403Url(audioUrl).firstOrNull() != false
                        Logger.d("Stream", "is 403 $is403Url")
                        if (!is403Url) {
                            dataSpecReturn =
                                if (servesSaavnUncapped(saavnUpgradeOn, row.itag) && sessionPins.pinOf(mediaId) != SaavnSessionProvider.YOUTUBE) {
                                    sessionPins.pin(mediaId, SaavnSessionProvider.SAAVN)
                                    dataSpec.withSaavnNetworkUriAndKey(SaavnCacheKeys.of(mediaId), audioUrl)
                                } else {
                                    // Cold YouTube serve while a detached race is still
                                    // pending (#575): pin YOUTUBE now so a later chunk
                                    // cannot read the detached Saavn row and flip
                                    // encoding mid-stream (#564). Session-scoped only.
                                    if (
                                        saavnUpgradeOn &&
                                        sessionPins.pinOf(mediaId) == null &&
                                        mediaId in streamRepository.racingVideoIds.value
                                    ) {
                                        sessionPins.pin(mediaId, SaavnSessionProvider.YOUTUBE)
                                    }
                                    dataSpec.withUri(audioUrl.toUri()).subrange(dataSpec.uriPositionOffset, chunkLength)
                                }
                            resolved = true
                            return@runBlocking
                        }
                    }
                }
                streamRepository
                    .getStream(
                        dataStoreManager,
                        mediaId,
                        isDownloading = false,
                        isVideo = false,
                    ).lastOrNull()
                    ?.let { streamedUrl ->
                        Logger.d("Stream", streamedUrl)
                        Logger.d("Stream", "Audio")
                        var servedSpec = dataSpec.withUri(streamedUrl.toUri())
                        var isSaavnWinner = false
                        var pinnedSaavnWinner = false
                        if (saavnUpgradeOn) {
                            val winnerRow = streamRepository.getNewFormat(mediaId).lastOrNull()
                            if (servesSaavnUncapped(saavnUpgradeOn, winnerRow?.itag) && sessionPins.pinOf(mediaId) != SaavnSessionProvider.YOUTUBE) {
                                sessionPins.pin(mediaId, SaavnSessionProvider.SAAVN)
                                servedSpec = servedSpec.withCacheKey(SaavnCacheKeys.of(mediaId))
                                isSaavnWinner = true
                            } else if (sessionPins.pinOf(mediaId) == SaavnSessionProvider.YOUTUBE && winnerRow?.itag == 0) {
                                // Strict provenance (ADR-026): the cold race won
                                // Saavn inside a YouTube-pinned session. Serving
                                // it under the plain key would mix encodings;
                                // fail the chunk open instead — the adapter's
                                // hot-swap promotion flips the pin and the retry
                                // then resolves through the Saavn namespace.
                                pinnedSaavnWinner = true
                            } else if (
                                sessionPins.pinOf(mediaId) == null &&
                                mediaId in streamRepository.racingVideoIds.value
                            ) {
                                // YouTube won the grace window but its race is still
                                // detached (#575): pin this session to the provider
                                // actually serving so the late Saavn row cannot flip
                                // chunks mid-track (#564). The adapter's hot-swap is
                                // the only later flip, at a player boundary.
                                sessionPins.pin(mediaId, SaavnSessionProvider.YOUTUBE)
                            }
                        }
                        if (pinnedSaavnWinner) {
                            // ADR-029 review: never strand the session — fetch a
                            // YouTube-only stream and serve that under the plain
                            // key. Only a failed fetch fails the chunk open (the
                            // loader retry re-enters here; the detached race is
                            // settled by then, so the retry is a fresh cold race).
                            val youtubeUrl =
                                streamRepository.getYouTubeStreamOnly(dataStoreManager, mediaId)
                            if (youtubeUrl != null) {
                                dataSpecReturn =
                                    dataSpec.withUri(youtubeUrl.toUri()).subrange(dataSpec.uriPositionOffset, chunkLength)
                                resolved = true
                                return@runBlocking
                            }
                            throw java.io.IOException(
                                "Pinned YouTube session resolved a Saavn winner for $mediaId and the YouTube-only fetch failed",
                            )
                        }
                        // Saavn winners open unbounded (true length to the parser);
                        // YouTube winners keep the bounded-range serve.
                        dataSpecReturn =
                            if (isSaavnWinner) {
                                servedSpec
                            } else {
                                servedSpec.subrange(dataSpec.uriPositionOffset, chunkLength)
                            }
                        resolved = true
                    }
            }
        }
        // getStream above is where a live broadcast is first recognised. Its HLS playlist URL must
        // not be read as a file, so this source fails and the track is rebuilt as HLS.
        if (LiveStreamRegistry.isLive(videoId)) throw LiveStreamDetectedException(videoId)
        if (!resolved) {
            Logger.e("Stream", "Failed to resolve stream URL for $mediaId")
            throw java.io.IOException("Failed to resolve stream URL for $mediaId")
        }
        return@Factory dataSpecReturn
    }
}

@UnstableApi
private fun provideExtractorFactory(): ExtractorsFactory =
    ExtractorsFactory {
        arrayOf(
            FlacExtractor(
                FlacExtractor.FLAG_DISABLE_ID3_METADATA,
            ),
            MatroskaExtractor(
                DefaultSubtitleParserFactory(),
            ),
            FragmentedMp4Extractor(
                DefaultSubtitleParserFactory(),
            ),
            Mp4Extractor(
                DefaultSubtitleParserFactory(),
            ),
            // Plain-container extractors: catalog streams are served as mp4/flac/mkv,
            // but Streamify Vault private files can be any user format (mp3/wav/ogg/
            // aac/avi). Sniffing is additive — these only claim bytes they recognize.
            Mp3Extractor(),
            WavExtractor(),
            OggExtractor(),
            AdtsExtractor(),
            AviExtractor(),
        )
    }

@UnstableApi
private fun provideMediaSourceFactory(
    context: Context,
    downloadCache: SimpleCache,
    playerCache: SimpleCache,
    streamRepository: StreamRepository,
    dataStoreManager: DataStoreManager,
    coroutineScope: CoroutineScope,
    sessionPins: SaavnSessionPins = SaavnSessionPins(),
): DefaultMediaSourceFactory =
    DefaultMediaSourceFactory(
        provideResolvingDataSourceFactory(
            context,
            provideCacheDataSource(
                downloadCache,
                playerCache,
                context,
                provideProxy(dataStoreManager),
            ),
            downloadCache,
            playerCache,
            dataStoreManager,
            streamRepository,
            coroutineScope,
            sessionPins = sessionPins,
        ),
        provideExtractorFactory(),
    ).setLoadErrorHandlingPolicy(LiveStreamAwareLoadErrorHandlingPolicy())

/** The proxy the user configured, for every HTTP source the player opens. */
private fun provideProxy(dataStoreManager: DataStoreManager): Proxy? =
    dataStoreManager.getJVMProxy()?.let {
        Proxy(
            when (it.type) {
                DataStoreManager.ProxyType.PROXY_TYPE_HTTP -> Proxy.Type.HTTP
                DataStoreManager.ProxyType.PROXY_TYPE_SOCKS -> Proxy.Type.SOCKS
            },
            java.net.InetSocketAddress(it.host, it.port),
        )
    }

/**
 * HLS for live broadcasts. The playlist placeholder is resolved through the same getStream every
 * other track uses, which answers with the broadcast's HLS playlist once it knows the video is live.
 */
@UnstableApi
private fun provideLiveStreamMediaSourceFactory(
    context: Context,
    streamRepository: StreamRepository,
    dataStoreManager: DataStoreManager,
): HlsMediaSource.Factory =
    HlsMediaSource.Factory(
        liveStreamDataSourceFactory(provideHttpDataSourceFactory(context, provideProxy(dataStoreManager))) { videoId ->
            runBlocking(Dispatchers.IO) {
                streamRepository
                    .getStream(
                        dataStoreManager,
                        videoId,
                        isDownloading = false,
                        isVideo = false,
                    ).lastOrNull()
            }
        },
    )

@OptIn(UnstableApi::class)
private fun provideMergingMediaSource(
    context: Context,
    downloadCache: SimpleCache,
    playerCache: SimpleCache,
    streamRepository: StreamRepository,
    coroutineScope: CoroutineScope,
    dataStoreManager: DataStoreManager,
    sessionPins: SaavnSessionPins = SaavnSessionPins(),
): MergingMediaSourceFactory =
    MergingMediaSourceFactory(
        provideMediaSourceFactory(
            context,
            downloadCache,
            playerCache,
            streamRepository,
            dataStoreManager,
            coroutineScope,
            sessionPins = sessionPins,
        ),
        provideLiveStreamMediaSourceFactory(context, streamRepository, dataStoreManager),
        context,
        downloadCache,
    )

@UnstableApi
private fun provideRendererFactory(context: Context): DefaultRenderersFactory =
    object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink =
            DefaultAudioSink
                .Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        arrayOf(LimiterAudioProcessor()),
                        SilenceSkippingAudioProcessor(
                            2_000_000,
                            (20_000 / 2_000_000).toFloat(),
                            2_000_000,
                            0,
                            256,
                        ),
                        SonicAudioProcessor(),
                    ),
                ).build()
    }

@UnstableApi
private fun provideCacheDataSource(
    downloadCache: SimpleCache,
    playerCache: SimpleCache,
    context: Context,
    proxy: Proxy? = null,
): CacheDataSource.Factory =
    CacheDataSource
        .Factory()
        .setCache(downloadCache)
        .setUpstreamDataSourceFactory(
            CacheDataSource
                .Factory()
                .setCache(playerCache)
                .setUpstreamDataSourceFactory(provideHttpDataSourceFactory(context, proxy)),
        ).setCacheWriteDataSinkFactory(null)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

/**
 * Dedicated P0 media HTTP client with its own [Dispatcher] and [ConnectionPool]
 * so background/artwork/metadata traffic cannot trigger OkHttp host limits or
 * HTTP/2 head-of-line blocking against active playback (S12 P0-2).
 */
@UnstableApi
private fun provideHttpDataSourceFactory(
    context: Context,
    proxy: Proxy?,
    arbitrator: NetworkArbitrator? = null,
    trafficClass: TrafficClass = TrafficClass.P0_ACTIVE_MEDIA,
): DataSource.Factory {
    val builder =
        OkHttpClient
            .Builder()
            .dispatcher(Dispatcher())
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(8.seconds)
            .readTimeout(12.seconds)
            .proxy(proxy)
            .addInterceptor(
                HttpLoggingInterceptor()
                    .apply {
                        level = HttpLoggingInterceptor.Level.HEADERS
                    },
            )
    if (arbitrator != null && !trafficClass.isExemptFromThrottling) {
        builder.addInterceptor(ArbitrationInterceptor(arbitrator, defaultClass = trafficClass))
    }
    return DefaultDataSource.Factory(
        context,
        OkHttpDataSource.Factory(builder.build()),
    )
}

const val VIDEO_EXTRACTOR_OKHTTP_NAME = "video_extractor_okhttp"
const val VIDEO_CLIENT_REFUSAL_HOOK = "video_client_refusal_hook"

@UnstableApi
private fun provideVideoOkHttpClient(proxy: Proxy?): OkHttpClient =
    OkHttpClient
        .Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequestsPerHost = 16
            },
        ).connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(20.seconds)
        .readTimeout(30.seconds)
        .writeTimeout(30.seconds)
        .retryOnConnectionFailure(true)
        .proxy(proxy)
        .build()

@UnstableApi
internal fun isUnmeteredNetwork(context: Context): Boolean {
    val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val activeNetwork = connectivity.activeNetwork ?: return false
    val capabilities = connectivity.getNetworkCapabilities(activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

@UnstableApi
private fun provideLoadControl(
    role: PlayerRole = PlayerRole.ACTIVE,
    tierProvider: () -> NetworkTier = { NetworkTier.STANDARD },
): LoadControl =
    AdaptiveLoadControl(
        role = role,
        tierProvider = tierProvider,
    )

@UnstableApi
private fun provideAudioAttributes(): AudioAttributes =
    AudioAttributes
        .Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

@UnstableApi
private fun provideDatabaseProvider(context: Context) = StandaloneDatabaseProvider(context)

@UnstableApi
private fun provideSimpleCache(
    context: Context,
    cacheName: String,
    cacheSize: Int = -1,
    databaseProvider: DatabaseProvider,
) = SimpleCache(
    context.filesDir.resolve(cacheName),
    when (cacheSize) {
        -1 -> NoOpCacheEvictor()
        else -> LeastRecentlyUsedCacheEvictor(cacheSize * 1024 * 1024L)
    },
    databaseProvider,
)

@OptIn(UnstableApi::class)
fun loadMediaService() {
    loadKoinModules(mediaServiceModule)
}

@OptIn(UnstableApi::class)
fun startService(
    context: Context,
    serviceConnection: ServiceConnection,
) {
    val intent = Intent(context, SimpleMediaService::class.java)
    try {
        context.startService(intent)
    } catch (e: IllegalStateException) {
        // BackgroundServiceStartNotAllowedException / ForegroundServiceStartNotAllowedException (Android 12+)
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { fgsError ->
            Logger.w("Service", "Failed to start service from background: ${fgsError.message}")
        }
    }
    runCatching {
        context.bindService(intent, serviceConnection, BIND_AUTO_CREATE)
    }.onFailure { bindError ->
        Logger.w("Service", "Failed to bind service: ${bindError.message}")
    }
    Logger.d("Service", "Service started")
}

@OptIn(UnstableApi::class)
fun stopService(context: Context) {
    context.stopService(Intent(context, SimpleMediaService::class.java))
}

@OptIn(UnstableApi::class)
fun setServiceActivitySession(
    context: Context,
    cls: Class<out Activity>,
    musicService: IBinder?,
) {
    (musicService as? SimpleMediaService.MusicBinder)?.setActivitySession(context, cls)
}