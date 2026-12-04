package com.maxrave.simpmusic.data.discography

import com.maxrave.domain.data.model.browse.album.Track
import kotlinx.serialization.Serializable
import kotlin.math.abs

enum class TrackSourceKind(
    val priority: Int,
) {
    SONGS_SHELF_FALLBACK(0),
    COMPILATION(1),
    SINGLE(2),
    EP(3),
    STUDIO_ALBUM(4),
}

enum class DiscographySort {
    POPULAR,
    NEWEST,
    OLDEST,
    TITLE,
}

data class CanonicalTrackKey(
    val normalizedBaseTitle: String,
    val qualifiers: Set<String>,
    val isExplicit: Boolean,
)

@Serializable
data class MergedDiscographyTrack(
    val track: Track,
    val sourceKind: TrackSourceKind,
    val releaseYear: Int? = null,
    val popularRank: Int? = null,
    val discoveryOrder: Int = 0,
    val alternateVideoIds: List<String> = emptyList(),
)

object DiscographyTrackMerger {
    private val PRESERVED_QUALIFIERS =
        listOf(
            "live",
            "remix",
            "acoustic",
            "instrumental",
            "unplugged",
            "demo",
            "karaoke",
            "slowed",
            "sped_up",
        )

    private val BRACKET_REGEX = Regex("""\s*[\(\[]([^\)\]]*)[\)\]]""")
    private val DASH_SUFFIX_REGEX =
        Regex(
            """\s+-\s+(remaster(?:ed)?(?:\s+\d{4})?|single(?:\s+version)?|album(?:\s+version)?|radio\s+edit|deluxe(?:\s+edition)?)$""",
            RegexOption.IGNORE_CASE,
        )
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun canonicalKey(track: Track): CanonicalTrackKey {
        val raw = track.title.trim()
        val qualifiers = LinkedHashSet<String>()

        fun collectQualifiers(text: String) {
            val lower = text.lowercase()
            for (q in PRESERVED_QUALIFIERS) {
                val pattern = if (q == "sped_up") "sped up" else q
                if (Regex("""\b${Regex.escape(pattern)}\b""").containsMatchIn(lower)) {
                    qualifiers.add(q)
                }
            }
        }

        collectQualifiers(raw)

        // Strip bracketed/parenthetical suffixes unless they carry a preserved qualifier.
        var stripped =
            BRACKET_REGEX.replace(raw) { match ->
                val inner = match.groupValues[1].lowercase()
                val hasQualifier =
                    PRESERVED_QUALIFIERS.any { q ->
                        val pattern = if (q == "sped_up") "sped up" else q
                        Regex("""\b${Regex.escape(pattern)}\b""").containsMatchIn(inner)
                    }
                if (hasQualifier) " ($inner)" else ""
            }
        stripped = DASH_SUFFIX_REGEX.replace(stripped, "")
        val normalized =
            stripped
                .lowercase()
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .ifBlank { raw.lowercase().replace(WHITESPACE_REGEX, " ").trim() }

        return CanonicalTrackKey(
            normalizedBaseTitle = normalized,
            qualifiers = qualifiers,
            isExplicit = track.isExplicit,
        )
    }

    fun merge(
        existing: List<MergedDiscographyTrack>,
        incoming: List<MergedDiscographyTrack>,
    ): List<MergedDiscographyTrack> {
        if (incoming.isEmpty()) return existing
        if (existing.isEmpty()) return collapseList(incoming)
        return collapseList(existing + incoming)
    }

    private fun collapseList(items: List<MergedDiscographyTrack>): List<MergedDiscographyTrack> {
        val result = ArrayList<MergedDiscographyTrack>(items.size)
        val byVideoId = HashMap<String, Int>(items.size * 2)
        val byKey = HashMap<CanonicalTrackKey, MutableList<Int>>(items.size)

        for (candidate in items) {
            val vid = candidate.track.videoId
            if (vid.isBlank()) continue

            var matchedIdx = byVideoId[vid]
            if (matchedIdx == null) {
                for (alt in candidate.alternateVideoIds) {
                    matchedIdx = byVideoId[alt]
                    if (matchedIdx != null) break
                }
            }

            val key = canonicalKey(candidate.track)
            if (matchedIdx == null) {
                val bucket = byKey[key]
                if (bucket != null) {
                    val candDur = candidate.track.durationSeconds ?: 0
                    for (idx in bucket) {
                        val curDur = result[idx].track.durationSeconds ?: 0
                        if (candDur <= 0 || curDur <= 0 || abs(candDur - curDur) <= 4) {
                            matchedIdx = idx
                            break
                        }
                    }
                }
            }

            if (matchedIdx == null) {
                val newIdx = result.size
                result.add(candidate)
                byVideoId[vid] = newIdx
                for (alt in candidate.alternateVideoIds) byVideoId[alt] = newIdx
                byKey.getOrPut(key) { mutableListOf() }.add(newIdx)
            } else {
                val merged = mergePair(result[matchedIdx], candidate)
                result[matchedIdx] = merged
                byVideoId[merged.track.videoId] = matchedIdx
                for (alt in merged.alternateVideoIds) byVideoId[alt] = matchedIdx
            }
        }
        return result
    }

