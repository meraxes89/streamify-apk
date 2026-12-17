package com.streamify.blend.engine

import com.streamify.blend.contract.BlendImpressionEntry
import com.streamify.blend.crypto.Sha256Pure
import com.streamify.blend.math.AffinityEvaluator
import com.streamify.blend.math.EvaluatedPool
import com.streamify.blend.math.EvaluatedTrack
import com.streamify.blend.math.FixedPoint
import kotlin.math.max
import kotlin.math.sqrt

data class ScoredTrackSelection(
    val track: EvaluatedTrack,
    val contributors: List<String>,
    val consensusScore: Double,
    val selectionRank: Int,
)

object QuotaAllocator {
    const val TARGET_SLATE_SIZE = 50
    const val MAX_CONSENSUS_SLOTS = 14
    const val MAX_PER_ARTIST = 2
    const val MAX_BRIDGE_PER_SEED_OWNER = 2

    fun allocate(
        pool: EvaluatedPool,
        impressionHistory: List<BlendImpressionEntry>,
        utcDateIso: String,
        epochSeed: Long,
    ): List<ScoredTrackSelection> {
        if (pool.tracks.isEmpty()) return emptyList()

        val sortedMemberIds = pool.sortedMembers.map { it.userId }
        val activeIds = sortedMemberIds.filter { it in pool.activeMemberIds }
        val fatigueByTrack = buildFatigueMap(impressionHistory, utcDateIso)
        val jitterByTrack = pool.tracks.associate { it.videoId to Sha256Pure.trackJitter(epochSeed, it.videoId) }

        val consensusByTrack = LinkedHashMap<String, Double>(pool.tracks.size)
        val contributorsByTrack = LinkedHashMap<String, List<String>>(pool.tracks.size)
        val soloScoreByUserAndTrack = LinkedHashMap<String, Map<String, Double>>()

        val k = max(1, sortedMemberIds.size)
        for (track in pool.tracks) {
            val fatigue = fatigueByTrack[track.videoId] ?: 1.0
            val jitter = jitterByTrack.getValue(track.videoId)
            val affinitiesDesc =
                sortedMemberIds
                    .map { track.affinityByUser[it] ?: 0.0 }
                    .sortedDescending()
            val s1 = affinitiesDesc.getOrElse(0) { 0.0 }
            val s2 = affinitiesDesc.getOrElse(1) { 0.0 }
            val meanS = affinitiesDesc.sum() / k.toDouble()
            val coAttrFrac =
                affinitiesDesc.count { it >= AffinityEvaluator.CO_ATTRIBUTION_THRESHOLD }.toDouble() / k.toDouble()

            val consensus =
                fatigue * (0.55 * sqrt(s1 * s2) + 0.30 * meanS + 0.15 * coAttrFrac) + jitter
            consensusByTrack[track.videoId] = consensus
            contributorsByTrack[track.videoId] = AffinityEvaluator.resolveContributors(track, sortedMemberIds)
        }

        for (u in activeIds) {
            val perTrack = LinkedHashMap<String, Double>(pool.tracks.size)
            for (track in pool.tracks) {
                val fatigue = fatigueByTrack[track.videoId] ?: 1.0
                val jitter = jitterByTrack.getValue(track.videoId)
                val tUi = track.directByUser[u] ?: 0.0
                val maxPeer =
                    sortedMemberIds
                        .filter { it != u }
                        .maxOfOrNull { track.affinityByUser[it] ?: 0.0 } ?: 0.0
                perTrack[track.videoId] = fatigue * (0.78 * tUi + 0.22 * maxPeer) + jitter
            }
            soloScoreByUserAndTrack[u] = perTrack
        }

        val chosen = ArrayList<EvaluatedTrack>(TARGET_SLATE_SIZE)
        val chosenIds = HashSet<String>(TARGET_SLATE_SIZE)
        val artistCounts = HashMap<String, Int>()

        fun artistKey(track: EvaluatedTrack): String =
            track.meta.primaryArtistId?.takeIf { it.isNotBlank() }
                ?: "name:${track.meta.artistName.trim().lowercase()}"

        fun canPick(track: EvaluatedTrack): Boolean {
            if (track.videoId in chosenIds) return false
            val aKey = artistKey(track)
            if (aKey != "name:" && (artistCounts[aKey] ?: 0) >= MAX_PER_ARTIST) return false
            return true
        }

        fun pick(track: EvaluatedTrack) {
            chosen.add(track)
            chosenIds.add(track.videoId)
            val aKey = artistKey(track)
            if (aKey != "name:") {
                artistCounts[aKey] = (artistCounts[aKey] ?: 0) + 1
            }
        }

        val sortedByConsensus =
            pool.tracks.sortedWith { a, b ->
                val cmp =
                    FixedPoint
                        .quantize1e6(consensusByTrack.getValue(b.videoId))
                        .compareTo(FixedPoint.quantize1e6(consensusByTrack.getValue(a.videoId)))
                if (cmp != 0) cmp else FixedPoint.compareAscii(a.videoId, b.videoId)
            }

        when {
            // Case C: 0 active members -> assemble from external bridge candidates.
            activeIds.isEmpty() -> {
                for (track in sortedByConsensus) {
                    if (chosen.size >= TARGET_SLATE_SIZE) break
                    if (canPick(track)) pick(track)
                }
            }

            // Case B: 1 active member -> 35 active member + 15 external bridge (with backfill).
            activeIds.size == 1 -> {
                val soloUid = activeIds.first()
                val bridgeTarget = 15
                val activeTarget = 35
                val bridgeCandidates =
                    sortedByConsensus.filter { it.isDiscoveryOrBridge && (it.directByUser[soloUid] ?: 0.0) == 0.0 }
                for (track in bridgeCandidates) {
                    if (chosen.size >= bridgeTarget) break
                    if (canPick(track)) pick(track)
                }
                val soloRanked =
                    pool.tracks.sortedWith { a, b ->
                        val sa = soloScoreByUserAndTrack.getValue(soloUid).getValue(a.videoId)
                        val sb = soloScoreByUserAndTrack.getValue(soloUid).getValue(b.videoId)
                        val cmp = FixedPoint.quantize1e6(sb).compareTo(FixedPoint.quantize1e6(sa))
                        if (cmp != 0) cmp else FixedPoint.compareAscii(a.videoId, b.videoId)
                    }
                for (track in soloRanked) {
                    if (chosen.size >= TARGET_SLATE_SIZE) break
                    if (chosen.size >= bridgeTarget + activeTarget) break
                    if (canPick(track)) pick(track)
                }
                for (track in soloRanked) {
                    if (chosen.size >= TARGET_SLATE_SIZE) break
                    if (canPick(track)) pick(track)
                }
            }

            // Standard Case (>= 2 active members): Consensus + Discovery/Bridge + Sainte-Lague Solo.
            else -> {
                // Bucket 1: Consensus Pool (up to 14 slots where S_(2) >= 0.38).
                for (track in sortedByConsensus) {
                    if (chosen.size >= MAX_CONSENSUS_SLOTS) break
                    val contributors = contributorsByTrack.getValue(track.videoId)
                    if (contributors.size >= 2 && canPick(track)) {
                        pick(track)
                    }
                }

                // Bucket 2: Discovery / Bridge Pool (8 slots, or 10 when k >= 4).
                val bridgeCap = if (pool.sortedMembers.size >= 4) 10 else 8
                val bridgeCountByOwner = HashMap<String, Int>()
                var bridgePicked = 0
                for (track in sortedByConsensus) {
                    if (bridgePicked >= bridgeCap || chosen.size >= TARGET_SLATE_SIZE) break
                    if (!track.isInAnyTop40Familiar && track.isDiscoveryOrBridge && canPick(track)) {
                        val owner = track.seedOwnerUserId
                        if (owner != null && (bridgeCountByOwner[owner] ?: 0) >= MAX_BRIDGE_PER_SEED_OWNER) continue
                        pick(track)
                        bridgePicked++
                        if (owner != null) {
                            bridgeCountByOwner[owner] = (bridgeCountByOwner[owner] ?: 0) + 1
                        }
                    }
                }

                // Bucket 3: Credit-adjusted Sainte-Lague Solo Anchor Pool.
                val creditByUser = HashMap<String, Double>(activeIds.size)
                val soloSlotsByUser = HashMap<String, Int>(activeIds.size)
                for (u in activeIds) {
                    val count = chosen.count { u in contributorsByTrack.getValue(it.videoId) }
                    creditByUser[u] = count * 0.5
                    soloSlotsByUser[u] = 0
                }

                val rankedByUser =
                    activeIds.associateWith { u ->
                        val scores = soloScoreByUserAndTrack.getValue(u)
                        pool.tracks.sortedWith { a, b ->
                            val cmp =
                                FixedPoint
                                    .quantize1e6(scores.getValue(b.videoId))
                                    .compareTo(FixedPoint.quantize1e6(scores.getValue(a.videoId)))
                            if (cmp != 0) cmp else FixedPoint.compareAscii(a.videoId, b.videoId)
                        }
                    }
                val cursorByUser = activeIds.associateWith { 0 }.toMutableMap()
                val exhaustedUsers = HashSet<String>()

                while (chosen.size < TARGET_SLATE_SIZE && exhaustedUsers.size < activeIds.size) {
                    val nextUser =
                        activeIds
                            .filter { it !in exhaustedUsers }
                            .minWithOrNull { a, b ->
                                val scoreA = (soloSlotsByUser.getValue(a) + creditByUser.getValue(a) + 0.5)
                                val scoreB = (soloSlotsByUser.getValue(b) + creditByUser.getValue(b) + 0.5)
                                val cmp = FixedPoint.quantize1e6(scoreA).compareTo(FixedPoint.quantize1e6(scoreB))
                                if (cmp != 0) cmp else FixedPoint.compareAscii(a, b)
                            } ?: break

                    val list = rankedByUser.getValue(nextUser)
                    var idx = cursorByUser.getValue(nextUser)
                    var pickedTrack: EvaluatedTrack? = null
                    while (idx < list.size) {
                        val candidate = list[idx]
                        idx++
                        if (canPick(candidate)) {
                            pickedTrack = candidate
                            break
                        }
                    }
                    cursorByUser[nextUser] = idx
                    if (pickedTrack != null) {
                        pick(pickedTrack)
                        soloSlotsByUser[nextUser] = soloSlotsByUser.getValue(nextUser) + 1
                    } else {
                        exhaustedUsers.add(nextUser)
                    }
                }

                // Final backfill if artist caps left < 50 tracks.
                if (chosen.size < TARGET_SLATE_SIZE) {
                    for (track in sortedByConsensus) {
                        if (chosen.size >= TARGET_SLATE_SIZE) break
                        if (canPick(track)) pick(track)
                    }
                }
            }
        }

        return chosen.mapIndexed { idx, track ->
            ScoredTrackSelection(
                track = track,
                contributors = contributorsByTrack.getValue(track.videoId),
                consensusScore = consensusByTrack.getValue(track.videoId),
                selectionRank = idx,
            )
        }
    }

