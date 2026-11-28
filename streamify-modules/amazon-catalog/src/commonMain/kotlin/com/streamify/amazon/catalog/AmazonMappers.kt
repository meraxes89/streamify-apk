package com.streamify.amazon.catalog

import kotlin.math.roundToInt

/**
 * Canonical data mappers (1:1 port of `amazon-catalog-engine/src/mappers.mjs`).
 */
object AmazonMappers {
    private val ARTWORK_SCALE_REGEX = Regex("""\._S[XY]\d+_\.""")
    private val YEAR_REGEX = Regex("""\b(19\d\d|20\d\d)\b""")
    private val ISO_DURATION_REGEX = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")

    fun formatAmazonArtwork(url: String?, targetSize: Int = 500): List<AmazonThumbnail> {
        if (url.isNullOrBlank()) return emptyList()
        val thumbnails = mutableListOf(AmazonThumbnail(url = url, width = targetSize, height = targetSize))
        if (url.contains("._S")) {
            val highRes = url.replace(ARTWORK_SCALE_REGEX, "._SX${targetSize}_.")
            thumbnails.add(0, AmazonThumbnail(url = highRes, width = targetSize, height = targetSize))
        }
        return thumbnails
    }

    fun parseYearFromDate(dateStr: String?): Int? {
        if (dateStr.isNullOrBlank()) return null
        return YEAR_REGEX.find(dateStr)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun parseDuration(durationMsOrSec: Double?): Int {
        if (durationMsOrSec == null || durationMsOrSec.isNaN()) return 0
        return if (durationMsOrSec > 10_000.0) {
            (durationMsOrSec / 1000.0).roundToInt()
        } else {
            durationMsOrSec.roundToInt()
        }
    }

    fun parseDuration(duration: String?): Int {
        if (duration.isNullOrBlank()) return 0
        val trimmed = duration.trim()
        trimmed.toDoubleOrNull()?.let { return parseDuration(it) }

        val parts = trimmed.split(":")
        if (parts.size == 2) {
            val m = parts[0].toIntOrNull() ?: 0
            val s = parts[1].toIntOrNull() ?: 0
            return m * 60 + s
        }
        if (parts.size == 3) {
            val h = parts[0].toIntOrNull() ?: 0
            val m = parts[1].toIntOrNull() ?: 0
            val s = parts[2].toIntOrNull() ?: 0
            return h * 3600 + m * 60 + s
        }

        val iso = ISO_DURATION_REGEX.find(trimmed)
        if (iso != null && (iso.groupValues[1].isNotEmpty() || iso.groupValues[2].isNotEmpty() || iso.groupValues[3].isNotEmpty())) {
            val h = iso.groupValues[1].toIntOrNull() ?: 0
            val m = iso.groupValues[2].toIntOrNull() ?: 0
            val s = iso.groupValues[3].toIntOrNull() ?: 0
            return h * 3600 + m * 60 + s
        }
        return 0
    }

    fun mapAmazonTrack(item: RawAmazonItem?): AmazonTrack? {
        if (item == null) return null
        val asin = item.asin.ifBlank { item.id.ifBlank { item.trackId } }
        val title = item.title.ifBlank { item.name }

        val artists = when {
            !item.artists.isNullOrEmpty() -> item.artists.map { a ->
                val rawId = a.id.removePrefix("amzn:artist:")
                AmazonArtistRef(
                    name = a.name,
                    id = if (rawId.isNotBlank()) "amzn:artist:$rawId" else ""
                )
            }
            !item.artistName.isNullOrBlank() -> listOf(
                AmazonArtistRef(
                    name = item.artistName,
                    id = if (!item.artistAsin.isNullOrBlank()) "amzn:artist:${item.artistAsin}" else ""
                )
            )
            else -> emptyList()
        }

        val album = if (!item.albumName.isNullOrBlank()) {
            AmazonAlbumRef(
                name = item.albumName,
                id = if (!item.albumAsin.isNullOrBlank()) "amzn:album:${item.albumAsin}" else ""
            )
        } else {
            null
        }

        val durationSeconds = when {
            item.durationNumber != null -> parseDuration(item.durationNumber)
            !item.durationRaw.isNullOrBlank() -> parseDuration(item.durationRaw)
            else -> 0
        }

        val releaseDate = item.releaseDate
        return AmazonTrack(
            id = "amzn:track:$asin",
            videoId = "amzn:$asin",
            title = title,
            artists = artists,
            album = album,
            durationSeconds = durationSeconds,
            thumbnails = formatAmazonArtwork(item.artOriginal),
            releaseDate = releaseDate,
            releaseYear = parseYearFromDate(releaseDate),
            label = item.copyright,
            source = "amazon",
            rawAsin = asin
        )
    }

    fun mapAmazonAlbum(item: RawAmazonItem?): AmazonAlbum? {
        if (item == null) return null
        val asin = item.asin.ifBlank { item.id }
        val title = item.title.ifBlank { item.name }
        val mappedTracks = item.tracks.mapNotNull { mapAmazonTrack(it) }
        val releaseDate = item.releaseDate

        return AmazonAlbum(
            id = "amzn:album:$asin",
            title = title,
            artist = AmazonArtistRef(
                name = item.artistName.orEmpty(),
                id = if (!item.artistAsin.isNullOrBlank()) "amzn:artist:${item.artistAsin}" else ""
            ),
            thumbnails = formatAmazonArtwork(item.artOriginal),
            releaseDate = releaseDate,
            releaseYear = parseYearFromDate(releaseDate),
            trackCount = item.trackCount ?: mappedTracks.size,
            tracks = mappedTracks,
            source = "amazon",
            rawAsin = asin
        )
    }

    fun mapAmazonPlaylist(item: RawAmazonItem?): AmazonPlaylist? {
        if (item == null) return null
        val asin = item.asin.ifBlank { item.id.ifBlank { item.playlistId } }
        val title = item.title.ifBlank { item.name }
        val mappedTracks = item.tracks.mapNotNull { mapAmazonTrack(it) }

        return AmazonPlaylist(
            id = "amzn:playlist:$asin",
            title = title,
            author = item.author ?: "Amazon Music",
            description = item.description.orEmpty(),
            thumbnails = formatAmazonArtwork(item.artOriginal),
            trackCount = item.trackCount ?: mappedTracks.size,
            tracks = mappedTracks,
            source = "amazon",
            rawAsin = asin
        )
    }

    fun mapAmazonArtist(item: RawAmazonItem?): AmazonArtist? {
        if (item == null) return null
        val asin = item.asin.ifBlank { item.id }
        val name = item.name.ifBlank { item.title }

        return AmazonArtist(
            id = "amzn:artist:$asin",
            name = name,
            thumbnails = formatAmazonArtwork(item.artOriginal),
            source = "amazon",
            rawAsin = asin
        )
    }
}
