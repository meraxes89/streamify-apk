package com.maxrave.simpmusic.ui.component

import coil3.PlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision

/**
 * Shared display-sized hero artwork request (#591): explicit decode size at the hero's measured
 * pixel dimensions with explicitly saved [Precision.INEXACT]. Decode dimensions match what the
 * painter resolved from layout constraints before this helper existed (same cache keys, same
 * 550ms crossfade, same placeholder key), so settled pixels are unchanged; the size is now
 * pinned against momentary constraint changes during navigation/scroll. A non-positive dimension
 * leaves that axis to the painter's original-size resolution, as before.
 */
internal fun buildHeroImageRequest(
    context: PlatformContext,
    url: String?,
    widthPx: Int,
    heightPx: Int,
    placeholderCacheKey: String? = null,
): ImageRequest =
    ImageRequest
        .Builder(context)
        .data(url)
        .apply {
            if (placeholderCacheKey != null) {
                placeholderMemoryCacheKey(placeholderCacheKey)
            }
            if (widthPx > 0 && heightPx > 0) {
                size(widthPx, heightPx)
            }
        }
        .precision(Precision.INEXACT)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .diskCacheKey(url)
        .memoryCacheKey(url)
        .crossfade(550)
        .build()
