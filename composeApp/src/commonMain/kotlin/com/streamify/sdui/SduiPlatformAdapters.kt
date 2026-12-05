package com.streamify.sdui

import com.streamify.announcements.PinnedManifestSignatureVerifier
import com.streamify.sdui.contract.SduiRouteTemplate
import com.streamify.sdui.contract.SduiStringKeys
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.bundle.SduiBundleSource
import com.streamify.sdui.core.bundle.SduiPreloadTier
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStringResPort

/**
 * Wall-clock adapter delegating to [sduiCurrentEpochMs] across Android, JVM, iOS, and WasmJS.
 */
class SystemSduiClockAdapter : SduiClockPort {
    override fun nowMs(): Long = sduiCurrentEpochMs()
}

/**
 * String-resource adapter mapping server-referenced resource keys to app-local strings.
 * Returns null when a key is unknown so [SduiTextResolver] falls back to server-provided text.
 */
class ComposeStringResAdapter(
    private val lookup: Map<String, String> = DEFAULT_STRINGS,
) : SduiStringResPort {
    override fun resolve(key: String, locale: String, args: List<String>): String? {
        val template = lookup[key] ?: return null
        if (args.isEmpty()) return template
        var resolved = template
        for (i in args.indices) {
            resolved = resolved.replace("%${i + 1}\$s", args[i])
        }
        return resolved
    }

    companion object {
        val DEFAULT_STRINGS: Map<String, String> = mapOf(
            SduiStringKeys.HOME_TITLE to "Home",
            SduiStringKeys.HOME_QUICK_PICKS to "Quick picks",
            SduiStringKeys.HOME_FOR_YOU to "Made for you",
            SduiStringKeys.HOME_NEW_RELEASES to "New releases",
            SduiStringKeys.SEARCH_EXPLORE_TITLE to "Explore",
            SduiStringKeys.SEARCH_MOODS_GENRES to "Moods & genres",
            SduiStringKeys.LIBRARY_TITLE to "Library",
            SduiStringKeys.LIBRARY_PLAYLISTS to "Playlists",
            SduiStringKeys.LIBRARY_LIKED_SONGS to "Liked songs",
            SduiStringKeys.LIBRARY_DOWNLOADS to "Downloads",
            SduiStringKeys.ACTION_PLAY to "Play",
            SduiStringKeys.ACTION_SHUFFLE to "Shuffle",
            SduiStringKeys.ACTION_SAVE to "Save",
            SduiStringKeys.ACTION_SEE_ALL to "See all",
            SduiStringKeys.ACTION_RETRY to "Retry",
            SduiStringKeys.STATE_LOADING to "Loading…",
            SduiStringKeys.STATE_EMPTY to "Nothing here yet",
        )
    }
}

data class SduiScreenSpec(
    val screenId: String,
    val preloadTier: SduiPreloadTier,
    val supportsEntityParams: Boolean = false,
    val defaultEnabled: Boolean = true,
)

/**
 * Static delivery and verification configuration for Streamify SDUI bundles, mirroring
 * [com.streamify.notifications.NotificationRuntimeConfig] (Edge CDN primary + GitHub raw
 * static fallback, pinned Ed25519 release public key).
 */
object SduiRuntimeConfig {
    const val HOME_SCREEN_ID: String = "home"
    const val SEARCH_EXPLORE_SCREEN_ID: String = "search_explore"
    const val LIBRARY_SCREEN_ID: String = "library"
    const val ARTIST_DETAIL_SCREEN_ID: String = "artist_detail"
    const val PLAYLIST_DETAIL_SCREEN_ID: String = "playlist_detail"
    const val PLAYER_OVERLAYS_SCREEN_ID: String = "player_overlays"
    const val DEFAULT_KEY_ID: String = "sdui-2026-primary"

    val SCREEN_SPECS: List<SduiScreenSpec> = listOf(
        SduiScreenSpec(HOME_SCREEN_ID, SduiPreloadTier.BOOT_CRITICAL),
        SduiScreenSpec(SEARCH_EXPLORE_SCREEN_ID, SduiPreloadTier.IDLE_PREFETCH),
        SduiScreenSpec(LIBRARY_SCREEN_ID, SduiPreloadTier.IDLE_PREFETCH),
        SduiScreenSpec(ARTIST_DETAIL_SCREEN_ID, SduiPreloadTier.ON_DEMAND_CACHED, supportsEntityParams = true),
        SduiScreenSpec(PLAYLIST_DETAIL_SCREEN_ID, SduiPreloadTier.ON_DEMAND_CACHED, supportsEntityParams = true),
        SduiScreenSpec(PLAYER_OVERLAYS_SCREEN_ID, SduiPreloadTier.ON_DEMAND_CACHED),
    )

    val DEFAULT_TRUSTED_KEYS: Map<String, ByteArray> by lazy {
        val raw = hexToBytesOrNull(PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX)
        if (raw != null && raw.size == 32) {
            mapOf(DEFAULT_KEY_ID to raw)
        } else {
            emptyMap()
        }
    }

    /** Boot-critical preload sources strictly restricted to "home". */
    val DEFAULT_SOURCES: List<SduiBundleSource> = listOf(
        sourceFor(HOME_SCREEN_ID),
    )

    /** Idle-prefetch sources warmed after first frame. */
    val IDLE_SOURCES: List<SduiBundleSource> = SCREEN_SPECS
        .filter { it.preloadTier == SduiPreloadTier.IDLE_PREFETCH }
        .map { sourceFor(it.screenId) }

    val DEFAULT_SHELL_CONFIG: ShellConfig = ShellConfig(
        schemaVersion = 1,
        deepLinkAllowlist = listOf(
            "home",
            "search",
            "library",
            "settings",
            "notifications",
            "analytics",
            "wrapped",
            "mix_for_you",
            "taste_calibration",
            "mood/*",
            "playlist/*",
            "album/*",
            "artist/*",
            "podcast/*",
            "browse/*",
        ),
        routeTemplates = listOf(
            SduiRouteTemplate("artist/{id}"),
            SduiRouteTemplate("playlist/{id}"),
            SduiRouteTemplate("album/{id}"),
            SduiRouteTemplate("mood/{id}"),
            SduiRouteTemplate("podcast/{id}"),
            SduiRouteTemplate("browse/{id}"),
        ),
        httpsOnly = true,
        circuitBreakerFailureThreshold = 3,
        telemetryCapacityPerMinute = 60,
    )

    fun sourceFor(screenId: String): SduiBundleSource = SduiBundleSource(
        screenId = screenId,
        primaryUrl = "https://sdui.streamify.app/v1/screens/$screenId.json",
        fallbackUrl = "https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/sdui/screens/$screenId.json",
    )
}
