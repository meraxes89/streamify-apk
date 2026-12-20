package com.maxrave.domain.data.player

import com.maxrave.common.MediaVersion

/**
 * Generic media item wrapper (no Media3 dependencies)
 */
data class GenericMediaItem(
    val mediaId: String,
    val uri: String?,
    val metadata: GenericMediaMetadata,
    val customCacheKey: String? = null,
    /** Explicit per-track version override; `null` defers to the global watch-video default. */
    val mediaVersion: MediaVersion? = null,
    /** Monotonic switch fence paired with [mediaVersion] to drop stale callbacks. */
    val switchGeneration: Long = 0L,
) {
    companion object {
        val EMPTY =
            GenericMediaItem(
                mediaId = "",
                uri = null,
                metadata = GenericMediaMetadata.EMPTY,
            )
    }
}