package com.streamify.brain.candidate

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.prior.PublicPriorAsset
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.spi.MergedCandidate

internal class ResolveAndVetoKernel(
    private val identityResolver: IdentityResolver,
) {
    fun resolveAndFilterTracks(
        pool: HarvestedPool,
        taste: TasteSnapshot,
        recentExposures: List<ExposureRecord>,
        nowEpochMs: Long,
        fatiguePolicy: FatiguePolicy,
        priorAsset: PublicPriorAsset? = null,
    ): List<MergedCandidate> {
        val dismissedTracks = activeDismissedTracks(recentExposures, nowEpochMs, fatiguePolicy)
        val dismissedArtists = activeDismissedArtists(recentExposures, nowEpochMs, fatiguePolicy)
        val vetoedArtistKeys = buildVetoedArtistKeys(taste, dismissedArtists)

        val merged = identityResolver.deduplicateTracks(pool.candidates)
        return merged.mapNotNull { item ->
            val track = item.primary
            val isVetoedTrack = track.trackKey in taste.vetoedTracks || track.trackKey in dismissedTracks
            val isVetoedArtist = track.artistIds.any { it in taste.vetoedArtists || it in dismissedArtists } ||
                track.isCorroboratedNameVeto(vetoedArtistKeys, taste, priorAsset)
            val isLiveBroadcast = track.isLive || track.audioFeatures?.isLive == true
            if (isVetoedTrack || isVetoedArtist || isLiveBroadcast) {
                return@mapNotNull null
            }
            if (track.genres.isEmpty() && track.artistIds.isNotEmpty()) {
                val inferred = track.artistIds.flatMap { taste.artistGenres[it].orEmpty() }.distinct()
                if (inferred.isNotEmpty()) {
                    item.copy(primary = track.copy(genres = inferred))
                } else {
                    item
                }
            } else {
                item
            }
        }
    }

    fun filterArtists(
        artists: List<ArtistNode>,
        taste: TasteSnapshot,
        recentExposures: List<ExposureRecord>,
        nowEpochMs: Long,
        fatiguePolicy: FatiguePolicy,
    ): List<ArtistNode> {
        val dismissedArtists = activeDismissedArtists(recentExposures, nowEpochMs, fatiguePolicy)
        val vetoedKeys = buildVetoedArtistKeys(taste, dismissedArtists)
        return artists
            .distinctBy { it.artistId }
            .filter { node ->
                node.artistId !in taste.vetoedArtists &&
                    node.artistId !in dismissedArtists &&
                    identityResolver.canonicalArtistKeys(listOf(node.artistId), listOf(node.name))
                        .none { it in vetoedKeys }
            }
    }

    fun filterYtmSections(
        sections: List<YtmPassthroughSection>,
        taste: TasteSnapshot,
        recentExposures: List<ExposureRecord>,
        nowEpochMs: Long,
        fatiguePolicy: FatiguePolicy,
    ): List<YtmPassthroughSection> {
        if (sections.isEmpty()) return emptyList()
        val dismissedTracks = activeDismissedTracks(recentExposures, nowEpochMs, fatiguePolicy)
        val dismissedArtists = activeDismissedArtists(recentExposures, nowEpochMs, fatiguePolicy)
        val vetoedArtistKeys = buildVetoedArtistKeys(taste, dismissedArtists)

        return sections.mapNotNull { section ->
            val seenKeys = HashSet<TrackKey>()
            val filteredItems = section.items.filter { item ->
                val vetoedArtist = item.artistIds.any { it in taste.vetoedArtists || it in dismissedArtists } ||
                    identityResolver.canonicalArtistKeys(item.artistIds, item.artistNames)
                        .any { it in vetoedArtistKeys }
                if (vetoedArtist) return@filter false
                if (item.itemType == YtmPassthroughItem.Kind.TRACK) {
                    val key = identityResolver.canonicalTrackKey(
                        rawVideoId = item.id,
                        title = item.title,
                        primaryArtist = item.artistNames.firstOrNull(),
                    )
                    if (key in taste.vetoedTracks || key in dismissedTracks) return@filter false
                    if (!seenKeys.add(key)) return@filter false
                }
                true
            }
            if (filteredItems.isEmpty()) null else section.copy(items = filteredItems)
        }
    }

    /**
     * Canonical keys of every vetoed / dismissed artist, so "Hide Artist" issued on an official
     * `UC…` channel also suppresses the auto-generated Topic channel and bare-name items of the
     * same human artist. Dismissed exposure records carry the vetoed artist's normalized name as
     * an `nm:` pseudo-id (see [DefaultHomeBrain]'s ArtistVetoed handling), which maps onto the
     * name-derived keys of incoming candidates.
     */
    private fun buildVetoedArtistKeys(
        taste: TasteSnapshot,
        dismissedArtists: Set<ArtistId>,
    ): Set<String> {
        if (taste.vetoedArtists.isEmpty() && dismissedArtists.isEmpty()) return emptySet()
        val keys = HashSet<String>(taste.vetoedArtists.size + dismissedArtists.size)
        for (id in taste.vetoedArtists) {
            val label = taste.vetoedArtistLabels[id]
            val names = if (label.isNullOrBlank()) emptyList() else listOf(label)
            keys.addAll(identityResolver.canonicalArtistKeys(listOf(id), names))
        }
        for (id in dismissedArtists) {
            keys.addAll(identityResolver.canonicalArtistKeys(listOf(id), emptyList()))
        }
        return keys
    }

    private fun com.streamify.brain.api.CandidateItem.artistKeysIntersect(vetoedKeys: Set<String>): Boolean {
        if (vetoedKeys.isEmpty() || (artistIds.isEmpty() && artistNames.isEmpty())) return false
        return identityResolver.canonicalArtistKeys(artistIds, artistNames).any { it in vetoedKeys }
    }

    /**
     * Prevents bare `nm:<normalized>` name collisions from vetoing unrelated artists that carry a
     * distinct channel ID (e.g. indie band "Low" vs. another artist "Low" with a different channel).
     * Allows name-based veto when:
     * - a canonical ID key matches directly, OR
     * - the candidate has no real artist IDs, OR
     * - the raw artist name indicates a YouTube Topic / VEVO / Official channel variant, OR
     * - there is genre or related-artist graph corroboration with a vetoed artist, OR
     * - the normalized name is sufficiently specific (length >= 6 and not a known ambiguous token).
     */
    private fun com.streamify.brain.api.CandidateItem.isCorroboratedNameVeto(
        vetoedKeys: Set<String>,
        taste: TasteSnapshot,
        priorAsset: PublicPriorAsset? = null,
    ): Boolean {
        if (vetoedKeys.isEmpty() || (artistIds.isEmpty() && artistNames.isEmpty())) return false
        val candidateKeys = identityResolver.canonicalArtistKeys(artistIds, artistNames)
        val matchedKeys = candidateKeys.filter { it in vetoedKeys }
        if (matchedKeys.isEmpty()) return false

        val hasRealIdMatch = matchedKeys.any { !it.startsWith(DefaultIdentityResolver.NAME_KEY_PREFIX) }
        if (hasRealIdMatch) return true
        if (artistIds.isEmpty()) return true

        val hasChannelVariantLabel = artistNames.any { raw ->
            val lower = raw.lowercase()
            lower.contains(" - topic") || lower.endsWith("vevo") || lower.contains("official")
        }
        if (hasChannelVariantLabel) return true

        val vetoedGenres = taste.vetoedArtists
            .flatMap { taste.artistGenres[it].orEmpty() }
            .toSet()
        if (genres.isNotEmpty() && vetoedGenres.isNotEmpty() && genres.any { it in vetoedGenres }) {
            return true
        }

        val relatedToVetoed = artistIds.any { aid ->
            taste.vetoedArtists.any { vetoedId -> aid in taste.relatedArtistGraph[vetoedId].orEmpty() }
        }
        if (relatedToVetoed) return true

        return matchedKeys.any { key ->
            val norm = key.removePrefix(DefaultIdentityResolver.NAME_KEY_PREFIX)
            val flaggedAmbiguous = priorAsset?.lookupArtist(norm)?.isAmbiguous == true
            !flaggedAmbiguous && norm.length >= 6 && norm !in AMBIGUOUS_ARTIST_NAMES
        }
    }

    private fun activeDismissedTracks(
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
    ): Set<TrackKey> {
        val cutoff = nowEpochMs - policy.explicitDismissDays.toLong() * MS_PER_DAY
        return exposures.asSequence()
            .filter { it.kind == ExposureKind.DISMISSED && it.atEpochMs >= cutoff && it.trackKey.value.isNotEmpty() }
            .map { it.trackKey }
            .toSet()
    }

    private fun activeDismissedArtists(
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
    ): Set<ArtistId> {
        val cutoff = nowEpochMs - policy.explicitDismissDays.toLong() * MS_PER_DAY
        return exposures.asSequence()
            .filter { it.kind == ExposureKind.DISMISSED && it.atEpochMs >= cutoff && it.trackKey.value.isEmpty() }
            .flatMap { it.artistIds.asSequence() }
            .toSet()
    }

    companion object {
        private const val MS_PER_DAY = 86_400_000L
        private val AMBIGUOUS_ARTIST_NAMES = setOf("low", "fuel", "live", "air", "her", "him", "yes", "who")
    }
}
