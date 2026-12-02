package com.streamify.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavController
import kotlin.time.TimeSource

/**
 * Pure time-window double-tap gate used by [StreamifyNavigator].
 */
internal class NavigationTapGate(
    private val windowMs: Long = StreamifyNavigator.DOUBLE_TAP_WINDOW_MS,
    private val clockMs: () -> Long,
) {
    private var lastNavTimeMs: Long? = null
    private var lastRouteKey: String? = null

    fun tryAcquire(routeKey: String): Boolean {
        val nowMs = clockMs()
        val prevMs = lastNavTimeMs
        if (routeKey == lastRouteKey && prevMs != null && (nowMs - prevMs) < windowMs) {
            return false
        }
        lastNavTimeMs = nowMs
        lastRouteKey = routeKey
        return true
    }

    fun reset() {
        lastNavTimeMs = null
        lastRouteKey = null
    }
}

/**
 * Centralized navigation dispatcher that enforces lifecycle and rapid double-tap guards
 * so tapping a card during an active exit transition or double-tapping cannot push duplicate
 * destinations onto the back stack.
 */
class StreamifyNavigator(
    private val navController: NavController,
    private val seedStore: NavigationSeedStore = NavigationSeedStore.shared,
    clockMs: () -> Long = defaultClockMs(),
) {
    private val tapGate = NavigationTapGate(clockMs = clockMs)

    fun navigate(
        route: Any,
        routeKey: String = route.toString(),
        seed: DestinationSeed? = null,
    ): Boolean {
        val currentEntry = navController.currentBackStackEntry
        if (currentEntry != null && currentEntry.lifecycle.currentState != Lifecycle.State.RESUMED) {
            return false
        }

        if (!tapGate.tryAcquire(routeKey)) {
            return false
        }

        if (seed != null) {
            seedStore.put(routeKey, seed)
            seedStore.setPendingHero(seed.heroKey)
        } else {
            seedStore.setPendingHero(null)
        }

        navController.navigate(route) {
            launchSingleTop = true
        }
        return true
    }

    fun popBack(): Boolean {
        tapGate.reset()
        seedStore.clearPendingHero()
        return navController.popBackStack()
    }

    companion object {
        const val DOUBLE_TAP_WINDOW_MS: Long = 350L

        private fun defaultClockMs(): () -> Long {
            val start = TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}

val LocalStreamifyNavigator: ProvidableCompositionLocal<StreamifyNavigator?> =
    staticCompositionLocalOf { null }

@Composable
fun rememberStreamifyNavigator(navController: NavController): StreamifyNavigator =
    remember(navController) { StreamifyNavigator(navController = navController) }

fun NavController.navigateGuarded(
    navigator: StreamifyNavigator?,
    route: Any,
    routeKey: String = route.toString(),
    seed: DestinationSeed? = null,
) {
    if (navigator != null) {
        navigator.navigate(route = route, routeKey = routeKey, seed = seed)
    } else {
        if (seed != null) {
            NavigationSeedStore.shared.put(routeKey, seed)
        }
        navigate(route) {
            launchSingleTop = true
        }
    }
}
