package com.streamify.brain.candidate

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.FatiguePolicy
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
    ): List<MergedCandidate> {
        val dismissedTracks = activeDismissedTracks(recentExposures, nowEpochMs, fatiguePolicy)
        val dismissedArtists = activeDismissedArtists(recentExposures, nowEpochMs, fatiguePolicy)
        val vetoedArtistKeys = buildVetoedArtistKeys(taste, dismissedArtists)

        val merged = identityResolver.deduplicateTracks(pool.candidates)
        return merged.mapNotNull { item ->
            val track = item.primary
            val isVetoedTrack = track.trackKey in taste.vetoedTracks || track.trackKey in dismissedTracks
            val isVetoedArtist = track.artistIds.any { it in taste.vetoedArtists || it in dismissedArtists } ||
                track.artistKeysIntersect(vetoedArtistKeys)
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
    }
}
