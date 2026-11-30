package com.streamify.brain.ranking

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.spi.IdentityResolver

/**
 * Canonical artist identity index over a [TasteSnapshot]: maps normalized artist names and
 * lowercased artist IDs to the taste-known IDs that share them, so affinity and anchor matching
 * still fires when a provider returned a Topic-channel id, an official-channel id, or no id at
 * all.
 *
 * [knownPairs] supplies (artistId, artistName) observations from the current harvest — library
 * songs, followed artists, and remote candidates all carry both — which is what teaches the
 * index which taste-known id a bare artist name refers to.
 *
 * Built once per scoring pass — [ScoringKernel] and [ShelfComposer] share one instance.
 */
internal class ArtistIdentityIndex(
    internal val resolver: IdentityResolver,
    private val taste: TasteSnapshot,
    knownPairs: List<Pair<ArtistId, String>> = emptyList(),
) {
    /** Normalized artist name -> artist IDs known to taste under that name. */
    private val idsByNormalizedName: Map<String, Set<ArtistId>>

    /** All taste-known artist IDs (scores, anchors, genres, related graph) by lowercased id. */
    private val knownIdsByStrippedId: Map<String, ArtistId>

    init {
        val byName = HashMap<String, MutableSet<ArtistId>>()
        val byStrippedId = HashMap<String, ArtistId>()
        fun register(id: ArtistId, name: String?) {
            val stripped = id.value.trim().lowercase()
            if (stripped.isNotEmpty() && stripped !in byStrippedId) {
                byStrippedId[stripped] = id
            }
            if (!name.isNullOrBlank()) {
                val norm = resolver.normalizeArtist(name)
                if (norm.isNotEmpty()) {
                    byName.getOrPut(norm) { LinkedHashSet() }.add(id)
                }
            }
        }

        for (anchor in taste.anchorArtists) register(anchor.artistId, anchor.name)
        for ((id, _) in taste.artistScores) register(id, null)
        for ((id, _) in taste.artistGenres) register(id, null)
        for ((src, rels) in taste.relatedArtistGraph) {
            register(src, null)
            rels.forEach { register(it, null) }
        }
        for ((id, name) in knownPairs) register(id, name)
        idsByNormalizedName = byName
        knownIdsByStrippedId = byStrippedId
    }

    /**
     * Taste-known artist IDs matching the given candidate identity: direct id matches (raw or
     * stripped), plus name matches when either side carries a non-blank artist name.
     */
    fun resolve(
        artistIds: List<ArtistId>,
        artistNames: List<String>,
    ): Set<ArtistId> {
        if (artistIds.isEmpty() && artistNames.isEmpty()) return emptySet()
        val out = LinkedHashSet<ArtistId>(artistIds.size + artistNames.size)
        for (id in artistIds) {
            val raw = id.value.trim()
            if (raw.isEmpty()) continue
            out.add(id)
            knownIdsByStrippedId[raw.lowercase()]?.let { out.add(it) }
        }
        for (name in artistNames) {
            if (name.isBlank()) continue
            idsByNormalizedName[resolver.normalizeArtist(name)]?.let(out::addAll)
        }
        return out
    }

    /** True when any candidate key equals any taste-known key for the given artist. */
    fun matches(
        candidateIds: List<ArtistId>,
        candidateNames: List<String>,
        knownId: ArtistId,
        knownName: String?,
    ): Boolean {
        for (id in candidateIds) {
            if (id == knownId) return true
            if (id.value.trim().lowercase() == knownId.value.trim().lowercase()) return true
        }
        val knownNorm = resolver.normalizeArtist(knownName.orEmpty())
        if (knownNorm.isEmpty()) return false
        for (name in candidateNames) {
            if (name.isBlank()) continue
            if (resolver.normalizeArtist(name) == knownNorm) return true
        }
        return false
    }
}
