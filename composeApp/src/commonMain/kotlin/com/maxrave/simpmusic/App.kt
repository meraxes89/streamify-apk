package com.maxrave.simpmusic

import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND
import com.maxrave.common.LibraryChipType
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.data.update.UpdateSanitizer
import com.maxrave.simpmusic.data.update.UpdateStateHolder
import com.maxrave.simpmusic.data.update.resolveDeviceBinary
import com.maxrave.simpmusic.expect.Orientation
import com.maxrave.simpmusic.expect.currentOrientation
import com.maxrave.simpmusic.expect.openUrl
import com.maxrave.simpmusic.expect.ui.BindNavigationBackHandler
import com.maxrave.simpmusic.expect.ui.PlatformBackHandler
import com.maxrave.simpmusic.expect.ui.LocalWindowBackdrop
import com.maxrave.simpmusic.expect.ui.invalidateBackdropScene
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.expect.ui.shouldInvalidateBackdropForShellChange
import com.maxrave.simpmusic.expect.ui.rememberIsReducedMotionEnabled
import com.maxrave.simpmusic.ui.theme.motionSpec
import com.maxrave.simpmusic.expect.ui.rememberStartupPermissionRequester
import com.maxrave.simpmusic.expect.ui.shouldPromptStartupPermissions
import com.maxrave.simpmusic.expect.ui.shouldPromptUnknownSourcesPermission
import com.maxrave.simpmusic.extension.copy
import com.maxrave.simpmusic.ui.component.AppBottomNavigationBar
import com.maxrave.simpmusic.ui.component.AppNavigationRail
import com.maxrave.simpmusic.ui.component.DesktopSidebar
import com.maxrave.simpmusic.ui.component.LocalGlassSurfaceVisible
import com.maxrave.simpmusic.ui.component.LiquidGlassAppBottomNavigationBar
import com.maxrave.simpmusic.ui.component.LocalAppDialogOpen
import com.maxrave.simpmusic.ui.component.LocalNowPlayingOpen
import com.maxrave.simpmusic.ui.component.LocalUserStarted
import com.maxrave.simpmusic.ui.component.StreamifyUpdateDialog
import com.maxrave.simpmusic.ui.component.UpdateDockedPill
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.KeyboardArrowDown
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.home.AnalyticsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.HomeDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.NotificationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.WrappedDestination
import com.maxrave.simpmusic.ui.screen.home.TasteCalibrationScreen
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDynamicPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.MixForYouDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.player.FullscreenDestination
import com.maxrave.simpmusic.ui.navigation.destination.search.SearchDestination
import com.maxrave.simpmusic.ui.navigation.AppScreenPolicies
import com.maxrave.simpmusic.ui.navigation.graph.AppNavigationGraph
import com.streamify.motion.LocalMotionConfig
import com.streamify.motion.PlayerSheetAnchor
import com.streamify.motion.rememberPlatformIndication
import com.streamify.motion.rememberPlatformMotionConfig
import com.streamify.motion.rememberPlayerSheetState
import com.streamify.motion.swipeUpToExpand
import com.streamify.navigation.BackLayer
import com.streamify.navigation.InstallPlatformBackBridge
import com.streamify.navigation.LocalBackCoordinator
import com.streamify.navigation.LocalFallbackBackHandler
import com.streamify.navigation.LocalNavigationSeedStore
import com.streamify.navigation.LocalStreamifyNavigator
import com.streamify.navigation.rememberBackPriorityCoordinator
import com.streamify.navigation.rememberChromePolicy
import com.streamify.navigation.rememberStreamifyNavigator
import com.streamify.navigation.navigateTopLevelTab
import com.streamify.navigation.settlePredictiveRelease
import com.maxrave.simpmusic.ui.screen.MiniPlayer
import com.maxrave.simpmusic.expect.ui.rememberPlatformContext
import com.maxrave.simpmusic.ui.screen.login.GoogleOnboardingAuthScreen
import com.maxrave.simpmusic.ui.screen.other.AppLogCapture
import com.maxrave.simpmusic.ui.screen.other.StreamifySplashScreen
import com.streamify.supabase.AuthState
import com.streamify.supabase.StreamifyAuthManager
import com.maxrave.simpmusic.ui.screen.player.LandscapePlayerPanel
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerArtworkHandoff
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerSheetContainer
import com.maxrave.simpmusic.ui.screen.player.LocalPlayerSheetState
import com.maxrave.simpmusic.ui.screen.player.NowPlayingScreen
import com.maxrave.simpmusic.ui.screen.player.NowPlayingScreenContent
import com.maxrave.simpmusic.ui.screen.player.PlayerArtworkHandoff
import com.maxrave.simpmusic.ui.screen.player.PlayerBottomSheet
import com.maxrave.simpmusic.ui.screen.player.PlayerSheetContainerState
import com.maxrave.simpmusic.ui.screen.player.PlayerSheetMotion
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.maxrave.simpmusic.startup.BootStage
import com.maxrave.simpmusic.startup.ColdStartGate
import com.maxrave.simpmusic.startup.LocalColdStartInteractiveReady
import com.maxrave.simpmusic.startup.StartupThemeSnapshot
import com.maxrave.simpmusic.ui.theme.AppTheme
import com.maxrave.simpmusic.ui.theme.THEME_COLOR_ALBUM_ART
import com.maxrave.simpmusic.ui.theme.rememberArtworkSeedColor
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.LocalPlaybackActive
import com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController
import com.maxrave.simpmusic.ui.theme.SovereignGraphicsFrameMonitor
import com.maxrave.simpmusic.ui.theme.sovereignFrameTiming
import com.maxrave.simpmusic.ui.theme.toAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.ForceDarkContent
import com.maxrave.simpmusic.ui.theme.desktopPanelDark
import com.maxrave.simpmusic.ui.theme.desktopWindowDark
import com.maxrave.simpmusic.ui.theme.desktopWindowLight
import com.maxrave.simpmusic.ui.theme.fontFamily
import com.maxrave.simpmusic.ui.theme.parseThemeColorHex
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.utils.isAppLinkAvailable
import com.maxrave.simpmusic.utils.libraryTabOf
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import com.maxrave.simpmusic.expect.ui.isSovereignFrostedBlurAllowed
import com.maxrave.simpmusic.ui.component.menu.GlassBackdropHost
import com.maxrave.simpmusic.ui.component.menu.IosMenuOverlayController
import com.maxrave.simpmusic.ui.component.menu.IosMenuOverlayHost
import com.maxrave.simpmusic.ui.component.menu.LocalMenuOriginRegistry
import com.maxrave.simpmusic.ui.component.menu.LocalMenuOverlayController
import com.maxrave.simpmusic.ui.component.menu.MenuOriginRegistry
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.cancel
import simpmusic.composeapp.generated.resources.do_not_show_again
import simpmusic.composeapp.generated.resources.download
import simpmusic.composeapp.generated.resources.good_night
import simpmusic.composeapp.generated.resources.notification
import simpmusic.composeapp.generated.resources.settings
import simpmusic.composeapp.generated.resources.sleep_timer_off
import simpmusic.composeapp.generated.resources.this_app_needs_to_access_your_notification
import simpmusic.composeapp.generated.resources.this_link_is_not_supported
import simpmusic.composeapp.generated.resources.unknown
import simpmusic.composeapp.generated.resources.update_available
import simpmusic.composeapp.generated.resources.update_message
import simpmusic.composeapp.generated.resources.yes
import kotlin.time.ExperimentalTime

