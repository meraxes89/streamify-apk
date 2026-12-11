package com.maxrave.simpmusic.ui.component

import coil3.PlatformContext
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.crossfadeMillis
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Size
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the #591 shared hero-request contract: explicit measured size, saved
 * [Precision.INEXACT], URL disk/memory keys, 550ms crossfade, and the placeholder key carried
 * through unchanged — matching the former inline builders at every hero site.
 */
class HeroImageRequestTest {

    @Test
    fun heroRequestSavesMeasuredSizePrecisionKeysAndPlaceholder() = runBlocking {
        val request = buildHeroImageRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            widthPx = 1600,
            heightPx = 1280,
            placeholderCacheKey = "shelf-cover",
        )

        assertEquals(
            Size(Dimension.Pixels(1600), Dimension.Pixels(1280)),
            request.sizeResolver.size(),
        )
        assertEquals(Precision.INEXACT, request.precision)
        assertEquals(URL, request.diskCacheKey)
        assertEquals(URL, request.memoryCacheKey?.key)
        assertEquals(MemoryCache.Key("shelf-cover"), request.placeholderMemoryCacheKey)
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.diskCachePolicy)
        assertEquals(550, request.crossfadeMillis)
    }

    @Test
    fun heroRequestWithoutPlaceholderOrSizeStaysPainterResolved() = runBlocking {
        val request = buildHeroImageRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            widthPx = 0,
            heightPx = 0,
        )

        assertEquals(Size.ORIGINAL, request.sizeResolver.size())
        assertNull(request.placeholderMemoryCacheKey)
        assertEquals(Precision.INEXACT, request.precision)
    }

    private companion object {
        const val URL = "https://example.test/hero.jpg"
    }
}
