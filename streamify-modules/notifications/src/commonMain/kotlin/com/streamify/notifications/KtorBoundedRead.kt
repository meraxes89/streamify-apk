package com.streamify.notifications

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable

/**
 * Reads an HTTP response body up to [maxBytes], returning null if Content-Length
 * or the streamed byte count exceeds the cap.
 */
internal suspend fun HttpResponse.readBoundedBytes(maxBytes: Int): ByteArray? {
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
    if (chunks.size == 1) return chunks[0]
    val out = ByteArray(total)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(out, offset)
        offset += chunk.size
    }
    return out
}
