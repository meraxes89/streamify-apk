package com.streamify.blend.math

import com.streamify.blend.contract.BlendMemberInput
import com.streamify.blend.contract.ExternalBridgeTrack
import com.streamify.brain.api.CapsuleFamiliarTrack
import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TrackSeedMeta
import kotlin.math.max
import kotlin.math.min

data class EvaluatedTrack(
    val videoId: String,
    val meta: TrackSeedMeta,
    val directByUser: Map<String, Double>,
    val affinityByUser: Map<String, Double>,
    val isInAnyTop40Familiar: Boolean,
    val isDiscoveryOrBridge: Boolean,
    val seedOwnerUserId: String?,
)

data class EvaluatedPool(
    val sortedMembers: List<BlendMemberInput>,
    val activeMemberIds: Set<String>,
    val tracks: List<EvaluatedTrack>,
    val familiarByUser: Map<String, Map<String, CapsuleFamiliarTrack>>,
    val artistAffinityByUser: Map<String, Map<String, Double>>,
)

object AffinityEvaluator {
    const val CO_ATTRIBUTION_THRESHOLD = 0.38
    const val SECONDARY_BRIDGE_THRESHOLD = 0.22

    fun isActiveMember(capsule: TasteCapsuleV1?): Boolean =
        capsule != null && (capsule.familiarTracks.isNotEmpty() || capsule.discoveryCandidates.isNotEmpty())

    fun evaluate(
        members: List<BlendMemberInput>,
        serverVetoedTrackIds: Set<String>,
        externalBridgeCandidates: List<ExternalBridgeTrack>,
    ): EvaluatedPool {
        val sortedMembers = members.sortedWith { a, b -> FixedPoint.compareAscii(a.userId, b.userId) }
        val activeMemberIds =
            sortedMembers
                .filter { isActiveMember(it.capsule) }
                .mapTo(LinkedHashSet()) { it.userId }

        val vetoedTracks = HashSet(serverVetoedTrackIds)
        val vetoedArtists = HashSet<String>()
        for (member in sortedMembers) {
            val capsule = member.capsule ?: continue
            vetoedTracks.addAll(capsule.vetoedVideoIds)
            vetoedArtists.addAll(capsule.vetoedArtistIds)
        }

        val catalogByVideoId = LinkedHashMap<String, TrackSeedMeta>()
        val familiarByUser = LinkedHashMap<String, Map<String, CapsuleFamiliarTrack>>()
        val top40Ids = HashSet<String>()
        val discoveryByUser = LinkedHashMap<String, Map<String, Double>>()
        val artistByUser = LinkedHashMap<String, Map<String, Double>>()
        val coPlayAdjacency = LinkedHashMap<String, MutableList<Pair<String, Double>>>()
        val discoverySet = HashSet<String>()
        val seedOwnerByVideoId = LinkedHashMap<String, String>()

        for (member in sortedMembers) {
            val capsule = member.capsule ?: continue
            for ((vid, meta) in capsule.trackCatalog) {
                if (FixedPoint.isValidVideoId(vid) && meta.title.isNotBlank() && meta.durationSec > 0) {
                    if (vid !in catalogByVideoId) catalogByVideoId[vid] = meta
                }
            }

            val famMap = LinkedHashMap<String, CapsuleFamiliarTrack>()
            capsule.familiarTracks.forEachIndexed { idx, entry ->
                if (FixedPoint.isValidVideoId(entry.videoId)) {
                    famMap[entry.videoId] = entry
                    if (idx < 40) top40Ids.add(entry.videoId)
                }
            }
            familiarByUser[member.userId] = famMap

            val discMap = LinkedHashMap<String, Double>()
            for (entry in capsule.discoveryCandidates) {
                if (FixedPoint.isValidVideoId(entry.videoId)) {
                    discMap[entry.videoId] = entry.bridgeScore
                    discoverySet.add(entry.videoId)
                    if (entry.videoId !in seedOwnerByVideoId) seedOwnerByVideoId[entry.videoId] = member.userId
                }
            }
            discoveryByUser[member.userId] = discMap

            val artMap = LinkedHashMap<String, Double>()
            for (artist in capsule.topArtists) {
                artMap[artist.artistId] = max(artMap[artist.artistId] ?: 0.0, artist.normScore)
                val normalizedName = artist.name?.trim()?.lowercase()
                if (!normalizedName.isNullOrBlank()) {
                    val nameKey = "name:$normalizedName"
                    artMap[nameKey] = max(artMap[nameKey] ?: 0.0, artist.normScore)
                }
            }
            artistByUser[member.userId] = artMap

            for (edge in capsule.coPlayEdges) {
                coPlayAdjacency.getOrPut(edge.videoIdA) { ArrayList() }.add(edge.videoIdB to edge.weight)
                coPlayAdjacency.getOrPut(edge.videoIdB) { ArrayList() }.add(edge.videoIdA to edge.weight)
            }
        }

        val externalBridgeByVideoId = LinkedHashMap<String, ExternalBridgeTrack>()
        for (ext in externalBridgeCandidates) {
            if (!FixedPoint.isValidVideoId(ext.videoId)) continue
            if (ext.meta.title.isBlank() || ext.meta.durationSec <= 0) continue
            if (ext.videoId !in catalogByVideoId) catalogByVideoId[ext.videoId] = ext.meta
            if (ext.videoId !in externalBridgeByVideoId) externalBridgeByVideoId[ext.videoId] = ext
            discoverySet.add(ext.videoId)
            if (ext.videoId !in seedOwnerByVideoId) seedOwnerByVideoId[ext.videoId] = ext.seedOwnerUserId
        }

        val candidateIds =
            catalogByVideoId.keys
                .filter { vid ->
                    if (vid in vetoedTracks) return@filter false
                    val meta = catalogByVideoId[vid] ?: return@filter false
                    val artistId = meta.primaryArtistId
                    if (artistId != null && artistId in vetoedArtists) return@filter false
                    true
                }.sortedWith(FixedPoint::compareAscii)

        val evaluatedTracks =
            candidateIds.map { vid ->
                val meta = catalogByVideoId.getValue(vid)
                val directMap = LinkedHashMap<String, Double>()
                val affinityMap = LinkedHashMap<String, Double>()
                val neighbors = coPlayAdjacency[vid].orEmpty()

                for (member in sortedMembers) {
                    val uid = member.userId
                    val fam = familiarByUser[uid]?.get(vid)
                    val disc = discoveryByUser[uid]?.get(vid)
                    val ext = externalBridgeByVideoId[vid]?.takeIf { it.seedOwnerUserId == uid }

                    val direct =
                        when {
                            fam != null -> {
                                val boost = 1.0 + 0.18 * fam.fastShare + (if (fam.isLiked) 0.08 else 0.0)
                                min(1.0, fam.normScore * boost)
                            }
                            disc != null -> {
                                0.62 * disc
                            }
                            ext != null -> {
                                0.62 * ext.bridgeScore
                            }
                            else -> {
                                0.0
                            }
                        }

                    val artScores = artistByUser[uid].orEmpty()
                    val artistScore =
                        meta.primaryArtistId?.let { artScores[it] }
                            ?: artScores["name:${meta.artistName.trim().lowercase()}"]
                            ?: 0.0

                    val userFamMap = familiarByUser[uid].orEmpty()
                    var maxCoPlay = 0.0
                    for ((neighborId, edgeWeight) in neighbors) {
                        val neighborNorm = userFamMap[neighborId]?.normScore ?: 0.0
                        val prod = edgeWeight * neighborNorm
                        if (prod > maxCoPlay) maxCoPlay = prod
                    }
                    val indirect = 0.72 * artistScore + 0.28 * maxCoPlay
                    val s = max(direct, 0.78 * indirect).coerceIn(0.0, 1.0)
                    directMap[uid] = direct
                    affinityMap[uid] = s
                }

                EvaluatedTrack(
                    videoId = vid,
                    meta = meta,
                    directByUser = directMap,
                    affinityByUser = affinityMap,
                    isInAnyTop40Familiar = vid in top40Ids,
                    isDiscoveryOrBridge = vid in discoverySet,
                    seedOwnerUserId = seedOwnerByVideoId[vid],
                )
            }

        return EvaluatedPool(
            sortedMembers = sortedMembers,
            activeMemberIds = activeMemberIds,
            tracks = evaluatedTracks,
            familiarByUser = familiarByUser,
            artistAffinityByUser = artistByUser,
        )
    }

