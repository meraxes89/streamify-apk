package com.maxrave.media3.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/** Pure request descriptor produced by [BoundedRangeWindow] (free of Android types for JVM tests). */
internal data class BoundedRangeRequest(
    val position: Long,
    val length: Long,
    val headers: Map<String, String>,
)

/**
 * Pure Kotlin state machine translating open-ended or oversized media reads into consecutive
 * bounded HTTP range requests (1 MiB by default).
 *
 * Kept free of `android.net.Uri` so chunk sizing, `Content-Range` EOF termination, and header
 * merging are unit-tested directly on plain JVM JUnit.
 */
internal class BoundedRangeWindow(
    private val chunkSizeBytes: Long = BoundedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
    private val extraHeaders: Map<String, String> = emptyMap(),
) {
    var cursor: Long = 0L
        private set
    var endExclusive: Long = C.LENGTH_UNSET.toLong()
        private set
    var discoveredTotal: Boolean = false
        private set

    private var baseHeaders: Map<String, String> = emptyMap()

    fun begin(
        position: Long,
        length: Long,
        queryTotalBytes: Long?,
        requestHeaders: Map<String, String>,
    ): Long {
        require(chunkSizeBytes > 0L) { "chunkSizeBytes must be > 0, was $chunkSizeBytes" }
        cursor = position
        baseHeaders = requestHeaders
        val validQueryTotal = queryTotalBytes?.takeIf { it > 0L }
        endExclusive =
            when {
                length != C.LENGTH_UNSET.toLong() -> {
                    val requestedEnd = cursor + length
                    if (validQueryTotal != null) minOf(requestedEnd, validQueryTotal) else requestedEnd
                }

                validQueryTotal != null -> {
                    validQueryTotal
                }

                else -> {
                    C.LENGTH_UNSET.toLong()
                }
            }
        discoveredTotal = endExclusive != C.LENGTH_UNSET.toLong()
        return if (discoveredTotal) (endExclusive - cursor).coerceAtLeast(0L) else C.LENGTH_UNSET.toLong()
    }

    fun isAtEof(): Boolean = discoveredTotal && cursor >= endExclusive

    fun nextRequest(): BoundedRangeRequest {
        val remaining =
            if (discoveredTotal) {
                (endExclusive - cursor).coerceAtLeast(0L)
            } else {
                chunkSizeBytes
            }
        val length = minOf(chunkSizeBytes, remaining)
        val mergedHeaders =
            if (extraHeaders.isEmpty()) {
                baseHeaders
            } else {
                LinkedHashMap(baseHeaders).apply { putAll(extraHeaders) }
            }
        return BoundedRangeRequest(position = cursor, length = length, headers = mergedHeaders)
    }

    fun onResponseHeaders(headers: Map<String, List<String>>) {
        if (discoveredTotal) return
        val totalFromHeaders = BoundedRangeDataSource.extractContentRangeTotal(headers)
        if (totalFromHeaders != null) {
            endExclusive = totalFromHeaders
            discoveredTotal = true
        }
    }

    fun onBytesRead(bytesRead: Int) {
        cursor += bytesRead
    }

    fun reset() {
        cursor = 0L
        endExclusive = C.LENGTH_UNSET.toLong()
        discoveredTotal = false
        baseHeaders = emptyMap()
    }
}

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
    private val window = BoundedRangeWindow(chunkSizeBytes = chunkSizeBytes, extraHeaders = extraHeaders)
    private var baseSpec: DataSpec? = null
    private var chunkRemaining = 0L
    private var chunkOpen = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        closeChunk()
        baseSpec = dataSpec
        val queryTotal =
            dataSpec.uri
                .getQueryParameter("clen")
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        val total =
            window.begin(
                position = dataSpec.position,
                length = dataSpec.length,
                queryTotalBytes = queryTotal,
                requestHeaders = dataSpec.httpRequestHeaders,
            )
        if (window.isAtEof()) return 0L
        openNextChunk()
        return if (window.discoveredTotal) {
            (window.endExclusive - window.cursor).coerceAtLeast(0L)
        } else {
            total
        }
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (window.isAtEof()) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                if (window.isAtEof()) return C.RESULT_END_OF_INPUT
                openNextChunk()
            }
            val maxRead = minOf(length.toLong(), chunkRemaining).toInt()
            val bytesRead = upstream.read(buffer, offset, maxRead)
            if (bytesRead != C.RESULT_END_OF_INPUT) {
                window.onBytesRead(bytesRead)
                chunkRemaining -= bytesRead
                return bytesRead
            }
            chunkRemaining = 0L
            window.onResponseHeaders(upstream.responseHeaders)
            if (window.isAtEof()) return C.RESULT_END_OF_INPUT
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun openNextChunk() {
        val specTemplate = requireNotNull(baseSpec)
        val req = window.nextRequest()
        val chunkSpec =
            specTemplate
                .buildUpon()
                .setPosition(req.position)
                .setLength(req.length)
                .setHttpRequestHeaders(req.headers)
                .build()

        val openedBytes =
            try {
                upstream.open(chunkSpec)
            } catch (e: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode == HTTP_RANGE_NOT_SATISFIABLE && window.cursor > 0L) {
                    chunkOpen = false
                    chunkRemaining = 0L
                    return
                }
                throw e
            }
        chunkOpen = true
        window.onResponseHeaders(upstream.responseHeaders)
        chunkRemaining =
            when {
                openedBytes > 0L -> minOf(req.length, openedBytes)
                else -> req.length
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
        chunkRemaining = 0L
        window.reset()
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
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        /** Parses the total byte length from an HTTP `Content-Range: bytes X-Y/TOTAL` header. */
        fun parseContentRangeTotal(headerValue: String?): Long? {
            if (headerValue.isNullOrBlank()) return null
            val match = CONTENT_RANGE_REGEX.find(headerValue.trim()) ?: return null
            return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0L }
        }

        internal fun extractContentRangeTotal(headers: Map<String, List<String>>): Long? {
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