package com.streamify.amazon.catalog

import kotlinx.serialization.Serializable

@Serializable
data class AmazonThumbnail(
    val url: String,
    val width: Int = 500,
    val height: Int = 500
)

@Serializable
data class AmazonArtistRef(
    val name: String,
    val id: String = ""
)

@Serializable
data class AmazonAlbumRef(
    val name: String,
    val id: String = ""
)

@Serializable
data class AmazonTrack(
    val id: String,
    val videoId: String,
    val title: String,
    val artists: List<AmazonArtistRef> = emptyList(),
    val album: AmazonAlbumRef? = null,
    val durationSeconds: Int = 0,
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val releaseDate: String? = null,
    val releaseYear: Int? = null,
    val label: String? = null,
    val source: String = "amazon",
    val rawAsin: String = "",
    val isrc: String? = null,
    val isExplicit: Boolean? = null
)

@Serializable
data class AmazonAlbum(
    val id: String,
    val title: String,
    val artist: AmazonArtistRef = AmazonArtistRef(name = ""),
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val releaseDate: String? = null,
    val releaseYear: Int? = null,
    val trackCount: Int = 0,
    val tracks: List<AmazonTrack> = emptyList(),
    val source: String = "amazon",
    val rawAsin: String = ""
)

@Serializable
data class AmazonPlaylist(
    val id: String,
    val title: String,
    val author: String = "Amazon Music",
    val description: String = "",
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val trackCount: Int = 0,
    val tracks: List<AmazonTrack> = emptyList(),
    val source: String = "amazon",
    val rawAsin: String = ""
)

@Serializable
data class AmazonArtist(
    val id: String,
    val name: String,
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val source: String = "amazon",
    val rawAsin: String = ""
)

@Serializable
data class AmazonSearchResult(
    val query: String,
    val tracks: List<AmazonTrack> = emptyList(),
    val albums: List<AmazonAlbum> = emptyList(),
    val artists: List<AmazonArtist> = emptyList(),
    val playlists: List<AmazonPlaylist> = emptyList()
)

@Serializable
data class AmazonInstantSearchResult(
    val query: String,
    val suggestions: List<String> = emptyList(),
    val queryId: String? = null
)

@Serializable
data class AmazonHomeSection(
    val title: String,
    val sectionId: String,
    val playlists: List<AmazonPlaylist> = emptyList(),
    val stations: List<AmazonGenreStation> = emptyList()
)

@Serializable
data class AmazonHomeResult(
    val territory: String,
    val sections: List<AmazonHomeSection>,
    val source: String = "amazon"
)

@Serializable
data class AmazonNextResult(
    val currentTrackId: String,
    val queue: List<AmazonTrack>,
    val continuationToken: String? = null,
    val source: String = "amazon"
)

@Serializable
data class AmazonProbeResult(
    val territory: String,
    val status: String,
    val host: String,
    val region: String,
    val sessionId: String,
    val deviceId: String,
    val deviceType: String,
    val hasCsrf: Boolean,
    val circuitState: CircuitState,
    val cooldownMs: Long,
    val timestamp: Long
)

@Serializable
data class AmazonPodcastShow(
    val id: String,
    val rawId: String = "",
    val title: String,
    val description: String = "",
    val provider: String = "Amazon Music",
    val categories: List<String> = emptyList(),
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val episodes: List<AmazonPodcastEpisode> = emptyList(),
    val url: String = "",
    val source: String = "amazon:podcast"
)

@Serializable
data class AmazonPodcastEpisode(
    val id: String,
    val rawId: String = "",
    val title: String,
    val description: String = "",
    val podcastTitle: String = "",
    val thumbnails: List<AmazonThumbnail> = emptyList(),
    val streamUrl: String? = null,
    val isDirectAudioStream: Boolean = false,
    val url: String = "",
    val source: String = "amazon:podcast"
)

@Serializable
data class AmazonPodcastSearchResult(
    val query: String,
    val shows: List<AmazonPodcastShow> = emptyList(),
    val episodes: List<AmazonPodcastEpisode> = emptyList(),
    val source: String = "amazon:podcast"
)

@Serializable
data class AmazonGenreStation(
    val stationKey: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val artworkUrl: String,
    val thumbnails: List<AmazonThumbnail> = emptyList()
)

@Serializable
data class AmazonStationSeed(
    val title: String,
    val artist: String = ""
)

@Serializable
data class AmazonStation(
    val stationId: String,
    val seed: AmazonStationSeed,
    val title: String,
    val tracks: List<AmazonTrack> = emptyList(),
    val source: String = "amazon:station"
)

@Serializable
enum class AmazonAudioTier {
    ULTRA_HD,
    HD,
    STANDARD,
    DOLBY_ATMOS,
    SONY_360RA
}

@Serializable
data class AmazonBadge(
    val id: String,
    val label: String,
    val type: String,
    val icon: String? = null,
    val bitDepth: Int? = null,
    val sampleRateKhz: Double? = null
)

@Serializable
data class AmazonAudioBadgesResult(
    val tier: AmazonAudioTier,
    val badges: List<AmazonBadge>,
    val isLossless: Boolean,
    val isHiRes: Boolean,
    val isSpatial: Boolean,
    val specLabel: String
)

@Serializable
data class AmazonTrackCredits(
    val asin: String = "",
    val title: String,
    val primaryArtists: List<AmazonArtistRef>,
    val album: AmazonAlbumRef?,
    val label: String,
    val copyright: String,
    val releaseDate: String?,
    val releaseYear: Int?,
    val isExplicit: Boolean,
    val language: String = "English",
    val audioSpecs: AmazonAudioBadgesResult,
    val source: String = "amazon:credits"
)

@Serializable
data class AmazonVideoResult(
    val query: String,
    val status: String = "UNAVAILABLE",
    val videos: List<String> = emptyList(),
    val source: String = "amazon:video",
    val note: String = "Amazon-only catalog; YouTube video fallback removed"
)

@Serializable
data class AmazonLyricCue(
    val startMs: Long,
    val text: String
)

@Serializable
data class AmazonLyricsResult(
    val track: String,
    val artist: String? = null,
    val durationSeconds: Int? = null,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null,
    val instrumental: Boolean = false,
    val cues: List<AmazonLyricCue> = emptyList(),
    val source: String = "ytm-atv"
)

/**
 * Input wrapper for mapping raw Amazon catalog items from RPC, Firefly, or HTML microdata.
 */
data class RawAmazonItem(
    val asin: String = "",
    val id: String = "",
    val trackId: String = "",
    val playlistId: String = "",
    val title: String = "",
    val name: String = "",
    val artistName: String? = null,
    val artistAsin: String? = null,
    val artists: List<AmazonArtistRef>? = null,
    val albumName: String? = null,
    val albumAsin: String? = null,
    val artOriginal: String? = null,
    val durationRaw: String? = null,
    val durationNumber: Double? = null,
    val releaseDate: String? = null,
    val copyright: String? = null,
    val author: String? = null,
    val description: String? = null,
    val trackCount: Int? = null,
    val tracks: List<RawAmazonItem> = emptyList()
)
