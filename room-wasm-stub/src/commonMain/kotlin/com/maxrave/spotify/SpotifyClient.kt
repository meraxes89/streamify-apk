package com.maxrave.spotify

import io.ktor.client.statement.HttpResponse

/**
 * Web build stub: Spotify link import is served by the Rust server scraper on web, so the
 * anonymous web-player client is never exercised there. Present only to satisfy commonMain.
 */
class SpotifyClient {
    suspend fun getSpotifyLastestTotpSecret(): HttpResponse = error("Spotify is not available on web")

    suspend fun getSpotifyClientToken(): HttpResponse = error("Spotify is not available on web")
}
