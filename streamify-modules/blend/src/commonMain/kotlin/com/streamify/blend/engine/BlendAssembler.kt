package com.streamify.blend.engine

import com.streamify.blend.contract.BlendAssemblyInput
import com.streamify.blend.contract.BlendAssemblyResult
import com.streamify.blend.contract.BlendMemberStatV1
import com.streamify.blend.contract.BlendOverlayV1
import com.streamify.blend.contract.BlendSlateTrack
import com.streamify.blend.contract.BlendSlateV1
import com.streamify.blend.contract.BlendStoryPayloadV1
import com.streamify.blend.crypto.Sha256Pure
import com.streamify.blend.math.AffinityEvaluator
import com.streamify.blend.math.EvaluatedPool
import com.streamify.blend.math.FixedPoint
import com.streamify.blend.math.TasteMatchScorer
import kotlin.math.min

/**
 * Pure, stateless, synchronous Day-1 deterministic Blend assembler (`:streamify-blend`).
 * Given identical [BlendAssemblyInput], produces bit-for-bit identical [BlendSlateV1] across all KMP targets.
 */
object BlendAssembler {
    const val COMPUTED_BY_CLIENT_B3 = "client_b3"

    fun assemble(input: BlendAssemblyInput): BlendAssemblyResult {
        if (input.members.isEmpty()) {
            return BlendAssemblyResult.InsufficientSignal("No Blend members provided")
        }

        val epochSeed =
            Sha256Pure.deriveEpochSeed(
                playlistId = input.playlistId,
                utcDateIso = input.utcDateIso,
                memberSetHash = input.memberSetHash,
            )

        val pool =
            AffinityEvaluator.evaluate(
                members = input.members,
                serverVetoedTrackIds = input.serverVetoedTrackIds,
                externalBridgeCandidates = input.externalBridgeCandidates,
            )

        if (pool.tracks.isEmpty()) {
            return BlendAssemblyResult.InsufficientSignal(
                "No eligible non-vetoed tracks across member capsules or bridge seeds",
            )
        }

        val selected =
            QuotaAllocator.allocate(
                pool = pool,
                impressionHistory = input.impressionHistory,
                utcDateIso = input.utcDateIso,
                epochSeed = epochSeed.seed,
            )

        if (selected.isEmpty()) {
            return BlendAssemblyResult.InsufficientSignal("Quota allocation produced 0 tracks")
        }

        val sequenced = AcousticSequencer.sequence(selected, pool)
        val matchSummary = TasteMatchScorer.scoreGroup(pool)

        val attributionMap = LinkedHashMap<String, List<String>>(sequenced.size)
        val countByMember = HashMap<String, Int>(pool.sortedMembers.size)
        val slateTracks =
            sequenced.map { item ->
                attributionMap[item.track.videoId] = item.contributors
                for (uid in item.contributors) {
                    countByMember[uid] = (countByMember[uid] ?: 0) + 1
                }
                BlendSlateTrack(
                    videoId = item.track.videoId,
                    meta = item.track.meta,
                    contributors = item.contributors,
                )
            }

        val memberStats =
            pool.sortedMembers.map { member ->
                BlendMemberStatV1(
                    userId = member.userId,
                    attributedTrackCount = countByMember[member.userId] ?: 0,
                    isWarmingUp = member.userId !in pool.activeMemberIds,
                )
            }

        val story =
            buildStory(
                pool = pool,
                sequenced = sequenced,
                groupMatchPct = matchSummary.groupMatchPct,
            )

        val overlay =
            BlendOverlayV1(
                schemaVersion = 1,
                epochSeedHex = epochSeed.seedHex,
                computedBy = COMPUTED_BY_CLIENT_B3,
                isProvisional = matchSummary.isProvisional,
                groupMatchPct = matchSummary.groupMatchPct,
                pairwiseScores = matchSummary.pairwiseScores,
                memberStats = memberStats,
                story = story,
                trackAttributions = attributionMap,
            )

        return BlendAssemblyResult.Success(
            slate =
                BlendSlateV1(
                    tracks = slateTracks,
                    overlay = overlay,
                    matchPct = matchSummary.groupMatchPct,
                ),
        )
    }

    private fun buildStory(
        pool: EvaluatedPool,
        sequenced: List<ScoredTrackSelection>,
        groupMatchPct: Int,
    ): BlendStoryPayloadV1 {
        val anchor =
            sequenced
                .filter { it.contributors.size >= 2 }
                .maxWithOrNull { a, b ->
                    val cmp = FixedPoint.quantize1e6(a.consensusScore).compareTo(FixedPoint.quantize1e6(b.consensusScore))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(b.track.videoId, a.track.videoId)
                }

        val artistShareScore = HashMap<String, Double>()
        val artistDisplayName = HashMap<String, String>()
        for (member in pool.sortedMembers) {
            val cap = member.capsule ?: continue
            for (artist in cap.topArtists) {
                val name = artist.name?.trim()?.takeIf { it.isNotBlank() } ?: continue
                val key = name.lowercase()
                if (key !in artistDisplayName) artistDisplayName[key] = name
            }
        }
        for (key in artistDisplayName.keys) {
            val memberScores =
                pool.sortedMembers.mapNotNull { member ->
                    val cap = member.capsule ?: return@mapNotNull null
                    cap.topArtists
                        .firstOrNull { it.name?.trim()?.lowercase() == key }
                        ?.normScore
                }
            if (memberScores.size >= 2) {
                val sortedDesc = memberScores.sortedDescending()
                artistShareScore[key] = min(sortedDesc[0], sortedDesc[1]) * memberScores.size
            }
        }

        val topSharedArtists =
            artistShareScore.entries
                .sortedWith { a, b ->
                    val cmp = FixedPoint.quantize1e6(b.value).compareTo(FixedPoint.quantize1e6(a.value))
                    if (cmp != 0) cmp else FixedPoint.compareAscii(a.key, b.key)
                }.take(3)
                .map { artistDisplayName.getValue(it.key) }

        val memberSignatures = LinkedHashMap<String, String>()
        for (member in pool.sortedMembers) {
            val cap = member.capsule ?: continue
            val sig =
                cap.topGenres
                    .sortedWith(
                        compareByDescending<com.streamify.brain.api.CapsuleGenreAffinity> {
                            FixedPoint.quantize1e6(it.normScore)
                        }.thenBy { it.genreKey },
                    ).firstOrNull()
                    ?.genreKey
                    ?: cap.topArtists
                        .asSequence()
                        .filter { !it.name.isNullOrBlank() }
                        .sortedWith(
                            compareByDescending<com.streamify.brain.api.CapsuleArtistAffinity> {
                                FixedPoint.quantize1e6(it.normScore)
                            }.thenBy { it.artistId },
                        ).firstOrNull()
                        ?.name
                        ?.trim()
            if (sig != null) {
                memberSignatures[member.userId] = sig
            }
        }

        val vibeArchetype =
            when {
                groupMatchPct >= 75 -> "HIGH_OVERLAP_TWINS"
                groupMatchPct >= 48 -> "FRESH_DISCOVERY_CREW"
                else -> "GENRE_COLLISION"
            }

        return BlendStoryPayloadV1(
            vibeArchetype = vibeArchetype,
            anchorTrackId = anchor?.track?.videoId,
            anchorTrackTitle = anchor?.track?.meta?.title,
            anchorTrackArtist = anchor?.track?.meta?.artistName,
            anchorContributors = anchor?.contributors.orEmpty(),
            topSharedArtists = topSharedArtists,
            memberSignatures = memberSignatures,
        )
    }
}