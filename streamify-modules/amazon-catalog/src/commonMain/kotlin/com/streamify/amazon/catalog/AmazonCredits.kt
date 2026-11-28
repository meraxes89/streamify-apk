package com.streamify.amazon.catalog

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class AmazonCreditsInput(
    val asin: String = "",
    val id: String = "",
    val title: String = "",
    val artists: List<AmazonArtistRef> = emptyList(),
    val artist: String? = null,
    val album: AmazonAlbumRef? = null,
    val albumName: String? = null,
    val isExplicit: Boolean = false,
    val copyright: String? = null,
    val label: String? = null,
    val releaseDate: String? = null,
    val releaseDateEpoch: Long? = null,
    val releaseYear: Int? = null,
    val languageOfPerformance: String = "English",
    val contentEncoding: List<String> = emptyList(),
    val isAtmos: Boolean = false,
    val isUltraHd: Boolean = false,
    val isHd: Boolean = true
)

/**
 * Extracts liner notes, master label copyright, and audio specs
 * (1:1 port of `amazon-catalog-engine/src/credits.mjs`).
 */
object AmazonCredits {
    private val FOUR_DIGIT_YEAR_REGEX = Regex("""^(\d{4})""")

    fun extractTrackCredits(input: AmazonCreditsInput?): AmazonTrackCredits? {
        if (input == null) return null

        val asin = input.asin.ifBlank { input.id.removePrefix("amzn:track:") }
        val primaryArtists = when {
            input.artists.isNotEmpty() -> input.artists
            !input.artist.isNullOrBlank() -> listOf(AmazonArtistRef(name = input.artist))
            else -> emptyList()
        }
        val albumRef = input.album ?: input.albumName?.let { AmazonAlbumRef(name = it) }
        val label = input.copyright ?: input.label ?: "Master Recording"
        val copyrightLine = if (label.startsWith("℗")) label else "℗ $label"
        val audioSpecs = AmazonBadges.detectAudioBadges(
            AmazonBadgeMetadataInput(
                contentEncoding = input.contentEncoding,
                isAtmos = input.isAtmos,
                isUltraHd = input.isUltraHd,
                isHd = input.isHd
            )
        )

        val derivedYear = input.releaseYear
            ?: deriveReleaseYear(input.releaseDate, input.releaseDateEpoch)

        return AmazonTrackCredits(
            asin = asin,
            title = input.title,
            primaryArtists = primaryArtists,
            album = albumRef,
            label = label,
            copyright = copyrightLine,
            releaseDate = input.releaseDate ?: input.releaseDateEpoch?.toString(),
            releaseYear = derivedYear,
            isExplicit = input.isExplicit,
            language = input.languageOfPerformance,
            audioSpecs = audioSpecs
        )
    }

    internal fun deriveReleaseYear(releaseDate: String?, releaseDateEpoch: Long? = null): Int? {
        if (releaseDateEpoch != null) {
            val ms = if (releaseDateEpoch < 1_000_000_000_000L) releaseDateEpoch * 1000L else releaseDateEpoch
            return Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).year
        }
        if (releaseDate.isNullOrBlank()) return null
        FOUR_DIGIT_YEAR_REGEX.find(releaseDate)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        val epoch = releaseDate.toLongOrNull() ?: return null
        val ms = if (epoch < 1_000_000_000_000L) epoch * 1000L else epoch
        return Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).year
    }
}
