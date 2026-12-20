package com.maxrave.common

/** Effective playback stream topology requested for a canonical track. */
enum class MediaVersion {
    AUDIO_ONLY,
    AUDIO_VIDEO,
}

/** Individual media leg resolved by Media3 `ResolvingDataSource`. */
enum class StreamLeg {
    AUDIO,
    VIDEO,
}

/**
 * Immutable identity for a track + requested media version + monotonic switch fence.
 */
data class CanonicalTrackKey(
    val trackId: String,
    val version: MediaVersion,
    val switchGeneration: Long = 0L,
)

/**
 * Single authority for encoding and parsing audio vs. video stream legs across
 * `composeApp` producers and `core/media/media3` resolvers.
 *
 * Uses a typed internal URI scheme (`streamify://media/{audio|video}/<trackId>`) for
 * explicit resolver intent while keeping cache keys legacy-compatible with existing
 * `downloadCache` / `playerCache` entries (`<trackId>` for audio, `"Video<trackId>"`
 * for video).
 */
@ConsistentCopyVisibility
data class MediaStreamKey private constructor(
    val cleanId: String,
    val isVideo: Boolean,
) {
    /** Explicit stream leg for this key. */
    val leg: StreamLeg
        get() = if (isVideo) StreamLeg.VIDEO else StreamLeg.AUDIO

    /** Typed internal URI consumed by Media3 `ResolvingDataSource`. */
    val streamUri: String
        get() =
            when (leg) {
                StreamLeg.AUDIO -> "$AUDIO_URI_PREFIX$cleanId"
                StreamLeg.VIDEO -> "$VIDEO_URI_PREFIX$cleanId"
            }

    /** Legacy-compatible cache key (`<trackId>` for audio, `"Video<trackId>"` for video). */
    val cacheKey: String
        get() = if (isVideo) "${MERGING_DATA_TYPE.VIDEO}$cleanId" else cleanId

    /** Backwards-compatible alias for [cacheKey]. */
    val encodedKey: String
        get() = cacheKey

    companion object {
        const val STREAM_URI_SCHEME = "streamify://media/"
        const val AUDIO_URI_PREFIX = "${STREAM_URI_SCHEME}audio/"
        const val VIDEO_URI_PREFIX = "${STREAM_URI_SCHEME}video/"

        fun isTypedStreamUri(raw: String): Boolean =
            raw.startsWith(AUDIO_URI_PREFIX) || raw.startsWith(VIDEO_URI_PREFIX)

        fun forLeg(
            rawId: String,
            leg: StreamLeg,
        ): MediaStreamKey = of(rawId = rawId, isVideo = leg == StreamLeg.VIDEO)

        fun of(
            rawId: String,
            isVideo: Boolean,
        ): MediaStreamKey {
            val stripped = stripPrefixes(rawId)
            require(stripped.isNotBlank()) { "MediaStreamKey requires non-blank cleanId (raw='$rawId')" }
            return MediaStreamKey(cleanId = stripped, isVideo = isVideo)
        }

        fun parse(rawKey: String): MediaStreamKey =
            when {
                rawKey.startsWith(VIDEO_URI_PREFIX) -> {
                    of(rawKey.removePrefix(VIDEO_URI_PREFIX), isVideo = true)
                }

                rawKey.startsWith(AUDIO_URI_PREFIX) -> {
                    of(rawKey.removePrefix(AUDIO_URI_PREFIX), isVideo = false)
                }

                rawKey.startsWith(MERGING_DATA_TYPE.VIDEO) -> {
                    of(rawKey, isVideo = true)
                }

                else -> {
                    of(rawKey, isVideo = false)
                }
            }

        private fun stripPrefixes(rawId: String): String =
            rawId
                .removePrefix(VIDEO_URI_PREFIX)
                .removePrefix(AUDIO_URI_PREFIX)
                .removePrefix(MERGING_DATA_TYPE.VIDEO)
                .removePrefix(MERGING_DATA_TYPE.SONG)
    }
}
