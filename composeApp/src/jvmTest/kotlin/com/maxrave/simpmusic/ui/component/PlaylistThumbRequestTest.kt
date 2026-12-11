package com.maxrave.simpmusic.ui.component

import coil3.PlatformContext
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
 * Pins the #593 shared playlist-thumbnail request contract: explicit tile size, saved
 * [Precision.INEXACT], enabled cache policies, 150ms crossfade, and no explicit cache keys
 * (Coil's URL keyer entries are unchanged from the former inline builders).
 */
class PlaylistThumbRequestTest {

    @Test
    fun playlistThumbRequestSavesSizePrecisionAndPolicies() = runBlocking {
        val request = buildPlaylistThumbRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            sizePx = 148,
        )

        assertEquals(
            Size(Dimension.Pixels(148), Dimension.Pixels(148)),
            request.sizeResolver.size(),
        )
        assertEquals(Precision.INEXACT, request.precision)
        assertNull(request.diskCacheKey)
        assertNull(request.memoryCacheKey)
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.diskCachePolicy)
        assertEquals(150, request.crossfadeMillis)
    }

    @Test
    fun playlistThumbRequestWithoutPositiveSizeStaysOriginal() = runBlocking {
        val request = buildPlaylistThumbRequest(
            context = PlatformContext.INSTANCE,
            url = URL,
            sizePx = 0,
        )

        assertEquals(Size.ORIGINAL, request.sizeResolver.size())
        assertEquals(Precision.INEXACT, request.precision)
    }

    private companion object {
        const val URL = "https://example.test/cover.jpg"
    }
}
