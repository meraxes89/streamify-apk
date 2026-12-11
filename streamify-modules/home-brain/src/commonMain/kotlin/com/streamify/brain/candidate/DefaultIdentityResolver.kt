package com.streamify.brain.candidate

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.spi.MergedCandidate
import kotlin.math.max

class DefaultIdentityResolver : IdentityResolver {
    override fun canonicalTrackKey(
        rawVideoId: String?,
        title: String,
        primaryArtist: String?,
    ): TrackKey {
        val cleanedId = rawVideoId?.trim().orEmpty()
        if (cleanedId.isNotEmpty()) {
            return TrackKey(cleanedId)
        }
        val normTitle = normalizeTitle(title)
        val normArtist = normalizeArtist(primaryArtist.orEmpty())
        return TrackKey("sig:$normTitle|$normArtist")
    }

    override fun normalizeTitle(title: String): String {
        var s = title.lowercase().trim()
        // Strip common trailing/embedded bracketed qualifiers like (Official Audio), [Lyrics], (feat. X)
        s = stripBracketedSuffixes(s)
        s = s.replace(FEAT_INLINE_REGEX, " ")
        s = cleanAlphaNumeric(s)
        return s
    }

    override fun normalizeArtist(artist: String): String {
        val noTopic = artist.trim().replace(TOPIC_SUFFIX_REGEX, "")
        val primary = noTopic.split(",", "&", "feat.", "ft.", " x ", "×")
            .firstOrNull()
            .orEmpty()
        return cleanAlphaNumeric(primary.lowercase().trim())
    }

    override fun canonicalArtistKey(
        artistId: ArtistId?,
        artistName: String?,
    ): String {
        val nameKey = normalizeArtist(artistName.orEmpty())
        if (artistName != null && nameKey.isNotEmpty()) return nameKey
        val rawId = artistId?.value?.trim().orEmpty()
        if (rawId.isEmpty()) return ""
        // Prefer a readable name when known; ids fall back to the raw id with the Topic/Official
        // channel decorations stripped so "UCxxx" and "UCxxx - Topic" unify.
        return rawId.replace(TOPIC_SUFFIX_REGEX, "").lowercase()
    }

    override fun canonicalArtistKeys(
        artistIds: List<ArtistId>,
        artistNames: List<String>,
    ): Set<String> {
        val keys = LinkedHashSet<String>(artistIds.size + artistNames.size)
        for (name in artistNames) {
            val norm = normalizeArtist(name)
            if (norm.isNotEmpty()) keys.add(NAME_KEY_PREFIX + norm)
        }
        for (id in artistIds) {
            val raw = id.value.trim()
            if (raw.isEmpty()) continue
            // Pseudo name keys ("nm:<norm>") pass through untouched; real channel ids are
            // lowercased. Topic and official channel ids never unify by value — the name key is
            // the bridge — so exact-id matching keeps its simple form.
            keys.add(if (raw.startsWith(NAME_KEY_PREFIX)) raw else raw.lowercase())
        }
        return keys
    }

    override fun deduplicateTracks(candidates: List<CandidateItem>): List<MergedCandidate> {
        if (candidates.isEmpty()) return emptyList()

        val groups = ArrayList<MutableMergeGroup>()
        val keyToGroup = HashMap<TrackKey, MutableMergeGroup>()
        val sigToGroup = HashMap<String, MutableMergeGroup>()

        for (item in candidates) {
            val resolvedKey = if (item.trackKey.value.isNotBlank()) {
                item.trackKey
            } else {
                canonicalTrackKey(item.videoId, item.title, item.artistNames.firstOrNull())
            }
            val sig = buildSignature(item.title, item.artistNames.firstOrNull())

            val existing = keyToGroup[resolvedKey] ?: sig?.let { sigToGroup[it] }
            if (existing == null) {
                val g = MutableMergeGroup(primary = item.copy(trackKey = resolvedKey))
                g.recordOrigin(item)
                groups.add(g)
                keyToGroup[resolvedKey] = g
                if (item.videoId.isNotBlank()) {
                    keyToGroup[TrackKey(item.videoId)] = g
                }
                if (sig != null) {
                    sigToGroup[sig] = g
                }
            } else {
                existing.merge(item.copy(trackKey = resolvedKey))
                keyToGroup[resolvedKey] = existing
                if (item.videoId.isNotBlank()) {
                    keyToGroup[TrackKey(item.videoId)] = existing
                }
                if (sig != null) {
                    sigToGroup[sig] = existing
                }
            }
        }

        return groups.map { it.toMerged() }
    }

    private fun buildSignature(title: String, primaryArtist: String?): String? {
        val t = normalizeTitle(title)
        val a = normalizeArtist(primaryArtist.orEmpty())
        if (t.isEmpty() || a.isEmpty()) return null
        return "$t|$a"
    }

