package com.maxrave.simpmusic.ui.navigation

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
import com.streamify.navigation.ChromePolicy
import com.streamify.navigation.MotionKind
import com.streamify.navigation.PolicyResolver
import com.streamify.navigation.ScreenPolicy
import com.streamify.navigation.policyResolverOf

/**
 * App-owned route-to-[ScreenPolicy] mapping for all 28 destinations across the 5 graphs.
 */
object AppScreenPolicies {
    private inline fun <reified T : Any> key(): String =
        requireNotNull(T::class.qualifiedName) { "Destination ${T::class} must have a qualifiedName" }

    private val topLevelTab = ScreenPolicy(
        motion = MotionKind.Fade,
        chrome = ChromePolicy(showNavBar = true, showMiniPlayer = true),
    )

    private val detailScreen = ScreenPolicy(
        motion = MotionKind.SharedAxisZ,
        chrome = ChromePolicy(showNavBar = true, showMiniPlayer = true),
    )

    private val secondaryScreen = ScreenPolicy(
        motion = MotionKind.SharedAxisX,
        chrome = ChromePolicy(showNavBar = true, showMiniPlayer = true),
    )

    private val fullscreenTakeover = ScreenPolicy(
        motion = MotionKind.SlideVertical,
        chrome = ChromePolicy(
            showNavBar = false,
            showMiniPlayer = false,
            forceDarkContent = true,
            immersive = true,
        ),
    )

    private val loginScreen = ScreenPolicy(
        motion = MotionKind.SharedAxisX,
        chrome = ChromePolicy(showNavBar = false, showMiniPlayer = false),
    )

    val routes: Map<String, ScreenPolicy> = mapOf(
        // Top-level tabs
        key<HomeDestination>() to topLevelTab,
        key<SearchDestination>() to topLevelTab,
        key<LibraryDestination>() to topLevelTab,
        key<MixForYouDestination>() to topLevelTab,
        key<AnalyticsDestination>() to topLevelTab,
        // Detail / drill-down screens
        key<AlbumDestination>() to detailScreen,
        key<ArtistDestination>() to detailScreen,
        key<PlaylistDestination>() to detailScreen,
        key<PodcastDestination>() to detailScreen,
        key<LocalPlaylistDestination>() to detailScreen,
        key<LibraryDynamicPlaylistDestination>() to detailScreen,
        key<MoreAlbumsDestination>() to detailScreen,
        key<BrowseDestination>() to detailScreen,
        key<MoodDestination>() to detailScreen,
        // Secondary / utility screens
        key<SettingsDestination>() to secondaryScreen,
        key<NotificationDestination>() to secondaryScreen,
        key<AnnouncementInboxDestination>() to secondaryScreen,
        key<CreditDestination>() to secondaryScreen,
        key<AppLogDestination>() to secondaryScreen,
        key<AdminDashboardDestination>() to secondaryScreen,
        key<ListenTogetherDestination>() to secondaryScreen,
        key<ListenTogetherSettingsDestination>() to secondaryScreen,
        // Full-bleed takeovers
        key<WrappedDestination>() to fullscreenTakeover,
        key<FullscreenDestination>() to fullscreenTakeover,
        // Login flows
        key<LoginDestination>() to loginScreen,
        key<SpotifyLoginDestination>() to loginScreen,
        key<DiscordLoginDestination>() to loginScreen,
        key<LastfmLoginDestination>() to loginScreen,
    )

    val resolver: PolicyResolver = policyResolverOf(routes = routes)
}
