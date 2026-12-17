package com.streamify.blend.engine

import com.streamify.blend.contract.BlendMemberInput
import com.streamify.blend.contract.BridgeSeedQuery
import com.streamify.blend.math.AffinityEvaluator
import com.streamify.blend.math.FixedPoint
import com.streamify.blend.math.TasteMatchScorer
import kotlin.math.max

/**
 * Pure synchronous pre-planner (Phase 1 of B3) that decides whether the host
 * should fetch up to 3 `RDAMVM<videoId>` radio bridges before invoking [BlendAssembler.assemble].
 */
object BlendBridgePlanner {
    const val OVERLAP_TRIGGER_THRESHOLD = 0.22
    const val MIN_UNION_DISCOVERY_POOL = 30
    const val MAX_BRIDGE_QUERIES = 3

    fun plan(
        members: List<BlendMemberInput>,
        serverVetoedTrackIds: Set<String> = emptySet(),
    ): List<BridgeSeedQuery> {
        val sorted = members.sortedWith { a, b -> FixedPoint.compareAscii(a.userId, b.userId) }
        val active = sorted.filter { AffinityEvaluator.isActiveMember(it.capsule) }
        if (active.isEmpty()) return emptyList()

        val vetoedTracks = HashSet(serverVetoedTrackIds)
        val vetoedArtists = HashSet<String>()
        for (m in sorted) {
            val c = m.capsule ?: continue
            vetoedTracks.addAll(c.vetoedVideoIds)
            vetoedArtists.addAll(c.vetoedArtistIds)
        }

        val unionDiscovery = HashSet<String>()
        for (m in active) {
            val c = m.capsule ?: continue
            for (d in c.discoveryCandidates) {
                if (FixedPoint.isValidVideoId(d.videoId) && d.videoId !in vetoedTracks) {
                    val artistId = c.trackCatalog[d.videoId]?.primaryArtistId
                    if (artistId == null || artistId !in vetoedArtists) {
                        unionDiscovery.add(d.videoId)
                    }
                }
            }
        }

        var maxOmega = 0.0
        val minPairOverlapByUser = active.associate { it.userId to 1.0 }.toMutableMap()

        if (active.size >= 2) {
            val artistsByUser =
                active.associate { m ->
                    val map = LinkedHashMap<String, Double>()
                    for (a in m.capsule!!.topArtists) {
                        val key = a.artistId.ifBlank { "name:${a.name.orEmpty().trim().lowercase()}" }
                        map[key] = max(map[key] ?: 0.0, a.normScore)
                    }
                    m.userId to map
                }
            val tracksByUser =
                active.associate { m ->
                    m.userId to m.capsule!!.familiarTracks.associate { it.videoId to it.normScore }
                }

            for (i in 0 until active.size) {
                for (j in i + 1 until active.size) {
                    val u = active[i].userId
                    val v = active[j].userId
                    val jArt = TasteMatchScorer.weightedJaccard(artistsByUser.getValue(u), artistsByUser.getValue(v))
                    val jTrk = TasteMatchScorer.weightedJaccard(tracksByUser.getValue(u), tracksByUser.getValue(v))
                    val omega = 0.60 * jArt + 0.40 * jTrk
                    if (omega > maxOmega) maxOmega = omega
                    if (omega < (minPairOverlapByUser[u] ?: 1.0)) minPairOverlapByUser[u] = omega
                    if (omega < (minPairOverlapByUser[v] ?: 1.0)) minPairOverlapByUser[v] = omega
                }
            }
        }

        val shouldTrigger =
            active.size == 1 ||
                maxOmega < OVERLAP_TRIGGER_THRESHOLD ||
                unionDiscovery.size < MIN_UNION_DISCOVERY_POOL

        if (!shouldTrigger) return emptyList()

        val orderedSeedOwners =
            active.sortedWith { a, b ->
                val cmp =
                    FixedPoint
                        .quantize1e6(minPairOverlapByUser[a.userId] ?: 1.0)
                        .compareTo(FixedPoint.quantize1e6(minPairOverlapByUser[b.userId] ?: 1.0))
                if (cmp != 0) cmp else FixedPoint.compareAscii(a.userId, b.userId)
            }

        val queries = ArrayList<BridgeSeedQuery>(MAX_BRIDGE_QUERIES)
        for (member in orderedSeedOwners) {
            if (queries.size >= MAX_BRIDGE_QUERIES) break
            val capsule = member.capsule ?: continue
            val seed =
                capsule.familiarTracks
                    .asSequence()
                    .filter { entry ->
                        FixedPoint.isValidVideoId(entry.videoId) &&
                            entry.videoId !in vetoedTracks &&
                            (capsule.trackCatalog[entry.videoId]?.primaryArtistId?.let { it !in vetoedArtists } ?: true)
                    }.maxWithOrNull { a, b ->
                        val cmp =
                            FixedPoint
                                .quantize1e6(a.normScore)
                                .compareTo(FixedPoint.quantize1e6(b.normScore))
                        if (cmp != 0) cmp else FixedPoint.compareAscii(b.videoId, a.videoId)
                    } ?: continue

            queries.add(
                BridgeSeedQuery(
                    seedOwnerUserId = member.userId,
                    seedVideoId = seed.videoId,
                    radioPlaylistId = "RDAMVM${seed.videoId}",
                    limit = 15,
                ),
            )
        }
        return queries
    }
}