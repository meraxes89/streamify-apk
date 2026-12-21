package com.streamify.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.flow.map

@PublishedApi
internal val LocalNavContainerColor = staticCompositionLocalOf { Color.Unspecified }

/**
 * Single `NavHost` wrapper that preserves graph identity across policy or configuration changes.
 *
 * [policies] and [reduceMotion] are evaluated only inside the NavHost-level transition lambdas,
 * never captured inside [builder], so updating policies never rebuilds the `NavGraph` or clears
 * the back stack. Destinations built with [streamifyComposable] must not override transition
 * lambdas locally.
 */
@Composable
fun StreamifyNavHost(
    navController: NavHostController,
    startDestination: Any,
    policies: PolicyResolver,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    containerColor: Color = Color.Unspecified,
    hasActiveHero: (() -> Boolean)? = null,
    builder: NavGraphBuilder.() -> Unit,
) {
    val entranceRegistry = remember { NavEntranceRegistry() }
    val seedStore = LocalNavigationSeedStore.current
    val resolvedHasActiveHero = hasActiveHero ?: { seedStore.hasPendingHero() }
    val resolvedHasActiveHeroState = rememberUpdatedState(resolvedHasActiveHero)
    val currentEntry by navController.currentBackStackEntryAsState()
    val visibleEntries by navController.visibleEntries.collectAsState()

    // Bind pending hero to the settled entry outside transition lambdas (no snapshot
    // mutation during transition evaluation), then clear pending hero only after a
    // pop/transition settles on a non-hero destination, preserving the hero state
    // during return popEnter/popExit transitions.
    LaunchedEffect(currentEntry?.id, visibleEntries.size, seedStore) {
        currentEntry?.id?.let(seedStore::bindPendingHeroEntryId)
        if (visibleEntries.size <= 1 && seedStore.hasPendingHero()) {
            val heroEntryId = seedStore.pendingHeroEntryId()
            if (heroEntryId == null || currentEntry?.id != heroEntryId) {
                seedStore.clearPendingHero()
            }
        }
    }

    CompositionLocalProvider(
        LocalNavEntranceRegistry provides entranceRegistry,
        LocalNavContainerColor provides containerColor,
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = modifier,
            enterTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = false,
                    reduceMotion = reduceMotion,
                    hasActiveHero = resolvedHasActiveHeroState.value(),
                )
                entranceRegistry.stage(targetState.id, spec)
                MotionResolver.enterTransition(spec)
            },
            exitTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = false,
                    reduceMotion = reduceMotion,
                    hasActiveHero = resolvedHasActiveHeroState.value(),
                )
                MotionResolver.exitTransition(spec)
            },
            popEnterTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = true,
                    reduceMotion = reduceMotion,
                    hasActiveHero = resolvedHasActiveHeroState.value(),
                )
                entranceRegistry.stage(targetState.id, spec)
                MotionResolver.enterTransition(spec)
            },
            popExitTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = true,
                    reduceMotion = reduceMotion,
                    hasActiveHero = resolvedHasActiveHeroState.value(),
                )
                MotionResolver.exitTransition(spec)
            },
            builder = builder,
        )

        val backCoordinator = LocalBackCoordinator.current
        val hasNavBackStack by
            remember(navController) {
                navController.currentBackStack.map { it.size > 1 }
            }.collectAsState(initial = false)
        DisposableEffect(backCoordinator, hasNavBackStack) {
            // Runs strictly AFTER NavHost's own DisposableEffect inside Scaffold's
            // SubcomposeLayout pass, guaranteeing AndroidBackBridge stays above NavHost.
            backCoordinator?.ensureBridgeAboveNavHost()
            onDispose {}
        }
    }
}

/**
 * Reactively derives the current [ChromePolicy] from [navController]'s back stack entry.
 */
@Composable
fun rememberChromePolicy(
    navController: NavHostController,
    policies: PolicyResolver,
): State<ChromePolicy> {
    val entryState = navController.currentBackStackEntryAsState()
    return remember(entryState, policies) {
        derivedStateOf {
            policies.policyFor(entryState.value?.destination).chrome
        }
    }
}

/**
 * Registers a typed destination inside [StreamifyNavHost] and provides
 * [LocalNavAnimatedVisibilityScope] and [LocalNavEntranceInfo] to its content without setting
 * per-destination transition lambdas that would shadow [StreamifyNavHost]'s pair-based resolver.
 */
inline fun <reified T : Any> NavGraphBuilder.streamifyComposable(
    noinline content: @Composable AnimatedVisibilityScope.(NavBackStackEntry) -> Unit,
) {
    composable<T> { entry ->
        val registry = LocalNavEntranceRegistry.current
        val fallbackInfo = remember(entry.id) {
            NavEntranceInfo(
                entryId = entry.id,
                isPop = false,
                motionKind = MotionKind.None,
                durationMillis = 0,
            )
        }
        SideEffect {
            registry?.commitStaged(entry.id)
        }
        DisposableEffect(entry.id, registry) {
            onDispose {
                registry?.evict(entry.id)
            }
        }
        val entranceInfo = registry?.infoFor(entry.id) ?: fallbackInfo
        val containerColor = LocalNavContainerColor.current
        CompositionLocalProvider(
            LocalNavAnimatedVisibilityScope provides this,
            LocalNavEntranceInfo provides entranceInfo,
        ) {
            if (containerColor != Color.Unspecified) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(containerColor),
                ) {
                    content(entry)
                }
            } else {
                content(entry)
            }
        }
    }
}

/**
 * Navigates to a top-level tab symmetrically: if [destination] is already on the back stack,
 * pops back to it so `popEnter`/`popExit` transitions run; otherwise navigates with
 * `saveState`/`restoreState` and `launchSingleTop`. Clears any pending hero and resets
 * [navigator]'s tap gate so tab switches never inherit stale detail-push state.
 */
fun <T : Any> NavController.navigateTopLevelTab(
    destination: T,
    navigator: StreamifyNavigator? = null,
    seedStore: NavigationSeedStore = NavigationSeedStore.shared,
) {
    if (navigator != null) {
        navigator.prepareForTopLevelTabSwitch()
    } else {
        StreamifyNavigator.resetFallbackTapGate()
        seedStore.clearPendingHero()
    }
    val popped = popBackStack(route = destination, inclusive = false)
    if (!popped) {
        navigate(destination) {
            popUpTo(graph.startDestinationId) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }
}
