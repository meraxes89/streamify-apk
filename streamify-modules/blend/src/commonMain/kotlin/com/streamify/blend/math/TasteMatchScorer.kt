package com.streamify.blend.math

import com.streamify.blend.contract.BlendMemberInput
import com.streamify.blend.contract.BlendPairwiseMatchV1
import com.streamify.brain.api.TasteCapsuleV1
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MatchScoreSummary(
    val groupMatchPct: Int,
    val isProvisional: Boolean,
    val pairwiseScores: List<BlendPairwiseMatchV1>,
)

object TasteMatchScorer {
    fun scoreGroup(pool: EvaluatedPool): MatchScoreSummary {
        val members = pool.sortedMembers
        val activeCount = pool.activeMemberIds.size
        val trackById = pool.tracks.associateBy { it.videoId }

        val pairwise = ArrayList<BlendPairwiseMatchV1>()
        val activePairScores = ArrayList<Int>()

        for (i in 0 until members.size) {
            for (j in i + 1 until members.size) {
                val u = members[i]
                val v = members[j]
                val uActive = u.userId in pool.activeMemberIds
                val vActive = v.userId in pool.activeMemberIds

                if (!uActive || !vActive) {
                    pairwise.add(
                        BlendPairwiseMatchV1(
                            userA = u.userId,
                            userB = v.userId,
                            matchPct = null,
                        ),
                    )
                    continue
                }

                val pairResult = scorePair(u, v, pool, trackById)
                activePairScores.add(pairResult.matchPct ?: 50)
                pairwise.add(pairResult)
            }
        }

        val (groupPct, provisional) =
            when {
                activeCount <= 1 -> {
                    50 to true
                }
                activePairScores.size == 1 -> {
                    activePairScores.first() to false
                }
                else -> {
                    val meanSqrt = activePairScores.sumOf { sqrt(it.toDouble()) } / activePairScores.size.toDouble()
                    (meanSqrt * meanSqrt).roundToInt().coerceIn(12, 99) to false
                }
            }

        return MatchScoreSummary(
            groupMatchPct = groupPct,
            isProvisional = provisional,
            pairwiseScores = pairwise,
        )
    }

    private fun scorePair(
        u: BlendMemberInput,
        v: BlendMemberInput,
        pool: EvaluatedPool,
        trackById: Map<String, EvaluatedTrack>,
    ): BlendPairwiseMatchV1 {
        val capU = u.capsule!!
        val capV = v.capsule!!

        val artistsU = artistScoreMap(capU)
        val artistsV = artistScoreMap(capV)
        val sArt = concaveJaccard(weightedJaccard(artistsU, artistsV))

        val famU = capU.familiarTracks.associate { it.videoId to it.normScore }
        val famV = capV.familiarTracks.associate { it.videoId to it.normScore }
        val top20Union =
            (capU.familiarTracks.take(20).map { it.videoId } + capV.familiarTracks.take(20).map { it.videoId }).toSet()
        val crossSatisfaction =
            if (top20Union.isEmpty()) {
                0.0
            } else {
                top20Union.sumOf { vid ->
                    val t = trackById[vid] ?: return@sumOf 0.0
                    min(t.affinityByUser[u.userId] ?: 0.0, t.affinityByUser[v.userId] ?: 0.0)
                } / top20Union.size.toDouble()
            }
        val sTrk = concaveJaccard(weightedJaccard(famU, famV)) * 0.55 + 0.45 * crossSatisfaction

        val genresU = capU.topGenres.associate { it.genreKey to it.normScore }
        val genresV = capV.topGenres.associate { it.genreKey to it.normScore }
        val hasGenres = genresU.size >= 2 && genresV.size >= 2
        val sGen = if (hasGenres) concaveJaccard(weightedJaccard(genresU, genresV)) else 0.0

        val sTrait = traitCosine(capU.traitVector, capV.traitVector)
        val sAco = acousticGaussianOverlap(capU, capV)

        val raw =
            if (hasGenres) {
                0.36 * sArt + 0.26 * sTrk + 0.14 * sGen + 0.12 * sTrait + 0.12 * sAco
            } else {
                // Redistribute 0.14 genre weight proportionally to artist (0.36/0.48) and acoustic (0.12/0.48).
                val wArt = 0.36 + 0.14 * 0.75
                val wAco = 0.12 + 0.14 * 0.25
                wArt * sArt + 0.26 * sTrk + 0.12 * sTrait + wAco * sAco
            }

        val matchPct =
            FixedPoint
                .clamp(18.0 + 80.0 * raw.coerceAtLeast(0.0).pow(0.78), 12.0, 99.0)
                .roundToInt()

        val sharedArtists =
            capU.topArtists
                .mapNotNull { a ->
                    val name = a.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val key = a.artistId
                    val partnerScore = artistsV[key] ?: artistsV["name:${name.trim().lowercase()}"] ?: return@mapNotNull null
                    name to min(a.normScore, partnerScore)
                }.distinctBy { it.first.lowercase() }
                .sortedWith { a, b ->
                    val cmp = FixedPoint.quantize1e6(b.second).compareTo(FixedPoint.quantize1e6(a.second))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(a.first, b.first)
                }.take(3)
                .map { it.first }

        val anchorTrack =
            pool.tracks
                .filter { (it.affinityByUser[u.userId] ?: 0.0) >= 0.38 && (it.affinityByUser[v.userId] ?: 0.0) >= 0.38 }
                .maxWithOrNull { a, b ->
                    val sa = min(a.affinityByUser[u.userId] ?: 0.0, a.affinityByUser[v.userId] ?: 0.0)
                    val sb = min(b.affinityByUser[u.userId] ?: 0.0, b.affinityByUser[v.userId] ?: 0.0)
                    val cmp = FixedPoint.quantize1e6(sa).compareTo(FixedPoint.quantize1e6(sb))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(b.videoId, a.videoId)
                }?.videoId

        return BlendPairwiseMatchV1(
            userA = u.userId,
            userB = v.userId,
            matchPct = matchPct,
            sharedArtistNames = sharedArtists,
            anchorTrackId = anchorTrack,
        )
    }