    private fun stripBracketedSuffixes(input: String): String {
        val sb = StringBuilder(input.length)
        var depthParen = 0
        var depthBracket = 0
        for (ch in input) {
            when (ch) {
                '(' -> depthParen++
                ')' -> if (depthParen > 0) depthParen--
                '[' -> depthBracket++
                ']' -> if (depthBracket > 0) depthBracket--
                else -> if (depthParen == 0 && depthBracket == 0) sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun cleanAlphaNumeric(input: String): String {
        val sb = StringBuilder(input.length)
        var lastWasSpace = true
        for (ch in input) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch)
                lastWasSpace = false
            } else if (!lastWasSpace) {
                sb.append(' ')
                lastWasSpace = true
            }
        }
        return sb.toString().trim()
    }

    private class MutableMergeGroup(
        var primary: CandidateItem,
    ) {
        val origins = LinkedHashSet<OriginTag>()
        val labels = LinkedHashMap<OriginTag, String>()
        var bestPlayCount: Int = primary.analyticsPlayCount
        var bestYtmRank: Int? = primary.ytmRank
        var latestRecency: Long? = primary.recencyEpochMs

        fun recordOrigin(item: CandidateItem) {
            origins.add(item.originTag)
            val label = item.originLabel?.takeIf { it.isNotBlank() }
            if (label != null && item.originTag !in labels) {
                labels[item.originTag] = label
            }
        }

        fun merge(other: CandidateItem) {
            recordOrigin(other)
            bestPlayCount = max(bestPlayCount, other.analyticsPlayCount)
            bestYtmRank = when {
                bestYtmRank == null -> other.ytmRank
                other.ytmRank == null -> bestYtmRank
                else -> minOf(bestYtmRank!!, other.ytmRank)
            }
            latestRecency = when {
                latestRecency == null -> other.recencyEpochMs
                other.recencyEpochMs == null -> latestRecency
                else -> max(latestRecency!!, other.recencyEpochMs)
            }

            val otherWins = qualityScore(other) > qualityScore(primary)
            val winner = if (otherWins) other else primary
            val loser = if (otherWins) primary else other

            // artistIds/artistNames are parallel lists: never mix one side's ids
            // with the other's names (a combined-string name paired with another
            // side's ids rendered channel IDs as artist names downstream).
            // Prefer a coherent pair when the winner's own lists desync.
            fun coherent(item: CandidateItem) = item.artistNames.isNotEmpty() && item.artistIds.size == item.artistNames.size

            val pair = if (!coherent(winner) && coherent(loser)) loser else winner
            primary = winner.copy(
                genres = (winner.genres + loser.genres).distinct(),
                artistIds = pair.artistIds.ifEmpty { loser.artistIds },
                artistNames = pair.artistNames.ifEmpty { loser.artistNames },
                thumbnailUrl = winner.thumbnailUrl ?: loser.thumbnailUrl,
                audioFeatures = winner.audioFeatures ?: loser.audioFeatures,
            )
        }

        fun toMerged(): MergedCandidate {
            val resolvedPool = when {
                OriginTag.FAVORITES in origins ||
                    OriginTag.LISTENING_HISTORY in origins ||
                    OriginTag.ANALYTICS_TOP in origins ||
                    OriginTag.PERSONAL_PLAYLIST in origins ||
                    OriginTag.ANCHOR_ARTIST_TOP in origins -> com.streamify.brain.api.SlotPool.FAMILIAR
                else -> primary.sourcePool
            }
            return MergedCandidate(
                primary = primary.copy(
                    sourcePool = resolvedPool,
                    analyticsPlayCount = bestPlayCount,
                    ytmRank = bestYtmRank,
                    recencyEpochMs = latestRecency,
                ),
                originTags = origins.toSet(),
                originLabels = labels.toMap(),
                bestAnalyticsPlayCount = bestPlayCount,
                bestYtmRank = bestYtmRank,
                latestRecencyEpochMs = latestRecency,
            )
        }

        private fun qualityScore(item: CandidateItem): Int {
            var s = 0
            if (item.originTag != OriginTag.CACHED_REMOTE) s += 20
            if (item.videoType == MUSIC_VIDEO_TYPE_ATV) s += 15
            if (!item.isLive) s += 10
            if (!item.thumbnailUrl.isNullOrBlank()) s += 4
            if (item.audioFeatures != null) s += 4
            if (item.genres.isNotEmpty()) s += 2
            if (item.durationSeconds > 0) s += 2
            return s
        }
    }

    companion object {
        const val MUSIC_VIDEO_TYPE_ATV = "MUSIC_VIDEO_TYPE_ATV"

        /** Prefix marking a canonical artist key derived from a normalized artist name. */
        const val NAME_KEY_PREFIX = "nm:"
        private val FEAT_INLINE_REGEX = Regex("\\b(feat\\.?|ft\\.?)\\b.*$")
        private val TOPIC_SUFFIX_REGEX = Regex("""\s*[-–]\s*(Topic|Official Artist Channel|Official)\s*$""")
    }
}
