package com.maxrave.simpmusic.ui.navigation

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Structural regression guards for PR #419 / Issue #421 so platform-parity and
 * NavHost graph-identity invariants cannot silently regress.
 */
class NavigationRegressionTest {
    private fun repoFile(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun localFallbackBackHandlerIsProvidedAtAppRootBeforeScaffoldAndNowPlaying() {
        val appSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt")
        val providerIndex = appSource.indexOf("LocalFallbackBackHandler provides")
        val scaffoldIndex = appSource.indexOf("Scaffold(")
        val nowPlayingIndex = appSource.indexOf("PlayerBottomSheet(")

        assertTrue(providerIndex >= 0, "App.kt must provide LocalFallbackBackHandler")
        assertTrue(scaffoldIndex > providerIndex, "LocalFallbackBackHandler must wrap Scaffold")
        assertTrue(nowPlayingIndex > providerIndex, "LocalFallbackBackHandler must wrap PlayerBottomSheet")
        assertFalse(
            appSource.contains("StreamifySharedTransitionLayout"),
            "App.kt must not wrap NavHost in an inert StreamifySharedTransitionLayout",
        )
    }

    @Test
    fun nowPlayingSheetDisablesMaterialBackPressAndMountsPredictiveHandlerInsideSheet() {
        val source = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/player/NowPlayingScreen.kt")
        val sheetIndex = source.indexOf("ModalBottomSheet(")
        val handlerIndex = source.indexOf("PlatformPredictiveBackHandler(")

        assertTrue(sheetIndex >= 0, "NowPlayingScreen must render ModalBottomSheet")
        assertTrue(handlerIndex > sheetIndex, "PlatformPredictiveBackHandler must be inside ModalBottomSheet content")
        assertTrue(
            source.contains("shouldDismissOnBackPress = false"),
            "ModalBottomSheet must disable Material3 internal back press so PlatformPredictiveBackHandler owns it",
        )
        assertFalse(
            source.contains("settlePredictiveRelease(commit = true)"),
            "NowPlayingScreen must not launch settlePredictiveRelease(commit = true) concurrently with hideSheet()",
        )
        assertTrue(
            source.contains("predictiveProgressFlow.tryEmit"),
            "NowPlayingScreen must avoid launching a new coroutine per predictive-back frame",
        )
    }

    @Test
    fun graphsUseStreamifyComposableAndLocalNavInnerPaddingWithoutBareComposable() {
        val graphFiles = listOf(
            "AppNavigationGraph.kt",
            "HomeScreenGraph.kt",
            "LibraryScreenGraph.kt",
            "ListScreenGraph.kt",
            "LoginScreenGraph.kt",
        )
        for (name in graphFiles) {
            val source = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/navigation/graph/$name")
            assertFalse(
                source.contains("androidx.navigation.compose.composable"),
                "$name must use streamifyComposable, not bare composable",
            )
            assertFalse(
                source.contains("hideNavBar") || source.contains("showNavBar") || source.contains("hideBottomBar"),
                "$name must not thread imperative chrome callbacks",
            )
        }

        val appGraph = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/navigation/graph/AppNavigationGraph.kt")
        assertTrue(appGraph.contains("StreamifyNavHost("))
        assertTrue(appGraph.contains("LocalNavInnerPadding provides innerPadding"))
        assertTrue(appGraph.contains("LocalStreamifyNavigator provides"))
        assertTrue(appGraph.contains("containerColor = MaterialTheme.colorScheme.background"))
    }

    @Test
    fun homeNavigationUsesStreamifyNavigatorAndArtworkPaletteCacheWithoutHttpClient() {
        val homeSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/HomeScreen.kt")
        assertFalse(
            homeSource.contains("HttpClient(CIO)"),
            "HomeScreen must not instantiate HttpClient(CIO) inside composition",
        )
        assertFalse(
            homeSource.contains("rememberNetworkLoader("),
            "HomeScreen must not use rememberNetworkLoader for redundant artwork fetches",
        )
        assertTrue(
            homeSource.contains("ArtworkPaletteCache.shared"),
            "HomeScreen must hydrate header tint from ArtworkPaletteCache.shared",
        )
        assertTrue(
            homeSource.contains("LocalStreamifyNavigator.current"),
            "HomeScreen must dispatch navigation through LocalStreamifyNavigator",
        )

        val shelvesSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/HomeBrainShelves.kt")
        assertTrue(shelvesSource.contains("navigateGuarded("))

        val adapterSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdapterItems.kt")
        assertTrue(adapterSource.contains("navigateGuarded("))
    }

    @Test
    fun streamifyNavHostForwardsBuilderWithoutCapturingPolicies() {
        val navHostSource = repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/StreamifyNavHost.kt")
        assertTrue(
            navHostSource.contains("builder = builder,"),
            "StreamifyNavHost must forward builder directly to NavHost without wrapping or capturing policies",
        )
    }

    @Test
    fun allTopLevelTabSurfacesUseNavigateTopLevelTabWithoutRawStartPopUpTo() {
        val tabSurfaces = listOf(
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AppBottomNavigationBar.kt",
            "composeApp/src/androidMain/kotlin/com/maxrave/simpmusic/ui/component/LiquidGlassAppBottomNavigationBar.android.kt",
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/DesktopSidebar.kt",
        )
        for (path in tabSurfaces) {
            val source = repoFile(path)
            assertTrue(
                source.contains("navController.navigateTopLevelTab("),
                "$path must use navController.navigateTopLevelTab for symmetric tab transitions",
            )
            assertFalse(
                source.contains("popUpTo(navController.graph.startDestinationId)") ||
                    source.contains("popUpTo(graph.startDestinationId)"),
                "$path must not bypass navigateTopLevelTab with raw popUpTo(startDestinationId)",
            )
            assertTrue(
                source.contains("reloadDestinationIfNeeded("),
                "$path must preserve same-tab reloadDestinationIfNeeded handling",
            )
        }
    }

    @Test
    fun detailScreensUseSeededSkeletonsInsteadOfBareSpinnersAndAppDocksMiniPlayer() {
        val albumSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AlbumScreen.kt")
        assertTrue(albumSource.contains("LocalNavigationSeedStore.current"))
        assertTrue(albumSource.contains("SeededDetailLoadingSkeleton("))

        val playlistSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/PlaylistScreen.kt")
        assertTrue(playlistSource.contains("LocalNavigationSeedStore.current"))
        assertTrue(playlistSource.contains("SeededDetailLoadingSkeleton("))

        val moodSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/MoodScreen.kt")
        assertTrue(moodSource.contains("LocalNavigationSeedStore.current"))
        assertTrue(moodSource.contains("SeededListLoadingSkeleton("))

        val appSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt")
        assertTrue(appSource.contains("chromePolicy.showRailOnExpanded"))
        assertTrue(appSource.contains("isDockedMiniPlayerOnly"))
    }

    @Test
    fun heroExpandSharedElementsAndBlurGatingAreWired() {
        val adapterSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdapterItems.kt")
        assertTrue(adapterSource.contains("Modifier.sharedHero("))
        assertTrue(adapterSource.contains("memoryCacheKey(thumb)"))

        val skeletonSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/SeededDetailSkeleton.kt")
        assertTrue(skeletonSource.contains("Modifier.sharedHero("))
        assertTrue(skeletonSource.contains("placeholderMemoryCacheKey("))

        val albumSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AlbumScreen.kt")
        assertTrue(albumSource.contains("Modifier.sharedHero("))
        assertTrue(albumSource.contains("buildHeroImageRequest("))

        val heroRequestSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/HeroImageRequest.kt")
        assertTrue(heroRequestSource.contains("placeholderMemoryCacheKey("))
        assertTrue(albumSource.contains("allowBlur ="))

        val heroScaffoldSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CollectionHeroScaffold.kt")
        assertTrue(heroScaffoldSource.contains("Modifier.sharedHero("))
        assertTrue(heroScaffoldSource.contains("buildHeroImageRequest("))

        val playlistSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/PlaylistScreen.kt")
        assertTrue(playlistSource.contains("CollectionHeroHeader("))
        assertTrue(playlistSource.contains("allowBlur ="))
    }

    @Test
    fun tabSurfacesDoNotUseRawNavigateAndNavigatorPreservesReturnHero() {
        val tabSurfaces = listOf(
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AppBottomNavigationBar.kt",
            "composeApp/src/androidMain/kotlin/com/maxrave/simpmusic/ui/component/LiquidGlassAppBottomNavigationBar.android.kt",
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/DesktopSidebar.kt",
        )
        for (path in tabSurfaces) {
            val source = repoFile(path)
            assertFalse(
                source.contains("navController.navigate(screen.destination)"),
                "$path must not call raw navController.navigate(screen.destination) on same-tab fallback",
            )
        }

        val navigatorSource = repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/StreamifyNavigator.kt")
        assertTrue(
            navigatorSource.contains("seedStore.setPendingHero(seed.heroKey)"),
            "navigateGuarded fallback must set pendingHero on seedStore",
        )
        assertTrue(
            navigatorSource.contains("prepareForTopLevelTabSwitch()"),
            "StreamifyNavigator must expose prepareForTopLevelTabSwitch()",
        )
        val popBackBlock = navigatorSource.substringAfter("fun popBack(): Boolean {").substringBefore("fun prepareForTopLevelTabSwitch()")
        assertFalse(
            popBackBlock.contains("clearPendingHero()"),
            "popBack() must not clear pendingHero before popBackStack() so return hero morphs run",
        )

        val navHostSource = repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/StreamifyNavHost.kt")
        assertTrue(
            navHostSource.contains("prepareForTopLevelTabSwitch()"),
            "navigateTopLevelTab must reset navigator tapGate and clear pendingHero",
        )
        assertTrue(
            navHostSource.contains("LocalNavigationSeedStore.current"),
            "StreamifyNavHost must read LocalNavigationSeedStore.current for hero state",
        )
        assertTrue(
            navHostSource.contains("registry?.evict(entry.id)"),
            "streamifyComposable must evict NavEntranceRegistry entries on dispose",
        )
        assertTrue(
            navHostSource.contains("registry?.commitStaged(entry.id)"),
            "streamifyComposable must commit staged NavEntranceInfo via SideEffect",
        )
        assertFalse(
            navHostSource.contains("entranceRegistry.record("),
            "StreamifyNavHost transition lambdas must stage() rather than mutating SnapshotStateMap",
        )
        assertFalse(
            navHostSource.contains("bindPendingHeroEntryId(targetState.id)"),
            "StreamifyNavHost must bind pending hero outside transition lambdas, not mutate snapshot state there",
        )

        val staggeredSource = repoFile("streamify-modules/motion/src/commonMain/kotlin/com/streamify/motion/StaggeredEntrance.kt")
        val graphicsBlock = staggeredSource.substringAfter("this.graphicsLayer {")
        assertTrue(
            graphicsBlock.contains("progress.value"),
            "staggeredEnter must read progress.value inside graphicsLayer for draw-phase animation",
        )
    }

    @Test
    fun capabilityGateCircularSeedsBlurCacheAndScrubSettlingAreWired() {
        val navGraphSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/navigation/graph/AppNavigationGraph.kt")
        assertTrue(
            navGraphSource.contains("NavigationCapability.heroesAllowed("),
            "AppNavigationGraph must gate StreamifySharedTransitionLayout via NavigationCapability.heroesAllowed",
        )
        assertTrue(
            navGraphSource.contains("isTier4SoftwareRasterizer()"),
            "AppNavigationGraph must pass isTier4SoftwareRasterizer() into NavigationCapability.heroesAllowed",
        )
        assertTrue(
            navGraphSource.contains("hasActiveHero = {"),
            "AppNavigationGraph must thread heroesEnabled into StreamifyNavHost hasActiveHero",
        )
        assertTrue(
            navGraphSource.contains("!= Orientation.LANDSCAPE"),
            "AppNavigationGraph hasActiveHero gate must fall back to DepthPush in landscape",
        )

        val albumSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AlbumScreen.kt")
        assertTrue(
            albumSource.contains("enableSharedHero = uiState.loadState == LocalPlaylistState.PlaylistLoadState.Loading"),
            "AlbumScreen must detach skeleton sharedHero once loadState transitions to Success",
        )

        val playlistSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/PlaylistScreen.kt")
        assertTrue(
            playlistSource.contains("enableSharedHero = uiState is PlaylistUIState.Loading"),
            "PlaylistScreen must detach skeleton sharedHero once uiState transitions to Success",
        )

        val skeletonSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/SeededDetailSkeleton.kt")
        assertTrue(
            skeletonSource.contains("seed?.isCircularArtwork == true"),
            "SeededDetailLoadingSkeleton must honor DestinationSeed.isCircularArtwork",
        )

        val uiExtSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/extension/UIExt.kt")
        val blurFn = uiExtSource.substringAfter("fun sovereignBarBlurStyle(").substringBefore("fun ultraThinBarStyle(")
        assertTrue(
            blurFn.contains("remember(tint, tintAlpha, resolvedAllowBlur)"),
            "sovereignBarBlurStyle must remember HazeBlurStyle across unchanged inputs",
        )

        val nowPlayingSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/player/NowPlayingScreen.kt")
        assertTrue(
            nowPlayingSource.contains("isSettlingPredictiveRelease"),
            "NowPlayingScreen must guard predictive scrub snapTo against settlePredictiveRelease cancellation",
        )

        val policiesSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/navigation/AppScreenPolicies.kt")
        assertTrue(
            policiesSource.contains("35 destinations"),
            "AppScreenPolicies KDoc must match the 35 covered destinations",
        )
        val adrSource = repoFile("docs/adr/ADR-018-spatial-navigation-polish.md")
        assertTrue(adrSource.contains("id: ADR-018"))

        val appSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt")
        assertTrue(
            appSource.contains("LocalStreamifyNavigator provides navigator"),
            "App.kt must provide LocalStreamifyNavigator above Scaffold so tab bars and graphs share it",
        )
        assertTrue(
            appSource.contains("navigator = navigator"),
            "App.kt navigateTopLevelTab calls must pass navigator",
        )

        val navigatorSource = repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/StreamifyNavigator.kt")
        val fallbackBlock = navigatorSource.substringAfter("fun NavController.navigateGuarded(")
        assertTrue(
            fallbackBlock.contains("Lifecycle.State.RESUMED") && fallbackBlock.contains("tryAcquireFallback("),
            "navigateGuarded fallback must enforce RESUMED lifecycle and fallback tap gate",
        )

        assertTrue(
            skeletonSource.contains("seed?.entityId"),
            "SeededDetailLoadingSkeleton must consume DestinationSeed.entityId",
        )

        val viewModelModuleSource = repoFile(
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/di/ViewModelModule.kt",
        )
        assertTrue(
            viewModelModuleSource.contains("single {\n            LibraryViewModel(") &&
                viewModelModuleSource.contains("single {\n            HomeViewModel(") &&
                viewModelModuleSource.contains("single {\n            AnalyticsViewModel("),
            "Tab ViewModels must be Koin singles (like SearchViewModel) so tab switches keep their state",
        )
    }

    @Test
    fun backPriorityCoordinatorAndBridgeAreWiredInAppAndNavHost() {
        val appSource = repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt")
        val navHostSource =
            repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/StreamifyNavHost.kt")
        val navHostIndex = navHostSource.indexOf("NavHost(")
        val promoteIndex = navHostSource.indexOf("ensureBridgeAboveNavHost()")

        assertTrue(appSource.contains("LocalBackCoordinator provides backCoordinator"))
        assertTrue(appSource.contains("InstallPlatformBackBridge(backCoordinator)"))
        assertTrue(navHostIndex >= 0 && promoteIndex > navHostIndex)
    }

    @Test
    fun noDirectAndroidxBackHandlerImportsOutsideNavigationAndroidMain() {
        val forbidden =
            listOf(
                "import androidx.activity.compose.BackHandler",
                "import androidx.activity.compose.PredictiveBackHandler",
            )
        val allowedSuffix = "streamify-modules/navigation/src/androidMain"
        val roots =
            listOf(
                File("composeApp/src"),
                File("../composeApp/src"),
                File("streamify-modules"),
                File("../streamify-modules"),
            ).filter { it.isDirectory }
                .distinctBy { it.canonicalPath }

        val violations = mutableListOf<String>()
        for (root in roots) {
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val normalizedPath = file.path.replace('\\', '/')
                    if (normalizedPath.contains(allowedSuffix)) return@forEach
                    val lines = file.readLines()
                    for (line in lines) {
                        val trimmed = line.trim()
                        for (token in forbidden) {
                            if (trimmed == token || trimmed.startsWith("$token ")) {
                                violations += "$normalizedPath contains forbidden '$token'"
                            }
                        }
                    }
                }
        }
        assertTrue(
            violations.isEmpty(),
            "Direct AndroidX BackHandler/PredictiveBackHandler imports bypass BackPriorityCoordinator:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun platformBackHandlersRequireExplicitBackLayer() {
        val expectBackHandler =
            repoFile("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/expect/ui/PlatformBackHandler.kt")
        val expectPredictive =
            repoFile("streamify-modules/navigation/src/commonMain/kotlin/com/streamify/navigation/PredictiveBack.kt")
        assertTrue(expectBackHandler.contains("layer: BackLayer,"))
        assertTrue(expectPredictive.contains("layer: BackLayer,"))
        assertFalse(expectBackHandler.contains("layer: BackLayer ="))
        assertFalse(expectPredictive.contains("layer: BackLayer ="))
    }
}
