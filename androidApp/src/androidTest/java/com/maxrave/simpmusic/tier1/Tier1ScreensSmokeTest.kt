package com.maxrave.simpmusic.tier1

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.maxrave.simpmusic.MainActivity
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tier 1 all-screens render smoke on the ciMinified (R8) APK: every registry
 * destination without a live player queue / vault fixture / admin session is
 * navigated to in the REAL graph, must become the current route, compose its
 * first frame without crashing, and keep MainActivity STARTED. One test per
 * destination (generated from Tier1Destinations) so failures name the screen.
 * The registry itself is pinned to the graph by Tier1DestinationRegistryTest
 * on the PR fast gate.
 */
@RunWith(AndroidJUnit4::class)
class Tier1ScreensSmokeTest : Tier1TestBase() {
    companion object {
        @JvmStatic
        @BeforeClass
        fun seed() {
            Tier1Seed.seed(
                androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation()
                    .targetContext,
            )
        }
    }

    @Test
    fun visitsHome() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("HomeDestination"))
        }
    }

    @Test
    fun visitsSearch() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("SearchDestination"))
        }
    }

    @Test
    fun visitsLibrary() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("LibraryDestination"))
        }
    }

    @Test
    fun visitsMixForYou() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("MixForYouDestination"))
        }
    }

    @Test
    fun visitsAnalytics() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("AnalyticsDestination"))
        }
    }

    @Test
    fun visitsWrapped() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("WrappedDestination"))
        }
    }

    @Test
    fun visitsAnnouncementInbox() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("AnnouncementInboxDestination"))
        }
    }

    @Test
    fun visitsAppLog() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("AppLogDestination"))
        }
    }

    @Test
    fun visitsCredit() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("CreditDestination"))
        }
    }

    @Test
    fun visitsListenTogether() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("ListenTogetherDestination"))
        }
    }

    @Test
    fun visitsListenTogetherSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("ListenTogetherSettingsDestination"))
        }
    }

    @Test
    fun visitsNotification() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("NotificationDestination"))
        }
    }

    @Test
    fun visitsSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("SettingsDestination"))
        }
    }

    @Test
    fun visitsTasteCalibration() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("TasteCalibrationDestination"))
        }
    }

    @Test
    fun visitsMood() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("MoodDestination"))
        }
    }

    @Test
    fun visitsLibraryDynamicPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("LibraryDynamicPlaylistDestination"))
        }
    }

    @Test
    fun visitsAlbum() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("AlbumDestination"))
        }
    }

    @Test
    fun visitsArtist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("ArtistDestination"))
        }
    }

    @Test
    fun visitsArtistAllSongs() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("ArtistAllSongsDestination"))
        }
    }

    @Test
    fun visitsBrowse() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("BrowseDestination"))
        }
    }

    @Test
    fun visitsLocalPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("LocalPlaylistDestination"))
        }
    }

    @Test
    fun visitsMoreAlbums() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("MoreAlbumsDestination"))
        }
    }

    @Test
    fun visitsPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("PlaylistDestination"))
        }
    }

    @Test
    fun visitsPodcast() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("PodcastDestination"))
        }
    }

    @Test
    fun visitsLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("LoginDestination"))
        }
    }

    @Test
    fun visitsSpotifyLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("SpotifyLoginDestination"))
        }
    }

    @Test
    fun visitsDiscordLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("DiscordLoginDestination"))
        }
    }

    @Test
    fun visitsLastfmLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("LastfmLoginDestination"))
        }
    }

    @Test
    fun visitsVaultGate() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("VaultGateDestination"))
        }
    }

    @Test
    fun visitsVaultWorkspace() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("VaultWorkspaceDestination"))
        }
    }

    @Test
    fun visitsVaultStorageSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            visit(scenario, Tier1Destinations.byName("VaultStorageSettingsDestination"))
        }
    }
}