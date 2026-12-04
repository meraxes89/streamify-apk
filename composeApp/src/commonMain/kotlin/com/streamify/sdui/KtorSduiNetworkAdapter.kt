package com.streamify.sdui

import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable

/**
 * Ktor-backed [SduiNetworkPort] using a single shared [HttpClient], ETag revalidation, and
 * bounded response reads so malformed/oversized payloads cannot OOM any client target.
 */
class KtorSduiNetworkAdapter(
    private val httpClient: HttpClient,
    private val maxPayloadBytes: Int = DEFAULT_MAX_PAYLOAD_BYTES,
) : SduiNetworkPort {

    override suspend fun fetch(url: String, etag: String?): SduiFetchResult {
        val response = httpClient.get(url) {
            if (!etag.isNullOrBlank()) {
                header(HttpHeaders.IfNoneMatch, etag)
            }
        }
        val status = response.status.value
        val responseEtag = response.headers[HttpHeaders.ETag]
        if (status == 304) {
            return SduiFetchResult(status = 304, body = null, etag = responseEtag ?: etag)
        }
        if (status != 200) {
            return SduiFetchResult(status = status, body = null, etag = responseEtag)
        }
        val body = response.readBoundedBytes(maxPayloadBytes)
            ?: return SduiFetchResult(status = 502, body = null, etag = responseEtag)
        return SduiFetchResult(status = 200, body = body, etag = responseEtag)
    }

    private suspend fun HttpResponse.readBoundedBytes(maxBytes: Int): ByteArray? {
        val declared = contentLength()
        if (declared != null && declared > maxBytes.toLong()) return null

        val channel = bodyAsChannel()
        val buf = ByteArray(8192)
        val chunks = mutableListOf<ByteArray>()
        var total = 0
        while (true) {
            val n = channel.readAvailable(buf, 0, buf.size)
            if (n == -1) break
            if (n == 0) continue
            total += n
            if (total > maxBytes) return null
            chunks += buf.copyOf(n)
        }
        if (chunks.isEmpty()) return ByteArray(0)
        if (chunks.size == 1) return chunks[0]
        val out = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    companion object {
        const val DEFAULT_MAX_PAYLOAD_BYTES: Int = 2 * 1024 * 1024
    }
}
