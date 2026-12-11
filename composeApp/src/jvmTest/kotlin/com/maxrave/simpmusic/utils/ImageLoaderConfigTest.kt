package com.maxrave.simpmusic.utils

import coil3.Canvas
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Path.Companion.toPath
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ImageLoaderConfigTest {

    @Test
    fun memoryCacheCapEvictsEldestEntries() = runBlocking {
        val loader = buildLoader(maxMemoryCacheSizeBytes = 100L)
        try {
            val cache = loader.memoryCache!!
            fun put(key: String) {
                cache[MemoryCache.Key(key)] = MemoryCache.Value(TestImage(key, sizeBytes = 40L))
            }

            put("a")
            put("b")
            put("c")

            assertEquals(100L, cache.maxSize)
            // Strong-tier size is capped: three 40-byte entries in a 100-byte cache hold exactly
            // two. (Combined `keys` also lists the weak tier, where evicted entries linger until
            // GC, so size — strong-only by construction in RealMemoryCache — is the assertion.)
            assertEquals(80L, cache.size)
            assertTrue(cache.keys.contains(MemoryCache.Key("c")))

            put("d")
            assertEquals(80L, cache.size)
            assertTrue(cache.keys.contains(MemoryCache.Key("d")))
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun precisionDefaultsToInexactButExplicitExactIsPreserved() = runBlocking {
        val decoders = mutableListOf<Precision>()
        val loader = buildLoader(maxMemoryCacheSizeBytes = 1024L, capturedPrecisions = decoders)
        try {
            assertEquals(Precision.INEXACT, loader.defaults.precision)

            val unset = ImageRequest
                .Builder(PlatformContext.INSTANCE)
                .data(URL)
                .size(8, 8)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            assertIs<SuccessResult>(loader.execute(unset))

            val exact = ImageRequest
                .Builder(PlatformContext.INSTANCE)
                .data(URL)
                .size(8, 8)
                .diskCachePolicy(CachePolicy.DISABLED)
                .precision(Precision.EXACT)
                .memoryCacheKey("exact-seed")
                .diskCacheKey(URL + "EXACT")
                .build()
            assertIs<SuccessResult>(loader.execute(exact))

            assertEquals(listOf(Precision.INEXACT, Precision.EXACT), decoders)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun nonPositiveMemoryBudgetIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            ImageLoader.Builder(PlatformContext.INSTANCE).applyCommonImageLoaderBudget(0L)
        }
    }

    @Test
    fun bitmapParallelismIsDeviceAdaptive() {
        // Low-RAM devices always stay at the floor, whatever their core count.
        assertEquals(2, ImageLoaderConfig.bitmapFactoryMaxParallelism(8, isLowRamDevice = true))
        assertEquals(2, ImageLoaderConfig.bitmapFactoryMaxParallelism(16, isLowRamDevice = true))
        // Half the logical cores, clamped to Coil's own [2, 4] envelope.
        assertEquals(2, ImageLoaderConfig.bitmapFactoryMaxParallelism(4, isLowRamDevice = false))
        assertEquals(3, ImageLoaderConfig.bitmapFactoryMaxParallelism(6, isLowRamDevice = false))
        assertEquals(4, ImageLoaderConfig.bitmapFactoryMaxParallelism(8, isLowRamDevice = false))
        assertEquals(4, ImageLoaderConfig.bitmapFactoryMaxParallelism(32, isLowRamDevice = false))
        assertEquals(2, ImageLoaderConfig.bitmapFactoryMaxParallelism(1, isLowRamDevice = false))
    }

    @Test
    fun memoryTrimKeepsDiskFallbackAndTtl() = runBlocking {
        val directory = Files.createTempDirectory("coil-image-loader-config-test")
        val diskCache = DiskCache
            .Builder()
            .directory(directory.resolve("cache").toString().toPath())
            .maxSizeBytes(1024L * 1024)
            .build()
        val client = TestNetworkClient()
        lateinit var loader: ImageLoader
        loader = ImageLoader
            .Builder(PlatformContext.INSTANCE)
            .mainCoroutineContext(Dispatchers.Unconfined)
            .diskCache(diskCache)
            .applyCommonImageLoaderBudget(1024L)
            .components {
                add(NetworkFirstInterceptor(ttlMillis = DAY_MS, nowMillis = { client.nowMillis }) { loader })
                add(NetworkFetcher.Factory(networkClient = { client }))
                add(Decoder.Factory { result, _, _ ->
                    Decoder {
                        val body = result.source.source().readUtf8()
                        DecodeResult(TestImage(body.removePrefix("cover:")), isSampled = false)
                    }
                })
            }.build()
        try {
            val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(URL).size(1, 1).build()

            assertIs<SuccessResult>(loader.execute(request))
            client.requests.clear()

            // Simulate the Android trim hook clearing RAM under memory pressure.
            loader.memoryCache?.clear()
            client.nowMillis += DAY_MS - 1
            client.failure = IOException("offline")

            val result = assertIs<SuccessResult>(loader.execute(request))
            assertEquals("old", assertIs<TestImage>(result.image).label)
            assertEquals(0, client.requests.size)
        } finally {
            loader.shutdown()
            diskCache.shutdown()
            directory.toFile().deleteRecursively()
        }
    }

    private fun buildLoader(
        maxMemoryCacheSizeBytes: Long,
        capturedPrecisions: MutableList<Precision> = mutableListOf(),
    ): ImageLoader =
        ImageLoader
            .Builder(PlatformContext.INSTANCE)
            .mainCoroutineContext(Dispatchers.Unconfined)
            .applyCommonImageLoaderBudget(maxMemoryCacheSizeBytes)
            .components {
                add(NetworkFetcher.Factory(networkClient = { TestNetworkClient() }))
                add(Decoder.Factory { _, options, _ ->
                    capturedPrecisions += options.precision
                    Decoder { DecodeResult(TestImage("cover:old"), isSampled = false) }
                })
            }.build()

    private class TestNetworkClient : NetworkClient {
        val requests = mutableListOf<NetworkRequest>()
        var failure: Exception? = null
        var nowMillis = 1_800_000_000_000L

        override suspend fun <T> executeRequest(
            request: NetworkRequest,
            block: suspend (NetworkResponse) -> T,
        ): T {
            if (request.headers["Cache-Control"]?.contains("only-if-cached") == true) {
                return block(NetworkResponse(code = 504))
            }
            requests += request
            failure?.let { throw it }
            val response = NetworkResponse(
                code = 200,
                requestMillis = nowMillis,
                responseMillis = nowMillis,
                headers = NetworkHeaders.Builder().set("Content-Type", "image/test").build(),
                body = NetworkResponseBody(Buffer().writeUtf8("cover:old")),
            )
            try {
                return block(response)
            } finally {
                response.body?.close()
            }
        }
    }

    private class TestImage(
        val label: String,
        private val sizeBytes: Long = 4L,
    ) : Image {
        override val size: Long = sizeBytes
        override val width = 1
        override val height = 1
        override val shareable = true

        override fun draw(canvas: Canvas) = error("These cache tests do not draw images")
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val URL = "https://example.test/cover.img"
    }
}
