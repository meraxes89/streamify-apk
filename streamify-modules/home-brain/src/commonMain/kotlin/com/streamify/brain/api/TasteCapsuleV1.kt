package com.streamify.brain.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object CapsuleCaps {
    const val SCHEMA_VERSION = 1
    const val MAX_FAMILIAR_TRACKS = 120
    const val MAX_DISCOVERY_CANDIDATES = 80
    const val MAX_TOP_ARTISTS = 50
    const val MAX_TOP_GENRES = 20
    const val MAX_CO_PLAY_EDGES = 60
    const val MAX_VETOED_TRACKS = 200
    const val MAX_VETOED_ARTISTS = 50
    const val HYDRATION_OVERFETCH_LIMIT = 180
}

@Serializable
data class TasteCapsuleV1(
    @SerialName("v") val schemaVersion: Int = CapsuleCaps.SCHEMA_VERSION,
    @SerialName("source_cursor") val sourceCursor: Long,
    @SerialName("generated_at_ms") val generatedAtEpochMs: Long,
    @SerialName("effective_play_mass") val effectivePlayMass: Double,
    @SerialName("memory_horizon_mix") val memoryHorizonMix: Double,
    /** 6-D Pillar-2 EB-shrunk trait vector (empty or size 6). */
    @SerialName("trait_vector") val traitVector: List<Float> = emptyList(),
    @SerialName("acoustic_profile") val acousticProfile: CapsuleAcousticProfile,
    @SerialName("familiar_tracks") val familiarTracks: List<CapsuleFamiliarTrack>,
    @SerialName("discovery_candidates") val discoveryCandidates: List<CapsuleDiscoveryTrack>,
    @SerialName("top_artists") val topArtists: List<CapsuleArtistAffinity>,
    @SerialName("top_genres") val topGenres: List<CapsuleGenreAffinity>,
    /** Undirected high-weight co-play pairs among familiar_tracks for B4 collaborative graph seeding. */
    @SerialName("co_play_edges") val coPlayEdges: List<CapsuleCoPlayEdge> = emptyList(),
    @SerialName("vetoed_video_ids") val vetoedVideoIds: List<String> = emptyList(),
    @SerialName("vetoed_artist_ids") val vetoedArtistIds: List<String> = emptyList(),
    /** Deduplicated metadata seed map keyed by 11-char YT videoId. Every track in familiar + discovery MUST exist here. */
    @SerialName("track_catalog") val trackCatalog: Map<String, TrackSeedMeta>,
)

@Serializable
data class CapsuleFamiliarTrack(
    @SerialName("id") val videoId: String,
    /** Normalized (0.0, 1.0] saturation affinity within this user's profile (for Pareto-equal cross-user blending). */
    @SerialName("norm_score") val normScore: Double,
    /** Raw decayed weight (quantized 1e-6) for B4 ALS confidence weighting c_ui = 1 + alpha * log(1 + raw). */
    @SerialName("raw_weight") val rawWeight: Double,
    /** Ratio of 4-day fast weight to total weight [0.0, 1.0] — lets B3/B4 boost 7-day fresh binges. */
    @SerialName("fast_share") val fastShare: Double,
    @SerialName("liked") val isLiked: Boolean = false,
)

@Serializable
data class CapsuleDiscoveryTrack(
    @SerialName("id") val videoId: String,
    /** Triangulation + taste pre-score normalized [0.0, 1.0]. */
    @SerialName("bridge_score") val bridgeScore: Double,
    /** Provenance tag: "RDAMVM_HOP1", "RDAMVM_HOP2", "CO_OCCURRENCE_PLAYLIST", "RDEM_ARTIST". */
    @SerialName("edge_kind") val primaryEdgeKind: String,
    /** Seed videoId or artistId that spawned this candidate. */
    @SerialName("seed_id") val seedId: String? = null,
)

@Serializable
data class CapsuleArtistAffinity(
    @SerialName("id") val artistId: String,
    @SerialName("name") val name: String? = null,
    @SerialName("norm_score") val normScore: Double,
    @SerialName("is_anchor") val isAnchor: Boolean = false,
)

@Serializable
data class CapsuleGenreAffinity(
    @SerialName("genre") val genreKey: String,
    @SerialName("norm_score") val normScore: Double,
)

@Serializable
data class CapsuleCoPlayEdge(
    @SerialName("a") val videoIdA: String,
    @SerialName("b") val videoIdB: String,
    @SerialName("w") val weight: Double,
)

@Serializable
data class CapsuleAcousticProfile(
    @SerialName("mean_bpm") val meanBpm: Float? = null,
    @SerialName("std_bpm") val stdBpm: Float? = null,
    @SerialName("mean_energy") val meanEnergy: Float? = null,
    @SerialName("mean_loudness_db") val meanLoudnessDb: Float? = null,
)

@Serializable
data class TrackSeedMeta(
    @SerialName("t") val title: String,
    @SerialName("a") val artistName: String,
    @SerialName("aid") val primaryArtistId: String? = null,
    @SerialName("al") val albumName: String? = null,
    @SerialName("d") val durationSec: Int,
    @SerialName("th") val thumbUrl: String? = null,
    @SerialName("ex") val isExplicit: Boolean = false,
    @SerialName("bpm") val bpm: Int? = null,
    @SerialName("en") val energy: Float? = null,
)