package com.streamify.amazon.catalog

/**
 * Public API surface for `:streamify-amazon-catalog`.
 *
 * Exposes all anonymous Amazon Music catalog, metadata, browse, search,
 * podcast, station, badge, credit, and YT ATV timed-lyrics capabilities for
 * direct Koin wiring across the app.
 */
interface AmazonCatalogApi {
    /** API 1: Curated editorial showcase & charts. */
    suspend fun getHome(territory: String = "US"): AmazonHomeResult

    /** API 2: Catalog search (tracks, albums, artists, playlists). */
    suspend fun search(
        query: String,
        territory: String = "US",
        limit: Int = 10
    ): AmazonSearchResult

    /** API 3: Instant search suggestions / auto-complete. */
    suspend fun instantSearch(
        query: String,
        territory: String = "US",
        limit: Int = 5,
        contentTier: String = "NIGHTWING"
    ): AmazonInstantSearchResult

    /** API 4: Universal browse for albums, playlists, artists, or podcasts. */
    suspend fun getBrowse(browseId: String, territory: String = "US"): AmazonBrowseResult?

    /** API 5: Autoplay next queue generation. */
    suspend fun getNext(trackOrAsin: String, territory: String = "US"): AmazonNextResult

    /** API 5b: Autoplay queue from track metadata. */
    suspend fun getNext(track: AmazonTrack, territory: String = "US"): AmazonNextResult

    /** API 6: High-definition Amazon artwork URL scaler. */
    fun getThumb(url: String?, size: Int = 500): String

    /** API 7: External Amazon Music playlist link import. */
    suspend fun scrapePlaylist(urlOrAsin: String, territory: String = "US"): AmazonPlaylist?

    /** API 8: Synchronized lyrics (YT ATV timed-lyrics provider). */
    suspend fun getLyrics(
        track: String,
        artist: String = "",
        durationSeconds: Int? = null
    ): AmazonLyricsResult

    /** API 8b: Synchronized lyrics with optional direct YTM videoId lock (zero drift). */
    suspend fun getLyrics(
        track: String,
        artist: String = "",
        durationSeconds: Int? = null,
        videoId: String?
    ): AmazonLyricsResult = getLyrics(track, artist, durationSeconds)

    /** API 12: Multi-territory session & circuit-breaker probe. */
    suspend fun probe(territory: String = "US"): AmazonProbeResult

    suspend fun getAlbum(urlOrAsin: String, territory: String = "US"): AmazonAlbum?
    suspend fun getPlaylist(urlOrAsin: String, territory: String = "US"): AmazonPlaylist?
    suspend fun getArtist(urlOrAsin: String, territory: String = "US"): AmazonArtist?

    suspend fun searchPodcasts(
        query: String,
        territory: String = "US",
        limit: Int = 10
    ): AmazonPodcastSearchResult

    suspend fun getPodcastShow(showIdOrUrl: String): AmazonPodcastShow
    suspend fun getPodcastEpisode(episodeIdOrUrl: String): AmazonPodcastEpisode

    fun getGenreStations(): List<AmazonGenreStation>
    suspend fun createStation(seedTitle: String, seedArtist: String = "", limit: Int = 20): AmazonStation

    fun getAudioBadges(input: AmazonBadgeMetadataInput?): AmazonAudioBadgesResult
    fun getTrackCredits(input: AmazonCreditsInput?): AmazonTrackCredits?
    suspend fun getMusicVideos(artistOrTrack: String): AmazonVideoResult
}

sealed class AmazonBrowseResult {
    data class Album(val value: AmazonAlbum) : AmazonBrowseResult()
    data class Playlist(val value: AmazonPlaylist) : AmazonBrowseResult()
    data class Artist(val value: AmazonArtist) : AmazonBrowseResult()
    data class PodcastShow(val value: AmazonPodcastShow) : AmazonBrowseResult()
    data class Scraped(val value: AmazonScrapedEntity) : AmazonBrowseResult()
}
