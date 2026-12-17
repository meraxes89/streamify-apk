package com.streamify.blend.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BlendOverlayV1(
    @SerialName("v") val schemaVersion: Int = 1,
    @SerialName("epoch_seed_hex") val epochSeedHex: String,
    @SerialName("computed_by") val computedBy: String, // "client_b3" | "batch_b4"
    @SerialName("is_provisional") val isProvisional: Boolean = false,
    @SerialName("group_match_pct") val groupMatchPct: Int,
    /** Canonical key: "${minUid}|${maxUid}" -> pairwise score + top shared artist. */
    @SerialName("pairwise_scores") val pairwiseScores: List<BlendPairwiseMatchV1>,
    /** Per-member slot & status breakdown for B6 avatar filter pills & cold-start badges. */
    @SerialName("member_stats") val memberStats: List<BlendMemberStatV1>,
    /** Story cards payload rendered in the B6 Blend Header / Story sheet. */
    @SerialName("story") val story: BlendStoryPayloadV1,
    /** videoId -> ordered contributor userIds (size 1..5; index 0 == playlist_tracks.added_by). */
    @SerialName("track_attributions") val trackAttributions: Map<String, List<String>>,
)

@Serializable
data class BlendPairwiseMatchV1(
    @SerialName("user_a") val userA: String, // lexicographically userA < userB
    @SerialName("user_b") val userB: String,
    @SerialName("match_pct") val matchPct: Int?, // null if either user is warming_up
    @SerialName("shared_artist_names") val sharedArtistNames: List<String> = emptyList(),
    @SerialName("anchor_track_id") val anchorTrackId: String? = null,
)

@Serializable
data class BlendMemberStatV1(
    @SerialName("user_id") val userId: String,
    @SerialName("track_count") val attributedTrackCount: Int,
    @SerialName("warming_up") val isWarmingUp: Boolean = false,
)

@Serializable
data class BlendStoryPayloadV1(
    /** Deterministic vibe archetype: e.g. "HIGH_OVERLAP_TWINS", "GENRE_COLLISION", "FRESH_DISCOVERY_CREW". */
    @SerialName("vibe_archetype") val vibeArchetype: String,
    /** Track #1 that brings the group together (null if 0 overlap). */
    @SerialName("anchor_track_id") val anchorTrackId: String? = null,
    @SerialName("anchor_track_title") val anchorTrackTitle: String? = null,
    @SerialName("anchor_track_artist") val anchorTrackArtist: String? = null,
    @SerialName("anchor_contributors") val anchorContributors: List<String> = emptyList(),
    /** Top <= 3 shared artists across >= 2 members. */
    @SerialName("top_shared_artists") val topSharedArtists: List<String> = emptyList(),
    /** Unique signature genre/artist per user ("What each friend brings"). */
    @SerialName("member_signatures") val memberSignatures: Map<String, String> = emptyMap(),
)