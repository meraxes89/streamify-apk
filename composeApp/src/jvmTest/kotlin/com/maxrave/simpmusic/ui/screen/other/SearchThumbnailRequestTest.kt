package com.maxrave.simpmusic.ui.screen.other

import coil3.PlatformContext
import coil3.request.CachePolicy
import coil3.request.crossfadeMillis
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Size
import com.maxrave.simpmusic.ui.component.buildMoodCoverRequest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Pins the #589 shared thumbnail-request contract: explicit display size, saved
 * [Precision.INEXACT], enabled cache policies, URL disk key, and the unchanged 200ms crossfade
 * (`crossfade(true)`), so Search/Mood decode sizes can never drift from the displayed size.
 */
class SearchThumbnailRequestTest {

    @Test
    fun searchThumbnailRequestSavesSizePrecisionAndCacheKeys(): Unit = runBlocking {
        val request = buildSearchThumbnailRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            sizePx = 360,
        )

        assertEquals(Size(360, 360), request.sizeResolver.size())
        assertEquals(Precision.INEXACT, request.precision)
        assertEquals(URL, request.diskCacheKey)
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.diskCachePolicy)
        assertEquals(200, request.crossfadeMillis)
        assertNotNull(request.data)
    }

    @Test
    fun searchThumbnailRequestWithoutPositiveSizeStaysOriginal(): Unit = runBlocking {
        val request = buildSearchThumbnailRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            sizePx = 0,
        )

        assertEquals(Size.ORIGINAL, request.sizeResolver.size())
        assertEquals(Precision.INEXACT, request.precision)
    }

    @Test
    fun moodCoverRequestMatchesFormerRawStringDecode(): Unit = runBlocking {
        val request = buildMoodCoverRequest(
            context = PlatformContext.INSTANCE,
            artworkUrl = URL,
            coverSizePx = 144,
        )

        assertEquals(
            Size(Dimension.Pixels(144), Dimension.Pixels(144)),
            request.sizeResolver.size(),
        )
        assertEquals(Precision.INEXACT, request.precision)
        assertEquals(URL, request.diskCacheKey)
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.diskCachePolicy)
        // The former raw-String model had no crossfade configured; keep it that way.
        assertEquals(0, request.crossfadeMillis)
    }

    private companion object {
        const val URL = "https://example.test/cover.img"
    }
}
