package com.maxrave.simpmusic.viewModel

import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.amazon.catalog.AmazonTrack
import kotlin.math.abs

/**
 * Stateless, zero-drift sidecar resolver that upgrades 16:9 letterboxed YouTube
 * thumbnails (`i.ytimg.com` / `img.youtube.com`) to square 1:1 studio artwork via
 * [AmazonCatalogApi.getThumb].
 *
 * Leaves `lh3.googleusercontent.com` and video-mode tracks untouched, and rejects any
 * candidate that fails title, artist, qualifier, or duration symmetry checks.
 */
internal class AmazonArtUpgradeResolver(
    private val amazonCatalog: AmazonCatalogApi,
    private val maxCacheEntries: Int = 100,
) {
    private val cache = LinkedHashMap<String, String>()
    private val missCache = HashSet<String>()

    fun needsArtUpgrade(
        artworkUrl: String?,
        isVideo: Boolean,
    ): Boolean {
        if (isVideo || artworkUrl.isNullOrBlank()) return false
        val lower = artworkUrl.lowercase()
        return lower.contains("i.ytimg.com") || lower.contains("img.youtube.com")
    }

    fun getCached(videoId: String): String? = cache[videoId]

    suspend fun resolve(
        videoId: String,
        title: String,
        artist: String,
        durationSeconds: Int,
        currentArtworkUrl: String?,
        isVideo: Boolean,
        targetSize: Int = 600,
    ): String? {
        if (videoId.isBlank() || title.isBlank()) return null
        if (!needsArtUpgrade(currentArtworkUrl, isVideo)) return null

        cache[videoId]?.let { return it }
        if (videoId in missCache) return null

        val cleanTitle = normalizeTitle(title)
        val cleanArtist = normalizeArtist(artist)
        if (cleanTitle.isBlank()) return null

        val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        val searchRes =
            runCatching {
                amazonCatalog.search(query = query, limit = 5)
            }.getOrNull() ?: return null

        val matched =
            searchRes.tracks.firstOrNull { candidate ->
                isValidMatch(
                    ytmRawTitle = title,
                    ytmCleanTitle = cleanTitle,
                    ytmCleanArtist = cleanArtist,
                    ytmDurationSec = durationSeconds,
                    candidate = candidate,
                )
            }

        val rawArt = matched?.thumbnails?.lastOrNull()?.url?.takeIf { it.isNotBlank() }
        if (rawArt == null) {
            recordMiss(videoId)
            return null
        }

        val scaled = amazonCatalog.getThumb(rawArt, targetSize).takeIf { it.isNotBlank() }
        if (scaled == null) {
            recordMiss(videoId)
            return null
        }

        recordHit(videoId, scaled)
        return scaled
    }

    internal fun isValidMatch(
        ytmRawTitle: String,
        ytmCleanTitle: String,
        ytmCleanArtist: String,
        ytmDurationSec: Int,
        candidate: AmazonTrack,
    ): Boolean {
        val candCleanTitle = normalizeTitle(candidate.title)
        if (candCleanTitle.isBlank()) return false

        // 1. Qualifier symmetry (never pair Remix/Live/Acoustic/etc. with Original or vice versa).
        if (extractQualifiers(ytmRawTitle) != extractQualifiers(candidate.title)) {
            return false
        }

        // 2. Duration window guard (within 15s when both durations are known).
        if (ytmDurationSec > 0 && candidate.durationSeconds > 0) {
            if (abs(candidate.durationSeconds - ytmDurationSec) > MAX_DURATION_DRIFT_SECONDS) {
                return false
            }
        }

        // 3. Title similarity check.
        if (!titlesMatch(ytmCleanTitle, candCleanTitle)) {
            return false
        }

        // 4. Primary artist match when YTM artist is known.
        if (ytmCleanArtist.isNotBlank()) {
            val candArtists = candidate.artists.map { normalizeArtist(it.name) }.filter { it.isNotBlank() }
            if (candArtists.isEmpty()) return false
            val artistMatched =
                candArtists.any { cand ->
                    cand == ytmCleanArtist || cand.contains(ytmCleanArtist) || ytmCleanArtist.contains(cand)
                }
            if (!artistMatched) return false
        }

        return true
    }

    private fun titlesMatch(
        a: String,
        b: String,
    ): Boolean {
        if (a == b) return true
        val tokensA = tokenize(a)
        val tokensB = tokenize(b)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        val intersection = tokensA.intersect(tokensB).size
        val minSize = minOf(tokensA.size, tokensB.size)
        return intersection == minSize && intersection.toFloat() / maxOf(tokensA.size, tokensB.size) >= 0.6f
    }

    private fun extractQualifiers(rawTitle: String): Set<String> {
        val lower = rawTitle.lowercase()
        return QUALIFIERS.filterTo(mutableSetOf()) { q ->
            Regex("""\b${Regex.escape(q)}\b""").containsMatchIn(lower)
        }
    }

    private fun normalizeTitle(raw: String): String {
        var s = raw
        for (delim in DELIMITERS) {
            if (s.contains(delim)) {
                val parts = s.split(delim)
                if (parts.size == 2) s = parts[0].trim()
            }
        }
        s = TITLE_NOISE_REGEX.replace(s, " ")
        return WHITESPACE_REGEX.replace(s, " ").trim().lowercase()
    }

    private fun normalizeArtist(raw: String): String {
        var s = ARTIST_NOISE_REGEX.replace(raw, " ")
        s = s.split(",").firstOrNull().orEmpty()
        return WHITESPACE_REGEX.replace(s, " ").trim().lowercase()
    }

    private fun tokenize(text: String): Set<String> =
        NON_ALNUM_REGEX.split(text).filter { it.isNotBlank() }.toSet()

    private fun recordHit(
        videoId: String,
        url: String,
    ) {
        if (cache.size >= maxCacheEntries && !cache.containsKey(videoId)) {
            cache.keys.firstOrNull()?.let { cache.remove(it) }
        }
        cache[videoId] = url
    }

    private fun recordMiss(videoId: String) {
        if (missCache.size >= maxCacheEntries) {
            missCache.clear()
        }
        missCache.add(videoId)
    }

    companion object {
        private const val MAX_DURATION_DRIFT_SECONDS = 15
        private val DELIMITERS = listOf(" – ", " — ", " - ", " // ", " | ")
        private val TITLE_NOISE_REGEX =
            Regex(
                """\((?:official|audio|video|remastered|remaster|radio edit|edit|deluxe|version|feat\.|feat|ft\.|with|bonus|lyrics|lyric video|hd|4k|mv|topic|vevo).*?\)|\[.*?\]""",
                RegexOption.IGNORE_CASE,
            )
        private val ARTIST_NOISE_REGEX =
            Regex("""(\s*-\s*Topic|\s*VEVO|\s*Official|(?:feat\.|ft\.).*)""", RegexOption.IGNORE_CASE)
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
        private val QUALIFIERS =
            listOf("remix", "live", "acoustic", "slowed", "reverb", "sped up", "instrumental", "cover", "karaoke")
    }
}
