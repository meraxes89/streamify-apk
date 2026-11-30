package com.maxrave.simpmusic.ui.navigation

import androidx.navigation.NavDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AdminDashboardDestination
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
import com.maxrave.simpmusic.ui.navigation.destination.home.WrappedDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDynamicPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.MixForYouDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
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
import com.streamify.navigation.MotionKind
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppScreenPoliciesTest {
    private val allDestinations: List<KClass<*>> = listOf(
        HomeDestination::class,
        SearchDestination::class,
        LibraryDestination::class,
        MixForYouDestination::class,
        AnalyticsDestination::class,
        WrappedDestination::class,
        FullscreenDestination::class,
        AdminDashboardDestination::class,
        CreditDestination::class,
        AnnouncementInboxDestination::class,
        AppLogDestination::class,
        MoodDestination::class,
        ListenTogetherDestination::class,
        ListenTogetherSettingsDestination::class,
        NotificationDestination::class,
        SettingsDestination::class,
        LibraryDynamicPlaylistDestination::class,
        AlbumDestination::class,
        ArtistDestination::class,
        LocalPlaylistDestination::class,
        MoreAlbumsDestination::class,
        BrowseDestination::class,
        PlaylistDestination::class,
        PodcastDestination::class,
        LoginDestination::class,
        SpotifyLoginDestination::class,
        DiscordLoginDestination::class,
        LastfmLoginDestination::class,
    )

    private fun policyFor(klass: KClass<*>) =
        AppScreenPolicies.resolver.policyFor(
            NavDestination("composable").apply {
                route = requireNotNull(klass.qualifiedName)
            },
        )

    @Test
    fun all28DestinationsHaveExplicitPolicies() {
        assertEquals(28, allDestinations.size)
        assertEquals(28, AppScreenPolicies.routes.size)
        for (klass in allDestinations) {
            val key = requireNotNull(klass.qualifiedName)
            assertTrue(AppScreenPolicies.routes.containsKey(key), "Missing policy for $key")
        }
    }

    @Test
    fun topLevelTabsUseFadeAndShowChrome() {
        val tabs = listOf(
            HomeDestination::class,
            SearchDestination::class,
            LibraryDestination::class,
            MixForYouDestination::class,
            AnalyticsDestination::class,
        )
        for (tab in tabs) {
            val policy = policyFor(tab)
            assertEquals(MotionKind.Fade, policy.motion)
            assertTrue(policy.chrome.showNavBar)
            assertTrue(policy.chrome.showMiniPlayer)
        }
    }

    @Test
    fun takeoversHideChromeAndForceDarkContent() {
        for (takeover in listOf(WrappedDestination::class, FullscreenDestination::class)) {
            val policy = policyFor(takeover)
            assertEquals(MotionKind.SlideVertical, policy.motion)
            assertFalse(policy.chrome.showNavBar)
            assertFalse(policy.chrome.showMiniPlayer)
            assertTrue(policy.chrome.forceDarkContent)
            assertTrue(policy.chrome.immersive)
        }
    }

    @Test
    fun loginDestinationsHideChrome() {
        val logins = listOf(
            LoginDestination::class,
            SpotifyLoginDestination::class,
            DiscordLoginDestination::class,
            LastfmLoginDestination::class,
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
            route = "${AlbumDestination::class.qualifiedName}/{browseId}?from=home"
        }
        val policy = AppScreenPolicies.resolver.policyFor(dest)
        assertEquals(MotionKind.SharedAxisZ, policy.motion)
        assertTrue(policy.chrome.showNavBar)
    }
}
