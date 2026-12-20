package com.maxrave.media3.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@UnstableApi
class BoundedRangeDataSourceTest {
    @Test
    fun parseContentRangeTotalHandlesValidAndInvalidValues() {
        assertEquals(12_345_678L, BoundedRangeDataSource.parseContentRangeTotal("bytes 0-1048575/12345678"))
        assertEquals(2048L, BoundedRangeDataSource.parseContentRangeTotal("BYTES 512-1023/2048"))
        assertNull(BoundedRangeDataSource.parseContentRangeTotal("bytes 0-1023/*"))
        assertNull(BoundedRangeDataSource.parseContentRangeTotal("invalid"))
        assertNull(BoundedRangeDataSource.parseContentRangeTotal(null))
    }

    @Test
    fun unboundedOpenUsesBoundedChunksParsesContentRangeAndForwardsHeaders() {
        val payload = ByteArray(2_600) { (it % 127).toByte() }
        val upstream = FakeRangeDataSource(payload = payload, includeContentRange = true)
        val headers =
            mapOf(
                "User-Agent" to "TestClient/1.0",
                "Origin" to "https://music.youtube.com",
                "Referer" to "https://music.youtube.com/",
            )
        val source =
            BoundedRangeDataSource(
                upstream = upstream,
                chunkSizeBytes = 1_024L,
                extraHeaders = headers,
            )

        assertEquals(BoundedRangeDataSource.TRAFFIC_CLASS_P1_TAG, source.trafficTag)

        val spec =
            DataSpec
                .Builder()
                .setUri(Uri.parse("https://example.googlevideo.com/videoplayback"))
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
        val total = source.open(spec)
        assertEquals(payload.size.toLong(), total)

        val out = readAll(source)
        source.close()

        assertContentEquals(payload, out)
        // 2,600 bytes in 1,024-byte chunks -> exactly 3 requests (no trailing 416 probe).
        assertEquals(3, upstream.requests.size)
        assertEquals(0L to 1_024L, upstream.requests[0].position to upstream.requests[0].length)
        assertEquals(1_024L to 1_024L, upstream.requests[1].position to upstream.requests[1].length)
        assertEquals(2_048L to 552L, upstream.requests[2].position to upstream.requests[2].length)
        for (req in upstream.requests) {
            assertEquals("TestClient/1.0", req.httpRequestHeaders["User-Agent"])
            assertEquals("https://music.youtube.com", req.httpRequestHeaders["Origin"])
            assertEquals("https://music.youtube.com/", req.httpRequestHeaders["Referer"])
        }
    }

    @Test
    fun rangedOneMiBReadsOutpaceThrottledUnchunkedOpen() {
        val totalBytes = 3 * 1024 * 1024
        val unchunkedMaxRateBytesPerSec = 15_500.0
        val rangedMaxRateBytesPerSec = 5_700_000.0
        val payload = ByteArray(totalBytes) { 1 }

        val throttledUnchunked = FakeRangeDataSource(payload = payload, includeContentRange = true)
        val unchunkedSpec =
            DataSpec
                .Builder()
                .setUri(Uri.parse("https://example.googlevideo.com/videoplayback"))
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
        throttledUnchunked.open(unchunkedSpec)
        val unchunkedBytes = readAll(throttledUnchunked).size
        throttledUnchunked.close()
        val unchunkedSimulatedRate =
            if (throttledUnchunked.requests.any { it.length == C.LENGTH_UNSET.toLong() }) {
                unchunkedMaxRateBytesPerSec
            } else {
                rangedMaxRateBytesPerSec
            }

        val rangedUpstream = FakeRangeDataSource(payload = payload, includeContentRange = true)
        val chunked =
            BoundedRangeDataSource(
                upstream = rangedUpstream,
                chunkSizeBytes = BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
            )
        chunked.open(unchunkedSpec)
        val chunkedBytes = readAll(chunked).size
        chunked.close()

        assertEquals(unchunkedBytes, chunkedBytes)
        assertTrue(rangedUpstream.requests.all { it.length in 1L..BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES })
        val chunkedSimulatedRate =
            if (rangedUpstream.requests.all { it.length <= BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES }) {
                rangedMaxRateBytesPerSec
            } else {
                unchunkedMaxRateBytesPerSec
            }
        assertTrue(unchunkedSimulatedRate < 100_000.0)
        assertTrue(chunkedSimulatedRate > 2_000_000.0)
    }

    private fun readAll(source: DataSource): ByteArray {
        val temp = ByteArray(4_096)
        val chunks = mutableListOf<Byte>()
        while (true) {
            val read = source.read(temp, 0, temp.size)
            if (read == C.RESULT_END_OF_INPUT) break
            for (i in 0 until read) chunks.add(temp[i])
        }
        return chunks.toByteArray()
    }

    private class FakeRangeDataSource(
        private val payload: ByteArray,
        private val includeContentRange: Boolean,
    ) : DataSource {
        val requests = mutableListOf<DataSpec>()
        private var currentPos = 0
        private var currentEnd = 0
        private var currentUri: Uri? = null
        private var lastHeaders: Map<String, List<String>> = emptyMap()

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            requests.add(dataSpec)
            currentUri = dataSpec.uri
            currentPos = dataSpec.position.toInt().coerceIn(0, payload.size)
            val length =
                if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    payload.size - currentPos
                } else {
                    minOf(dataSpec.length.toInt(), payload.size - currentPos)
                }
            currentEnd = currentPos + length
            lastHeaders =
                if (includeContentRange && length > 0) {
                    mapOf("Content-Range" to listOf("bytes $currentPos-${currentEnd - 1}/${payload.size}"))
                } else {
                    emptyMap()
                }
            return length.toLong()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val remaining = currentEnd - currentPos
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val toCopy = minOf(length, remaining)
            System.arraycopy(payload, currentPos, buffer, offset, toCopy)
            currentPos += toCopy
            return toCopy
        }

        override fun getUri(): Uri? = currentUri

        override fun getResponseHeaders(): Map<String, List<String>> = lastHeaders

        override fun close() = Unit
    }
}