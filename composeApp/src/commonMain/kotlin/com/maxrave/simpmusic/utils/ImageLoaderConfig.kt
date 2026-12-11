package com.maxrave.simpmusic.utils

import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.size.Precision

/**
 * Shared Coil budget (#581, parent spec #580): an explicit bounded memory cache plus a
 * permissive default precision for both shells, replacing Coil's percent-of-heap default
 * (20% of `memoryClass` on Android, 15% of max heap on desktop — both unbounded in absolute
 * bytes on large-heap devices). The 512 MB disk cache, `NetworkFirstInterceptor` 24h TTL and
 * offline stale fallback are unchanged: trimming RAM only forces a re-decode from the same
 * disk entry at the same displayed size, so settled pixels are identical.
 *
 * Precision note: the loader default reaches `execute()` requests that do not set precision
 * explicitly (non-Android applies loader defaults directly; Android's `RequestService` resolves
 * precision itself for those). `AsyncImage` requests are INEXACT on every platform regardless:
 * `AsyncImagePainter` pre-sets INEXACT whenever the request does not define precision. Requests
 * that set precision explicitly (e.g. `ArtworkSeedColor`'s 64×64 EXACT seed sample) are untouched. `maxBitmapSize` is deliberately not set: Coil's 4096×4096 default already
 * binds, and a 2048 cap could shrink >2K sources displayed full-width on 2560px panels (#580 §4.1).
 */
object ImageLoaderConfig {
    /** Decoded-bitmap RAM budget on Android (#580 Graphics PSS target leaves room for Skia surfaces). */
    const val ANDROID_MEMORY_CACHE_MAX_SIZE_BYTES: Long = 64L * 1024 * 1024

    /** Decoded-bitmap RAM budget on desktop, where the tablet Graphics PSS budget does not apply. */
    const val DESKTOP_MEMORY_CACHE_MAX_SIZE_BYTES: Long = 256L * 1024 * 1024

    /**
     * Device-adaptive BitmapFactory/ImageDecoder concurrency for Android: low-RAM devices get 2,
     * everything else gets half the logical cores clamped to [2, 4] (Coil's own default is 4, so
     * 8-core tablets keep 4 while 4-core phones drop to 2 instead of saturating every core during
     * a cold-cache fling).
     */
    fun bitmapFactoryMaxParallelism(
        availableProcessors: Int,
        isLowRamDevice: Boolean,
    ): Int =
        if (isLowRamDevice) {
            2
        } else {
            (availableProcessors / 2).coerceIn(2, 4)
        }
}

/** Applies the shared #581 memory/precision budget to a shell's [ImageLoader.Builder]. */
fun ImageLoader.Builder.applyCommonImageLoaderBudget(maxMemoryCacheSizeBytes: Long): ImageLoader.Builder = apply {
    require(maxMemoryCacheSizeBytes > 0) { "Memory cache budget must be positive" }
    memoryCache {
        MemoryCache
            .Builder()
            .maxSizeBytes(maxMemoryCacheSizeBytes)
            // Coil already defaults both to true; pin them so a Coil default change cannot
            // silently unbound the strong cache or drop the weak tier.
            .strongReferencesEnabled(true)
            .weakReferencesEnabled(true)
            .build()
    }
    precision(Precision.INEXACT)
}
