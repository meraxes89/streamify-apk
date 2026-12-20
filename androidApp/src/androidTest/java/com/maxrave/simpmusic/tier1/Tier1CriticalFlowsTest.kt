package com.maxrave.simpmusic.tier1

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.simpmusic.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Critical user flows on the ciMinified (R8) APK, nightly Tier 1 lane:
 * seeded-track playback (real ExoPlayer state on the stock `-noaudio`
 * emulator), Fullscreen player entry, and like/theme persistence across a
 * full activity relaunch. Assertions are on observable state (player
 * singleton, Room, DataStore) — never pixels — so these stay deterministic.
 */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class Tier1CriticalFlowsTest : Tier1TestBase() {
    companion object {
        @JvmStatic
        @BeforeClass
        fun seed() {
            Tier1Seed.seed(
                InstrumentationRegistry.getInstrumentation().targetContext,
            )
        }
    }

    @Test
    fun playsSeededTrackAndOpensFullscreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = Tier1Seed.writeSilentWav(context)
        val mediaId = "vault_private://tier1-seed-tone"
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            awaitStarted(scenario)
            val handler = resolveOnMain<MediaPlayerHandler>(scenario)
            val player = resolveOnMain<MediaPlayerInterface>(scenario)
            scenario.onActivity {
                handler.addMediaItem(
                    GenericMediaItem(
                        mediaId = mediaId,
                        uri = "file://${wav.absolutePath}",
                        metadata = GenericMediaMetadata(title = Tier1Seed.SONG_TITLE, artist = Tier1Seed.ARTIST_NAME),
                    ),
                    playWhenReady = true,
                )
            }
            awaitCondition("seeded track isPlaying", timeoutMs = 15_000) { isPlaying(scenario, player) }
            assertEquals(mediaId, handler.nowPlaying.value?.mediaId)
            visit(scenario, Tier1Destinations.byName("FullscreenDestination"))
            scenario.onActivity { player.pause() }
        }
    }

    @Test
    fun likeSurvivesRelaunch() {
        try {
            runBlocking { Tier1Seed.setLiked(Tier1Seed.LIKE_VIDEO_ID, liked = true) }
            ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
                awaitStarted(scenario)
            }
            ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
                awaitStarted(scenario)
                val likedIds = runBlocking { Tier1Seed.likedVideoIds() }
                assertTrue(
                    "liked seed song must persist across relaunch (liked: $likedIds)",
                    likedIds.contains(Tier1Seed.LIKE_VIDEO_ID),
                )
            }
        } finally {
            runBlocking { Tier1Seed.setLiked(Tier1Seed.LIKE_VIDEO_ID, liked = false) }
        }
    }

    @Test
    fun themeSettingSurvivesRelaunch() {
        var dataStore: DataStoreManager? = null
        try {
            ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
                awaitStarted(scenario)
                dataStore = resolveOnMain<DataStoreManager>(scenario)
                runBlocking { dataStore!!.setThemeMode(DataStoreManager.THEME_MODE_DARK) }
                visit(scenario, Tier1Destinations.byName("SettingsDestination"))
            }
            ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
                awaitStarted(scenario)
                val ds = resolveOnMain<DataStoreManager>(scenario)
                val mode = runBlocking { ds.themeMode.first() }
                assertEquals(DataStoreManager.THEME_MODE_DARK, mode)
            }
        } finally {
            dataStore?.let { ds ->
                runBlocking { ds.setThemeMode(DataStoreManager.THEME_MODE_SYSTEM) }
            }
        }
    }
}