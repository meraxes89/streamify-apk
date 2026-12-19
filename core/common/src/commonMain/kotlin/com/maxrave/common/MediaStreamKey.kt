package com.maxrave.common

/**
 * Single authority for encoding and parsing audio vs. video stream keys across
 * `composeApp` producers and `core/media/media3` resolvers.
 *
 * Eliminates fragmented `MERGING_DATA_TYPE.VIDEO` prefix manipulation that allowed
 * `uri = null` or plain `customCacheKey` values to silently fall back to audio.
 */
@ConsistentCopyVisibility
data class MediaStreamKey private constructor(
    val cleanId: String,
    val isVideo: Boolean,
) {
    /** Canonical URI and `customCacheKey` consumed by Media3 `ResolvingDataSource`. */
    val encodedKey: String
        get() = if (isVideo) "${MERGING_DATA_TYPE.VIDEO}$cleanId" else cleanId

    companion object {
        fun of(
            rawId: String,
            isVideo: Boolean,
        ): MediaStreamKey {
            val stripped =
                rawId
                    .removePrefix(MERGING_DATA_TYPE.VIDEO)
                    .removePrefix(MERGING_DATA_TYPE.SONG)
            require(stripped.isNotBlank()) { "MediaStreamKey requires non-blank cleanId (raw='$rawId')" }
            return MediaStreamKey(cleanId = stripped, isVideo = isVideo)
        }

        fun parse(rawKey: String): MediaStreamKey {
            val isVideo = rawKey.startsWith(MERGING_DATA_TYPE.VIDEO)
            return of(rawKey, isVideo = isVideo)
        }
    }
}
