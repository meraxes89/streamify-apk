package com.maxrave.simpmusic.tier1

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.maxrave.simpmusic.MainActivity
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tier 2 deep screens suite (nightly, full androidTest run on ciMinified):
 * every registry destination — including the Tier 2-only player, vault
 * preview and admin entries — renders, then survives a configuration-change
 * recreate with its route intact. Generated from Tier1Destinations; the
 * registry/graph parity guard lives in Tier1DestinationRegistryTest (PR gate).
 */
@RunWith(AndroidJUnit4::class)
class Tier2ScreensDeepTest : Tier1TestBase() {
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
    fun deepVisitsHome() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("HomeDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsSearch() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("SearchDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsLibrary() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("LibraryDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsMixForYou() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("MixForYouDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAnalytics() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AnalyticsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsWrapped() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("WrappedDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAnnouncementInbox() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AnnouncementInboxDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAppLog() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AppLogDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsCredit() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("CreditDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsListenTogether() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("ListenTogetherDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsListenTogetherSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("ListenTogetherSettingsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsNotification() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("NotificationDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("SettingsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsTasteCalibration() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("TasteCalibrationDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAdminDashboard() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AdminDashboardDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAdminListenerDetail() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AdminListenerDetailDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsMood() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("MoodDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsLibraryDynamicPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("LibraryDynamicPlaylistDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsAlbum() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("AlbumDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsArtist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("ArtistDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsArtistAllSongs() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("ArtistAllSongsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsBrowse() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("BrowseDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsLocalPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("LocalPlaylistDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsMoreAlbums() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("MoreAlbumsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsPlaylist() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("PlaylistDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsPodcast() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("PodcastDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("LoginDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsSpotifyLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("SpotifyLoginDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsDiscordLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("DiscordLoginDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsLastfmLogin() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("LastfmLoginDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsFullscreen() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("FullscreenDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsVaultGate() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("VaultGateDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsVaultWorkspace() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("VaultWorkspaceDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsVaultPreview() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("VaultPreviewDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }

    @Test
    fun deepVisitsVaultStorageSettings() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            val entry = Tier1Destinations.byName("VaultStorageSettingsDestination")
            visit(scenario, entry)
            scenario.recreate()
            awaitStarted(scenario)
            val route = currentRoute(navController())
            assertTrue(
                "route lost after recreate for ${entry.name} (route: $route)",
                route != null &&
                    (
                        route.contains(entry.name) ||
                            (entry.mayRedirectHome && route.contains("HomeDestination"))
                    ),
            )
        }
    }
}