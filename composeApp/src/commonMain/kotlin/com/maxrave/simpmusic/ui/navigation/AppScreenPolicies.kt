package com.maxrave.simpmusic.ui.navigation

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
import com.streamify.navigation.ChromePolicy
import com.streamify.navigation.MotionKind
import com.streamify.navigation.PolicyResolver
import com.streamify.navigation.ScreenPolicy
import com.streamify.navigation.policyResolverOf
import kotlinx.serialization.serializer

/**
 * App-owned route-to-[ScreenPolicy] mapping for all 35 destinations across the 5 graphs.
 */
object AppScreenPolicies {
    inline fun <reified T : Any> routeKey(): String = serializer<T>().descriptor.serialName

    private val topLevelTab = ScreenPolicy(
        motion = MotionKind.Fade,
        chrome = ChromePolicy(showNavBar = true, showMiniPlayer = true, showRailOnExpanded = true),
    )

    private val detailScreen = ScreenPolicy(
        motion = MotionKind.SharedAxisZ,
        chrome = ChromePolicy(showNavBar = false, showMiniPlayer = true, showRailOnExpanded = true),
    )

    private val secondaryScreen = ScreenPolicy(
        motion = MotionKind.Fade,
        chrome = ChromePolicy(showNavBar = false, showMiniPlayer = false, showRailOnExpanded = true),
    )

    private val fullscreenTakeover = ScreenPolicy(
        motion = MotionKind.SlideVertical,
        chrome = ChromePolicy(
            showNavBar = false,
            showMiniPlayer = false,
            showRailOnExpanded = false,
        ),
    )

    private val loginScreen = ScreenPolicy(
        motion = MotionKind.Fade,
        chrome = ChromePolicy(showNavBar = false, showMiniPlayer = false, showRailOnExpanded = false),
    )

    val routes: Map<String, ScreenPolicy> = mapOf(
        // Top-level tabs
        routeKey<HomeDestination>() to topLevelTab,
        routeKey<SearchDestination>() to topLevelTab,
        routeKey<LibraryDestination>() to topLevelTab,
        routeKey<MixForYouDestination>() to topLevelTab,
        routeKey<AnalyticsDestination>() to topLevelTab,
        // Detail / drill-down screens
        routeKey<AlbumDestination>() to detailScreen,
        routeKey<ArtistDestination>() to detailScreen,
        routeKey<ArtistAllSongsDestination>() to detailScreen,
        routeKey<PlaylistDestination>() to detailScreen,
        routeKey<PodcastDestination>() to detailScreen,
        routeKey<LocalPlaylistDestination>() to detailScreen,
        routeKey<LibraryDynamicPlaylistDestination>() to detailScreen,
        routeKey<MoreAlbumsDestination>() to detailScreen,
        routeKey<BrowseDestination>() to detailScreen,
        routeKey<MoodDestination>() to detailScreen,
        routeKey<VaultWorkspaceDestination>() to detailScreen,
        routeKey<AdminListenerDetailDestination>() to detailScreen,
        routeKey<VaultStorageSettingsDestination>() to detailScreen,
        // Secondary / utility screens
        routeKey<SettingsDestination>() to secondaryScreen,
        routeKey<NotificationDestination>() to secondaryScreen,
        routeKey<AnnouncementInboxDestination>() to secondaryScreen,
        routeKey<CreditDestination>() to secondaryScreen,
        routeKey<AppLogDestination>() to secondaryScreen,
        routeKey<AdminDashboardDestination>() to secondaryScreen,
        routeKey<ListenTogetherDestination>() to secondaryScreen,
        routeKey<ListenTogetherSettingsDestination>() to secondaryScreen,
        // Full-bleed takeovers
        routeKey<WrappedDestination>() to fullscreenTakeover,
        routeKey<FullscreenDestination>() to fullscreenTakeover,
        routeKey<TasteCalibrationDestination>() to fullscreenTakeover,
        routeKey<VaultGateDestination>() to fullscreenTakeover,
        routeKey<VaultPreviewDestination>() to fullscreenTakeover,
        // Login flows
        routeKey<LoginDestination>() to loginScreen,
        routeKey<SpotifyLoginDestination>() to loginScreen,
        routeKey<DiscordLoginDestination>() to loginScreen,
        routeKey<LastfmLoginDestination>() to loginScreen,
    )

    val resolver: PolicyResolver = policyResolverOf(routes = routes)
}
