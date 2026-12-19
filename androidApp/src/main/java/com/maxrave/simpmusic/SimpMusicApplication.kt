package com.maxrave.simpmusic

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import android.os.StrictMode
import android.util.Log
import androidx.work.Configuration
import androidx.work.WorkManager
import cat.ereza.customactivityoncrash.config.CaocConfig
import co.touchlab.kermit.LogcatWriter
import co.touchlab.kermit.Severity
import co.touchlab.kermit.Logger as KermitLogger
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.bitmapFactoryMaxParallelism
import coil3.compose.preferEndFirstIntrinsicSize
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import com.maxrave.common.AppIdentity
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.LibrarySyncPhoneRepository
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.di.viewModelModule
import com.maxrave.simpmusic.service.backup.AutoBackupScheduler
import com.maxrave.simpmusic.service.sync.LibrarySyncScheduler
import com.maxrave.simpmusic.startup.BootStage
import com.maxrave.simpmusic.startup.ColdStartGate
import com.maxrave.simpmusic.utils.ImageLoaderConfig
import com.maxrave.simpmusic.utils.NetworkFirstInterceptor
import com.maxrave.simpmusic.utils.applyCommonImageLoaderBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import multiplatform.network.cmptoast.AppContext
import okhttp3.OkHttpClient
import okio.FileSystem
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.logger.Level
import org.simpmusic.crashlytics.configCrashlytics
import org.simpmusic.discord.configDiscord
import org.simpmusic.lastfm.configLastfm
import java.io.File

