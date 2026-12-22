package com.maxrave.simpmusic.data.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.Json

/**
 * Shared plumbing for the lyric providers, which are all raced against each
 * other: a provider that hangs holds up the whole lookup. The deadlines are
 * therefore far shorter than streaming timeouts elsewhere — a lyric that
 * arrives after the second chorus is of no use to anyone, and the fallbacks
 * behind it are the better answer.
 *
 * Every provider response crosses this one trust boundary: HTTPS only,
 * redirects capped, body size capped while reading (never after), and
 * per-host failure cooldowns so a dead or rate-limiting mirror cannot burn
 * every lookup's race window. Nothing about a request — URL, headers, or
 * body — is logged here.
 */
internal class LyricsHttp(
    private val client: HttpClient = defaultClient(),
    private val circuit: ProviderCircuit = ProviderCircuit(),
) {
    /** Body of a successful GET, or null for any failure at all. */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String? {
        var current = url
        var redirects = 0
        while (true) {
            if (!current.startsWith("https://", ignoreCase = true)) return null
            val host = runCatching { Url(current).host }.getOrNull().orEmpty()
            if (host.isEmpty() || circuit.isCoolingDown(host)) return null

            val response =
                runCatching {
                    client.get(current) {
                        header("User-Agent", USER_AGENT)
                        header("Accept", "application/json")
                        headers.forEach { (name, value) -> header(name, value) }
                    }
                }.getOrNull()
                    ?: run {
                        circuit.recordFailure(host)
                        return null
                    }

            val status = response.status.value
            if (status in REDIRECT_STATUSES) {
                if (++redirects > MAX_REDIRECTS) return null
                val location = response.headers[HttpHeaders.Location] ?: return null
                current = resolveRedirect(current, location) ?: return null
                continue
            }
            if (status == 429) {
                circuit.recordFailure(host, retryAfterMs(response))
                return null
            }
            if (status !in 200..299) {
                if (status >= 500) circuit.recordFailure(host)
                return null
            }

            val bytes = response.readBoundedBytes(MAX_BODY_BYTES) ?: return null
            circuit.recordSuccess(host)
            return bytes.decodeToString()
        }
    }

    private fun retryAfterMs(response: HttpResponse): Long? =
        response.headers[HttpHeaders.RetryAfter]
            ?.toLongOrNull()
            ?.times(1_000L)

    private fun resolveRedirect(
        current: String,
        location: String,
    ): String? {
        if (location.isBlank()) return null
        if (location.startsWith("https://", ignoreCase = true)) return location
        if (location.startsWith("http://", ignoreCase = true)) return location
        val base = runCatching { Url(current) }.getOrNull() ?: return null
        val origin =
            buildString {
                append(base.protocol.name).append("://").append(base.host)
                if (base.port != base.protocol.defaultPort) append(':').append(base.port)
            }
        return when {
            location.startsWith("//") -> {
                "${base.protocol.name}:$location"
            }
            location.startsWith("/") -> {
                origin + location
            }
            else -> {
                val directory = base.encodedPath.substringBeforeLast('/', missingDelimiterValue = "")
                if (directory.isEmpty()) "$origin/$location" else origin + directory + "/" + location
            }
        }
    }

    /** Same bounded read as the SDUI adapter: refuse oversized bodies while streaming them in. */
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
        const val USER_AGENT = "Streamify (https://github.com/meraxes89/streamify-apk)"
        const val MAX_BODY_BYTES = 1_048_576
        const val MAX_REDIRECTS = 3

        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

        val json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }

        /** [base] with [params] appended as URL-escaped query parameters. */
        fun url(
            base: String,
            vararg params: Pair<String, String>,
        ): String {
            if (params.isEmpty()) return base
            return URLBuilder(base)
                .apply {
                    params.forEach { (name, value) -> parameters.append(name, value) }
                }.buildString()
        }

        /** [base] with [segments] appended as path segments. */
        fun urlWithPath(
            base: String,
            vararg segments: String,
        ): String =
            URLBuilder(base)
                .apply {
                    appendPathSegments(*segments)
                }.buildString()

        private fun defaultClient(): HttpClient =
            HttpClient {
                // Redirects are followed by hand in get(), under the cap above.
                followRedirects = false
                install(HttpTimeout) {
                    requestTimeoutMillis = CALL_TIMEOUT_MS
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = CALL_TIMEOUT_MS
                }
            }

        private const val CALL_TIMEOUT_MS = 6_000L
        private const val CONNECT_TIMEOUT_MS = 3_000L
    }
}