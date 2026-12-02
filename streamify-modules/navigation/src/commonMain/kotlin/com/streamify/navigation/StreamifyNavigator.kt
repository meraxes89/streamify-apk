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
            seedStore.clearPendingHero()
        }

        navController.navigate(route) {
            launchSingleTop = true
        }
        if (seed?.heroKey != null) {
            navController.currentBackStackEntry?.id?.let { entryId ->
                seedStore.bindPendingHeroEntryId(entryId)
            }
        }
        return true
    }

    /**
     * Pops the current destination while keeping any active hero key intact for the
     * return transition; [StreamifyNavHost] clears the pending hero once the back stack
     * settles on the non-hero destination.
     */
    fun popBack(): Boolean {
        tapGate.reset()
        return navController.popBackStack()
    }

    /**
     * Resets tap-gate state and clears any pending hero before switching top-level tabs.
     */
    fun prepareForTopLevelTabSwitch() {
        tapGate.reset()
        seedStore.clearPendingHero()
    }

    companion object {
        const val DOUBLE_TAP_WINDOW_MS: Long = 350L

        private val fallbackTapGate = NavigationTapGate(clockMs = defaultClockMs())

        internal fun tryAcquireFallback(routeKey: String): Boolean =
            fallbackTapGate.tryAcquire(routeKey)

        internal fun resetFallbackTapGate() {
            fallbackTapGate.reset()
        }

        private fun defaultClockMs(): () -> Long {
            val start = TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}

val LocalStreamifyNavigator: ProvidableCompositionLocal<StreamifyNavigator?> =
    staticCompositionLocalOf { null }

@Composable
fun rememberStreamifyNavigator(
    navController: NavController,
    seedStore: NavigationSeedStore = LocalNavigationSeedStore.current,
): StreamifyNavigator =
    remember(navController, seedStore) {
        StreamifyNavigator(navController = navController, seedStore = seedStore)
    }

fun NavController.navigateGuarded(
    navigator: StreamifyNavigator?,
    route: Any,
    routeKey: String = route.toString(),
    seed: DestinationSeed? = null,
    seedStore: NavigationSeedStore = NavigationSeedStore.shared,
): Boolean {
    if (navigator != null) {
        return navigator.navigate(route = route, routeKey = routeKey, seed = seed)
    }
    val currentEntry = currentBackStackEntry
    if (currentEntry != null && currentEntry.lifecycle.currentState != Lifecycle.State.RESUMED) {
        return false
    }
    if (!StreamifyNavigator.tryAcquireFallback(routeKey)) {
        return false
    }
    if (seed != null) {
        seedStore.put(routeKey, seed)
        seedStore.setPendingHero(seed.heroKey)
    } else {
        seedStore.clearPendingHero()
    }
    navigate(route) {
        launchSingleTop = true
    }
    if (seed?.heroKey != null) {
        currentBackStackEntry?.id?.let { entryId ->
            seedStore.bindPendingHeroEntryId(entryId)
        }
    }
    return true
}
