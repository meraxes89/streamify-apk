package com.streamify.brain.api

import kotlinx.serialization.Serializable

private object PlaybackOriginKindSerializer : UnknownFallbackEnumSerializer<PlaybackOriginKind>(
    "PlaybackOriginKind",
    PlaybackOriginKind.entries,
    PlaybackOriginKind.UNKNOWN,
)

/**
 * Semantic origin of a playback queue, used by Pillar 1 to isolate social/Blend
 * listening from mutating the user's solo long-term taste priors.
 */
@Serializable(with = PlaybackOriginKindSerializer::class)
enum class PlaybackOriginKind {
    SOLO,
    STANDARD_PLAYLIST,
    COLLAB_PLAYLIST,
    BLEND,
    UNKNOWN,
}

@Serializable
data class PlaybackOriginContext(
    val playlistId: String? = null,
    val kind: PlaybackOriginKind = PlaybackOriginKind.SOLO,
) {
    companion object {
        val SOLO = PlaybackOriginContext(playlistId = null, kind = PlaybackOriginKind.SOLO)
    }
}