package com.maxrave.simpmusic.utils

import coil3.Canvas
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Dimension
import coil3.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Buffer
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Pins the #583 prewarm mechanism against real Coil 3.6.3 cache validity: a displayed-size
 * `Precision.INEXACT` pre-decode (200×200 source decoded at 160×160, power-of-two sample 1 →
 * full-size, not sampled) must satisfy a later INEXACT expanded request at a smaller displayed
 * size from `MEMORY_CACHE` with no second decode, while an EXACT expanded request misses and
 * re-decodes. The fake decoder mirrors BitmapFactory subsampling: INEXACT may return up to the
 * full source size, EXACT returns exactly the requested size.
 */
class NowPlayingArtworkPrewarmTest {

    @Test
    fun inexactExpandedRequestHitsPredecodedMemoryEntry() = runBlocking {
        val decodes = mutableListOf<Precision>()
        val loader = buildLoader(decodes)
        try {
            val prewarm = artworkRequest(sizePx = 160, precision = Precision.INEXACT)
            assertIs<SuccessResult>(loader.execute(prewarm))

            val expanded = artworkRequest(sizePx = 120, precision = Precision.INEXACT)
            val result = assertIs<SuccessResult>(loader.execute(expanded))

            assertEquals(DataSource.MEMORY_CACHE, result.dataSource)
            assertEquals(listOf(Precision.INEXACT), decodes)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun exactExpandedRequestMissesPredecodedMemoryEntry() = runBlocking {
        val decodes = mutableListOf<Precision>()
        val loader = buildLoader(decodes)
        try {
            val prewarm = artworkRequest(sizePx = 160, precision = Precision.INEXACT)
            assertIs<SuccessResult>(loader.execute(prewarm))

            val expanded = artworkRequest(sizePx = 120, precision = Precision.EXACT)
            val result = assertIs<SuccessResult>(loader.execute(expanded))

            assertEquals(DataSource.NETWORK, result.dataSource)
            assertEquals(listOf(Precision.INEXACT, Precision.EXACT), decodes)
            assertEquals(120, result.image.width)
            assertEquals(120, result.image.height)
        } finally {
            loader.shutdown()
        }
    }

    private fun artworkRequest(
        sizePx: Int,
        precision: Precision,
    ): ImageRequest =
        ImageRequest
            .Builder(PlatformContext.INSTANCE)
            .data(URL)
            .size(sizePx, sizePx)
            .precision(precision)
            .diskCacheKey(URL + "BIGGER")
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .build()

    private fun buildLoader(decodes: MutableList<Precision>): ImageLoader =
        ImageLoader
            .Builder(PlatformContext.INSTANCE)
            .mainCoroutineContext(Dispatchers.Unconfined)
            .components {
                add(NetworkFetcher.Factory(networkClient = { TestNetworkClient() }))
                add(Decoder.Factory { _, options, _ ->
                    decodes += options.precision
                    Decoder {
                        val dstWidth = (options.size.width as? Dimension.Pixels)?.px ?: SOURCE_PX
                        val dstHeight = (options.size.height as? Dimension.Pixels)?.px ?: SOURCE_PX
                        val outWidth: Int
                        val outHeight: Int
                        when (options.precision) {
                            Precision.EXACT -> {
                                outWidth = min(dstWidth, SOURCE_PX)
                                outHeight = min(dstHeight, SOURCE_PX)
                            }
                            Precision.INEXACT -> {
                                // BitmapFactory-style power-of-two subsample: largest sample that
                                // keeps both dimensions >= the request, never below 1.
                                var sample = 1
                                while (SOURCE_PX / (sample * 2) >= dstWidth && SOURCE_PX / (sample * 2) >= dstHeight) {
                                    sample *= 2
                                }
                                outWidth = SOURCE_PX / sample
                                outHeight = SOURCE_PX / sample
                            }
                        }
                        DecodeResult(
                            TestImage(outWidth, outHeight),
                            isSampled = outWidth != SOURCE_PX || outHeight != SOURCE_PX,
                        )
                    }
                })
            }.build()

    private class TestNetworkClient : NetworkClient {
        override suspend fun <T> executeRequest(
            request: NetworkRequest,
            block: suspend (NetworkResponse) -> T,
        ): T {
            val response = NetworkResponse(
                code = 200,
                headers = NetworkHeaders.Builder().set("Content-Type", "image/test").build(),
                body = NetworkResponseBody(Buffer().writeUtf8("cover")),
            )
            try {
                return block(response)
            } finally {
                response.body?.close()
            }
        }
    }

    private class TestImage(
        override val width: Int,
        override val height: Int,
    ) : Image {
        override val size: Long = width.toLong() * height.toLong() * 4L
        override val shareable = true

        override fun draw(canvas: Canvas) = error("These cache tests do not draw images")
    }

    private companion object {
        const val SOURCE_PX = 200
        const val URL = "https://example.test/cover.img"
    }
}
