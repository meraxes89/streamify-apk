package com.streamify.supabase

/**
 * Single source of truth for track metadata placeholder detection and sanitization
 * across Supabase DTO decoding, Room repair, upload hints, and catalog contributions.
 */
object MetadataSanitizer {
    private val PLACEHOLDER_TITLES = setOf(
        "synced track",
        "unknown track",
        "unknown title",
        "unknown",
        "untitled",
        "loading...",
    )

    private val PLACEHOLDER_ARTISTS = setOf(
        "unknown artist",
        "unknown",
        "various",
        "",
    )

    fun isPlaceholderTitle(raw: String?): Boolean {
        val norm = raw?.trim()?.lowercase() ?: return true
        return norm.isEmpty() || norm in PLACEHOLDER_TITLES
    }

    fun isPlaceholderArtist(raw: String?): Boolean {
        val norm = raw?.trim()?.lowercase() ?: return true
        return norm.isEmpty() || norm in PLACEHOLDER_ARTISTS
    }

    fun cleanTitleOrNull(raw: String?): String? =
        raw?.trim()?.takeUnless(::isPlaceholderTitle)

    fun cleanArtistOrNull(raw: String?): String? =
        raw?.trim()?.takeUnless(::isPlaceholderArtist)

    fun cleanAlbumOrNull(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && !it.equals("album", ignoreCase = true) }
}
