package com.maxrave.simpmusic.utils

import com.eygraber.uri.Uri
import com.maxrave.common.LibraryChipType
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.getPlatform

// Every path the deep-link router in App.kt opens; anything else gets its "link not supported" toast.
// A path added there must be added here too, or no launch banner can point at it.
private val APP_LINK_PATHS = setOf("notification", "watch", "playlist", "channel", "c", "album", "library", "analytics", "taste", "recognize", "join")

data class PlaylistJoinDeepLink(
    val playlistId: String,
    val rawToken: String,
    val isBlendLink: Boolean = false,
)

private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

const val LINK_HOST = "streamify-link-router.zephyr4289.workers.dev"

/**
 * Canonical external share URL for Blend invites.
 * Token stays strictly in the URL fragment (`#t=`) so it never hits HTTP logs or `Referer`.
 */
fun buildBlendInviteUrl(rawToken: String): String = "https://$LINK_HOST/blend#t=$rawToken"

/**
 * Canonical external share URL for collaborative playlist invites.
 * Token stays strictly in the URL fragment (`#t=`) so it never hits HTTP logs or `Referer`.
 */
fun buildPlaylistJoinUrl(
    playlistId: String,
    rawToken: String,
): String = "https://$LINK_HOST/join/$playlistId#t=$rawToken"

/**
 * Parses:
 * - `https://streamify.app/blend#t=<rawToken>`
 * - `streamify://blend#t=<rawToken>` (and local-IPC `streamify://blend?t=<rawToken>` from Android `intent://`)
 * - `https://streamify.app/join/<playlistId>#t=<rawToken>` (and legacy `https://simpmusic.org/app/join/...`)
 * - `streamify://join/<playlistId>#t=<rawToken>` / `simpmusic://join/<playlistId>#t=<rawToken>`
 *
 * Security invariant: on `https://`, raw tokens are accepted **only** in the URL fragment (`#t=`),
 * never in query parameters, so they do not hit server/CDN access logs or Referer headers.
 * Query `?t=` fallback is restricted strictly to local `streamify://` IPC handoffs.
 */
fun parsePlaylistJoinDeepLink(link: String): PlaylistJoinDeepLink? {
    val trimmed = link.trim()
    val fragmentIdx = trimmed.indexOf('#')
    val base = if (fragmentIdx >= 0) trimmed.substring(0, fragmentIdx) else trimmed
    val fragment = if (fragmentIdx >= 0) trimmed.substring(fragmentIdx + 1) else null

    val uri = runCatching { Uri.parse(base) }.getOrNull() ?: return null
    val isStreamifyScheme = base.startsWith("streamify://", ignoreCase = true)
    val isHttpsScheme = base.startsWith("https://", ignoreCase = true)
    val isSimpMusicScheme = base.startsWith("simpmusic://", ignoreCase = true)

    fun extractToken(raw: String?): String? =
        raw
            ?.split('&')
            ?.firstOrNull { it.startsWith("t=") }
            ?.removePrefix("t=")
            ?.takeIf { it.length in 16..256 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }

    val rawToken =
        extractToken(fragment)
            ?: if (isStreamifyScheme) extractToken(uri.query) else null
            ?: return null

    val isBlendPath =
        (isStreamifyScheme && uri.host == "blend") ||
            (isHttpsScheme && uri.pathSegments.firstOrNull() == "blend")
    if (isBlendPath) {
        return PlaylistJoinDeepLink(
            playlistId = "blend",
            rawToken = rawToken,
            isBlendLink = true,
        )
    }

    val playlistId =
        when {
            (isSimpMusicScheme || isStreamifyScheme) && uri.host == "join" ->
                uri.pathSegments.firstOrNull()
            isHttpsScheme -> {
                val segments = uri.pathSegments
                val joinIdx = segments.indexOf("join")
                if (joinIdx >= 0 && joinIdx + 1 < segments.size) segments[joinIdx + 1] else null
            }
            else -> null
        } ?: return null

    return if (UUID_REGEX.matches(playlistId)) {
        PlaylistJoinDeepLink(playlistId = playlistId.lowercase(), rawToken = rawToken)
    } else {
        null
    }
}

/**
 * Whether the screen a `simpmusic://` link opens exists for this user right now. Analytics, the
 * Wrapped chip and the AI taste card (`taste`) exist only while local tracking is on, the YouTube
 * playlists chip only while signed in, and song recognition (`recognize`) only on Android. The router
 * turns such a link away with a toast, and a launch banner pointing at one is not shown, so the two
 * always agree.
 */
fun isAppLinkAvailable(
    appPath: String?,
    libraryTab: LibraryChipType?,
    localTrackingOn: Boolean,
    youTubeLoggedIn: Boolean,
): Boolean =
    when {
        appPath !in APP_LINK_PATHS -> false
        appPath == "analytics" || appPath == "taste" -> localTrackingOn
        appPath == "recognize" -> getPlatform() == Platform.Android
        appPath == "library" && libraryTab == LibraryChipType.WRAPPED -> localTrackingOn
        appPath == "library" && libraryTab == LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> youTubeLoggedIn
        else -> true
    }

/**
 * [isAppLinkAvailable] for a link written out in full, as a banner carries it: an `https://` page
 * always is, and a link that is neither that nor `simpmusic://` never is.
 */
fun isAppLinkAvailable(
    link: String,
    localTrackingOn: Boolean,
    youTubeLoggedIn: Boolean,
): Boolean {
    if (link.startsWith("https://", ignoreCase = true)) return true
    if (!link.startsWith("simpmusic://")) return false
    val uri = runCatching { Uri.parse(link) }.getOrNull() ?: return false
    return isAppLinkAvailable(uri.host, libraryTabOf(uri), localTrackingOn, youTubeLoggedIn)
}

/** The Library chip a link asks for with `?tab=`. A `?type=` opens one of the lists instead and wins. */
fun libraryTabOf(link: Uri): LibraryChipType? =
    if (link.getQueryParameter("type").isNullOrBlank()) {
        link.getQueryParameter("tab")?.let { LibraryChipType.fromStringValue(it) }
    } else {
        null
    }
