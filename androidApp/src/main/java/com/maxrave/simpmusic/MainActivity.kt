package com.maxrave.simpmusic

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.net.toUri
import androidx.core.os.LocaleListCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.eygraber.uri.toKmpUriOrNull
import com.maxrave.common.FIRST_TIME_MIGRATION
import com.maxrave.common.SELECTED_LANGUAGE
import com.maxrave.common.STATUS_DONE
import com.maxrave.common.SUPPORTED_LANGUAGE
import com.maxrave.common.SUPPORTED_LOCATION
import com.maxrave.domain.data.model.intent.GenericIntent
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.ToastType
import com.maxrave.domain.mediaservice.roles.PlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackUiEvent
import com.maxrave.domain.repository.LibrarySyncPhoneRepository
import com.maxrave.logger.Logger
import com.maxrave.media3.di.setServiceActivitySession
import com.maxrave.media3.service.SimpleMediaService
import com.maxrave.media3.session.PlaybackPreferencesCache
import com.maxrave.simpmusic.service.test.notification.NotifyWork
import com.maxrave.simpmusic.startup.BootStage
import com.maxrave.simpmusic.startup.ColdStartGate
import com.maxrave.simpmusic.startup.StartupThemeSnapshot
import com.maxrave.simpmusic.utils.ComposeResUtils
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.streamify.supabase.StreamifyAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.simpmusic.crashlytics.pushPlayerError
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// Process-wide, so a recreated activity (rotation, theme change) does not count as opening the app.
private var lastLibrarySyncAt = 0L

/** Grace for the platform's own Service.onTaskRemoved before the activity-side fallback acts. */
private const val TASK_REMOVED_FALLBACK_DELAY_MS = 300L

@Suppress("DEPRECATION")
class MainActivity : AppCompatActivity() {
    val viewModel: SharedViewModel by inject()
    private val playbackEventBus: PlaybackEventBus by inject()
    private var eventBusSubscribed = false
    val dataStoreManager: DataStoreManager by inject()
    private val librarySync: LibrarySyncPhoneRepository by inject()
    private val mediaPlayerHandler: MediaPlayerHandler by inject()
    private val preferencesCache: PlaybackPreferencesCache by inject()

    private var mBound = false
    private var shouldUnbind = false

