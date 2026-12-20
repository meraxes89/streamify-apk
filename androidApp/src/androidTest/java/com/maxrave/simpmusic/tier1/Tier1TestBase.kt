package com.maxrave.simpmusic.tier1

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.simpmusic.MainActivity
import com.maxrave.simpmusic.ui.navigation.AppNavControllerHolder
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared harness for the Tier 1/2 emulator suites: real-graph navigation via
 * [AppNavControllerHolder] (the controller App.kt publishes), STARTED polling,
 * and route assertion against the live back stack. Screen composition
 * crashes kill the process and fail the instrumentation run outright, so
 * "route reached + activity STARTED + settle" is a true render smoke under
 * R8 — not a mock.
 */
abstract class Tier1TestBase {
    protected fun launcherIntent(): Intent {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertTrue("launch intent must resolve for ${context.packageName}", intent != null)
        return intent!!.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }

    protected fun seedOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Tier1Seed.seed(context)
    }

    /** Poll until STARTED (scenario.onActivity runs on the main thread). */
    protected fun awaitStarted(
        scenario: ActivityScenario<MainActivity>,
        timeoutMs: Long = 15_000,
    ) {
        val started = AtomicBoolean(false)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            scenario.onActivity { activity ->
                started.set(
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        !activity.isFinishing &&
                        !activity.isDestroyed,
                )
            }
            if (started.get()) return
            Thread.sleep(250)
        }
        assertTrue("MainActivity must reach STARTED within ${timeoutMs}ms", started.get())
    }

    protected fun awaitCondition(
        description: String,
        timeoutMs: Long = 10_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(250)
        }
        assertTrue("Timed out waiting for: $description", condition())
    }

    protected fun navController(): NavHostController {
        var controller: NavHostController? = null
        awaitCondition("AppNavControllerHolder published") {
            controller = AppNavControllerHolder.current
            controller != null
        }
        return controller!!
    }

    protected fun currentRoute(controller: NavHostController): String? {
        val route = AtomicReference<String?>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            route.set(controller.currentBackStackEntry?.destination?.route)
        }
        return route.get()
    }

    protected fun navigate(
        controller: NavHostController,
        route: Any,
    ) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            controller.navigate(route)
        }
    }

    /**
     * Visits one registry destination in the live scenario: navigate, wait for
     * its route (or the Home redirect for gated screens), let the first
     * composition settle, and re-assert the activity is alive and STARTED.
     */
    protected fun visit(
        scenario: ActivityScenario<MainActivity>,
        entry: Tier1Destination,
        settleMs: Long = 750,
    ) {
        awaitStarted(scenario)
        val controller = navController()
        navigate(controller, entry.build())
        val deadline = System.currentTimeMillis() + 10_000
        var route: String? = null
        while (System.currentTimeMillis() < deadline) {
            route = currentRoute(controller)
            if (route != null && route.contains(entry.name)) break
            if (entry.mayRedirectHome && route != null && route.contains("HomeDestination")) break
            Thread.sleep(250)
        }
        if (route == null || (!route.contains(entry.name) && !(entry.mayRedirectHome && route.contains("HomeDestination")))) {
            fail("route for ${entry.name} never became current (last route: $route)")
        }
        Thread.sleep(settleMs)
        awaitStarted(scenario, timeoutMs = 5_000)
    }

    protected inline fun <reified T : Any> resolveOnMain(scenario: ActivityScenario<MainActivity>): T {
        val resolved = AtomicReference<T?>()
        val failure = AtomicReference<Throwable?>()
        scenario.onActivity {
            try {
                resolved.set(
                    org.koin.mp.KoinPlatform
                        .getKoin()
                        .get<T>(),
                )
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        assertTrue("Koin resolution failed: ${failure.get()}", failure.get() == null)
        assertTrue("Koin must resolve ${T::class.java.simpleName}", resolved.get() != null)
        return resolved.get()!!
    }

    protected fun isPlaying(
        scenario: ActivityScenario<MainActivity>,
        player: com.maxrave.domain.mediaservice.player.MediaPlayerInterface,
    ): Boolean {
        val value = AtomicBoolean(false)
        scenario.onActivity {
            value.set(runCatching { player.isPlaying }.getOrDefault(false))
        }
        return value.get()
    }
}