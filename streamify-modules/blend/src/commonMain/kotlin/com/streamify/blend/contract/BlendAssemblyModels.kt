package com.streamify.blend.contract

import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TrackSeedMeta

data class BlendMemberInput(
    val userId: String,
    val displayName: String? = null,
    val capsule: TasteCapsuleV1? = null,
)

data class ExternalBridgeTrack(
    val videoId: String,
    val seedOwnerUserId: String,
    val meta: TrackSeedMeta,
    val bridgeScore: Double = 0.72,
)

data class BlendImpressionEntry(
    val trackId: String,
    val lastServedDateIso: String,
    val serveStreak: Int,
)

data class BlendAssemblyInput(
    val playlistId: String,
    val memberSetHash: String,
    val utcDateIso: String,
    val members: List<BlendMemberInput>,
    val serverVetoedTrackIds: Set<String> = emptySet(),
    val impressionHistory: List<BlendImpressionEntry> = emptyList(),
    val externalBridgeCandidates: List<ExternalBridgeTrack> = emptyList(),
)

data class BridgeSeedQuery(
    val seedOwnerUserId: String,
    val seedVideoId: String,
    val radioPlaylistId: String,
    val limit: Int = 15,
)

data class BlendSlateTrack(
    val videoId: String,
    val meta: TrackSeedMeta,
    val contributors: List<String>,
) {
    val primaryContributor: String
        get() = contributors.first()
}

data class BlendSlateV1(
    val tracks: List<BlendSlateTrack>,
    val overlay: BlendOverlayV1,
    val matchPct: Int,
)

sealed interface BlendAssemblyResult {
    data class Success(
        val slate: BlendSlateV1,
    ) : BlendAssemblyResult

    data class InsufficientSignal(
        val reason: String,
    ) : BlendAssemblyResult
}