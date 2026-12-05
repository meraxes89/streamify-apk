package com.maxrave.simpmusic

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import android.util.Log
import androidx.work.Configuration
import androidx.work.WorkManager
import cat.ereza.customactivityoncrash.config.CaocConfig
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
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
import com.maxrave.simpmusic.utils.NetworkFirstInterceptor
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
    SingletonImageLoader.Factory {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val coldStartIoDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val dataStoreManager: DataStoreManager by inject()
    private lateinit var autoBackupScheduler: AutoBackupScheduler

    override fun onCreate() {
        super.onCreate()
        // First, so the rest of startup reaches the App log too (Settings → Developer option).
        Logger.enableFileLogging(File(filesDir, "logs").path)
        // HomeBrain segmented store root (filesDir/home-brain) — before Koin resolves brain adapters.
        com.streamify.brain.adapter.AndroidBrainSegmentWriter.install(this)
        configCrashlytics(this, BuildKonfig.sentryDsn)
        configLastfm(BuildKonfig.lastfmApiKey, BuildKonfig.lastfmSecret)
        // Before Koin: DiscordRepository is created at start and reads which login this build uses.
        configDiscord(BuildKonfig.discordClientId)
        startKoin {
            androidLogger(level = if (BuildConfig.DEBUG) Level.DEBUG else Level.ERROR)
            androidContext(this@SimpMusicApplication)
            loadAllModules(
                AppIdentity(
                    applicationId = BuildConfig.APPLICATION_ID,
                    versionName = BuildConfig.VERSION_NAME,
                    platform = "Android ${Build.VERSION.RELEASE}",
                    isDevBuild = BuildConfig.DEBUG,
                ),
            )
            loadKoinModules(viewModelModule)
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
            loadKoinModules(com.streamify.brain.di.homeBrainModule)
            loadKoinModules(com.streamify.analytics.di.analyticsModule)
        }
        com.maxrave.common.PlaybackTelemetryBridge.attach(get<com.streamify.analytics.StreamifyTelemetryMultiplexer>())
        com.streamify.media.hal.StreamifyMedia3Module.init(this)
        applicationScope.launch(coldStartIoDispatcher) {
            com.maxrave.simpmusic.utils.StreamifyDefaultsInitializer.initialize(dataStoreManager)
        }
        // provide custom configuration
        val workConfig =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.INFO)
                .build()

        // initialize WorkManager
        WorkManager.initialize(this, workConfig)

        // Initialize and start AutoBackupScheduler
        autoBackupScheduler = AutoBackupScheduler(this, dataStoreManager)
        val librarySyncScheduler = LibrarySyncScheduler(this, get<LibrarySyncPhoneRepository>())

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

        AppContext.apply {
            set(applicationContext)
        }

        // Sovereign Notifications (RFC-007): initialize runtime, health context, and WorkManager schedule
        com.streamify.notifications.AndroidNotificationContextHolder.appContext = applicationContext
        val notifStore = get<com.streamify.notifications.NotificationStore>()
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
        applicationScope.launch(coldStartIoDispatcher) {
            // Defer non-critical WAL maintenance, schedulers, and notification sync past splash exit
            // so RenderThread and ART JIT have uncontended CPU cores during cold start.
            ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }
            launch {
                get<com.streamify.analytics.PlaybackAnalyticsRecorder>().recoverPendingWal()
                runCatching {
                    get<com.streamify.telemetry.ListeningTelemetrySpine>()
                        .seedFirstSeenFromRoomIfNeeded(get())
                }
            }
            launch {
                autoBackupScheduler.observeAndSchedule()
            }
            launch {
                librarySyncScheduler.observeAndSchedule()
            }
            launch {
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
                                OkHttpClient()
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
                .build()
        return imageLoader
    }
}