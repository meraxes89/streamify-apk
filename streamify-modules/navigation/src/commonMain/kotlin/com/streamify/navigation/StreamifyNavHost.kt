package com.streamify.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState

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
    builder: NavGraphBuilder.() -> Unit,
) {
    val entranceRegistry = remember { NavEntranceRegistry() }

    CompositionLocalProvider(LocalNavEntranceRegistry provides entranceRegistry) {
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
                )
                entranceRegistry.record(targetState.id, spec)
                MotionResolver.enterTransition(spec)
            },
            exitTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = false,
                    reduceMotion = reduceMotion,
                )
                MotionResolver.exitTransition(spec)
            },
            popEnterTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = true,
                    reduceMotion = reduceMotion,
                )
                entranceRegistry.record(targetState.id, spec)
                MotionResolver.enterTransition(spec)
            },
            popExitTransition = {
                val spec = MotionResolver.resolve(
                    initial = policies.policyFor(initialState.destination),
                    target = policies.policyFor(targetState.destination),
                    pop = true,
                    reduceMotion = reduceMotion,
                )
                MotionResolver.exitTransition(spec)
            },
            builder = builder,
        )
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
        val entranceInfo = remember(entry.id, registry) {
            registry?.infoFor(entry.id) ?: NavEntranceInfo(
                entryId = entry.id,
                isPop = false,
                motionKind = MotionKind.None,
                durationMillis = 0,
            )
        }
        CompositionLocalProvider(
            LocalNavAnimatedVisibilityScope provides this,
            LocalNavEntranceInfo provides entranceInfo,
        ) {
            content(entry)
        }
    }
}

/**
 * Navigates to a top-level tab symmetrically: if [destination] is already on the back stack,
 * pops back to it so `popEnter`/`popExit` transitions run; otherwise navigates with
 * `saveState`/`restoreState` and `launchSingleTop`.
 */
fun <T : Any> NavController.navigateTopLevelTab(destination: T) {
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
