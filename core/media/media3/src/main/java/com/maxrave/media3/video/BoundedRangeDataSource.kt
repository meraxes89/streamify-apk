package com.maxrave.media3.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Translates open-ended or oversized media reads into consecutive bounded HTTP range requests
 * (1 MiB by default) so googlevideo serves chunks at line rate instead of throttling an
 * open-ended progressive response down to ~1x bitrate.
 *
 * - Parses `Content-Range: bytes X-Y/TOTAL` on the first response (falling back to the `clen`
 *   query parameter) so EOF terminates cleanly without an extra HTTP 416 round-trip.
 * - Merges client-matched [extraHeaders] (`User-Agent`, `Origin`, `Referer`, etc.) into every
 *   outbound chunk request via `DataSpec.httpRequestHeaders`.
 * - Tags the source with [trafficTag] (`P1_TRANSITION_MEDIA`) for S12 bandwidth arbitration.
 */
@UnstableApi
class BoundedRangeDataSource(
    private val upstream: DataSource,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    private val extraHeaders: Map<String, String> = emptyMap(),
    val trafficTag: String = TRAFFIC_CLASS_P1_TAG,
) : DataSource {
    private var baseSpec: DataSpec? = null
    private var cursor = 0L
    private var endExclusive = C.LENGTH_UNSET.toLong()
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var discoveredTotal = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        require(chunkSizeBytes > 0L) { "chunkSizeBytes must be > 0, was $chunkSizeBytes" }
        closeChunk()

        baseSpec = dataSpec
        cursor = dataSpec.position
        discoveredTotal = false

        val queryTotal =
            dataSpec.uri
                .getQueryParameter("clen")
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        endExclusive =
            when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> {
                    val requestedEnd = cursor + dataSpec.length
                    if (queryTotal != null) minOf(requestedEnd, queryTotal) else requestedEnd
                }

                queryTotal != null -> {
                    queryTotal
                }

                else -> {
                    C.LENGTH_UNSET.toLong()
                }
            }
        discoveredTotal = endExclusive != C.LENGTH_UNSET.toLong()

        if (discoveredTotal && cursor >= endExclusive) {
            return 0L
        }

        openNextChunk()

        return if (discoveredTotal) {
            (endExclusive - cursor).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (discoveredTotal && cursor >= endExclusive) {
            return C.RESULT_END_OF_INPUT
        }

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                if (discoveredTotal && cursor >= endExclusive) {
                    return C.RESULT_END_OF_INPUT
                }
                openNextChunk()
            }
            val maxRead = minOf(length.toLong(), chunkRemaining).toInt()
            val bytesRead = upstream.read(buffer, offset, maxRead)
            if (bytesRead != C.RESULT_END_OF_INPUT) {
                cursor += bytesRead
                chunkRemaining -= bytesRead
                return bytesRead
            }
            // Server ended this chunk early (or total size reached without Content-Range).
            chunkRemaining = 0L
            if (!discoveredTotal) {
                val totalFromHeaders = extractContentRangeTotal(upstream.responseHeaders)
                if (totalFromHeaders != null) {
                    endExclusive = totalFromHeaders
                    discoveredTotal = true
                }
                if (discoveredTotal && cursor >= endExclusive) {
                    return C.RESULT_END_OF_INPUT
                }
            }
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun openNextChunk() {
        val specTemplate = requireNotNull(baseSpec)
        val remaining =
            if (discoveredTotal) {
                (endExclusive - cursor).coerceAtLeast(0L)
            } else {
                chunkSizeBytes
            }
        val length = minOf(chunkSizeBytes, remaining)
        val mergedHeaders =
            if (extraHeaders.isEmpty()) {
                specTemplate.httpRequestHeaders
            } else {
                LinkedHashMap(specTemplate.httpRequestHeaders).apply {
                    putAll(extraHeaders)
                }
            }
        val chunkSpec =
            specTemplate
                .buildUpon()
                .setPosition(cursor)
                .setLength(length)
                .setHttpRequestHeaders(mergedHeaders)
                .build()

        val openedBytes = upstream.open(chunkSpec)
        chunkOpen = true

        if (!discoveredTotal) {
            val totalFromHeaders = extractContentRangeTotal(upstream.responseHeaders)
            if (totalFromHeaders != null) {
                endExclusive = totalFromHeaders
                discoveredTotal = true
            }
        }

        chunkRemaining =
            when {
                openedBytes > 0L -> minOf(length, openedBytes)
                else -> length
            }
    }

    private fun closeChunk() {
        if (chunkOpen) {
            upstream.close()
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        cursor = 0L
        endExclusive = C.LENGTH_UNSET.toLong()
        chunkRemaining = 0L
        discoveredTotal = false
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
        private val extraHeaders: Map<String, String> = emptyMap(),
        val trafficTag: String = TRAFFIC_CLASS_P1_TAG,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            BoundedRangeDataSource(
                upstream = upstreamFactory.createDataSource(),
                chunkSizeBytes = chunkSizeBytes,
                extraHeaders = extraHeaders,
                trafficTag = trafficTag,
            )
    }

    companion object {
        /** 1 MiB bounded ranges keep googlevideo serving at line rate. */
        const val DEFAULT_CHUNK_SIZE_BYTES = 1L * 1024 * 1024

        /** S12 bandwidth isolation tag — companion video never claims P0 audio priority. */
        const val TRAFFIC_CLASS_P1_TAG = "P1_TRANSITION_MEDIA"

        private const val MAX_EMPTY_RANGES = 3

        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        /** Parses the total byte length from an HTTP `Content-Range: bytes X-Y/TOTAL` header. */
        fun parseContentRangeTotal(headerValue: String?): Long? {
            if (headerValue.isNullOrBlank()) return null
            val match = CONTENT_RANGE_REGEX.find(headerValue.trim()) ?: return null
            return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0L }
        }

        private fun extractContentRangeTotal(headers: Map<String, List<String>>): Long? {
            for ((key, values) in headers) {
                if (key.equals("Content-Range", ignoreCase = true)) {
                    for (value in values) {
                        parseContentRangeTotal(value)?.let { return it }
                    }
                }
            }
            return null
        }
    }
}