    fun weightedJaccard(
        x: Map<String, Double>,
        y: Map<String, Double>,
    ): Double {
        if (x.isEmpty() || y.isEmpty()) return 0.0
        val keys = HashSet<String>(x.size + y.size)
        keys.addAll(x.keys)
        keys.addAll(y.keys)
        var num = 0.0
        var den = 0.0
        for (k in keys) {
            val xv = x[k] ?: 0.0
            val yv = y[k] ?: 0.0
            num += min(xv, yv)
            den += max(xv, yv)
        }
        return num / (den + 1e-9)
    }

    private fun concaveJaccard(j: Double): Double = 1.0 - (1.0 - j.coerceIn(0.0, 1.0)).pow(2.4)

    private fun artistScoreMap(capsule: TasteCapsuleV1): Map<String, Double> {
        val map = LinkedHashMap<String, Double>(capsule.topArtists.size)
        for (artist in capsule.topArtists) {
            val key =
                if (artist.artistId.isNotBlank()) {
                    artist.artistId
                } else {
                    "name:${artist.name.orEmpty().trim().lowercase()}"
                }
            map[key] = max(map[key] ?: 0.0, artist.normScore)
        }
        return map
    }

    private fun traitCosine(
        zU: List<Float>,
        zV: List<Float>,
    ): Double {
        if (zU.size != 6 || zV.size != 6) return 0.5
        var dot = 0.0
        var normU = 0.0
        var normV = 0.0
        for (i in 0 until 6) {
            val a = zU[i].toDouble()
            val b = zV[i].toDouble()
            dot += a * b
            normU += a * a
            normV += b * b
        }
        if (normU <= 1e-9 || normV <= 1e-9) return 0.5
        val cos = (dot / (sqrt(normU) * sqrt(normV))).coerceIn(-1.0, 1.0)
        return (1.0 + cos) / 2.0
    }

    private fun acousticGaussianOverlap(
        u: TasteCapsuleV1,
        v: TasteCapsuleV1,
    ): Double {
        val bpmU = u.acousticProfile.meanBpm?.toDouble()
        val bpmV = v.acousticProfile.meanBpm?.toDouble()
        val bpmPart =
            if (bpmU != null && bpmV != null) {
                val d = bpmU - bpmV
                exp(-(d * d) / (2.0 * 28.0 * 28.0))
            } else {
                0.5
            }

        val enU = u.acousticProfile.meanEnergy?.toDouble()
        val enV = v.acousticProfile.meanEnergy?.toDouble()
        val enPart =
            if (enU != null && enV != null) {
                val d = enU - enV
                exp(-(d * d) / (2.0 * 0.25 * 0.25))
            } else {
                0.5
            }
        return 0.5 * bpmPart + 0.5 * enPart
    }
}