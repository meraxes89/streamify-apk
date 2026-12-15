package com.maxrave.simpmusic.ui.navigation.graph

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maxrave.simpmusic.expect.Orientation
import com.maxrave.simpmusic.expect.currentOrientation
import com.maxrave.simpmusic.expect.ui.isTier4SoftwareRasterizer
import com.maxrave.simpmusic.ui.navigation.AppScreenPolicies
import com.maxrave.simpmusic.ui.navigation.destination.home.AnalyticsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.HomeDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.WrappedDestination
import com.maxrave.simpmusic.ui.theme.ForceDarkContent
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.streamify.navigation.LocalNavigationSeedStore
import com.streamify.navigation.LocalStreamifyNavigator
import com.streamify.navigation.NavigationCapability
import com.streamify.navigation.StreamifyNavHost
import com.streamify.navigation.StreamifySharedTransitionLayout
import com.streamify.navigation.rememberStreamifyNavigator
import com.streamify.navigation.streamifyComposable
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.MixForYouDestination
import com.maxrave.simpmusic.ui.navigation.destination.player.FullscreenDestination
import com.maxrave.simpmusic.ui.navigation.destination.search.SearchDestination
import com.maxrave.simpmusic.ui.screen.home.HomeScreen
import com.maxrave.simpmusic.ui.screen.home.analytics.AnalyticsScreen
import com.maxrave.simpmusic.ui.screen.home.wrapped.WrappedScreen
import com.maxrave.simpmusic.ui.screen.library.LibraryScreen
import com.maxrave.simpmusic.ui.screen.library.MixForYouScreen
import com.maxrave.simpmusic.ui.screen.other.SearchScreen
import com.maxrave.simpmusic.ui.screen.player.FullscreenPlayer

internal val LocalNavInnerPadding = compositionLocalOf { PaddingValues(0.dp) }

@Composable
@ExperimentalMaterial3Api
@ExperimentalFoundationApi
fun AppNavigationGraph(
    innerPadding: PaddingValues,
    navController: NavHostController,
    startDestination: Any = HomeDestination,
    showNowPlayingSheet: () -> Unit = {},
    onScrolling: (onTop: Boolean) -> Unit = {},
) {
    val reduceMotion = LocalReduceMotion.current
    val heroesEnabled = NavigationCapability.heroesAllowed(
        reduceMotion = reduceMotion,
        tier4SoftwareRasterizer = isTier4SoftwareRasterizer(),
    )
    val navigator = LocalStreamifyNavigator.current ?: rememberStreamifyNavigator(navController)
    val seedStore = LocalNavigationSeedStore.current
    CompositionLocalProvider(
        LocalNavInnerPadding provides innerPadding,
        LocalStreamifyNavigator provides navigator,
    ) {
        StreamifySharedTransitionLayout(enabled = heroesEnabled) {
            StreamifyNavHost(
                navController = navController,
                startDestination = startDestination,
                policies = AppScreenPolicies.resolver,
                reduceMotion = reduceMotion,
                containerColor = MaterialTheme.colorScheme.background,
                hasActiveHero = {
                    heroesEnabled &&
                        currentOrientation() != Orientation.LANDSCAPE &&
                        seedStore.hasPendingHero()
                },
            ) {
            // Bottom bar destinations
            streamifyComposable<HomeDestination> {
                HomeScreen(
                    onScrolling = onScrolling,
                    navController = navController,
                )
            }
            streamifyComposable<SearchDestination> {
                SearchScreen(
                    navController = navController,
                )
            }
            streamifyComposable<LibraryDestination> {
                LibraryScreen(
                    innerPadding = LocalNavInnerPadding.current,
                    navController = navController,
                    onScrolling = onScrolling,
                )
            }
            // Only reachable as a tab while signed in to YouTube
            streamifyComposable<MixForYouDestination> {
                MixForYouScreen(
                    innerPadding = LocalNavInnerPadding.current,
                    navController = navController,
                    onScrolling = onScrolling,
                )
            }
            // Only reachable as a tab while local tracking is enabled.
            // Follows the app's ambient theme mode (light/dark/custom).
            streamifyComposable<AnalyticsDestination> {
                AnalyticsScreen(
                    navController = navController,
                    innerPadding = LocalNavInnerPadding.current,
                )
            }
            // Reached only from the Analytics screen's entry banner, so it inherits that screen's
            // gate on local tracking. ForceDarkContent for a different reason than Analytics: the reel
            // is drawn on its own near-black ground whatever the user's theme is, because it is an
            // event and because every card is also a share image that has to survive leaving the app.
            streamifyComposable<WrappedDestination> {
                ForceDarkContent {
                    WrappedScreen(
                        navController = navController,
                    )
                }
            }
            streamifyComposable<FullscreenDestination> {
                ForceDarkContent {
                    FullscreenPlayer(
                        navController,
                        showNowPlayingSheet = showNowPlayingSheet,
                    )
                }
            }
            // Home screen graph
            homeScreenGraph(navController = navController)
            // Library screen graph
            libraryScreenGraph(navController = navController)
            // List screen graph
            listScreenGraph(navController = navController)
            // Login screen graph
            loginScreenGraph(navController = navController)
            // Vault V3 screen graph
            vaultScreenGraph(navController = navController)
        }
        }
    }
}
