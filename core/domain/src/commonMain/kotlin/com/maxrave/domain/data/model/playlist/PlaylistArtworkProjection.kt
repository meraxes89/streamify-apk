package com.maxrave.domain.data.model.playlist

/**
 * Read-side artwork projection for a local playlist derived from `pair_song_local_playlist`
 * without writing derived URLs back to `local_playlist.thumbnail` or dual-writing legacy
 * `local_playlist.tracks`.
 */
data class PlaylistArtworkProjection(
    val customThumbnail: String? = null,
    val resolvedThumbnails: List<String> = emptyList(),
)