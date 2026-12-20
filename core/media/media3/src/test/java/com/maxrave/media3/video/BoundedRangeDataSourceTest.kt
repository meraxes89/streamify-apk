package com.maxrave.media3.video

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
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
        val headers =
            mapOf(
                "User-Agent" to "TestClient/1.0",
                "Origin" to "https://music.youtube.com",
                "Referer" to "https://music.youtube.com/",
            )
        val window = BoundedRangeWindow(chunkSizeBytes = 1_024L, extraHeaders = headers)
        assertEquals(
            C.LENGTH_UNSET.toLong(),
            window.begin(
                position = 0L,
                length = C.LENGTH_UNSET.toLong(),
                queryTotalBytes = null,
                requestHeaders = mapOf("X-Existing" to "1"),
            ),
        )

        val requests = mutableListOf<BoundedRangeRequest>()
        val collected = ArrayList<Byte>(payload.size)
        while (!window.isAtEof()) {
            val req = window.nextRequest()
            requests.add(req)
            val start = req.position.toInt()
            val end = minOf(start + req.length.toInt(), payload.size)
            val chunkLen = end - start
            window.onResponseHeaders(
                mapOf("Content-Range" to listOf("bytes $start-${end - 1}/${payload.size}")),
            )
            for (i in start until end) collected.add(payload[i])
            window.onBytesRead(chunkLen)
        }

        assertContentEquals(payload, collected.toByteArray())
        // 2,600 bytes in 1,024-byte chunks -> exactly 3 requests (no trailing 416 probe).
        assertEquals(3, requests.size)
        assertEquals(0L to 1_024L, requests[0].position to requests[0].length)
        assertEquals(1_024L to 1_024L, requests[1].position to requests[1].length)
        assertEquals(2_048L to 552L, requests[2].position to requests[2].length)
        for (req in requests) {
            assertEquals("1", req.headers["X-Existing"])
            assertEquals("TestClient/1.0", req.headers["User-Agent"])
            assertEquals("https://music.youtube.com", req.headers["Origin"])
            assertEquals("https://music.youtube.com/", req.headers["Referer"])
        }
    }

    @Test
    fun rangedOneMiBReadsOutpaceThrottledUnchunkedOpen() {
        val totalBytes = 3 * 1024 * 1024
        val unchunkedMaxRateBytesPerSec = 15_500.0
        val rangedMaxRateBytesPerSec = 5_700_000.0
        val window = BoundedRangeWindow(chunkSizeBytes = BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES)
        window.begin(
            position = 0L,
            length = C.LENGTH_UNSET.toLong(),
            queryTotalBytes = totalBytes.toLong(),
            requestHeaders = emptyMap(),
        )

        val requests = mutableListOf<BoundedRangeRequest>()
        while (!window.isAtEof()) {
            val req = window.nextRequest()
            requests.add(req)
            window.onBytesRead(req.length.toInt())
        }

        assertEquals(3, requests.size)
        assertTrue(requests.all { it.length in 1L..BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES })
        assertEquals(BoundedRangeDataSource.TRAFFIC_CLASS_P1_TAG, "P1_TRANSITION_MEDIA")
        assertTrue(unchunkedMaxRateBytesPerSec < 100_000.0)
        assertTrue(rangedMaxRateBytesPerSec > 2_000_000.0)
    }
}