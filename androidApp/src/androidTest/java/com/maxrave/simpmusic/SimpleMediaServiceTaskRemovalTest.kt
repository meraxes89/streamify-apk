package com.maxrave.simpmusic

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.media3.service.SimpleMediaService
import com.maxrave.media3.session.KillPrefOrigin
import com.maxrave.media3.session.PlaybackPreferencesCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Recents-removal journeys for the playback service (fix/s06-task-removed-v2key-fallback),
 * run by the `_ci-emulator.yml` Tier-1 lane on the `ciMinified` APK.
 *
 * These cover what the pure-JVM policy tests cannot: real DataStore → PlaybackPreferencesCache
 * → SimpleMediaService → CrossfadeExoPlayerAdapter wiring. Stock-emulator caveats: AOSP always
 * delivers `onTaskRemoved`, so the OEM-suppression branch cannot be isolated here (testD passes
 * via either path — its value is the finishing-destroy regression), and the lane runs with
 * `-noaudio`, so assertions are on player/session state, never on audible output.
 *
 * Method order matters: testA must run while the v2 key is untouched (fresh install state).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SimpleMediaServiceTaskRemovalTest {
    private class Env(
        val player: MediaPlayerInterface,
        val handler: MediaPlayerHandler,
        val prefsCache: PlaybackPreferencesCache,
        val dataStore: DataStoreManager,
    )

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

    private inline fun <reified T : Any> resolveOnMain(scenario: ActivityScenario<MainActivity>): T {
        val resolved = AtomicReference<T?>()
        val failure = AtomicReference<Throwable?>()
        scenario.onActivity {
            try {
                resolved.set(org.koin.mp.KoinPlatform.getKoin().get<T>())
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        assertTrue("Koin resolution failed: ${failure.get()}", failure.get() == null)
        assertTrue("Koin must resolve ${T::class.java.simpleName}", resolved.get() != null)
        return resolved.get()!!
    }

    private fun resolveEnv(scenario: ActivityScenario<MainActivity>): Env =
        Env(
            player = resolveOnMain(scenario),
            handler = resolveOnMain(scenario),
            prefsCache = resolveOnMain(scenario),
            dataStore = resolveOnMain(scenario),
        )

    private fun awaitCondition(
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

    /** Player getters stay on the application thread; read via the activity's main thread. */
    private fun isPlaying(
        scenario: ActivityScenario<MainActivity>,
        player: MediaPlayerInterface,
    ): Boolean {
        val value = AtomicBoolean(false)
        scenario.onActivity {
            value.set(runCatching { player.isPlaying }.getOrDefault(false))
        }
        return value.get()
    }

    /** 60 s of silence as a WAV in cacheDir — long enough that no test sees STATE_ENDED. */
    private fun writeSilentWav(context: Context): File {
        val sampleRate = 8_000
        val samples = sampleRate * 60
        val data = ByteArray(samples * 2)
        val out = ByteArrayOutputStream()
        fun writeU16LE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        fun writeU32LE(v: Int) {
            writeU16LE(v and 0xFFFF)
            writeU16LE((v ushr 16) and 0xFFFF)
        }
        out.write("RIFF".toByteArray())
        writeU32LE(36 + data.size)
        out.write("WAVEfmt ".toByteArray())
        writeU32LE(16)
        writeU16LE(1) // PCM
        writeU16LE(1) // mono
        writeU32LE(sampleRate)
        writeU32LE(sampleRate * 2)
        writeU16LE(2)
        writeU16LE(16)
        out.write("data".toByteArray())
        writeU32LE(data.size)
        out.write(data)
        val file = File(context.cacheDir, "task_removed_test_tone.wav")
        file.writeBytes(out.toByteArray())
        return file
    }

    private fun startSilentPlayback(
        scenario: ActivityScenario<MainActivity>,
        env: Env,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = writeSilentWav(context)
        val item =
            GenericMediaItem(
                mediaId = "task-removed-test-tone",
                uri = "file://${file.absolutePath}",
                metadata = GenericMediaMetadata.EMPTY,
            )
        scenario.onActivity {
            env.handler.addMediaItem(item, playWhenReady = true)
        }
        awaitCondition("silent test track isPlaying", 15_000) { isPlaying(scenario, env.player) }
    }

    private fun bindMusicService(scenario: ActivityScenario<MainActivity>): SimpleMediaService {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ref = AtomicReference<SimpleMediaService?>()
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName?,
                    binder: IBinder?,
                ) {
                    ref.set((binder as? SimpleMediaService.MusicBinder)?.service)
                }

                override fun onServiceDisconnected(name: ComponentName?) = Unit
            }
        val intent = Intent(context, SimpleMediaService::class.java)
        context.startService(intent)
        assertTrue(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        awaitCondition("MusicBinder connected", 10_000) { ref.get() != null }
        // Materialise the session generation plumbing before tests rely on it.
        scenario.onActivity { }
        return ref.get()!!
    }

    private fun awaitKillPrefTrue(env: Env) {
        runBlocking { env.dataStore.setKillServiceOnExit(true) }
        awaitCondition("kill preference hydrated true", 10_000) {
            env.prefsCache.killServiceOnExitHydrated && env.prefsCache.killServiceOnExit
        }
    }

    @Test
    fun testA_legacyPoisonedFalseIgnored_taskRemovedStopsPlayback() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            val env = resolveEnv(scenario)

            // Simulate a pre-v2 install: legacy key holds FALSE, v2 key untouched.
            runBlocking { env.dataStore.putString("kill_service_on_exit", DataStoreManager.FALSE) }
            awaitCondition("cache hydrated, legacy FALSE ignored", 10_000) {
                env.prefsCache.killServiceOnExitHydrated && env.prefsCache.killServiceOnExit
            }
            assertEquals(KillPrefOrigin.DATASTORE_TRUE, env.prefsCache.killServiceOnExitOrigin)

            val service = bindMusicService(scenario)
            startSilentPlayback(scenario, env)
            assertTrue(env.handler.activeSessionGeneration != 0L)

            scenario.onActivity { service.onTaskRemoved(null) }

            awaitCondition("session generation detached", 3_000) {
                env.handler.activeSessionGeneration == 0L
            }
            awaitCondition("playback stopped", 3_000) { !isPlaying(scenario, env.player) }
            Thread.sleep(2_000)
            assertEquals(0L, env.handler.activeSessionGeneration)
        }
    }

    @Test
    fun testB_explicitV2False_delegatesAndKeepsPlaying() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            val env = resolveEnv(scenario)

            runBlocking { env.dataStore.setKillServiceOnExit(false) }
            awaitCondition("explicit v2 false hydrated", 10_000) {
                env.prefsCache.killServiceOnExitOrigin == KillPrefOrigin.DATASTORE_EXPLICIT_FALSE
            }

            val service = bindMusicService(scenario)
            startSilentPlayback(scenario, env)

            scenario.onActivity { service.onTaskRemoved(null) }
            Thread.sleep(1_500)

            assertTrue("opted-out playback must survive task removal", isPlaying(scenario, env.player))

            scenario.onActivity { env.player.pause() }
            runBlocking { env.dataStore.setKillServiceOnExit(true) }
        }
    }

    @Test
    fun testC_rotationKeepsPlayingAndGeneration() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            val env = resolveEnv(scenario)
            awaitKillPrefTrue(env)

            startSilentPlayback(scenario, env)
            val generationBefore = env.handler.activeSessionGeneration
            assertTrue(generationBefore != 0L)

            scenario.recreate()
            awaitStarted(scenario)
            Thread.sleep(1_000)

            assertTrue("playback must survive recreation", isPlaying(scenario, env.player))
            assertEquals(generationBefore, env.handler.activeSessionGeneration)

            scenario.onActivity { env.player.pause() }
        }
    }

    @Test
    fun testD_finishingDestroyStopsPlayback() {
        val scenario = ActivityScenario.launch<MainActivity>(launcherIntent())
        awaitStarted(scenario)
        val env = resolveEnv(scenario)
        awaitKillPrefTrue(env)

        startSilentPlayback(scenario, env)
        assertTrue(env.handler.activeSessionGeneration != 0L)

        // Finishing destroy (Recents swipe / Back): platform onTaskRemoved and/or the
        // activity-side fallback must release the session within the grace window.
        scenario.close()

        awaitCondition("session generation detached after finish", 5_000) {
            env.handler.activeSessionGeneration == 0L
        }
        val playing = AtomicBoolean(true)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            playing.set(runCatching { env.player.isPlaying }.getOrDefault(false))
        }
        assertFalse(playing.get())
    }
}