    private fun buildFatigueMap(
        history: List<BlendImpressionEntry>,
        utcDateIso: String,
    ): Map<String, Double> {
        if (history.isEmpty()) return emptyMap()
        val todayDays = parseIsoDateDays(utcDateIso) ?: return emptyMap()
        val map = HashMap<String, Double>(history.size)
        for (entry in history) {
            val servedDays = parseIsoDateDays(entry.lastServedDateIso) ?: continue
            val age = todayDays - servedDays
            if (age !in 0..3) continue
            val factor =
                when {
                    entry.serveStreak <= 0 -> 1.00
                    entry.serveStreak == 1 -> 0.78
                    entry.serveStreak == 2 -> 0.48
                    else -> 0.22
                }
            map[entry.trackId] = factor
        }
        return map
    }

    /** Howard Hinnant's civil-to-days algorithm (pure integer math, zero Calendar/java.time). */
    internal fun parseIsoDateDays(isoDate: String): Long? {
        val parts = isoDate.split('-')
        if (parts.size != 3) return null
        val y = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val d = parts[2].toLongOrNull() ?: return null
        val yr = y - if (m <= 2L) 1L else 0L
        val era = (if (yr >= 0L) yr else yr - 399L) / 400L
        val yoe = yr - era * 400L
        val doy = (153L * (m + if (m > 2L) -3L else 9L) + 2L) / 5L + d - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        return era * 146097L + doe - 719468L
    }
}