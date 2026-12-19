package com.maxrave.simpmusic

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Tier 1 minified-emulator journeys (Trap 4), run against the `ciMinified`
 * (R8) APK by `_ci-emulator.yml` on merge-queue/`main` — never on PRs.
 *
 * Unlike the original 2-second [LaunchSmokeTest] (resumed-frame only), these
 * poll for STARTED and resolve the media-player singleton on the main
 * thread: the ANDROID-1 init-order NPE fired exactly there (service bind →
 * Koin `MediaPlayerInterface` creation), after the first frame. Resumed is
 * not enough.
 */
@RunWith(AndroidJUnit4::class)
class Tier1JourneysTest {
    private fun launcherIntent(): Intent {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertTrue("launch intent must resolve for ${context.packageName}", intent != null)
        return intent!!.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }

    /** Poll until STARTED (scenario.onActivity runs on the main thread). */
    private fun awaitStarted(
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

    @Test
    fun coldStartResolvesMediaPlayerSingleton() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            // The ANDROID-1 path: resolving MediaPlayerInterface constructs
            // CrossfadeExoPlayerAdapter (+ ExoPlayer) — any init-order or
            // R8-stripping failure surfaces here, on the main thread.
            val resolved = AtomicReference<MediaPlayerInterface?>()
            val failure = AtomicReference<Throwable?>()
            scenario.onActivity { _ ->
                try {
                    resolved.set(
                        org.koin.mp.KoinPlatform
                            .getKoin()
                            .get<MediaPlayerInterface>(),
                    )
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }
            assertTrue("MediaPlayerInterface resolution failed: ${failure.get()}", failure.get() == null)
            assertTrue("MediaPlayerInterface must resolve", resolved.get() != null)
        }
    }

    @Test
    fun recreateSurvivesConfigChange() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            scenario.recreate()
            awaitStarted(scenario)
        }
    }

    @Test
    fun deepLinksDoNotCrash() {
        val resolvableUris =
            listOf(
                "streamify://callback?code=test",
                "streamify://jam?id=test",
                "streamify://blend/invalid",
                "https://streamify.app/blend/invalid",
                "https://youtu.be/dQw4w9WgXcQ",
                "simpmusic://recognize",
                "wordbyword://lastfm-auth?token=test",
            )
        val expectedUnresolvableUris =
            listOf(
                // No host; manifest only registers callback/jam/blend hosts for streamify://.
                "streamify://",
            )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (uri in resolvableUris) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            // Deliver exactly like the OS would: resolve through the manifest
            // intent-filters first (ActivityScenario.launch requires an
            // explicit component). Fail loudly if a declared deep link stops resolving.
            val resolved = context.packageManager.queryIntentActivities(intent, 0).firstOrNull()
            assertTrue("expected deep link to resolve: $uri", resolved != null)
            intent.component =
                ComponentName(resolved!!.activityInfo.packageName, resolved.activityInfo.name)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                awaitStarted(scenario, timeoutMs = 10_000)
            }
        }
        for (uri in expectedUnresolvableUris) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            val resolved = context.packageManager.queryIntentActivities(intent, 0).firstOrNull()
            assertTrue("expected bare scheme URI not to resolve: $uri", resolved == null)
        }
    }
}