    // Retained across disconnect (activity-scoped, overwritten on next connect) so onDestroy
    // can still reach the service for the task-removed fallback after onStop unbound us.
    private var musicService: SimpleMediaService? = null
    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
//                mediaPlayerHandler.setActivitySession(this@MainActivity, MainActivity::class.java, service)
                setServiceActivitySession(this@MainActivity, MainActivity::class.java, service)
                musicService = (service as? SimpleMediaService.MusicBinder)?.service
                Logger.w("MainActivity", "onServiceConnected: ")
                mBound = true
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Logger.w("MainActivity", "onServiceDisconnected: ")
                mBound = false
            }
        }

    private fun Intent?.isImmediateMediaOrNotificationLaunch(): Boolean {
        if (this == null) return false
        return action == Intent.ACTION_VIEW ||
            action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH ||
            getBooleanExtra("from_notification", false) ||
            getBooleanExtra("from_widget", false) ||
            data != null ||
            hasExtra(Intent.EXTRA_TEXT)
    }

    override fun onStart() {
        super.onStart()
        if (intent.isImmediateMediaOrNotificationLaunch() || ColdStartGate.isAtLeast(BootStage.INTERACTIVE_READY)) {
            startMusicService()
            // Every return to the screen asks; the pass itself runs at most once a day.
            if (!BuildConfig.CI_OFFLINE_SEED) viewModel.runSmartDownloadsIfDue()
            syncLibraryIfDue()
        }
    }

    // ponytail: a fixed 5-minute gap between app-open rounds, since a computer that is off costs a
    // LAN sweep each time; WorkManager covers the rest every 15 minutes, and "Sync now" ignores it.
    private fun syncLibraryIfDue() {
        if (BuildConfig.CI_OFFLINE_SEED) return // Tier 1: no LAN sweep in deterministic CI
        val now = SystemClock.elapsedRealtime()
        if (lastLibrarySyncAt != 0L && now - lastLibrarySyncAt < 5 * 60_000L) return
        lastLibrarySyncAt = now
        lifecycleScope.launch { librarySync.syncNow() }
    }

    override fun onStop() {
        super.onStop()
        if (shouldUnbind) {
            unbindService(serviceConnection)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Logger.d("MainActivity", "onNewIntent: $intent")
        viewModel.setIntent(
            GenericIntent(
                action = intent.action,
                data = (intent.data ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.toUri())?.toKmpUriOrNull(),
                type = intent.type,
            ),
        )
    }

    @ExperimentalFoundationApi
    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        var isReady = false
        val themeSnapshot = AtomicReference<StartupThemeSnapshot?>(null)
        val bootStartMs = SystemClock.elapsedRealtime()
        splashScreen.setKeepOnScreenCondition {
            !isReady ||
                (themeSnapshot.get() == null && (SystemClock.elapsedRealtime() - bootStartMs) < 120L)
        }

        super.onCreate(savedInstanceState)

        // Pre-warm auth KeyStore decryption and 4-key theme snapshot on IO before setContent
        // so StreamifySplashScreen starts with the persisted theme and zero main-thread I/O stalls.
        lifecycleScope.launch(Dispatchers.IO) {
            launch { StreamifyAuthManager.initAsync(applicationContext) }
            val defaultTheme = StartupThemeSnapshot.defaultForPlatform()
            val snapshot =
                runCatching {
                    val liquidGlassSeeded =
                        dataStoreManager
                            .getString(
                                com.maxrave.simpmusic.utils.StreamifyDefaultsInitializer.LIQUID_GLASS_DEFAULT_V1_KEY,
                            ).first() == DataStoreManager.TRUE
                    StartupThemeSnapshot(
                        themeMode = dataStoreManager.themeMode.first(),
                        themeColorSource = dataStoreManager.themeColorSource.first(),
                        customThemeColorHex = dataStoreManager.customThemeColor.first(),
                        enableLiquidGlass =
                            if (liquidGlassSeeded) {
                                dataStoreManager.enableLiquidGlass.first()
                            } else {
                                DataStoreManager.TRUE
                            },
                    )
                }.getOrDefault(defaultTheme)
            themeSnapshot.set(snapshot)
        }
        VersionManager.initialize()
        val immediateMediaLaunch = intent.isImmediateMediaOrNotificationLaunch()
        if (immediateMediaLaunch) {
            (application as? SimpMusicApplication)?.apply {
                ensureMediaHalInitialized()
                ensureNotificationRuntimeInitialized()
            }
            if (viewModel.recreateActivity.value || viewModel.isServiceRunning) {
                viewModel.activityRecreateDone()
            } else {
                startMusicService()
            }
        }
        Logger.d("MainActivity", "onCreate: ")
        val data = (intent?.data ?: intent?.getStringExtra(Intent.EXTRA_TEXT)?.toUri())?.toKmpUriOrNull()
        if (data != null) {
            viewModel.setIntent(
                GenericIntent(
                    action = intent.action,
                    data = data,
                    type = intent.type,
                ),
            )
        }
        Logger.d("Italy", "Key: ${Locale.ITALY.toLanguageTag()}")

        // Check if the migration has already been done or not
        lifecycleScope.launch {
            if (dataStoreManager.getString(FIRST_TIME_MIGRATION).first() != STATUS_DONE) {
                Logger.d("Locale Key", "onCreate: ${Locale.getDefault().toLanguageTag()}")
                if (SUPPORTED_LANGUAGE.codes.contains(Locale.getDefault().toLanguageTag())) {
                    Logger.d(
                        "Contains",
                        "onCreate: ${
                            SUPPORTED_LANGUAGE.codes.contains(
                                Locale.getDefault().toLanguageTag(),
                            )
                        }",
                    )
                    putString(SELECTED_LANGUAGE, Locale.getDefault().toLanguageTag())
                    if (SUPPORTED_LOCATION.items.contains(Locale.getDefault().country)) {
                        putString("location", Locale.getDefault().country)
                    } else {
                        putString("location", "US")
                    }
                } else {
                    putString(SELECTED_LANGUAGE, "en-US")
                }
                // Fetch the selected language from wherever it was stored. In this case its SharedPref
                dataStoreManager.getString(SELECTED_LANGUAGE).first()?.let {
                    Logger.d("Locale Key", "getString: $it")
                    // Set this locale using the AndroidX library that will handle the storage itself
                    val localeList = LocaleListCompat.forLanguageTags(it)
                    AppCompatDelegate.setApplicationLocales(localeList)
                    // Set the migration flag to ensure that this is executed only once
                    putString(FIRST_TIME_MIGRATION, STATUS_DONE)
                }
            }
            val currentSelectedLanguage = dataStoreManager.getString(SELECTED_LANGUAGE).first()
            if (AppCompatDelegate.getApplicationLocales().toLanguageTags() != currentSelectedLanguage) {
                Logger.d(
                    "Locale Key",
                    "onCreate: ${AppCompatDelegate.getApplicationLocales().toLanguageTags()}",
                )
                putString(SELECTED_LANGUAGE, AppCompatDelegate.getApplicationLocales().toLanguageTags())
            }
        }

        enableEdgeToEdge(
            navigationBarStyle =
                SystemBarStyle.dark(
                    scrim = Color.Transparent.toArgb(),
                ),
            statusBarStyle =
                SystemBarStyle.dark(
                    scrim = Color.Transparent.toArgb(),
                ),
        )

        // Defer service bind (for non-media cold launches), update check, download restore,
        // smart downloads, LAN sync, and WorkManager enqueueing past splash exit.
        lifecycleScope.launch(Dispatchers.IO) {
            ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }
            launch(Dispatchers.Main) {
                if (!immediateMediaLaunch) {
                    if (viewModel.recreateActivity.value || viewModel.isServiceRunning) {
                        viewModel.activityRecreateDone()
                    } else {
                        startMusicService()
                    }
                }
            }
            kotlinx.coroutines.delay(500L)
            launch(Dispatchers.Main) {
                checkForUpdate()
                viewModel.checkIsRestoring()
                if (!BuildConfig.CI_OFFLINE_SEED) viewModel.runSmartDownloadsIfDue()
                syncLibraryIfDue()
            }
            val request =
                PeriodicWorkRequestBuilder<NotifyWork>(
                    12L,
                    TimeUnit.HOURS,
                ).addTag("Artist Worker")
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).build()
            WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
                "Artist Worker",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
            // Ensure any legacy blog worker from SimpMusic RSS is cancelled
            WorkManager.getInstance(applicationContext).cancelUniqueWork("Blog RSS Worker")
        }

        setContent {
            SideEffect {
                isReady = true
            }
            val initialTheme = remember { themeSnapshot.get() ?: StartupThemeSnapshot.defaultForPlatform() }
            App(initialThemeSnapshot = initialTheme)
        }
    }

    override fun onDestroy() {
        val finishing = isFinishing
        val tasksRemaining =
            runCatching {
                applicationContext.getSystemService(ActivityManager::class.java)?.appTasks?.size
            }.getOrNull()
        val killPref = runCatching { preferencesCache.killServiceOnExit }.getOrDefault(false)
        Logger.w(
            "MainActivity",
            "ACTIVITY_DESTROY isFinishing=$finishing isChangingConfig=$isChangingConfigurations " +
                "appTasksRemaining=$tasksRemaining killPref=$killPref",
        )

        if (killPref && shouldUnbind && finishing) {
            viewModel.setServiceRunning(false)
        }
        scheduleTaskRemovedFallback(finishing)
        super.onDestroy()
        Logger.d("MainActivity", "onDestroy: ")
    }

    /**
     * OEM fallback for platforms that destroy the activity on Recents swipe without delivering
     * `Service.onTaskRemoved` (seen on FuntouchOS/OriginOS-class recents implementations; stock
     * AOSP always delivers it to started services). Gated falsifiably: finishing destroy, no
     * configuration change (rotation/fold/theme/locale excluded), service was started+bound by
     * this activity, and 300 ms later the task list is still empty. The service re-checks the
     * captured session generation, so when the platform did deliver onTaskRemoved in the grace
     * window this is a guaranteed no-op.
     */
    private fun scheduleTaskRemovedFallback(finishing: Boolean) {
        if (!finishing || isChangingConfigurations || !shouldUnbind) return
        val service = musicService ?: return
        val generationAtDestroy =
            runCatching { mediaPlayerHandler.activeSessionGeneration }.getOrDefault(0L)
        Handler(Looper.getMainLooper()).postDelayed(
            {
                val tasksEmpty =
                    runCatching {
                        applicationContext.getSystemService(ActivityManager::class.java)?.appTasks?.isEmpty() == true
                    }.getOrDefault(false)
                if (tasksEmpty) {
                    service.handleTaskRemovedFallback(generationAtDestroy)
                }
            },
            TASK_REMOVED_FALLBACK_DELAY_MS,
        )
    }

    override fun onRestart() {
        super.onRestart()
        viewModel.activityRecreate()
    }

    private fun startMusicService() {
//        mediaPlayerHandler.startMediaService(this, serviceConnection)
        com.maxrave.media3.di
            .startService(this@MainActivity, serviceConnection)
        if (!eventBusSubscribed) {
            eventBusSubscribed = true
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    playbackEventBus.uiEvents.collect { event ->
                        when (event) {
                            is PlaybackUiEvent.Error -> pushPlayerError(event.error)
                            is PlaybackUiEvent.Toast -> {
                                val type = event.type
                                viewModel.makeToast(
                                    when (type) {
                                        is ToastType.ExplicitContent -> {
                                            ComposeResUtils.getResString(ComposeResUtils.StringType.EXPLICIT_CONTENT_BLOCKED)
                                        }

                                        is ToastType.PlayerError -> {
                                            ComposeResUtils.getResString(ComposeResUtils.StringType.TIME_OUT_ERROR, type.error)
                                        }

                                        is ToastType.SponsorBlockSkip -> {
                                            ComposeResUtils.getResString(ComposeResUtils.StringType.SPONSOR_BLOCK_SKIP, type.category)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        viewModel.setServiceRunning(true)
        shouldUnbind = true
        Logger.d("Service", "Service started")
    }

    private fun checkForUpdate() {
        if (BuildConfig.CI_OFFLINE_SEED) return // Tier 1: deterministic offline boot
        viewModel.checkForUpdate()
    }

    private fun putString(
        key: String,
        value: String,
    ) {
        viewModel.putString(key, value)
    }

    private fun getString(key: String): String? = viewModel.getString(key)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        viewModel.activityRecreate()
    }
}