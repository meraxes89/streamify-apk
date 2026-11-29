package com.streamify.brain.taste

import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.GraphPolicy
import kotlin.math.max
import kotlin.math.pow

internal data class GraphDiffusionResult(
    val trackScores: Map<TrackKey, Double>,
    val artistScores: Map<ArtistId, Double>,
    val genreScores: Map<GenreId, Double>,
)

/**
 * Compact integer-interned Tripartite + Co-Play Graph:
 *   User <-> Track <-> Artist <-> Genre
 *   Artist <-> RelatedArtist
 *   Track <-> Track (session co-play)
 *
 * Uses symmetric degree normalization 1 / (deg(u)^p * deg(v)^p) to prevent
 * high-degree umbrella genres ("Pop", "Music") from overwhelming specific niche ties.
 */
internal class TripartiteGraph(
    private val policy: GraphPolicy,
) {
    private val trackIds = ArrayList<TrackKey>()
    private val trackIndex = HashMap<TrackKey, Int>()
    private val artistIds = ArrayList<ArtistId>()
    private val artistIndex = HashMap<ArtistId, Int>()
    private val genreIds = ArrayList<GenreId>()
    private val genreIndex = HashMap<GenreId, Int>()

    private val trackBaseWeights = ArrayList<Double>()
    private val artistBaseWeights = ArrayList<Double>()
    private val genreBaseWeights = ArrayList<Double>()

    private val trackToArtists = ArrayList<MutableSet<Int>>()
    private val artistToTracks = ArrayList<MutableSet<Int>>()
    private val trackToGenres = ArrayList<MutableSet<Int>>()
    private val genreToTracks = ArrayList<MutableSet<Int>>()
    private val artistToGenres = ArrayList<MutableSet<Int>>()
    private val genreToArtists = ArrayList<MutableSet<Int>>()
    private val artistToRelated = ArrayList<MutableSet<Int>>()
    private val coPlayNeighbors = ArrayList<MutableMap<Int, Double>>()

    private fun internTrack(key: TrackKey): Int = trackIndex.getOrPut(key) {
        val idx = trackIds.size
        trackIds.add(key)
        trackBaseWeights.add(0.0)
        trackToArtists.add(LinkedHashSet())
        trackToGenres.add(LinkedHashSet())
        coPlayNeighbors.add(LinkedHashMap())
        idx
    }

    private fun internArtist(id: ArtistId): Int = artistIndex.getOrPut(id) {
        val idx = artistIds.size
        artistIds.add(id)
        artistBaseWeights.add(0.0)
        artistToTracks.add(LinkedHashSet())
        artistToGenres.add(LinkedHashSet())
        artistToRelated.add(LinkedHashSet())
        idx
    }

    private fun internGenre(raw: GenreId): Int {
        val normalized = GenreId(raw.value.trim().lowercase())
        return genreIndex.getOrPut(normalized) {
            val idx = genreIds.size
            genreIds.add(normalized)
            genreBaseWeights.add(0.0)
            genreToTracks.add(LinkedHashSet())
            genreToArtists.add(LinkedHashSet())
            idx
        }
    }

    fun addTrack(
        key: TrackKey,
        baseWeight: Double,
        artists: List<ArtistId>,
        genres: List<GenreId>,
    ) {
        val t = internTrack(key)
        trackBaseWeights[t] = trackBaseWeights[t] + baseWeight
        for (aId in artists) {
            val a = internArtist(aId)
            trackToArtists[t].add(a)
            artistToTracks[a].add(t)
        }
        for (gId in genres) {
            if (gId.value.isBlank()) continue
            val g = internGenre(gId)
            trackToGenres[t].add(g)
            genreToTracks[g].add(t)
            for (a in trackToArtists[t]) {
                artistToGenres[a].add(g)
                genreToArtists[g].add(a)
            }
        }
    }

    fun addArtistWeight(id: ArtistId, weight: Double, genres: List<GenreId> = emptyList()) {
        val a = internArtist(id)
        artistBaseWeights[a] = artistBaseWeights[a] + weight
        for (gId in genres) {
            if (gId.value.isBlank()) continue
            val g = internGenre(gId)
            artistToGenres[a].add(g)
            genreToArtists[g].add(a)
        }
    }

    fun addGenreWeight(id: GenreId, weight: Double) {
        if (id.value.isBlank()) return
        val g = internGenre(id)
        genreBaseWeights[g] = genreBaseWeights[g] + weight
    }

    fun addRelatedArtists(source: ArtistId, related: Collection<ArtistId>) {
        val u = internArtist(source)
        for (r in related) {
            if (r == source) continue
            val v = internArtist(r)
            artistToRelated[u].add(v)
            artistToRelated[v].add(u)
        }
    }

    fun addCoPlay(first: TrackKey, second: TrackKey, edgeWeight: Double) {
        if (first == second || edgeWeight <= 0.0) return
        val u = internTrack(first)
        val v = internTrack(second)
        coPlayNeighbors[u][v] = (coPlayNeighbors[u][v] ?: 0.0) + edgeWeight
        coPlayNeighbors[v][u] = (coPlayNeighbors[v][u] ?: 0.0) + edgeWeight
    }

    fun addAnchors(
        artists: List<AnchorArtist>,
        genres: List<GenreId>,
        shrunkArtistWeight: Double,
        shrunkGenreWeight: Double,
    ) {
        for (anchor in artists) {
            addArtistWeight(anchor.artistId, shrunkArtistWeight, anchor.genres)
            if (anchor.relatedArtistIds.isNotEmpty()) {
                addRelatedArtists(anchor.artistId, anchor.relatedArtistIds)
            }
        }
        for (genre in genres) {
            addGenreWeight(genre, shrunkGenreWeight)
        }
    }

    fun diffuse(): GraphDiffusionResult {
        val p = policy.degreeNormalizationPower.coerceIn(0.0, 1.0)
        val trackScores = DoubleArray(trackIds.size) { trackBaseWeights[it] }
        val artistScores = DoubleArray(artistIds.size) { artistBaseWeights[it] }
        val genreScores = DoubleArray(genreIds.size) { genreBaseWeights[it] }

        // Step 1: Co-play diffusion Track <-> Track
        val coPlayDelta = DoubleArray(trackIds.size)
        for (u in trackIds.indices) {
            val base = trackBaseWeights[u]
            if (base <= 0.0) continue
            val degU = max(1, coPlayNeighbors[u].size)
            for ((v, rawW) in coPlayNeighbors[u]) {
                val degV = max(1, coPlayNeighbors[v].size)
                val norm = 1.0 / (degU.toDouble().pow(p) * degV.toDouble().pow(p))
                coPlayDelta[v] += base * policy.coPlayEdgeWeight * rawW.coerceAtMost(policy.maxCoPlayEdgeWeight) * norm
            }
        }
        for (i in trackScores.indices) {
            trackScores[i] += coPlayDelta[i]
        }

        // Step 2: Track -> Artist (weighted by artistChannelAlpha) and Track -> Genre
        for (t in trackIds.indices) {
            val tScore = trackScores[t]
            if (tScore == 0.0) continue
            val degTArtists = max(1, trackToArtists[t].size)
            for (a in trackToArtists[t]) {
                val degA = max(1, artistToTracks[a].size)
                val norm = 1.0 / (degTArtists.toDouble().pow(p) * degA.toDouble().pow(p))
                artistScores[a] += tScore * policy.artistChannelAlpha * norm
            }
            val degTGenres = max(1, trackToGenres[t].size)
            for (g in trackToGenres[t]) {
                val degG = max(1, genreToTracks[g].size + genreToArtists[g].size)
                val norm = 1.0 / (degTGenres.toDouble().pow(p) * degG.toDouble().pow(p))
                genreScores[g] += tScore * policy.genreChannelAlpha * norm
            }
        }

        // Step 3: Artist -> Genre (degree-normalized)
        for (a in artistIds.indices) {
            val aScore = artistScores[a]
            if (aScore <= 0.0) continue
            val degA = max(1, artistToGenres[a].size)
            for (g in artistToGenres[a]) {
                val degG = max(1, genreToArtists[g].size + genreToTracks[g].size)
                val norm = 1.0 / (degA.toDouble().pow(p) * degG.toDouble().pow(p))
                genreScores[g] += aScore * policy.genreChannelAlpha * norm
            }
        }

        // Step 4: Artist <-> RelatedArtist + Genre -> Artist back-diffusion
        val relatedArtistDelta = DoubleArray(artistIds.size)
        for (u in artistIds.indices) {
            val aScore = artistScores[u]
            if (aScore <= 0.0) continue
            val degU = max(1, artistToRelated[u].size)
            for (v in artistToRelated[u]) {
                val degV = max(1, artistToRelated[v].size)
                val norm = 1.0 / (degU.toDouble().pow(p) * degV.toDouble().pow(p))
                relatedArtistDelta[v] += aScore * policy.relatedArtistEdgeWeight * norm
            }
        }

        val genreBackDelta = DoubleArray(artistIds.size)
        for (g in genreIds.indices) {
            val gScore = genreScores[g]
            if (gScore <= 0.0) continue
            val degG = max(1, genreToArtists[g].size + genreToTracks[g].size)
            for (a in genreToArtists[g]) {
                val degA = max(1, artistToGenres[a].size)
                val norm = 1.0 / (degG.toDouble().pow(p) * degA.toDouble().pow(p))
                genreBackDelta[a] += gScore * policy.genreChannelAlpha * norm
            }
        }

        for (a in artistIds.indices) {
            artistScores[a] += relatedArtistDelta[a] + genreBackDelta[a]
        }

        // Step 5: Propagate artist/genre affinity back to unplayed/connected tracks mildly
        val trackBackDelta = DoubleArray(trackIds.size)
        for (t in trackIds.indices) {
            val degT = max(1, trackToArtists[t].size)
            for (a in trackToArtists[t]) {
                val aScore = artistScores[a]
                if (aScore > 0.0) {
                    val degA = max(1, artistToTracks[a].size)
                    val norm = 1.0 / (degT.toDouble().pow(p) * degA.toDouble().pow(p))
                    trackBackDelta[t] += aScore * 0.25 * norm
                }
            }
        }
        for (t in trackIds.indices) {
            trackScores[t] += trackBackDelta[t]
        }

        val outTracks = HashMap<TrackKey, Double>(trackIds.size)
        for (i in trackIds.indices) {
            if (trackScores[i] != 0.0) outTracks[trackIds[i]] = trackScores[i]
        }
        val outArtists = HashMap<ArtistId, Double>(artistIds.size)
        for (i in artistIds.indices) {
            if (artistScores[i] != 0.0) outArtists[artistIds[i]] = artistScores[i]
        }
        val outGenres = HashMap<GenreId, Double>(genreIds.size)
        for (i in genreIds.indices) {
            if (genreScores[i] != 0.0) outGenres[genreIds[i]] = genreScores[i]
        }

        return GraphDiffusionResult(
            trackScores = outTracks,
            artistScores = outArtists,
            genreScores = outGenres,
        )
    }
}
