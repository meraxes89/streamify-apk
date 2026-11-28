package com.streamify.amazon.catalog

import io.ktor.http.encodeURLParameter

/**
 * Curated Genre Stations & Algorithmic Radio Generator
 * (1:1 port of `amazon-catalog-engine/src/stations.mjs`).
 */
class AmazonStationService(
    private val searchTracks: (suspend (query: String, limit: Int) -> AmazonSearchResult)? = null
) {
    fun getGenreStations(): List<AmazonGenreStation> = CURATED_GENRE_STATIONS.map { station ->
        station.copy(thumbnails = AmazonMappers.formatAmazonArtwork(station.artworkUrl))
    }

    suspend fun createStation(
        seedTitle: String,
        seedArtist: String = "",
        limit: Int = 20
    ): AmazonStation {
        if (seedTitle.isBlank()) {
            throw IllegalArgumentException("Seed track or artist is required to build station")
        }

        val query = if (seedArtist.isNotBlank()) "$seedArtist Radio" else "$seedTitle Mix"
        val tracks = searchTracks?.invoke(query, limit)?.tracks.orEmpty()

        return AmazonStation(
            stationId = "amzn:station:${seedTitle.lowercase().encodeURLParameter()}",
            seed = AmazonStationSeed(title = seedTitle, artist = seedArtist),
            title = "$seedTitle Radio",
            tracks = tracks
        )
    }

    companion object {
        val CURATED_GENRE_STATIONS: List<AmazonGenreStation> = listOf(
            AmazonGenreStation(
                stationKey = "amzn:station:focus",
                title = "Focus & Deep Work",
                subtitle = "Instrumental and ambient sounds for concentration",
                category = "Activity",
                artworkUrl = "https://m.media-amazon.com/images/I/71G1Pj3P5kL._SX500_.jpg"
            ),
            AmazonGenreStation(
                stationKey = "amzn:station:workout",
                title = "High Energy Workout",
                subtitle = "Upbeat EDM, hip-hop and pop to power your training",
                category = "Activity",
                artworkUrl = "https://m.media-amazon.com/images/I/81xGg6zB4DL._SX500_.jpg"
            ),
            AmazonGenreStation(
                stationKey = "amzn:station:chill",
                title = "Chill Vibes & Lo-Fi",
                subtitle = "Relaxing beats and mellow indie tracks",
                category = "Mood",
                artworkUrl = "https://m.media-amazon.com/images/I/71wLpWdG1uL._SX500_.jpg"
            ),
            AmazonGenreStation(
                stationKey = "amzn:station:classic_rock",
                title = "Classic Rock Legends",
                subtitle = "70s and 80s definitive anthems",
                category = "Genre",
                artworkUrl = "https://m.media-amazon.com/images/I/81xGg6zB4DL._SX500_.jpg"
            ),
            AmazonGenreStation(
                stationKey = "amzn:station:jazz_lounge",
                title = "Late Night Jazz Lounge",
                subtitle = "Acoustic jazz, bebop and noir saxophone",
                category = "Genre",
                artworkUrl = "https://m.media-amazon.com/images/I/71G1Pj3P5kL._SX500_.jpg"
            )
        )
    }
}
