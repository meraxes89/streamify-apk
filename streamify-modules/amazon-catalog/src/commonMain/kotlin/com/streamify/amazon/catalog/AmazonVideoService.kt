package com.streamify.amazon.catalog

/**
 * Amazon-only music video catalog surface (1:1 port of `amazon-catalog-engine/src/videos.mjs`).
 */
class AmazonVideoService {
    suspend fun getMusicVideos(artistOrTrack: String): AmazonVideoResult {
        if (artistOrTrack.isBlank()) {
            throw IllegalArgumentException("Artist or track name required")
        }
        return AmazonVideoResult(query = "$artistOrTrack Official Music Video")
    }
}
