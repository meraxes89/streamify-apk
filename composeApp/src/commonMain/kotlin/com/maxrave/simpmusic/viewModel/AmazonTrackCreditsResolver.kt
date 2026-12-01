package com.maxrave.simpmusic.viewModel

import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.amazon.catalog.AmazonCreditsInput
import com.streamify.amazon.catalog.AmazonTrackCredits

/**
 * Stateless, read-only sidecar resolver that fetches track credits from [AmazonCatalogApi]
 * on demand and caches results per `videoId` in memory.
 */
internal class AmazonTrackCreditsResolver(
    private val amazonCatalog: AmazonCatalogApi,
) {
    private val cache = mutableMapOf<String, AmazonTrackCredits>()

    fun getCached(videoId: String): AmazonTrackCredits? = cache[videoId]

    suspend fun resolve(
        videoId: String,
        title: String,
        primaryArtist: String,
        fallbackAlbumName: String? = null,
    ): Resolution {
        if (videoId.isBlank() || title.isBlank()) {
            return Resolution(credits = null, error = "No catalog credits found for this track.")
        }

        cache[videoId]?.let { cached ->
            return Resolution(credits = cached, error = null)
        }

        val query = listOf(title, primaryArtist).filter { it.isNotBlank() }.joinToString(" ")
        val attempt =
            runCatching {
                val searchRes = amazonCatalog.search(query = query, limit = 3)
                val matchedTrack =
                    searchRes.tracks.firstOrNull {
                        it.title.equals(title, ignoreCase = true)
                    } ?: searchRes.tracks.firstOrNull()

                val albumId =
                    matchedTrack?.album?.id
                        ?.removePrefix("amzn:album:")
                        ?.takeIf { it.isNotBlank() }
                val albumDetails =
                    if (matchedTrack != null && albumId != null && matchedTrack.releaseDate == null) {
                        runCatching { amazonCatalog.getAlbum(albumId) }.getOrNull()
                    } else {
                        null
                    }

                val input =
                    matchedTrack?.let {
                        AmazonCreditsInput(
                            asin = it.rawAsin,
                            id = it.id,
                            title = it.title.ifBlank { title },
                            artists = it.artists,
                            artist = primaryArtist.ifBlank { null },
                            album = it.album,
                            albumName = albumDetails?.title ?: fallbackAlbumName,
                            label = it.label,
                            releaseDate = it.releaseDate ?: albumDetails?.releaseDate,
                            releaseYear = it.releaseYear ?: albumDetails?.releaseYear,
                        )
                    }
                input?.let { amazonCatalog.getTrackCredits(it) }
            }

        val credits = attempt.getOrNull()
        return if (credits != null) {
            cache[videoId] = credits
            Resolution(credits = credits, error = null)
        } else {
            Resolution(credits = null, error = DEFAULT_UNAVAILABLE_MESSAGE)
        }
    }

    data class Resolution(
        val credits: AmazonTrackCredits?,
        val error: String?,
    )

    private companion object {
        const val DEFAULT_UNAVAILABLE_MESSAGE = "No catalog credits found for this track."
    }
}
