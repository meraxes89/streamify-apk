package com.maxrave.simpmusic.ui.navigation

import androidx.navigation.NavDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AdminDashboardDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AdminListenerDetailDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AnalyticsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AnnouncementInboxDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AppLogDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.CreditDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.HomeDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.MoodDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.NotificationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.TasteCalibrationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.WrappedDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDynamicPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.MixForYouDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistAllSongsDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.BrowseDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.MoreAlbumsDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PodcastDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.DiscordLoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.LastfmLoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.LoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.SpotifyLoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.player.FullscreenDestination
import com.maxrave.simpmusic.ui.navigation.destination.search.SearchDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.streamify.navigation.MotionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppScreenPoliciesTest {
    private val allRouteKeys: List<String> = listOf(
        AppScreenPolicies.routeKey<HomeDestination>(),
        AppScreenPolicies.routeKey<SearchDestination>(),
        AppScreenPolicies.routeKey<LibraryDestination>(),
        AppScreenPolicies.routeKey<MixForYouDestination>(),
        AppScreenPolicies.routeKey<AnalyticsDestination>(),
        AppScreenPolicies.routeKey<WrappedDestination>(),
        AppScreenPolicies.routeKey<FullscreenDestination>(),
        AppScreenPolicies.routeKey<AdminDashboardDestination>(),
        AppScreenPolicies.routeKey<AdminListenerDetailDestination>(),
        AppScreenPolicies.routeKey<CreditDestination>(),
        AppScreenPolicies.routeKey<AnnouncementInboxDestination>(),
        AppScreenPolicies.routeKey<AppLogDestination>(),
        AppScreenPolicies.routeKey<MoodDestination>(),
        AppScreenPolicies.routeKey<ListenTogetherDestination>(),
        AppScreenPolicies.routeKey<ListenTogetherSettingsDestination>(),
        AppScreenPolicies.routeKey<NotificationDestination>(),
        AppScreenPolicies.routeKey<SettingsDestination>(),
        AppScreenPolicies.routeKey<TasteCalibrationDestination>(),
        AppScreenPolicies.routeKey<LibraryDynamicPlaylistDestination>(),
        AppScreenPolicies.routeKey<AlbumDestination>(),
        AppScreenPolicies.routeKey<ArtistDestination>(),
        AppScreenPolicies.routeKey<ArtistAllSongsDestination>(),
        AppScreenPolicies.routeKey<LocalPlaylistDestination>(),
        AppScreenPolicies.routeKey<MoreAlbumsDestination>(),
        AppScreenPolicies.routeKey<BrowseDestination>(),
        AppScreenPolicies.routeKey<PlaylistDestination>(),
        AppScreenPolicies.routeKey<PodcastDestination>(),
        AppScreenPolicies.routeKey<LoginDestination>(),
        AppScreenPolicies.routeKey<SpotifyLoginDestination>(),
        AppScreenPolicies.routeKey<DiscordLoginDestination>(),
        AppScreenPolicies.routeKey<LastfmLoginDestination>(),
        AppScreenPolicies.routeKey<VaultGateDestination>(),
        AppScreenPolicies.routeKey<VaultWorkspaceDestination>(),
        AppScreenPolicies.routeKey<VaultPreviewDestination>(),
        AppScreenPolicies.routeKey<VaultStorageSettingsDestination>(),
    )

    private fun policyFor(routeKey: String) =
        AppScreenPolicies.resolver.policyFor(
            NavDestination("composable").apply {
                route = routeKey
            },
        )

    @Test
    fun all35DestinationsHaveExplicitPolicies() {
        assertEquals(35, allRouteKeys.size)
        assertEquals(35, AppScreenPolicies.routes.size)
        for (key in allRouteKeys) {
            assertTrue(AppScreenPolicies.routes.containsKey(key), "Missing policy for $key")
        }
    }

    @Test
    fun vaultPoliciesMatchSecurityAndChromeContract() {
        for (takeover in listOf(
            AppScreenPolicies.routeKey<VaultGateDestination>(),
            AppScreenPolicies.routeKey<VaultPreviewDestination>(),
        )) {
            val policy = policyFor(takeover)
            assertFalse(policy.chrome.showNavBar)
            assertFalse(policy.chrome.showMiniPlayer)
        }
        for (workspace in listOf(
            AppScreenPolicies.routeKey<VaultWorkspaceDestination>(),
            AppScreenPolicies.routeKey<VaultStorageSettingsDestination>(),
        )) {
            val policy = policyFor(workspace)
            assertFalse(policy.chrome.showNavBar)
            assertTrue(policy.chrome.showMiniPlayer)
            assertTrue(policy.chrome.showRailOnExpanded)
        }
    }

    @Test
    fun topLevelTabsUseFadeAndShowChrome() {
        val tabs = listOf(
            AppScreenPolicies.routeKey<HomeDestination>(),
            AppScreenPolicies.routeKey<SearchDestination>(),
            AppScreenPolicies.routeKey<LibraryDestination>(),
            AppScreenPolicies.routeKey<MixForYouDestination>(),
            AppScreenPolicies.routeKey<AnalyticsDestination>(),
        )
        for (tab in tabs) {
            val policy = policyFor(tab)
            assertEquals(MotionKind.Fade, policy.motion)
            assertTrue(policy.chrome.showNavBar)
            assertTrue(policy.chrome.showMiniPlayer)
        }
    }

    @Test
    fun takeoversHideChrome() {
        for (
        takeover in listOf(
            AppScreenPolicies.routeKey<WrappedDestination>(),
            AppScreenPolicies.routeKey<FullscreenDestination>(),
        )
        ) {
            val policy = policyFor(takeover)
            assertEquals(MotionKind.SlideVertical, policy.motion)
            assertFalse(policy.chrome.showNavBar)
            assertFalse(policy.chrome.showMiniPlayer)
        }
    }

    @Test
    fun loginDestinationsHideChrome() {
        val logins = listOf(
            AppScreenPolicies.routeKey<LoginDestination>(),
            AppScreenPolicies.routeKey<SpotifyLoginDestination>(),
            AppScreenPolicies.routeKey<DiscordLoginDestination>(),
            AppScreenPolicies.routeKey<LastfmLoginDestination>(),
        )
        for (login in logins) {
            val policy = policyFor(login)
            assertFalse(policy.chrome.showNavBar)
            assertFalse(policy.chrome.showMiniPlayer)
        }
    }

    @Test
    fun parameterizedRouteResolvesToDetailPolicy() {
        val dest = NavDestination("composable").apply {
            route = "${AppScreenPolicies.routeKey<AlbumDestination>()}/{browseId}?from=home"
        }
        val policy = AppScreenPolicies.resolver.policyFor(dest)
        assertEquals(MotionKind.SharedAxisZ, policy.motion)
        assertFalse(policy.chrome.showNavBar)
        assertTrue(policy.chrome.showMiniPlayer)
        assertTrue(policy.chrome.showRailOnExpanded)
    }

    @Test
    fun secondaryScreensCollapsePhoneChromeAndKeepExpandedRail() {
        for (route in listOf(
            AppScreenPolicies.routeKey<SettingsDestination>(),
            AppScreenPolicies.routeKey<NotificationDestination>(),
        )) {
            val policy = policyFor(route)
            assertEquals(MotionKind.Fade, policy.motion)
            assertFalse(policy.chrome.showNavBar)
            assertFalse(policy.chrome.showMiniPlayer)
            assertTrue(policy.chrome.showRailOnExpanded)
        }
    }
}
