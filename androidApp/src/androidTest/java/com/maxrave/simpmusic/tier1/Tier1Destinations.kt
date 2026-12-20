package com.maxrave.simpmusic.tier1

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

enum class Tier1DestKind {
    TAB,
    NO_ARG,
    SEEDED_ARG,
    GATED,
    EXTERNAL,
    PLAYER,
    VAULT,
}

/**
 * Registry of every destination in `AppNavigationGraph` (plus its subgraphs).
 *
 * This is the anti-rot contract for the emulator suites: the Tier 0 guard
 * test (`Tier1DestinationRegistryTest` in composeApp jvmTest) parses the real
 * `streamifyComposable<…>()` registrations and fails when this list drifts —
 * adding a screen without a registry entry (and therefore without emulator
 * coverage) fails PR CI.
 *
 * [tier1] marks the entries the Tier 1 smoke subset visits; the rest are
 * Tier 2-only (need a live player queue, a vault fixture, an admin session,
 * or a real file to preview). [mayRedirectHome] accepts the gate screens
 * bouncing straight back to Home (admin/vault guards) as a pass, as long as
 * the activity stays alive — a crash still fails the run by killing the
 * process, so this cannot mask a composition crash.
 */
data class Tier1Destination(
    val name: String,
    val kind: Tier1DestKind,
    val tier1: Boolean = true,
    val mayRedirectHome: Boolean = false,
    val build: () -> Any,
)

object Tier1Destinations {
    val all: List<Tier1Destination> =
        listOf(
            // Bottom tabs (gated tabs get their prefs from Tier1Seed).
            Tier1Destination("HomeDestination", Tier1DestKind.TAB, build = { HomeDestination }),
            Tier1Destination("SearchDestination", Tier1DestKind.TAB, build = { SearchDestination }),
            Tier1Destination("LibraryDestination", Tier1DestKind.TAB, build = { LibraryDestination }),
            Tier1Destination("MixForYouDestination", Tier1DestKind.GATED, build = { MixForYouDestination }),
            Tier1Destination("AnalyticsDestination", Tier1DestKind.GATED, build = { AnalyticsDestination }),
            Tier1Destination("WrappedDestination", Tier1DestKind.GATED, build = { WrappedDestination }),
            // Home graph, no-arg.
            Tier1Destination("AnnouncementInboxDestination", Tier1DestKind.NO_ARG, build = { AnnouncementInboxDestination }),
            Tier1Destination("AppLogDestination", Tier1DestKind.NO_ARG, build = { AppLogDestination }),
            Tier1Destination("CreditDestination", Tier1DestKind.NO_ARG, build = { CreditDestination }),
            Tier1Destination("ListenTogetherDestination", Tier1DestKind.NO_ARG, build = { ListenTogetherDestination }),
            Tier1Destination(
                "ListenTogetherSettingsDestination",
                Tier1DestKind.NO_ARG,
                build = { ListenTogetherSettingsDestination },
            ),
            Tier1Destination("NotificationDestination", Tier1DestKind.NO_ARG, build = { NotificationDestination }),
            Tier1Destination("SettingsDestination", Tier1DestKind.NO_ARG, build = { SettingsDestination }),
            Tier1Destination("TasteCalibrationDestination", Tier1DestKind.NO_ARG, build = { TasteCalibrationDestination() }),
            Tier1Destination(
                "AdminDashboardDestination",
                Tier1DestKind.GATED,
                tier1 = false,
                mayRedirectHome = true,
                build = { AdminDashboardDestination },
            ),
            // Home graph, seeded-arg.
            Tier1Destination(
                "AdminListenerDetailDestination",
                Tier1DestKind.SEEDED_ARG,
                tier1 = false,
                mayRedirectHome = true,
                build = { AdminListenerDetailDestination(userId = Tier1Seed.ADMIN_USER_ID) },
            ),
            Tier1Destination(
                "MoodDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { MoodDestination(params = Tier1Seed.MOOD_PARAMS) },
            ),
            // Library graph.
            Tier1Destination(
                "LibraryDynamicPlaylistDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { LibraryDynamicPlaylistDestination(type = Tier1Seed.DYNAMIC_PLAYLIST_TYPE) },
            ),
            // List graph (entity screens; seeded ids, offline error/empty states are fine).
            Tier1Destination(
                "AlbumDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { AlbumDestination(browseId = Tier1Seed.ALBUM_ID) },
            ),
            Tier1Destination(
                "ArtistDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { ArtistDestination(channelId = Tier1Seed.ARTIST_ID) },
            ),
            Tier1Destination(
                "ArtistAllSongsDestination",
                Tier1DestKind.SEEDED_ARG,
                build = {
                    ArtistAllSongsDestination(channelId = Tier1Seed.ARTIST_ID, artistName = Tier1Seed.ARTIST_NAME)
                },
            ),
            Tier1Destination(
                "BrowseDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { BrowseDestination(browseId = Tier1Seed.ALBUM_ID) },
            ),
            Tier1Destination(
                "LocalPlaylistDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { LocalPlaylistDestination(id = Tier1Seed.localPlaylistId) },
            ),
            Tier1Destination(
                "MoreAlbumsDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { MoreAlbumsDestination(id = Tier1Seed.ARTIST_ID) },
            ),
            Tier1Destination(
                "PlaylistDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { PlaylistDestination(playlistId = Tier1Seed.VIDEO_ID) },
            ),
            Tier1Destination(
                "PodcastDestination",
                Tier1DestKind.SEEDED_ARG,
                build = { PodcastDestination(podcastId = Tier1Seed.PODCAST_ID) },
            ),
            // Login graph: OAuth entry screens render-only (no network, no click-through).
            Tier1Destination("LoginDestination", Tier1DestKind.EXTERNAL, build = { LoginDestination }),
            Tier1Destination("SpotifyLoginDestination", Tier1DestKind.EXTERNAL, build = { SpotifyLoginDestination }),
            Tier1Destination("DiscordLoginDestination", Tier1DestKind.EXTERNAL, build = { DiscordLoginDestination }),
            Tier1Destination("LastfmLoginDestination", Tier1DestKind.EXTERNAL, build = { LastfmLoginDestination }),
            // Player (Tier 2: needs the seeded queue playing first).
            Tier1Destination(
                "FullscreenDestination",
                Tier1DestKind.PLAYER,
                tier1 = false,
                mayRedirectHome = true,
                build = { FullscreenDestination },
            ),
            // Vault graph.
            Tier1Destination("VaultGateDestination", Tier1DestKind.VAULT, build = { VaultGateDestination() }),
            Tier1Destination(
                "VaultWorkspaceDestination",
                Tier1DestKind.VAULT,
                mayRedirectHome = true,
                build = { VaultWorkspaceDestination() },
            ),
            Tier1Destination(
                "VaultPreviewDestination",
                Tier1DestKind.VAULT,
                tier1 = false,
                mayRedirectHome = true,
                build = { VaultPreviewDestination(fileId = "tier1-seed-missing-file") },
            ),
            Tier1Destination(
                "VaultStorageSettingsDestination",
                Tier1DestKind.VAULT,
                mayRedirectHome = true,
                build = { VaultStorageSettingsDestination },
            ),
        )

    fun byName(name: String): Tier1Destination = all.first { it.name == name }
}