class SimpMusicApplication :
    Application(),
    KoinComponent,
    SingletonImageLoader.Factory,
    Configuration.Provider {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val coldStartIoDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val dataStoreManager: DataStoreManager by inject()
    private val mediaHalInitialized = java.util.concurrent.atomic.AtomicBoolean(false)
    private val mediaCachesWarmed = java.util.concurrent.atomic.AtomicBoolean(false)
    private val notificationRuntimeInitialized = java.util.concurrent.atomic.AtomicBoolean(false)

    // Set only by newImageLoader(); onTrimMemory must never force-create the singleton to trim it.
    @Volatile
    private var coilImageLoader: ImageLoader? = null

    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.INFO)
                .build()

    fun ensureMediaHalInitialized() {
        if (mediaHalInitialized.compareAndSet(false, true)) {
            com.streamify.media.hal.StreamifyMedia3Module.init(this)
        }
    }

    /**
     * Pre-warms Media3 SimpleCache instances on an IO dispatcher so PLAYER_CACHE's
     * maxSongCacheSize read and SQLite cache scans never execute on the main thread.
     */
    fun ensureMediaCachesWarmedOnIo() {
        if (mediaCachesWarmed.compareAndSet(false, true)) {
            val koin = getKoin()
            koin.getOrNull<Any>(org.koin.core.qualifier.named(com.maxrave.common.Config.PLAYER_CACHE))
            koin.getOrNull<Any>(org.koin.core.qualifier.named(com.maxrave.common.Config.DOWNLOAD_CACHE))
            koin.getOrNull<Any>(org.koin.core.qualifier.named(com.maxrave.common.Config.CANVAS_CACHE))
        }
    }

    fun ensureNotificationRuntimeInitialized(): com.streamify.notifications.NotificationStore {
        val notifStore = get<com.streamify.notifications.NotificationStore>()
        if (notificationRuntimeInitialized.compareAndSet(false, true)) {
            com.streamify.notifications.AndroidNotificationContextHolder.appContext = applicationContext
            com.streamify.notifications.NotificationRuntimeRegistry.runtime =
                com.streamify.notifications.NotificationRuntime(
                    client = get<com.streamify.notifications.SignedManifestClient>(),
                    store = notifStore,
                    httpClient = get(org.koin.core.qualifier.named("notifications")),
                    deviceContextProvider = {
                        val installId = android.provider.Settings.Secure.getString(
                            contentResolver,
                            android.provider.Settings.Secure.ANDROID_ID,
                        ).orEmpty().ifBlank { "android-install" }
                        com.streamify.notifications.NotificationRuntimeConfig.buildDeviceContext(
                            installId = installId,
                            platform = "android",
                            locale = java.util.Locale.getDefault().toLanguageTag(),
                            appVersion = BuildConfig.VERSION_NAME,
                        )
                    },
                    smallIconResId = R.drawable.mono,
                )
        }
        return notifStore
    }

    override fun onCreate() {
        super.onCreate()
        // Tier 1 CI gate (ciMinified): surface main-thread disk/network and leaked
        // Closeables into logcat instead of letting them pass as silent jank/ANRs.
        // penaltyLog, not penaltyDeath, on the PR/merge path — death is nightly-only.
        // Publish the offline-CI flag where composeApp commonMain can read it
        // (its expect/actual reads this system property on Android).
        if (BuildConfig.CI_OFFLINE_SEED) {
            System.setProperty("streamify.ciOffline", "true")
        }
        if (BuildConfig.CI_FAIL_FAST) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build(),
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build(),
            )
        }
        // First, so the rest of startup reaches the App log too (Settings → Developer option).
        // Capture stays off until the user turns it on in the App log screen (#527 follow-up).
        com.maxrave.simpmusic.ui.screen.other.AppLogCapture.install(File(filesDir, "logs").path)
        // Debug builds only: mirror every log line (Debug and up) to logcat so an
        // `adb logcat` capture needs no in-app toggle. Release builds keep the
        // file writers above as the only output. No-op when not debuggable.
        if (BuildConfig.DEBUG) {
            KermitLogger.setMinSeverity(Severity.Verbose)
            KermitLogger.addLogWriter(LogcatWriter())
        }
        // HomeBrain segmented store root (filesDir/home-brain) — before Koin resolves brain adapters.
        com.streamify.brain.adapter.AndroidBrainSegmentWriter.install(this)
        configCrashlytics(this, BuildKonfig.sentryDsn)
        configLastfm(BuildKonfig.lastfmApiKey, BuildKonfig.lastfmSecret)
        // Before Koin: DiscordRepository is created at start and reads which login this build uses.
        configDiscord(BuildKonfig.discordClientId)
        // Finish startKoin with zero modules so Koin's end-of-block createEagerInstances() does not
        // instantiate 40+ createdAtStart=true core/ singletons (SimpleCache, YouTube, Spotify) on Main.
        startKoin {
            val koinVerbose = BuildConfig.DEBUG && System.getProperty("streamify.koin.debug") == "true"
            androidLogger(level = if (koinVerbose) Level.DEBUG else Level.ERROR)
            androidContext(this@SimpMusicApplication)
        }
        loadAllModules(
            AppIdentity(
                applicationId = BuildConfig.APPLICATION_ID,
                versionName = BuildConfig.VERSION_NAME,
                platform = "Android ${Build.VERSION.RELEASE}",
                isDevBuild = BuildConfig.DEBUG,
            ),
        )
        loadKoinModules(viewModelModule)
        loadKoinModules(com.maxrave.simpmusic.di.networkCoreModule)
        loadKoinModules(
            listOf(
                com.streamify.media.hal.di.mediaHalModule,
                com.streamify.lyrics.slyr.di.slyrModule,
                com.streamify.supabase.di.supabaseModule,
            ),
        )
        loadKoinModules(com.streamify.graphics.di.streamifyGraphicsModule)
        loadKoinModules(com.streamify.amazon.catalog.di.amazonCatalogModule)
        loadKoinModules(com.streamify.sync.v5.di.syncV5Module)
        loadKoinModules(com.streamify.continuity.di.continuityModule)
        loadKoinModules(com.streamify.brain.di.homeBrainModule)
        loadKoinModules(com.streamify.analytics.di.analyticsModule)
        loadKoinModules(com.maxrave.simpmusic.di.vaultIntegrationModule)
        loadKoinModules(
            org.koin.dsl.module {
                single {
                    com.maxrave.simpmusic.ui.widget.WidgetStateBridge(
                        applicationContext = applicationContext,
                        stateReader = get(),
                        processScope = get(org.koin.core.qualifier.named(com.maxrave.common.Config.PROCESS_SCOPE)),
                    )
                }
            },
        )
        registerVaultLifecycleObserver()

        // CI_FAIL_FAST (ciMinified): silent crash-restart would mask FATAL EXCEPTIONs
        // from instrumentation/logcat scans (ANDROID-1 was hidden this way). Skip it.
        if (!BuildConfig.CI_FAIL_FAST) {
            CaocConfig.Builder
            .create()
            .backgroundMode(CaocConfig.BACKGROUND_MODE_SILENT) // default: CaocConfig.BACKGROUND_MODE_SHOW_CUSTOM
            .enabled(true) // default: true
            .showErrorDetails(true) // default: true
            .showRestartButton(true) // default: true
            .errorDrawable(R.mipmap.ic_launcher_round)
            .logErrorOnRestart(false) // default: true
            .trackActivities(true) // default: false
            .minTimeBetweenCrashesMs(2000) // default: 3000 //default: bug image
            .restartActivity(MainActivity::class.java) // default: null (your app's launch activity)
            .apply()
        }

        AppContext.apply {
            set(applicationContext)
        }

        applicationScope.launch(coldStartIoDispatcher) {
            // Defer non-critical WAL maintenance, HAL/notification setup, defaults, and schedulers
            // past splash exit so RenderThread and ART JIT have uncontended CPU cores during cold start.
            ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }
            launch {
                ensureMediaCachesWarmedOnIo()
                ensureMediaHalInitialized()
            }
            launch {
                com.maxrave.simpmusic.utils.StreamifyDefaultsInitializer.initialize(dataStoreManager)
            }
            launch {
                com.maxrave.common.PlaybackTelemetryBridge.attach(
                    get<com.streamify.analytics.StreamifyTelemetryMultiplexer>(),
                )
                get<com.streamify.analytics.PlaybackAnalyticsRecorder>().recoverPendingWal()
                runCatching {
                    get<com.streamify.telemetry.ListeningTelemetrySpine>()
                        .seedFirstSeenFromRoomIfNeeded(get())
                }
            }
            launch {
                AutoBackupScheduler(this@SimpMusicApplication, dataStoreManager).observeAndSchedule()
            }
            launch {
                LibrarySyncScheduler(this@SimpMusicApplication, get<LibrarySyncPhoneRepository>()).observeAndSchedule()
            }
            launch {
                runCatching {
                    get<com.streamify.vault.bridge.VaultPlaybackQuarantineCoordinator>()
                        .performColdStartHygiene()
                }
            }
            launch {
                val notifStore = ensureNotificationRuntimeInitialized()
                val pollHours = notifStore.getPollIntervalHours()
                com.streamify.notifications.NotificationWorkScheduler.syncPeriodicSchedule(
                    this@SimpMusicApplication,
                    pollHours,
                )
                com.streamify.notifications.NotificationWorkScheduler.triggerForegroundSyncIfDue(
                    this@SimpMusicApplication,
                    System.currentTimeMillis(),
                )
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()

        Logger.w("Terminate", "Checking")
    }

    private fun registerVaultLifecycleObserver() {
        var startedCount = 0
        var isChangingConfigs = false
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit

                override fun onActivityStarted(activity: android.app.Activity) {
                    val wasBackgrounded = startedCount == 0 && !isChangingConfigs
                    startedCount++
                    isChangingConfigs = false
                    if (wasBackgrounded) {
                        runCatching { get<com.streamify.vault.api.VaultApi>().notifyAppForegrounded() }
                    }
                }

                override fun onActivityResumed(activity: android.app.Activity) = Unit

                override fun onActivityPaused(activity: android.app.Activity) = Unit

                override fun onActivityStopped(activity: android.app.Activity) {
                    isChangingConfigs = activity.isChangingConfigurations
                    startedCount = (startedCount - 1).coerceAtLeast(0)
                    if (startedCount == 0 && !isChangingConfigs) {
                        runCatching { get<com.streamify.vault.api.VaultApi>().notifyAppBackgrounded() }
                    }
                }

                override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit

                override fun onActivityDestroyed(activity: android.app.Activity) = Unit
            },
        )
    }

    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        lateinit var imageLoader: ImageLoader
        imageLoader =
            ImageLoader
                .Builder(context)
                .components {
                    add(NetworkFirstInterceptor { imageLoader })
                    add(
                        OkHttpNetworkFetcherFactory(
                            callFactory = {
                                com.maxrave.simpmusic.di.SharedOkHttpProvider.newDerivedClient {
                                    callTimeout(15L, java.util.concurrent.TimeUnit.SECONDS)
                                }
                            },
                        ),
                    )
                }.diskCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .diskCache(
                    DiskCache
                        .Builder()
                        .directory(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "image_cache")
                        .maxSizeBytes(512L * 1024 * 1024)
                        .build(),
                ).crossfade(true)
                // CrossfadePainter otherwise sizes itself as max(placeholder, image) once and keeps it,
                // so a square holder over a wide banner leaves the banner zoomed after the fade.
                .preferEndFirstIntrinsicSize(true)
                .applyCommonImageLoaderBudget(ImageLoaderConfig.ANDROID_MEMORY_CACHE_MAX_SIZE_BYTES)
                .bitmapFactoryMaxParallelism(
                    ImageLoaderConfig.bitmapFactoryMaxParallelism(
                        availableProcessors = Runtime.getRuntime().availableProcessors(),
                        isLowRamDevice =
                            getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true,
                    ),
                ).build()
        coilImageLoader = imageLoader
        return imageLoader
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val memoryCache = coilImageLoader?.memoryCache ?: return
        when {
            level >= TRIM_MEMORY_MODERATE -> memoryCache.clear()
            level >= TRIM_MEMORY_UI_HIDDEN ->
                memoryCache.trimToSize(ImageLoaderConfig.ANDROID_MEMORY_CACHE_MAX_SIZE_BYTES / 4)
            level >= TRIM_MEMORY_RUNNING_CRITICAL ->
                memoryCache.trimToSize(ImageLoaderConfig.ANDROID_MEMORY_CACHE_MAX_SIZE_BYTES / 2)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        coilImageLoader?.memoryCache?.clear()
    }
}