    private fun mergePair(
        a: MergedDiscographyTrack,
        b: MergedDiscographyTrack,
    ): MergedDiscographyTrack {
        val winner = if (compareQuality(a, b) >= 0) a else b
        val loser = if (winner === a) b else a

        val bestRank =
            listOfNotNull(a.popularRank, b.popularRank).minOrNull()
        val bestOrder = minOf(a.discoveryOrder, b.discoveryOrder)
        val bestYear =
            winner.releaseYear
                ?: listOfNotNull(a.releaseYear, b.releaseYear).minOrNull()
        val mergedAlts =
            (listOf(a.track.videoId, b.track.videoId) + a.alternateVideoIds + b.alternateVideoIds)
                .filter { it.isNotBlank() && it != winner.track.videoId }
                .distinct()

        val upgradedTrack =
            winner.track.copy(
                year = winner.track.year ?: bestYear?.toString() ?: loser.track.year,
                album = winner.track.album?.takeIf { !it.id.isNullOrBlank() || it.name.isNotBlank() } ?: loser.track.album,
                thumbnails = winner.track.thumbnails?.takeIf { it.isNotEmpty() } ?: loser.track.thumbnails,
                durationSeconds = winner.track.durationSeconds ?: loser.track.durationSeconds,
                duration = winner.track.duration ?: loser.track.duration,
            )

        return winner.copy(
            track = upgradedTrack,
            releaseYear = bestYear,
            popularRank = bestRank,
            discoveryOrder = bestOrder,
            alternateVideoIds = mergedAlts,
        )
    }

    private fun compareQuality(
        a: MergedDiscographyTrack,
        b: MergedDiscographyTrack,
    ): Int {
        if (a.sourceKind.priority != b.sourceKind.priority) {
            return a.sourceKind.priority.compareTo(b.sourceKind.priority)
        }
        val aYear = a.releaseYear ?: Int.MAX_VALUE
        val bYear = b.releaseYear ?: Int.MAX_VALUE
        if (aYear != bYear) {
            return bYear.compareTo(aYear) // earlier year wins
        }
        val aHasAlbum =
            !a.track.album
                ?.id
                .isNullOrBlank()
        val bHasAlbum =
            !b.track.album
                ?.id
                .isNullOrBlank()
        if (aHasAlbum != bHasAlbum) {
            return aHasAlbum.compareTo(bHasAlbum)
        }
        val aSquare = isSquareArtwork(a.track)
        val bSquare = isSquareArtwork(b.track)
        return aSquare.compareTo(bSquare)
    }

    private fun isSquareArtwork(track: Track): Boolean {
        val url =
            track.thumbnails
                ?.lastOrNull()
                ?.url
                .orEmpty()
        return url.contains("w544-h544", ignoreCase = true) ||
            url.contains("lh3.googleusercontent", ignoreCase = true) ||
            url.contains("yt3.googleusercontent", ignoreCase = true)
    }

    fun sort(
        tracks: List<MergedDiscographyTrack>,
        mode: DiscographySort,
        includeCompilations: Boolean,
    ): List<MergedDiscographyTrack> {
        val filtered =
            if (includeCompilations) {
                tracks
            } else {
                tracks.filter { it.sourceKind != TrackSourceKind.COMPILATION || it.popularRank != null }
            }
        return when (mode) {
            DiscographySort.POPULAR -> {
                filtered.sortedWith(
                    compareBy<MergedDiscographyTrack>(
                        { it.popularRank ?: Int.MAX_VALUE },
                        { -(it.releaseYear ?: Int.MIN_VALUE) },
                        { it.discoveryOrder },
                    ),
                )
            }
            DiscographySort.NEWEST -> {
                filtered.sortedWith(
                    compareBy<MergedDiscographyTrack>(
                        { -(it.releaseYear ?: Int.MIN_VALUE) },
                        { it.discoveryOrder },
                    ),
                )
            }
            DiscographySort.OLDEST -> {
                filtered.sortedWith(
                    compareBy<MergedDiscographyTrack>(
                        { it.releaseYear ?: Int.MAX_VALUE },
                        { it.discoveryOrder },
                    ),
                )
            }
            DiscographySort.TITLE -> {
                filtered.sortedWith(
                    compareBy<MergedDiscographyTrack>(
                        { it.track.title.lowercase() },
                        { it.discoveryOrder },
                    ),
                )
            }
        }
    }
}