    fun resolveContributors(
        track: EvaluatedTrack,
        sortedMemberIds: List<String>,
    ): List<String> {
        val qualified =
            sortedMemberIds
                .filter { (track.affinityByUser[it] ?: 0.0) >= CO_ATTRIBUTION_THRESHOLD }
                .sortedWith { a, b ->
                    val cmp =
                        FixedPoint
                            .quantize1e6(track.affinityByUser[b] ?: 0.0)
                            .compareTo(FixedPoint.quantize1e6(track.affinityByUser[a] ?: 0.0))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(a, b)
                }
        if (qualified.isNotEmpty()) return qualified

        val fallback = ArrayList<String>(2)
        val owner = track.seedOwnerUserId?.takeIf { it in sortedMemberIds }
        if (owner != null) {
            fallback.add(owner)
            val secondary =
                sortedMemberIds
                    .filter { it != owner && (track.affinityByUser[it] ?: 0.0) >= SECONDARY_BRIDGE_THRESHOLD }
                    .maxWithOrNull { a, b ->
                        val cmp =
                            FixedPoint
                                .quantize1e6(track.affinityByUser[a] ?: 0.0)
                                .compareTo(FixedPoint.quantize1e6(track.affinityByUser[b] ?: 0.0))
                        if (cmp != 0) cmp else FixedPoint.compareAscii(b, a)
                    }
            if (secondary != null) fallback.add(secondary)
            return fallback
        }

        val best =
            sortedMemberIds.maxWithOrNull { a, b ->
                val cmp =
                    FixedPoint
                        .quantize1e6(track.affinityByUser[a] ?: 0.0)
                        .compareTo(FixedPoint.quantize1e6(track.affinityByUser[b] ?: 0.0))
                if (cmp != 0) cmp else FixedPoint.compareAscii(b, a)
            }
        return listOfNotNull(best ?: sortedMemberIds.firstOrNull())
    }
}