internal fun shouldShowTasteCalibrationGate(
    isAuthenticated: Boolean,
    isEntranceBlocking: Boolean,
    hasCompletedTasteCalibration: Boolean?,
    hasDismissedThisSession: Boolean,
): Boolean =
    isAuthenticated &&
        !isEntranceBlocking &&
        hasCompletedTasteCalibration == false &&
        !hasDismissedThisSession
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalTime::class,
    ExperimentalFoundationApi::class,
)
@Composable
fun App(
    viewModel: SharedViewModel? = null,
    showDesktopNotificationPermissionDialog: Boolean = false,
    onDismissDesktopNotificationPermissionDialog: (doNotShowAgain: Boolean) -> Unit = {},
    onOpenDesktopNotificationSettings: (doNotShowAgain: Boolean) -> Unit = {},
    initialThemeSnapshot: StartupThemeSnapshot = StartupThemeSnapshot.defaultForPlatform(),
) {
    val platformContext = rememberPlatformContext()
    var isSplashVisible by rememberSaveable {
        mutableStateOf(true)
    }
    val bootStage by ColdStartGate.stage.collectAsStateWithLifecycle()
    val streamifyAuthState by StreamifyAuthManager.authState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        ColdStartGate.advanceTo(BootStage.SPLASH_ACTIVE)
        // Safety ceiling: StreamifySplashScreen.onEntranceSettled normally advances earlier.
        delay(840L)
        ColdStartGate.advanceTo(BootStage.SPLASH_PREMOUNT_SHELL)
    }

    LaunchedEffect(platformContext) {
        val koin = org.koin.mp.KoinPlatform.getKoin()
        val sduiDiagnostics = koin.getOrNull<com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector>()
        val sduiPreloader = koin.getOrNull<com.streamify.sdui.core.bundle.SduiPreloader>()
        val sduiBundleStore = koin.getOrNull<com.streamify.sdui.core.bundle.SduiBundleStore>()
        val sduiCoordinator = koin.getOrNull<com.streamify.sdui.SduiScreenCoordinator>()
        val sharedSduiHttpClient =
            koin.getOrNull<io.ktor.client.HttpClient>(
                org.koin.core.qualifier.named("sdui"),
            )

        // Fast parallel cold-path on IO: auth pre-warm, HomeBrain/TierGovernor singletons,
        // and local SDUI cold boot do not block each other or contend on Default during splash morphs.
        val coldWarmupDispatcher = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)
        launch(kotlinx.coroutines.Dispatchers.IO) {
            StreamifyAuthManager.initAsync(platformContext)
        }
        launch(coldWarmupDispatcher) {
            koin.getOrNull<com.streamify.graphics.governor.TierGovernor>()
        }
        launch(coldWarmupDispatcher) {
            koin.getOrNull<com.streamify.brain.api.HomeBrain>()
        }
        val ciOffline = com.maxrave.simpmusic.expect.ciOfflineEnabled()
        if (sduiPreloader != null && !com.maxrave.simpmusic.expect.CiOfflinePolicy.skipSduiNetwork(ciOffline)) {
            launch(kotlinx.coroutines.Dispatchers.Default) {
                sduiPreloader.coldBoot(com.streamify.sdui.SduiRuntimeConfig.DEFAULT_SOURCES)
                sduiCoordinator?.ensureLoaded(com.streamify.sdui.SduiRuntimeConfig.HOME_SCREEN_ID)
            }
        }

        // Defer non-visual network refreshes and audio/diagnostics setup until after splash settles.
        ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }

        launch(kotlinx.coroutines.Dispatchers.IO) {
            com.streamify.lyrics.slyr.BluetoothLatencyTracker.init(platformContext)
        }
        if (!com.maxrave.simpmusic.expect.CiOfflinePolicy.skipGreetingSync(ciOffline)) {
            launch(kotlinx.coroutines.Dispatchers.IO) {
                com.maxrave.simpmusic.data.RemoteGreetingManager.syncRemoteConfig(sharedSduiHttpClient)
            }
        }
        sduiDiagnostics?.startPump(this)
        if (sduiPreloader != null && !com.maxrave.simpmusic.expect.CiOfflinePolicy.skipSduiNetwork(ciOffline)) {
            launch(kotlinx.coroutines.Dispatchers.Default) {
                val etags = buildMap {
                    for (src in com.streamify.sdui.SduiRuntimeConfig.DEFAULT_SOURCES) {
                        val tag = sduiBundleStore?.cachedEtag(src.screenId)
                        if (tag != null) put(src.screenId, tag)
                    }
                }
                sduiPreloader.warmRefresh(com.streamify.sdui.SduiRuntimeConfig.DEFAULT_SOURCES, etags)
                sduiCoordinator?.loadScreen(
                    com.streamify.sdui.SduiRuntimeConfig.HOME_SCREEN_ID,
                    allowHotSwap = false,
                )
                // Idle-prefetch secondary SDUI screens 3s post-startup without blocking launch.
                kotlinx.coroutines.delay(3_000L)
                val idleSources = com.streamify.sdui.SduiRuntimeConfig.IDLE_SOURCES
                if (idleSources.isNotEmpty()) {
                    val idleEtags = buildMap {
                        for (src in idleSources) {
                            val tag = sduiBundleStore?.cachedEtag(src.screenId)
                            if (tag != null) put(src.screenId, tag)
                        }
                    }
                    sduiPreloader.warmRefresh(idleSources, idleEtags)
                }
            }
        }
    }

    val isEntranceBlocking = isSplashVisible || streamifyAuthState is AuthState.Loading
    var isShellMountReady by remember { mutableStateOf(false) }
    LaunchedEffect(bootStage) {
        if (bootStage.ordinal >= BootStage.SPLASH_PREMOUNT_SHELL.ordinal && !isShellMountReady) {
            // Yield 1 vsync frame so the splash fade/transition settles before MainAppContent subcomposes.
            androidx.compose.runtime.withFrameNanos { }
            isShellMountReady = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (isShellMountReady && bootStage.ordinal >= BootStage.SPLASH_PREMOUNT_SHELL.ordinal) {
            MainAppContent(
                viewModel = viewModel ?: koinInject(),
                platformContext = platformContext,
                bootStage = bootStage,
                streamifyAuthState = streamifyAuthState,
                isSplashVisible = isSplashVisible,
                showDesktopNotificationPermissionDialog = showDesktopNotificationPermissionDialog,
                onDismissDesktopNotificationPermissionDialog = onDismissDesktopNotificationPermissionDialog,
                onOpenDesktopNotificationSettings = onOpenDesktopNotificationSettings,
                initialThemeSnapshot = initialThemeSnapshot,
            )
        }

        val splashReduceMotion = rememberIsReducedMotionEnabled()
        AnimatedVisibility(
            visible = isEntranceBlocking,
            enter = EnterTransition.None,
            exit = fadeOut(
                animationSpec = if (splashReduceMotion) androidx.compose.animation.core.snap() else tween(250),
            ),
        ) {
            AppTheme(
                themeMode = initialThemeSnapshot.themeMode,
                themeColorSource = initialThemeSnapshot.themeColorSource,
                customThemeColor = parseThemeColorHex(initialThemeSnapshot.customThemeColorHex),
                sovereignGraphicsBeta = false,
            ) {
                StreamifySplashScreen(
                    onDismiss = {
                        ColdStartGate.advanceTo(BootStage.SPLASH_PREMOUNT_SHELL)
                        isSplashVisible = false
                    },
                    onEntranceSettled = {
                        ColdStartGate.advanceTo(BootStage.SPLASH_PREMOUNT_SHELL)
                    },
                    isAuthLoading = streamifyAuthState is AuthState.Loading,
                )
            }
        }
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalTime::class,
    ExperimentalFoundationApi::class,
)
@Composable
private fun MainAppContent(
    viewModel: SharedViewModel,
    platformContext: Any?,
    bootStage: BootStage,
    streamifyAuthState: AuthState,
    isSplashVisible: Boolean,
    showDesktopNotificationPermissionDialog: Boolean,
    onDismissDesktopNotificationPermissionDialog: (doNotShowAgain: Boolean) -> Unit,
    onOpenDesktopNotificationSettings: (doNotShowAgain: Boolean) -> Unit,
    initialThemeSnapshot: StartupThemeSnapshot,
) {
    val windowSize = currentWindowAdaptiveInfo().windowSizeClass
    val navController = rememberNavController()
    // Publish the root controller for instrumented emulator tests
    // (AppNavControllerHolder); production code never reads it back.
    androidx.compose.runtime.SideEffect {
        com.maxrave.simpmusic.ui.navigation.AppNavControllerHolder.current = navController
    }
    androidx.compose.runtime.DisposableEffect(navController) {
        onDispose {
            val holder = com.maxrave.simpmusic.ui.navigation.AppNavControllerHolder
            if (holder.current === navController) holder.current = null
        }
    }
    val navigator = rememberStreamifyNavigator(navController)
    val seedStore = LocalNavigationSeedStore.current
    BindNavigationBackHandler(navController)
    val isDesktopShell = getPlatform() == Platform.Desktop

    val sleepTimerState by viewModel.sleepTimerState.collectAsStateWithLifecycle()
    val nowPlayingData by viewModel.nowPlayingState.collectAsStateWithLifecycle()
    val playbackSurface by viewModel.playbackSurface.collectAsStateWithLifecycle()
    val isConnectSheetVisible by viewModel.isConnectSheetVisible.collectAsStateWithLifecycle()
    val castState by viewModel.castState.collectAsStateWithLifecycle()
    val updateData by viewModel.updateResponse.collectAsStateWithLifecycle()
    val intent by viewModel.intent.collectAsStateWithLifecycle()
    val intentSeq by viewModel.intentSeq.collectAsStateWithLifecycle()
    val showNotificationPermissionDialog by viewModel.showNotificationPermissionDialog.collectAsStateWithLifecycle()

    val isLiquidGlassEnabled by viewModel.getEnableLiquidGlass().collectAsStateWithLifecycle(initialThemeSnapshot.enableLiquidGlass)
    val collabViewModel: com.maxrave.simpmusic.viewModel.PlaylistCollaborationViewModel = koinViewModel()
    val collabUiState by collabViewModel.uiState.collectAsStateWithLifecycle()
    val blendState by collabViewModel.blendState.collectAsStateWithLifecycle()
    var activeJoinDeepLink by rememberSaveable(
        stateSaver =
            androidx.compose.runtime.saveable.Saver(
                save = { link -> link?.let { listOf(it.playlistId, it.rawToken, it.isBlendLink.toString()) } },
                restore = { saved ->
                    if (saved.size >= 2) {
                        com.maxrave.simpmusic.utils.PlaylistJoinDeepLink(
                            playlistId = saved[0],
                            rawToken = saved[1],
                            isBlendLink = saved.getOrNull(2)?.toBooleanStrictOrNull() ?: false,
                        )
                    } else {
                        null
                    }
                },
            ),
    ) { mutableStateOf<com.maxrave.simpmusic.utils.PlaylistJoinDeepLink?>(null) }
    val sovereignGraphicsBetaController: SovereignGraphicsBetaController = koinInject()
    LaunchedEffect(sovereignGraphicsBetaController) {
        sovereignGraphicsBetaController.observeDataStore()
    }
    // App-log capture is off by default and self-expires after 1 hour (#527 follow-up):
    // restore any still-valid persisted deadline at startup, then flip the gate off at expiry.
    val dataStoreManager: DataStoreManager = koinInject()
    val appLogCaptureDeadline by AppLogCapture.enabledUntilMs.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        AppLogCapture.restoreFrom(dataStoreManager)
    }
    LaunchedEffect(appLogCaptureDeadline) {
        val deadline = appLogCaptureDeadline
        if (deadline > 0L) {
            val remaining = deadline - AppLogCapture.nowMs()
            if (remaining > 0L) delay(remaining)
            AppLogCapture.expireIfDue()
        }
    }
    val isSovereignGraphicsBeta by sovereignGraphicsBetaController.sovereignGraphicsBeta.collectAsStateWithLifecycle(true)
    val reduceMotion = rememberIsReducedMotionEnabled()
    // Analytics only makes sense with local tracking on, so its tab follows that setting (enabled by default).
    val isLocalTrackingEnabled by viewModel.getLocalTrackingEnabled().collectAsStateWithLifecycle(DataStoreManager.TRUE)
    val showAnalyticsTab = isLocalTrackingEnabled != DataStoreManager.FALSE
    // Mix for you comes from the signed-in YouTube account, so its tab follows the session — the
    // same condition that used to hide the chip inside Library.
    val isYouTubeLoggedIn by viewModel.getYouTubeLoggedIn().collectAsStateWithLifecycle(DataStoreManager.FALSE)
    val showMixForYouTab = isYouTubeLoggedIn == TRUE

    val themeMode by viewModel.getThemeMode().collectAsStateWithLifecycle(initialThemeSnapshot.themeMode)
    val themeColorSource by viewModel.getThemeColorSource().collectAsStateWithLifecycle(initialThemeSnapshot.themeColorSource)
    val customThemeColorHex by viewModel.getCustomThemeColor().collectAsStateWithLifecycle(initialThemeSnapshot.customThemeColorHex)
    val isOfficialBuild by viewModel.isOfficialBuild.collectAsStateWithLifecycle()
    // MiniPlayer visibility: derived, never stored.
    //
    // This used to be a rememberSaveable Boolean written by a LaunchedEffect. Two things went
    // wrong with that. The effect only runs AFTER the first composition, so the first frame drew
    // whatever the initial value said — and rememberSaveable RESTORES a previously saved value,
    // so flipping that initial value from true to false changed nothing on a process that had
    // already saved true. The bar therefore showed, hid, and showed again on every start.
    //
    // Reading it straight from nowPlayingData removes both failure modes: there is no first-frame
    // guess to be wrong, and no saved copy to disagree with the source.
    val isShowMiniPlayer by remember {
        derivedStateOf {
            val item = nowPlayingData?.mediaItem
            (item != null && item != GenericMediaItem.EMPTY) ||
                ((playbackSurface.isRemoteControlling || playbackSurface.isDormant) && playbackSurface.remoteTrack != null)
        }
    }

    // Now playing screen
    var isShowNowPlaylistScreen by rememberSaveable {
        mutableStateOf(false)
    }

    // Fullscreen
    var isInFullscreen by rememberSaveable {
        mutableStateOf(false)
    }

    var shouldShowUpdateDialog by rememberSaveable {
        mutableStateOf(false)
    }

    val autoInstallCountdownSeconds by viewModel.autoInstallCountdownSeconds.collectAsStateWithLifecycle()

    var hasSkippedUpdateDialog by rememberSaveable {
        mutableStateOf(false)
    }

    val brainConfigSource: DataStoreBrainConfigSource = koinInject()
    val hasCompletedTasteCalibration by brainConfigSource.hasCompletedCalibration.collectAsStateWithLifecycle(initialValue = null)
    var hasDismissedTasteCalibration by rememberSaveable {
        mutableStateOf(false)
    }
    val isEntranceBlocking = isSplashVisible || streamifyAuthState is AuthState.Loading
    val needsTasteCalibration = shouldShowTasteCalibrationGate(
        isAuthenticated = streamifyAuthState is AuthState.Authenticated,
        isEntranceBlocking = isEntranceBlocking,
        hasCompletedTasteCalibration = hasCompletedTasteCalibration,
        hasDismissedThisSession = hasDismissedTasteCalibration,
    )

    val startupPermissionRequester = rememberStartupPermissionRequester()
    var hasCheckedStartupPermissions by rememberSaveable {
        mutableStateOf(false)
    }
    var showUnknownSourcesDialog by rememberSaveable {
        mutableStateOf(false)
    }
    var hasCheckedUnknownSources by rememberSaveable {
        mutableStateOf(false)
    }
    LaunchedEffect(isEntranceBlocking) {
        if (shouldPromptStartupPermissions(
                isEntranceBlocking = isEntranceBlocking,
                hasAllPermissions = startupPermissionRequester.hasAllRequiredPermissions(),
                doNotAskAgain = false,
                alreadyCheckedThisSession = hasCheckedStartupPermissions,
            )
        ) {
            hasCheckedStartupPermissions = true
            viewModel.showNotificationPermissionDialog()
        } else if (!isEntranceBlocking) {
            hasCheckedStartupPermissions = true
        }
    }
    LaunchedEffect(
        isEntranceBlocking,
        showNotificationPermissionDialog,
        showDesktopNotificationPermissionDialog,
        shouldShowUpdateDialog,
        autoInstallCountdownSeconds,
    ) {
        val otherDialogOpen =
            showNotificationPermissionDialog ||
                showDesktopNotificationPermissionDialog ||
                shouldShowUpdateDialog ||
                autoInstallCountdownSeconds != null
        if (shouldPromptUnknownSourcesPermission(
                isEntranceBlocking = isEntranceBlocking,
                otherDialogOpen = otherDialogOpen,
                needsPermission = startupPermissionRequester.needsUnknownSourcesPermission(),
                doNotAskAgain = false,
                alreadyCheckedThisSession = hasCheckedUnknownSources,
            )
        ) {
            hasCheckedUnknownSources = true
            showUnknownSourcesDialog = true
        } else if (!isEntranceBlocking && !otherDialogOpen) {
            hasCheckedUnknownSources = true
        }
    }

    // Every dialog this file raises on its own, plus blocking entrance animations.
    // Child screens (HomeScreen) wait until none is up; see LocalAppDialogOpen.
    val appDialogOpen =
        isEntranceBlocking ||
            needsTasteCalibration ||
            (streamifyAuthState is AuthState.Authenticated && hasCompletedTasteCalibration == null) ||
            sleepTimerState.isDone ||
            autoInstallCountdownSeconds != null ||
            shouldShowUpdateDialog ||
            showNotificationPermissionDialog ||
            showDesktopNotificationPermissionDialog ||
            showUnknownSourcesDialog ||
            isShowNowPlaylistScreen

    // Set by the first press or wheel scroll anywhere in the app this launch, or by opening Now
    // Playing. A launch banner that has not had its turn yet then waits for a later launch.
    var userStarted by remember {
        mutableStateOf(false)
    }
    LaunchedEffect(isShowNowPlaylistScreen) {
        if (isShowNowPlaylistScreen) userStarted = true
    }

    val menuOriginRegistry = remember { MenuOriginRegistry() }
    val menuOverlayController = remember { IosMenuOverlayController() }

    LaunchedEffect(intent, intentSeq, streamifyAuthState) {
        val intent = intent ?: return@LaunchedEffect
        val data = intent.data
        Logger.d("MainActivity", "onCreate: $data")
        if (data != null) {
            if (data.scheme == "streamify" && data.host == "callback") {
                // Supabase web OAuth callback (e.g. Google Sign-In fallback on Vivo or non-GMS devices):
                // Dispatch to StreamifyAuthManager's own SupervisorJob scope BEFORE clearing intent,
                // because setIntent(null) recomposes LaunchedEffect(intent, ...) and would cancel
                // an inline suspend handleAuthCallback() mid-exchange.
                val uriString = data.toString()
                Logger.d("MainActivity", "Streamify auth callback: $uriString")
                viewModel.setIntent(null)
                StreamifyAuthManager.submitAuthCallback(uriString, platformContext)
            } else if (data.scheme == "wordbyword" && data.host == "lastfm-auth") {
                // Last.fm sends the user back here after they approve access, carrying the request
                // token: wordbyword://lastfm-auth?token=xxx. The callback is fixed on the API
                // account, which is why the scheme is not "simpmusic".
                val token = data.getQueryParameter("token")
                Logger.d("MainActivity", "Last.fm callback, token present: ${!token.isNullOrEmpty()}")
                viewModel.setIntent(null)
                // Deliberately no navigation: the login screen is almost certainly already open —
                // the browser was opened from it — and navigating would stack a second copy on top
                // of it. The token is handed straight to the shared view model, and the screen
                // closes itself when it sees a session key appear.
                token?.let { viewModel.completeLastfmLogin(it) }
            } else if (data.scheme == "simpmusic" && data.host == "discord-auth") {
                // Discord sends the user back here after they approve SimpMusic (Full builds):
                // simpmusic://discord-auth?code=…&state=…. No navigation, as with Last.fm: the login
                // screen is already open and closes itself once the login is stored.
                Logger.d("MainActivity", "Discord callback, code present: ${!data.getQueryParameter("code").isNullOrEmpty()}")
                viewModel.setIntent(null)
                viewModel.completeDiscordLogin(data.toString())
            } else if (com.maxrave.simpmusic.utils.parsePlaylistJoinDeepLink(data.toString()) != null) {
                val joinLink = com.maxrave.simpmusic.utils.parsePlaylistJoinDeepLink(data.toString())!!
                activeJoinDeepLink = joinLink
                viewModel.setIntent(null)
                collabViewModel.handleIncomingJoinLink(
                    deepLink = joinLink,
                    isAuthenticated = streamifyAuthState is AuthState.Authenticated,
                )
            } else if (streamifyAuthState !is AuthState.Authenticated) {
                // Defer navigation deep links until AppNavigationGraph is mounted.
                return@LaunchedEffect
            } else if (data.scheme == "simpmusic" && data.host == "notification") {
                viewModel.setIntent(null)
                navController.navigate(
                    NotificationDestination,
                )
            } else if (data.host == "simpmusic.org" || data.scheme == "simpmusic") {
                // https://simpmusic.org/app/watch?v=VIDEO_ID
                // https://simpmusic.org/app/playlist?list=PLAYLIST_ID
                // https://simpmusic.org/app/channel/CHANNEL_ID
                // simpmusic://watch?v=VIDEO_ID  (host="watch", no path)
                // simpmusic://playlist?list=PLAYLIST_ID
                // simpmusic://channel/CHANNEL_ID
                val segments = data.pathSegments
                // For simpmusic.org: segments = ["app", "watch"] → appPath = segments[1]
                // For simpmusic://: host IS the appPath (e.g. host="watch"), segments = []
                val appPath =
                    if (data.scheme == "simpmusic") {
                        data.host
                    } else {
                        segments.getOrNull(1)
                    }
                Logger.d("MainActivity", "simpmusic.org deep link, appPath: $appPath")
                // A path added to the when below must also go into APP_LINK_PATHS in AppLinks.kt.
                // Some screens exist only with local tracking on or while signed in to YouTube; see
                // isAppLinkAvailable. Read before setIntent(null): clearing the intent changes this
                // effect's key, and the next frame cancels the effect wherever it is suspended, which
                // would lose a navigation waiting on these reads.
                val localTrackingOn = viewModel.getLocalTrackingEnabled().first() == TRUE
                val youTubeLoggedIn = viewModel.getYouTubeLoggedIn().first() == TRUE
                viewModel.setIntent(null)
                when (appPath) {
                    "notification" -> {
                        navController.navigate(NotificationDestination)
                    }

                    "watch" -> {
                        data.getQueryParameter("v")?.let { videoId ->
                            viewModel.loadSharedMediaItem(videoId)
                        }
                    }

                    "playlist" -> {
                        data.getQueryParameter("list")?.let { playlistId ->
                            if (playlistId.startsWith("OLAK5uy_")) {
                                navController.navigate(AlbumDestination(browseId = playlistId))
                            } else if (playlistId.startsWith("VL")) {
                                navController.navigate(PlaylistDestination(playlistId = playlistId))
                            } else {
                                navController.navigate(PlaylistDestination(playlistId = "VL$playlistId"))
                            }
                        }
                    }

                    "channel", "c" -> {
                        // simpmusic://channel/UCxxx → segments = ["UCxxx"]
                        // simpmusic.org/app/channel/UCxxx → segments = ["app", "channel", "UCxxx"]
                        val artistId =
                            if (data.scheme == "simpmusic") {
                                segments.firstOrNull()
                            } else {
                                segments.getOrNull(2)
                            }
                        artistId?.let {
                            if (it.startsWith("UC")) {
                                navController.navigate(ArtistDestination(channelId = it))
                            } else {
                                viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                            }
                        }
                    }

                    "album" -> {
                        data.getQueryParameter("id")?.let { albumId ->
                            navController.navigate(AlbumDestination(browseId = albumId))
                        }
                    }

                    // simpmusic://library                     → the Library tab
                    // simpmusic://library?type=favorite       → one of its collections
                    // Added for the Playlists widget, whose shortcuts have to reach these
                    // screens from the home screen without the app already running.
                    "library" -> {
                        val type = data.getQueryParameter("type")
                        if (type.isNullOrBlank()) {
                            // simpmusic://library?tab=wrapped → the Library tab on one of its chips,
                            // named as LibraryChipType stores them (a launch banner points at Wrapped).
                            val tab = libraryTabOf(data)
                            if (!isAppLinkAvailable(appPath, tab, localTrackingOn, youTubeLoggedIn)) {
                                viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                            } else {
                                viewModel.requestLibraryTab(tab)
                                navController.navigate(LibraryDestination)
                            }
                        } else {
                            navController.navigate(LibraryDynamicPlaylistDestination(type = type))
                        }
                    }

                    // simpmusic://analytics — added for the launch banners.
                    "analytics" -> {
                        if (isAppLinkAvailable(appPath, null, localTrackingOn, youTubeLoggedIn)) {
                            navController.navigate(AnalyticsDestination)
                        } else {
                            viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                        }
                    }

                    // simpmusic://taste — the AI taste card, which sits on Your library. A link of its
                    // own rather than library?tab=your_library, so it can say that the card exists only
                    // while local tracking is on.
                    "taste" -> {
                        if (isAppLinkAvailable(appPath, null, localTrackingOn, youTubeLoggedIn)) {
                            viewModel.requestLibraryTab(LibraryChipType.YOUR_LIBRARY)
                            navController.navigate(LibraryDestination)
                        } else {
                            viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                        }
                    }

                    // simpmusic://recognize — the Quick Settings tile (Android only): Search with the
                    // song recognition sheet open.
                    "recognize" -> {
                        if (isAppLinkAvailable(appPath, null, localTrackingOn, youTubeLoggedIn)) {
                            viewModel.requestSongRecognition(true)
                            // Single top: already on Search, that screen opens the sheet. A second
                            // copy would race the one leaving for the request.
                            navController.navigate(SearchDestination) { launchSingleTop = true }
                        } else {
                            viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                        }
                    }

                    else -> {
                        viewModel.makeToast(getString(Res.string.this_link_is_not_supported))
                    }
                }
            } else {
                Logger.d("MainActivity", "onCreate: $data")
                when (val path = data.pathSegments.firstOrNull()) {
                    "playlist" -> {
                        data
                            .getQueryParameter("list")
                            ?.let { playlistId ->
                                viewModel.setIntent(null)
                                if (playlistId.startsWith("OLAK5uy_")) {
                                    navController.navigate(
                                        AlbumDestination(
                                            browseId = playlistId,
                                        ),
                                    )
                                } else if (playlistId.startsWith("VL")) {
                                    navController.navigate(
                                        PlaylistDestination(
                                            playlistId = playlistId,
                                        ),
                                    )
                                } else {
                                    navController.navigate(
                                        PlaylistDestination(
                                            playlistId = "VL$playlistId",
                                        ),
                                    )
                                }
                            }
                    }

                    "channel", "c" -> {
                        data.lastPathSegment?.let { artistId ->
                            if (artistId.startsWith("UC")) {
                                viewModel.setIntent(null)
                                navController.navigate(
                                    ArtistDestination(
                                        channelId = artistId,
                                    ),
                                )
                            } else {
                                viewModel.makeToast(
                                    getString(
                                        Res.string.this_link_is_not_supported,
                                    ),
                                )
                            }
                        }
                    }

                    else -> {
                        when {
                            path == "watch" -> data.getQueryParameter("v")
                            data.host == "youtu.be" -> path
                            else -> null
                        }?.let { videoId ->
                            viewModel.loadSharedMediaItem(videoId)
                        }
                    }
                }
                viewModel.setIntent(null)
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(3_600_000L)
            viewModel.checkForUpdate(force = false)
        }
    }

    LaunchedEffect(updateData) {
        val response = updateData ?: return@LaunchedEffect
        // An update is offered if UpdateResolver verified an update manifest (code/hash/revocation)
        // or if legacy tag string comparison isBehind is true.
        if (viewModel.showedUpdateDialog && (UpdateStateHolder.latestManifest != null || VersionManager.isBehind(response.tagName))) {
            shouldShowUpdateDialog = true
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val visibleNavEntries by navController.visibleEntries.collectAsState()
    val isNavTransitionRunning = visibleNavEntries.size > 1
    val chromePolicy by rememberChromePolicy(navController, AppScreenPolicies.resolver)
    val isNavBarVisible = chromePolicy.showNavBar
    LaunchedEffect(navBackStackEntry) {
        Logger.d("MainActivity", "Current destination: ${navBackStackEntry?.destination?.route}")
        if (navBackStackEntry?.destination?.hierarchy?.any {
                it.hasRoute(FullscreenDestination::class)
            } == true
        ) {
            isShowNowPlaylistScreen = false
        }
        // Wrapped counts as fullscreen for the same reason the video player does: it is a
        // full-bleed reel, and the rail and the mini player would sit on top of the card the user
        // is meant to be reading — and on top of every card captured as a share image.
        isInFullscreen = navBackStackEntry?.destination?.hierarchy?.any {
            it.hasRoute(FullscreenDestination::class) || it.hasRoute(WrappedDestination::class)
        } == true
    }
    LaunchedEffect(showAnalyticsTab) {
        // Turning tracking off removes the Analytics tab, so leaving the user standing on it would
        // strand them on a screen no tab points at anymore.
        if (!showAnalyticsTab &&
            navBackStackEntry?.destination?.hierarchy?.any {
                it.hasRoute(AnalyticsDestination::class)
            } == true
        ) {
            navController.navigateTopLevelTab(
                destination = HomeDestination,
                navigator = navigator,
                seedStore = seedStore,
            )
        }
    }
    LaunchedEffect(showMixForYouTab) {
        // Same for signing out of YouTube: the Mix for you tab goes away, so nobody may be left
        // standing on a screen that has no mixes to show and no tab pointing at it.
        if (!showMixForYouTab &&
            navBackStackEntry?.destination?.hierarchy?.any {
                it.hasRoute(MixForYouDestination::class)
            } == true
        ) {
            navController.navigateTopLevelTab(
                destination = HomeDestination,
                navigator = navigator,
                seedStore = seedStore,
            )
        }
    }
    var isScrolledToTop by rememberSaveable(navBackStackEntry?.destination?.route) {
        mutableStateOf(true)
    }
    val appWindowSizeClass = windowSize.toAppWindowSizeClass()
    val isTablet = !appWindowSizeClass.isCompact
    val isTabletLandscape = isTablet && currentOrientation() == Orientation.LANDSCAPE

    val queueDataState by viewModel.getQueueDataState().collectAsStateWithLifecycle()
    val activeArtworkUrl =
        nowPlayingData?.mediaItem?.takeIf { it != GenericMediaItem.EMPTY }?.metadata?.artworkUri?.takeIf { it.isNotBlank() }
            ?: nowPlayingData?.takeIf { it.mediaItem != GenericMediaItem.EMPTY }?.songEntity?.thumbnails
    val activeVideoId =
        nowPlayingData?.mediaItem?.takeIf { it != GenericMediaItem.EMPTY }?.mediaId
            ?: nowPlayingData?.songEntity?.videoId
    val nextArtworkUrl =
        remember(queueDataState, activeVideoId) {
            val tracks = queueDataState?.data?.listTracks ?: return@remember null
            val idx = tracks.indexOfFirst { it.videoId == activeVideoId }
            if (idx >= 0) tracks.getOrNull(idx + 1)?.thumbnails?.lastOrNull()?.url else null
        }
    val artworkSeedColor =
        rememberArtworkSeedColor(
            artworkUrl = activeArtworkUrl,
            enabled = themeColorSource == THEME_COLOR_ALBUM_ART,
            nextArtworkUrl = nextArtworkUrl,
        )

    val parsedCustomThemeColor =
        remember(customThemeColorHex) {
            parseThemeColorHex(customThemeColorHex)
        }
    AppTheme(
        themeMode = themeMode,
        themeColorSource = themeColorSource,
        customThemeColor = parsedCustomThemeColor,
        artworkSeedColor = artworkSeedColor,
        sovereignGraphicsBeta = isSovereignGraphicsBeta,
    ) {
        SovereignGraphicsFrameMonitor(enabled = isSovereignGraphicsBeta)
        val platformMotionConfig = rememberPlatformMotionConfig()
        val platformIndication =
            rememberPlatformIndication(
                startColor = MaterialTheme.colorScheme.onSurfaceVariant,
                endColor = MaterialTheme.colorScheme.primary,
            )
        val backCoordinator = rememberBackPriorityCoordinator()
        androidx.compose.runtime.CompositionLocalProvider(
            com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass provides appWindowSizeClass,
            LocalStreamifyNavigator provides navigator,
            LocalBackCoordinator provides backCoordinator,
            LocalFallbackBackHandler provides { enabled, onBack ->
                PlatformBackHandler(layer = BackLayer.PLAYER_SHEET, enabled = enabled, onBack = onBack)
            },
            LocalMotionConfig provides platformMotionConfig,
            LocalIndication provides platformIndication,
            // Decoupled from AppTheme so toggling liquid glass never rebuilds MaterialTheme color schemes.
            LocalLiquidGlassEnabled provides (isLiquidGlassEnabled == TRUE),
            LocalColdStartInteractiveReady provides (bootStage == BootStage.INTERACTIVE_READY),
            LocalMenuOriginRegistry provides menuOriginRegistry,
            LocalMenuOverlayController provides menuOverlayController,
        ) {
        InstallPlatformBackBridge(backCoordinator)
        LaunchedEffect(isEntranceBlocking) {
            if (!isEntranceBlocking) {
                delay(320L)
                ColdStartGate.advanceTo(BootStage.INTERACTIVE_READY)
            }
        }
        LaunchedEffect(bootStage) {
            if (bootStage == BootStage.INTERACTIVE_READY) {
                com.streamify.wrapped.audio.sweepWrappedAudioOrphanCache()
            }
        }
        val previewCard = collabUiState.previewCard
        val pendingLink = activeJoinDeepLink
        if (pendingLink != null && (pendingLink.isBlendLink || (previewCard != null && collabUiState.previewPlaylistKind == "blend"))) {
            com.maxrave.simpmusic.ui.component.BlendJoiningOverlaySheet(
                step = blendState.joinStep,
                inviterName = previewCard?.ownerDisplayName,
                inviterAvatarUrl = previewCard?.ownerAvatarUrl,
                errorMessage = blendState.joinError,
                onConfirmJoin = {
                    collabViewModel.joinBlendWithToken(pendingLink.rawToken) { _, _, _ ->
                        activeJoinDeepLink = null
                        collabViewModel.dismissPreview()
                        navController.navigate(LibraryDestination)
                    }
                },
                onDismiss = {
                    activeJoinDeepLink = null
                    collabViewModel.dismissPreview()
                    collabViewModel.dismissBlendJoinOverlay()
                },
            )
        } else if (previewCard != null && pendingLink != null) {
            com.maxrave.simpmusic.ui.component.JoinPlaylistPreviewModalSheet(
                preview = previewCard,
                onAccept = {
                    collabViewModel.acceptInvite(pendingLink) {
                        activeJoinDeepLink = null
                    }
                },
                onDismiss = {
                    activeJoinDeepLink = null
                    collabViewModel.dismissPreview()
                },
                errorMessage = collabUiState.previewError,
                isSubmitting = collabUiState.isAcceptingInvite,
            )
        }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
            org.koin.mp.KoinPlatform.getKoin()
                .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                ?.onAppForegrounded()
            if (streamifyAuthState is AuthState.Authenticated) {
                collabViewModel.loadPendingInvites()
            }
        }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
            org.koin.mp.KoinPlatform.getKoin()
                .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                ?.flushCheckpointNow()
        }
        val streamifyAccessToken by com.streamify.supabase.SupabaseClient.accessToken.collectAsStateWithLifecycle()
        LaunchedEffect(streamifyAuthState, bootStage) {
            if (streamifyAuthState is AuthState.Authenticated) {
                collabViewModel.resumePendingJoinIfSignedIn(isAuthenticated = true)
            }
            val v5Coordinator = org.koin.mp.KoinPlatform.getKoin().getOrNull<com.streamify.sync.v5.SyncCoordinator>()
            when (val auth = streamifyAuthState) {
                is AuthState.Authenticated -> {
                    if (bootStage == BootStage.INTERACTIVE_READY) {
                        com.streamify.sync.StreamifySyncEngine.planeGPlaylistFenceEnabled = true
                        collabViewModel.loadPendingInvites()
                        org.koin.mp.KoinPlatform.getKoin()
                            .getOrNull<com.streamify.sync.blend.BlendOverlayStore>()
                            ?.warmFromDisk()
                        org.koin.mp.KoinPlatform.getKoin()
                            .getOrNull<com.streamify.brain.adapter.CapsuleExportCoordinator>()
                            ?.maybeUploadPassive()
                        org.koin.mp.KoinPlatform.getKoin()
                            .getOrNull<com.streamify.sync.playlist.PlaylistSyncEngine>()
                            ?.syncHeadsAndCatchUp()
                        com.streamify.sync.StreamifySyncEngine.onAuthenticatedUser(auth.user.id)
                        if (v5Coordinator != null) {
                            val info = com.streamify.supabase.resolvePlatformDeviceInfo()
                            val deviceId = com.streamify.sync.StreamifySyncEngine.getOrCreateDeviceId()
                            v5Coordinator.onAccountAuthenticated(
                                userId = auth.user.id,
                                deviceMeta = com.streamify.sync.v5.planec.DeviceMetadata(
                                    deviceId = deviceId,
                                    deviceName = info.deviceModel,
                                    platform = info.platform,
                                    appVersion = com.maxrave.simpmusic.BuildKonfig.versionName,
                                    versionCode = 0,
                                ),
                            )
                            v5Coordinator.triggerPlaneASync(deviceId)
                            val token = com.streamify.supabase.SupabaseClient.accessToken.value
                            if (!token.isNullOrBlank()) {
                                val wakeup = org.koin.mp.KoinPlatform.getKoin()
                                    .getOrNull<com.streamify.sync.v5.RealtimeSyncWakeupCoordinator>()
                                wakeup?.start(userId = auth.user.id, deviceId = deviceId, accessToken = token)
                                org.koin.mp.KoinPlatform.getKoin()
                                    .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                                    ?.start(selfDeviceId = deviceId)
                            }
                        } else {
                            com.streamify.sync.StreamifySyncEngine.triggerSync(auth.user.id)
                        }
                    }
                }
                is AuthState.Unauthenticated -> {
                    com.streamify.sync.StreamifySyncEngine.resetForAccountSwitch()
                    org.koin.mp.KoinPlatform.getKoin()
                        .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                        ?.stop()
                    org.koin.mp.KoinPlatform.getKoin()
                        .getOrNull<com.streamify.sync.v5.RealtimeSyncWakeupCoordinator>()
                        ?.stop()
                    v5Coordinator?.onAccountSignedOut(com.streamify.sync.v5.SignOutReason.USER_SIGN_OUT)
                    org.koin.mp.KoinPlatform.getKoin()
                        .getOrNull<com.streamify.sync.blend.BlendOverlayStore>()
                        ?.clear()
                }
                else -> Unit
            }
        }
        LaunchedEffect(streamifyAccessToken) {
            val token = streamifyAccessToken
            val auth = streamifyAuthState
            if (!token.isNullOrBlank() &&
                auth is AuthState.Authenticated &&
                bootStage == BootStage.INTERACTIVE_READY
            ) {
                val deviceId = com.streamify.sync.StreamifySyncEngine.getOrCreateDeviceId()
                val wakeup = org.koin.mp.KoinPlatform.getKoin()
                    .getOrNull<com.streamify.sync.v5.RealtimeSyncWakeupCoordinator>()
                wakeup?.start(userId = auth.user.id, deviceId = deviceId, accessToken = token)
                wakeup?.updateAccessToken(token)
                org.koin.mp.KoinPlatform.getKoin()
                    .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                    ?.start(selfDeviceId = deviceId)
            }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .sovereignFrameTiming(isSovereignGraphicsBeta)
                    .background(Color(0xFF060608)),
        ) {
            com.maxrave.simpmusic.ui.screen.player.content.applemusic.AudioOutputSheetHost(
                showOutputSheet = isConnectSheetVisible,
                castState = castState,
                onDismiss = viewModel::dismissConnectSheet,
            )
            if (bootStage.ordinal < BootStage.SPLASH_PREMOUNT_SHELL.ordinal) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                )
            } else {
            when (streamifyAuthState) {
                is AuthState.Unauthenticated -> {
                    GoogleOnboardingAuthScreen(
                        onAuthenticated = {
                            val current = StreamifyAuthManager.authState.value
                            if (current is AuthState.Authenticated) {
                                com.streamify.sync.StreamifySyncEngine.triggerSync(current.user.id)
                            }
                        },
                    )
                }
                is AuthState.Loading -> {
                    // Holding state while reading cached credentials from storage:
                    // Render clean background matching theme to prevent main Scaffold flash/thrash
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                }
                is AuthState.Authenticated -> {
                    // Read inside AppTheme so MaterialTheme reflects the resolved scheme.
                    val isLightScheme = MaterialTheme.colorScheme.background.luminance() > 0.5f

        // The desktop shell is a window colour with panels floating on it. The two schemes mirror
        // each other: the window takes the extreme (pure black / pure white) and the panel steps
        // one shade back towards the middle, so the panels read as raised either way.
        val desktopWindow = if (isLightScheme) desktopWindowLight else desktopWindowDark
        val desktopPanel =
            if (isLightScheme) MaterialTheme.colorScheme.surfaceContainer else desktopPanelDark

        // Backdrop base must match the page, so glass over an empty area reads as the page itself.
        // On Desktop the page is the panel: its colour is painted outside the recorded layer, and
        // colorScheme.background carries the seed's hue, which the glass's saturation boost brings out.
        val backdrop = rememberBackdrop(if (isDesktopShell) desktopPanel else MaterialTheme.colorScheme.background)
        val sheetMotionScheme = remember { MotionScheme.expressive() }
        val sheetMotion = remember(sheetMotionScheme) { PlayerSheetMotion(sheetMotionScheme) }
        val sheetCoroutineScope = rememberCoroutineScope()
        val sheetContainerState = remember { PlayerSheetContainerState() }
        val artworkHandoff = remember { PlayerArtworkHandoff() }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { sheetContainerState.coordinates = it },
        ) {
            val density = LocalDensity.current
            val dynamicCollapsedBound =
                sheetContainerState.bounds?.let { bounds ->
                    with(density) { (maxHeight.toPx() - bounds.top).toDp() }.coerceIn(60.dp, maxHeight)
                } ?: 60.dp
            val playerSheetState = rememberPlayerSheetState(
                dismissedBound = 0.dp,
                collapsedBound = dynamicCollapsedBound,
                expandedBound = maxHeight,
                initialAnchor = if (isShowNowPlaylistScreen && !isTabletLandscape) {
                    PlayerSheetAnchor.EXPANDED
                } else {
                    PlayerSheetAnchor.COLLAPSED
                },
                spatialSpec = sheetMotionScheme.defaultSpatialSpec(),
                isDismissible = false,
            )

            LaunchedEffect(isShowNowPlaylistScreen, isTabletLandscape) {
                if (!isTabletLandscape) {
                    if (isShowNowPlaylistScreen && playerSheetState.targetAnchor != PlayerSheetAnchor.EXPANDED) {
                        playerSheetState.expandSoft()
                    } else if (!isShowNowPlaylistScreen && playerSheetState.targetAnchor != PlayerSheetAnchor.COLLAPSED) {
                        playerSheetState.collapseSoft()
                    }
                }
            }
            LaunchedEffect(playerSheetState, isTabletLandscape) {
                snapshotFlow { playerSheetState.targetAnchor }.collect { anchor ->
                    if (!isTabletLandscape) {
                        isShowNowPlaylistScreen = (anchor == PlayerSheetAnchor.EXPANDED)
                    }
                }
            }

            val isBottomBarVisible by remember(playerSheetState, sheetMotion) {
                derivedStateOf {
                    !playerSheetState.isExpanded && sheetMotion.collapsedAlpha(playerSheetState.progress) > 0f
                }
            }

            // Backdrop captures freeze while the sheet morphs (#585): the Scaffold content under
            // the glass cannot change while the sheet is open, so the pre-morph patch is already
            // pixel-identical and re-capturing mid-collapse only burns two full-scene records.
            val isSheetInMotion by remember(playerSheetState) {
                derivedStateOf {
                    (playerSheetState.progress > 0f && playerSheetState.progress < 1f) ||
                        playerSheetState.isDragging
                }
            }

            CompositionLocalProvider(
                LocalPlayerSheetContainer provides if (!isTabletLandscape) sheetContainerState else null,
                LocalPlayerSheetState provides if (!isTabletLandscape) playerSheetState else null,
                // Provided in landscape too (#583): the side panel's Now Playing reads the same
                // pre-decoded handoff bitmap on open instead of decoding during the enter animation.
                LocalPlayerArtworkHandoff provides artworkHandoff,
            ) {
        val liveBlurSupported =
            remember { isLiveRenderEffectBlurSupported() } &&
                isSovereignFrostedBlurAllowed() &&
                !LocalReduceMotion.current
        GlassBackdropHost(
            liveBlurSupported = liveBlurSupported,
            overlay = {
                IosMenuOverlayHost(controller = menuOverlayController)
            },
            content = {
        Scaffold(
            // Watches for userStarted without consuming anything. Dialogs and sheets are windows or
            // layers of their own, so a press inside one (closing the update dialog, say) does not count.
            modifier =
                Modifier
                    .then(
                        if (!isTabletLandscape) {
                            Modifier
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) {
                                        if (!playerSheetState.isSettledExpanded) {
                                            placeable.placeRelative(0, 0)
                                        }
                                    }
                                }
                                .graphicsLayer {
                                    alpha = if (playerSheetState.isSettledExpanded) 0f else 1f
                                }
                        } else {
                            Modifier
                        },
                    )
                    .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (!userStarted) {
                            val type = awaitPointerEvent(PointerEventPass.Initial).type
                            if (type == PointerEventType.Press || type == PointerEventType.Scroll) {
                                userStarted = true
                            }
                        }
                    }
                },
            containerColor =
                if (isDesktopShell) desktopWindow else MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!isTablet) {
                    val isDockedMiniPlayerOnly = !isNavBarVisible && isShowMiniPlayer && chromePolicy.showMiniPlayer
                    val isBottomBarGlassVisible by remember(isTabletLandscape, playerSheetState) {
                        derivedStateOf {
                            isTabletLandscape || (!playerSheetState.isSettledExpanded && isBottomBarVisible)
                        }
                    }
                    CompositionLocalProvider(LocalGlassSurfaceVisible provides isBottomBarGlassVisible) {
                    Box(
                        contentAlignment = Alignment.BottomCenter,
                        modifier =
                            if (!isTabletLandscape) {
                                Modifier
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        layout(placeable.width, placeable.height) {
                                            if (sheetMotion.collapsedAlpha(playerSheetState.progress) > 0f) {
                                                placeable.placeRelative(0, 0)
                                            }
                                        }
                                    }
                                    .graphicsLayer {
                                        alpha = sheetMotion.collapsedAlpha(playerSheetState.progress).coerceIn(0f, 1f)
                                    }
                            } else {
                                Modifier
                            },
                    ) {
                        AnimatedVisibility(
                            isNavBarVisible,
                            enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 2 },
                            exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(120)),
                        ) {
                        // On Android both materials go through the folding bar, which draws the mini
                        // player itself. The liquid-glass bar has no non-Android actual, so other
                        // platforms always use the flat bar (with its own docked mini player).
                        val useFoldingBar = getPlatform() == Platform.Android
                        Box(
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            // Calibrated bottom edge vignette: strong opaque dissolve in flat mode;
                            // receding soft vignette in liquid glass so scrolling feeds don't blend edge-to-edge.
                            val isGlassOn = isLiquidGlassEnabled == TRUE
                            val isDarkBg = MaterialTheme.colorScheme.background.luminance() <= 0.5f
                            val bottomVignettePeakAlpha = when {
                                !isGlassOn -> 0.92f
                                isDarkBg -> 0.44f
                                else -> 0.34f
                            }
                            val vignetteBg = MaterialTheme.colorScheme.background
                            val vignetteBrush = remember(vignetteBg, bottomVignettePeakAlpha) {
                                Brush.verticalGradient(
                                    0.00f to Color.Transparent,
                                    0.45f to vignetteBg.copy(alpha = bottomVignettePeakAlpha * 0.45f),
                                    1.00f to vignetteBg.copy(alpha = bottomVignettePeakAlpha),
                                )
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .matchParentSize()
                                        .drawBehind { drawRect(vignetteBrush) },
                            )
                            Column {
                                AnimatedVisibility(
                                    isShowMiniPlayer && !useFoldingBar,
                                    enter = fadeIn() + slideInHorizontally(),
                                    exit = fadeOut(),
                                ) {
                                    MiniPlayer(
                                        Modifier
                                            // 56dp card + the 4dp gap below.
                                            .height(60.dp)
                                            .fillMaxWidth()
                                            .padding(
                                                // The bottom bar's own 16dp, so both edges line up.
                                                horizontal = 16.dp,
                                            ).padding(
                                                bottom = 4.dp,
                                            )
                                            .swipeUpToExpand(enabled = LocalPlayerSheetState.current == null) {
                                                isShowNowPlaylistScreen = true
                                            },
                                        backdrop = backdrop,
                                        navController = navController,
                                        onClick = {
                                            isShowNowPlaylistScreen = true
                                        },
                                        onClose = {
                                            viewModel.stopPlayer()
                                            viewModel.setServiceRunning(false)
                                        },
                                    )
                                }
                                if (useFoldingBar) {
                                    LiquidGlassAppBottomNavigationBar(
                                        navController = navController,
                                        backdrop = backdrop,
                                        viewModel = viewModel,
                                        onOpenNowPlaying = { isShowNowPlaylistScreen = true },
                                        isScrolledToTop = isScrolledToTop,
                                        showAnalyticsTab = showAnalyticsTab,
                                        showMixForYouTab = showMixForYouTab,
                                        liquidGlass = isLiquidGlassEnabled == TRUE,
                                    ) { klass ->
                                        viewModel.reloadDestination(klass)
                                    }
                                } else {
                                    AppBottomNavigationBar(
                                        navController = navController,
                                        showAnalyticsTab = showAnalyticsTab,
                                        showMixForYouTab = showMixForYouTab,
                                    ) { klass ->
                                        viewModel.reloadDestination(klass)
                                    }
                                }
                            }
                        }
                        }
                        AnimatedVisibility(
                            visible = isDockedMiniPlayerOnly,
                            enter = fadeIn(tween(180)) + slideInVertically(
                                animationSpec = spring(dampingRatio = 0.90f, stiffness = 400f),
                            ) { it },
                            exit = slideOutVertically(
                                animationSpec = spring(dampingRatio = 0.90f, stiffness = 400f),
                            ) { it } + fadeOut(tween(120)),
                        ) {
                            MiniPlayer(
                                Modifier
                                    .navigationBarsPadding()
                                    .height(60.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 8.dp)
                                    .swipeUpToExpand(enabled = LocalPlayerSheetState.current == null) {
                                        isShowNowPlaylistScreen = true
                                    },
                                backdrop = backdrop,
                                navController = navController,
                                onClick = {
                                    isShowNowPlaylistScreen = true
                                },
                                onClose = {
                                    viewModel.stopPlayer()
                                    viewModel.setServiceRunning(false)
                                },
                            )
                        }
                    }
                    }
                }
            },
            content = { innerPadding ->
                Box(
                    Modifier.fillMaxSize(),
                ) {
                    val tabletMiniPlayer: @Composable (Modifier) -> Unit = { modifier ->
                        androidx.compose.animation.AnimatedVisibility(
                            visible = isShowMiniPlayer && isTablet && chromePolicy.showMiniPlayer,
                            modifier = modifier,
                            enter = fadeIn() + slideInHorizontally(),
                            exit = fadeOut(),
                        ) {
                            MiniPlayer(
                                if (getPlatform() == Platform.Android) {
                                    Modifier
                                        // Glass keeps its 52dp card; the flat one is 56dp.
                                        .height(if (isLiquidGlassEnabled == TRUE) 56.dp else 60.dp)
                                        .fillMaxWidth(0.8f)
                                        .padding(
                                            horizontal = 12.dp,
                                        ).padding(
                                            bottom = 4.dp,
                                        )
                                        .swipeUpToExpand(enabled = LocalPlayerSheetState.current == null) {
                                            isShowNowPlaylistScreen = true
                                        }
                                } else {
                                    // Floating capsule, Apple Music style: a fixed size so it never
                                    // stretches to the window width, and no haze at all — the capsule
                                    // paints its own liquid glass. Layering haze underneath blurs the
                                    // same pixels twice and reads as a dark smear, not glass.
                                    // padding BEFORE height: the other way round the bottom margin
                                    // eats into the 72dp and the capsule ends up 52dp tall.
                                    // 60dp is the floor for this layout: the content row is centred
                                    // on the capsule's axis and the 16dp progress box hangs off the
                                    // bottom, so the height has to cover the taller of the artwork
                                    // (32dp) and the two text lines (~33dp), plus that 16dp, plus a
                                    // gap. Going lower means shrinking the artwork again.
                                    Modifier
                                        .wrapContentWidth()
                                        .padding(bottom = 20.dp)
                                        .height(60.dp)
                                },
                                backdrop = backdrop,
                                navController = navController,
                                onClick = {
                                    isShowNowPlaylistScreen = true
                                },
                                onClose = {
                                    viewModel.stopPlayer()
                                    viewModel.setServiceRunning(false)
                                },
                                // The page lives in the Now Playing panel, so the panel opens with it.
                                onOpenFullscreenLyrics = {
                                    viewModel.requestFullscreenLyrics()
                                    isShowNowPlaylistScreen = true
                                },
                            )
                        }
                    }
                    val capturePhoneBackdrop =
                        bootStage == BootStage.INTERACTIVE_READY &&
                            isLiquidGlassEnabled == TRUE &&
                            !isDesktopShell &&
                            !isInFullscreen &&
                            isBottomBarVisible &&
                            !isNavTransitionRunning
                    val captureDesktopBackdrop =
                        bootStage == BootStage.INTERACTIVE_READY &&
                            isLiquidGlassEnabled == TRUE &&
                            isDesktopShell &&
                            isTablet &&
                            !isInFullscreen &&
                            !isNavTransitionRunning
                    val isBackdropCaptureActive = capturePhoneBackdrop || captureDesktopBackdrop
                    val currentNavRoute = navBackStackEntry?.destination?.route
                    var wasBackdropCaptureActive by remember { mutableStateOf(isBackdropCaptureActive) }
                    var previousNavRoute by remember { mutableStateOf(currentNavRoute) }
                    LaunchedEffect(isBackdropCaptureActive, currentNavRoute, isSheetInMotion) {
                        // Freeze capture bookkeeping during the morph: trackers stay at their
                        // pre-motion values so the flush fires once at settle (existing predicate),
                        // never mid-collapse. Route changes detected on settle flush the same way.
                        if (isSheetInMotion) return@LaunchedEffect
                        val needsInvalidation =
                            shouldInvalidateBackdropForShellChange(
                                wasCaptureActive = wasBackdropCaptureActive,
                                isCaptureActive = isBackdropCaptureActive,
                                previousRoute = previousNavRoute,
                                currentRoute = currentNavRoute,
                                isSheetInMotion = isSheetInMotion,
                            )
                        wasBackdropCaptureActive = isBackdropCaptureActive
                        previousNavRoute = currentNavRoute
                        if (needsInvalidation) {
                            invalidateBackdropScene(backdrop)
                            // Re-flush once after entrance / crossfade animations finish settling (~320 ms)
                            // so returning screens never leave half-faded patches behind the glass bars.
                            kotlinx.coroutines.delay(320L)
                            invalidateBackdropScene(backdrop)
                        }
                    }
                    Row(
                        Modifier.fillMaxSize(),
                    ) {
                        // Everything left of Now Playing. On Desktop the capsule player sits on the centre of
                        // this whole area, sidebar included, so it lives here rather than in the content panel,
                        // which is both narrower than the capsule and clipped; and the area is what its glass
                        // records, so the part over the sidebar refracts the sidebar instead of nothing.
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) {
                            Row(
                                Modifier
                                    .fillMaxSize()
                                    .then(
                                        // The Desktop capsule player's glass refracts this. Off, the capsule
                                        // draws flat and nothing reads the recording, so skip it.
                                        if (captureDesktopBackdrop) {
                                            Modifier.layerBackdrop(backdrop, replayOnCapture = true)
                                        } else {
                                            Modifier
                                        },
                                    ),
                            ) {
                                if (isTablet && chromePolicy.showRailOnExpanded) {
                                    if (isDesktopShell) {
                                        DesktopSidebar(
                                            navController = navController,
                                            containerColor = desktopPanel,
                                            showAnalyticsTab = showAnalyticsTab,
                                            showMixForYouTab = showMixForYouTab,
                                            // No end padding: the content panel's own 8dp is the gap between the two.
                                            modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
                                        ) { klass ->
                                            viewModel.reloadDestination(klass)
                                        }
                                    } else {
                                        AppNavigationRail(
                                            navController = navController,
                                            showAnalyticsTab = showAnalyticsTab,
                                            showMixForYouTab = showMixForYouTab,
                                        ) { klass ->
                                            viewModel.reloadDestination(klass)
                                        }
                                    }
                                }
                                // Desktop only: the content sits in its own rounded panel floating on a
                                // pure black window, Spotify style, while the rail stays flat black
                                // outside it. Phones keep one continuous surface — the inset only reads
                                // as deliberate when there is a window frame around it.
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .weight(1f)
                                        .then(
                                            if (isDesktopShell) {
                                                Modifier
                                                    .padding(8.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(desktopPanel)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .then(
                                                // Android (phone + tablet) records the glass backdrop on this single
                                                // Box so `layerBackdrop(backdrop)` never migrates between two nodes
                                                // when a phone rotates between Compact and Medium/Expanded widths;
                                                // Desktop records it on the Row above, which includes the sidebar.
                                                if (capturePhoneBackdrop) {
                                                    Modifier.layerBackdrop(backdrop, replayOnCapture = true)
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    ) {
                                        val isPlayingFlow =
                                            remember(viewModel.controllerState) {
                                                viewModel.controllerState.map { it.isPlaying }.distinctUntilChanged()
                                            }
                                        val isPlaying by isPlayingFlow.collectAsStateWithLifecycle(initialValue = false)

            CompositionLocalProvider(
                                            LocalAppDialogOpen provides appDialogOpen,
                                            LocalNowPlayingOpen provides isShowNowPlaylistScreen,
                                            LocalUserStarted provides userStarted,
                                            LocalPlaybackActive provides isPlaying,
                                            // Do not pass the outer layerBackdrop(backdrop) down via LocalWindowBackdrop:
                                            // HomeScreen, SearchScreen, and LibraryScreen live inside that Box, so
                                            // sampling it from their top glass chips creates a RenderNode cycle
                                            // (RenderNode::prepareTreeImpl stack overflow). Each screen falls back
                                            // to its own sibling rememberBackdrop on the scrolling feed only.
                                            LocalWindowBackdrop provides null,
                                        ) {
                                            AppNavigationGraph(
                                                innerPadding = innerPadding,
                                                navController = navController,
                                                showNowPlayingSheet = {
                                                    isShowNowPlaylistScreen = true
                                                },
                                                onScrolling = {
                                                    isScrolledToTop = it
                                                },
                                            )
                                        }
                                    }
                                    if (!isDesktopShell) {
                                        tabletMiniPlayer(Modifier.padding(innerPadding).align(Alignment.BottomCenter))
                                    }
                                }
                            }
                            if (isDesktopShell) {
                                tabletMiniPlayer(Modifier.padding(innerPadding).align(Alignment.BottomCenter))
                            }
                        }
                        if (isTablet && isTabletLandscape && !isInFullscreen) {
                            LandscapePlayerPanel(
                                isVisibleTarget = isShowNowPlaylistScreen,
                                reduceMotion = LocalMotionConfig.current.reduceMotion,
                                isDesktopShell = isDesktopShell,
                                desktopPanel = desktopPanel,
                                contentPadding = innerPadding.copy(start = 0.dp, top = 0.dp, bottom = 0.dp),
                                motionScheme = sheetMotionScheme,
                                onDismiss = { isShowNowPlaylistScreen = false },
                            ) {
                                ForceDarkContent {
                                    NowPlayingScreenContent(
                                        navController = navController,
                                        sharedViewModel = viewModel,
                                        isExpanded = true,
                                        // Hidden panel stops ticking its leaves (#587), like the
                                        // portrait sheet does while collapsed.
                                        isSheetCollapsed = !isShowNowPlaylistScreen,
                                        dismissIcon = SimpIcons.ArrowForwardIos,
                                    ) {
                                        isShowNowPlaylistScreen = false
                                    }
                                }
                            }
                        }
                    }

                    if (hasSkippedUpdateDialog && !shouldShowUpdateDialog && !isShowNowPlaylistScreen) {
                        val response = updateData
                        if (response != null && (UpdateStateHolder.latestManifest != null || VersionManager.isBehind(response.tagName))) {
                            UpdateDockedPill(
                                targetVersion = response.tagName,
                                onClick = {
                                    shouldShowUpdateDialog = true
                                },
                                modifier =
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(
                                            top = if (isDesktopShell) 12.dp else 48.dp,
                                            end = 16.dp,
                                        ),
                            )
                        }
                    }
                }

                if (!isEntranceBlocking) {
                    if (sleepTimerState.isDone) {
                        Logger.w("MainActivity", "Sleep Timer Done: $sleepTimerState")
                        AlertDialog(
                            properties =
                                DialogProperties(
                                    dismissOnBackPress = false,
                                    dismissOnClickOutside = false,
                                ),
                            onDismissRequest = {
                                viewModel.stopSleepTimer()
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    viewModel.stopSleepTimer()
                                }) {
                                    Text(
                                        stringResource(Res.string.yes),
                                        style = typo().bodySmall,
                                    )
                                }
                            },
                            text = {
                                Text(
                                    stringResource(Res.string.sleep_timer_off),
                                    style = typo().labelSmall,
                                )
                            },
                            title = {
                                Text(
                                    stringResource(Res.string.good_night),
                                    style = typo().bodySmall,
                                )
                            },
                        )
                    } else if (autoInstallCountdownSeconds != null) {
                        val sec = autoInstallCountdownSeconds ?: 0
                        val targetLabel = updateData?.tagName?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                        AlertDialog(
                            onDismissRequest = {
                                if (sec > 0) viewModel.cancelPendingAutoInstall()
                            },
                            title = {
                                Text(text = "Installing Streamify$targetLabel")
                            },
                            text = {
                                Text(
                                    text =
                                        if (sec > 0) {
                                            "Update verified. Installing in ${sec}s — the app will close briefly to apply the update."
                                        } else {
                                            "Installing verified update… Please wait."
                                        },
                                )
                            },
                            confirmButton = {
                                if (sec > 0) {
                                    TextButton(onClick = { viewModel.cancelPendingAutoInstall() }) {
                                        Text(text = "Postpone")
                                    }
                                }
                            },
                        )
                    } else if (shouldShowUpdateDialog) {
                        val response = updateData ?: return@Scaffold
                        val updatePolicyState by UpdateStateHolder.state.collectAsStateWithLifecycle()
                        val manifest = updatePolicyState.latestManifest
                        val binary = remember(response.tagName) {
                            resolveDeviceBinary(
                                tag = response.tagName,
                                artifacts = manifest?.artifacts ?: emptyMap(),
                            )
                        }
                        val downloadState by com.maxrave.simpmusic.data.update.PlatformUpdater.state.collectAsStateWithLifecycle()
                        val currentVersion = remember { VersionManager.getVersionName() }
                        StreamifyUpdateDialog(
                            targetVersion = response.tagName,
                            currentVersion = currentVersion,
                            releaseDate = response.releaseTime,
                            changelog = response.body,
                            binary = binary,
                            isBreaking = updatePolicyState.isBreaking,
                            urgency = updatePolicyState.urgency,
                            remainingHours = updatePolicyState.remainingHours,
                            downloadState = downloadState,
                            onRetryDownload = {
                                val sha = manifest?.artifacts?.values?.firstOrNull { it.url == binary.downloadUrl }?.sha256.orEmpty()
                                com.maxrave.simpmusic.data.update.PlatformUpdater.startDownload(
                                    tag = response.tagName,
                                    url = binary.downloadUrl,
                                    expectedSha256 = sha,
                                )
                            },
                            onOpenInBrowser = { openUrl(binary.downloadUrl) },
                            onConfirmUpdate = {
                                if (downloadState is com.maxrave.simpmusic.data.update.UpdateDownloadState.Ready) {
                                    com.maxrave.simpmusic.data.update.PlatformUpdater.installOrApply(
                                        onFallbackOpenUrl = { url -> openUrl(url) },
                                        fallbackUrl = binary.downloadUrl,
                                    )
                                } else {
                                    val sha = manifest?.artifacts?.values?.firstOrNull { it.url == binary.downloadUrl }?.sha256.orEmpty()
                                    com.maxrave.simpmusic.data.update.PlatformUpdater.startDownload(
                                        tag = response.tagName,
                                        url = binary.downloadUrl,
                                        expectedSha256 = sha,
                                    )
                                }
                            },
                            onSkipLaunch = {
                                shouldShowUpdateDialog = false
                                viewModel.setShowedUpdateDialog(false)
                                hasSkippedUpdateDialog = true
                            },
                        )
                    } else if (showNotificationPermissionDialog || showDesktopNotificationPermissionDialog) {
                    val dismissPermissionDialog = {
                        if (showDesktopNotificationPermissionDialog) {
                            onDismissDesktopNotificationPermissionDialog(false)
                        } else {
                            viewModel.dismissNotificationPermissionDialog(false)
                        }
                    }
                    AlertDialog(
                        onDismissRequest = {
                            dismissPermissionDialog()
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    if (showDesktopNotificationPermissionDialog) {
                                        onOpenDesktopNotificationSettings(false)
                                    } else {
                                        viewModel.dismissNotificationPermissionDialog(false)
                                        startupPermissionRequester.requestMissingPermissions()
                                    }
                                },
                            ) {
                                Text(
                                    stringResource(
                                        if (showDesktopNotificationPermissionDialog) {
                                            Res.string.settings
                                        } else {
                                            Res.string.yes
                                        },
                                    ),
                                    style = typo().bodySmall,
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = dismissPermissionDialog) {
                                Text(
                                    stringResource(Res.string.cancel),
                                    style = typo().bodySmall,
                                )
                            }
                        },
                        title = {
                            Text(
                                stringResource(Res.string.notification),
                                style = typo().labelSmall,
                            )
                        },
                        text = {
                            Column {
                                Text(
                                    stringResource(Res.string.this_app_needs_to_access_your_notification),
                                    style = typo().bodySmall,
                                )
                                if (!showDesktopNotificationPermissionDialog) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        "Also allows access to local audio files on your device for offline library playback.",
                                        style = typo().bodySmall,
                                    )
                                }
                            }
                        },
                    )
                } else if (showUnknownSourcesDialog) {
                    val dismissUnknownSources = {
                        showUnknownSourcesDialog = false
                    }
                    AlertDialog(
                        onDismissRequest = dismissUnknownSources,
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    dismissUnknownSources()
                                    startupPermissionRequester.requestUnknownSourcesPermission()
                                },
                            ) {
                                Text(
                                    stringResource(Res.string.settings),
                                    style = typo().bodySmall,
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = dismissUnknownSources) {
                                Text(
                                    stringResource(Res.string.cancel),
                                    style = typo().bodySmall,
                                )
                            }
                        },
                        title = {
                            Text(
                                "Install app updates",
                                style = typo().labelSmall,
                            )
                        },
                        text = {
                            Text(
                                "Allow Streamify to install unknown apps so nightly builds and automatic updates can install directly.",
                                style = typo().bodySmall,
                            )
                        },
                    )
                }
            }
            },
        )
                if (!isTabletLandscape) {
                    val predictiveSheetScale = remember { Animatable(1f) }
                    var isSettlingPredictiveRelease by remember { mutableStateOf(false) }
                    val predictiveProgressFlow = remember {
                        MutableSharedFlow<Float>(
                            extraBufferCapacity = 1,
                            onBufferOverflow = BufferOverflow.DROP_OLDEST,
                        )
                    }
                    LaunchedEffect(predictiveProgressFlow) {
                        predictiveProgressFlow.collect { progress ->
                            if (!isSettlingPredictiveRelease) {
                                predictiveSheetScale.snapTo(1f - 0.08f * progress)
                            }
                        }
                    }
                    LaunchedEffect(playerSheetState.isCollapsed) {
                        if (playerSheetState.isCollapsed && predictiveSheetScale.value != 1f) {
                            predictiveSheetScale.snapTo(1f)
                        }
                    }
                    PlayerBottomSheet(
                        state = playerSheetState,
                        externalContainerState = sheetContainerState,
                        preserveContentWhenCollapsed = true,
                        contentScale = { predictiveSheetScale.value },
                        expandedBackgroundColor = Color.Black,
                        background = {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.5f)),
                            )
                        },
                        onPredictiveBackProgress = { progress ->
                            isSettlingPredictiveRelease = false
                            predictiveProgressFlow.tryEmit(progress)
                        },
                        onPredictiveBackCancel = {
                            isSettlingPredictiveRelease = true
                            sheetCoroutineScope.launch {
                                try {
                                    predictiveSheetScale.settlePredictiveRelease(commit = false)
                                } finally {
                                    isSettlingPredictiveRelease = false
                                }
                            }
                        },
                    ) {
                        ForceDarkContent {
                            NowPlayingScreenContent(
                                sharedViewModel = viewModel,
                                navController = navController,
                                isExpanded = playerSheetState.isSettledExpanded,
                                isSheetCollapsed = playerSheetState.isCollapsed,
                                dismissIcon = SimpIcons.KeyboardArrowDown,
                                onDismiss = {
                                    sheetCoroutineScope.launch { predictiveSheetScale.snapTo(1f) }
                                    playerSheetState.collapseSoft()
                                },
                            )
                            com.streamify.sdui.ui.SduiPlayerOverlayHost(
                                navController = navController,
                            )
                        }
                    }
                    }
            },
        )
            }
        }
        }
    }
}
            }

        AnimatedVisibility(
            visible = needsTasteCalibration,
            enter = fadeIn(animationSpec = motionSpec(tween(280))),
            exit = fadeOut(animationSpec = motionSpec(tween(280))),
        ) {
            ForceDarkContent {
                TasteCalibrationScreen(
                    isEditMode = false,
                    onCompleted = {
                        // Completion updates DataStoreBrainConfigSource.hasCompletedCalibration reactively.
                    },
                    onDismiss = {
                        hasDismissedTasteCalibration = true
                    },
                )
            }
        }
    }
}
}
