package com.maxrave.simpmusic.utils

private val YTIMG_HQDEFAULT_REGEX = Regex(
    """^(https?://i\.ytimg\.com/vi/[^/]+/)hqdefault\.jpg(\?.*)?$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Normalizes artwork URLs for square and list containers:
 * - Upgrades `http://` to `https://`.
 * - Rewrites YouTube `4:3` `hqdefault.jpg` (which has baked-in black letterbox bars) to
 *   pure `16:9` `mqdefault.jpg` so `ContentScale.Crop` fills square tiles edge-to-edge.
 * - Preserves native `1:1` `yt3.googleusercontent.com` / `lh3.googleusercontent.com` URLs.
 */
fun normalizeArtworkUrl(url: String?): String? {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val httpsUrl = if (trimmed.startsWith("http://", ignoreCase = true)) {
        "https://" + trimmed.substring(7)
    } else {
        trimmed
    }
    val hqMatch = YTIMG_HQDEFAULT_REGEX.matchEntire(httpsUrl) ?: return httpsUrl
    return "${hqMatch.groupValues[1]}mqdefault.jpg"
}
