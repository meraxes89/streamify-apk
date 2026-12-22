package com.maxrave.simpmusic.data.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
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
 * every lookup's race window. Every hop — redirect, error, cap hit or body —
 * runs inside its own `prepareGet().execute { }` block, so the connection
 * behind a response is released before the next hop starts or null is
 * returned. Nothing about a request — URL, headers, or body — is logged here.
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
        // Caller headers ride along hop to hop, minus credentials the moment
        // a redirect leaves the host they were given to.
        var sendHeaders = headers
        var previousHost: String? = null
        val redirectHosts = mutableSetOf<String>()
        while (true) {
            // Unparseable URLs and blank hosts are refused before the circuit
            // is even consulted — no request is ever made on a guess.
            val target = parseSecureUrl(current) ?: return null
            val host = target.host
            if (host.isBlank() || circuit.isCoolingDown(host)) return null
            if (previousHost != null && host != previousHost) sendHeaders = sendHeaders.withoutCredentials()

            val hop: HopOutcome =
                try {
                    // One response per execute block: whatever this block
                    // returns — body, redirect, or abort — the connection
                    // behind it is closed before the next hop or this null.
                    client.prepareGet(target) {
                        header("User-Agent", USER_AGENT)
                        header("Accept", "application/json")
                        sendHeaders.forEach { (name, value) -> header(name, value) }
                    }.execute { response ->
                        respondWith(response, host, target)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    circuit.recordFailure(host)
                    return null
                }

            when (hop) {
                HopOutcome.Abort -> return null
                is HopOutcome.Redirect -> {
                    redirectHosts += host
                    if (++redirects > MAX_REDIRECTS) return null
                    current = hop.location
                }
                is HopOutcome.Body -> {
                    redirectHosts.forEach { circuit.recordSuccess(it) }
                    circuit.recordSuccess(host)
                    return hop.bytes.decodeToString()
                }
            }
            previousHost = host
        }
    }

    /** What one response resolves to once its connection has been closed. */
    private sealed interface HopOutcome {
        /** A 2xx body under the size ceiling. */
        data class Body(val bytes: ByteArray) : HopOutcome

        /** A redirect to follow — the previous hop's response is already closed. */
        data class Redirect(val location: String) : HopOutcome

        /** Anything this client will not answer with. */
        data object Abort : HopOutcome
    }

    /** Reads one response into its outcome; runs inside the execute block. */
    private suspend fun respondWith(
        response: HttpResponse,
        host: String,
        target: Url,
    ): HopOutcome {
        val status = response.status.value
        if (status in REDIRECT_STATUSES) {
            val location =
                response.headers[HttpHeaders.Location]
                    ?.takeIf { it.isNotBlank() }
                    ?: return HopOutcome.Abort
            return resolveRedirect(target, location)?.let(HopOutcome::Redirect)
                ?: HopOutcome.Abort
        }
        if (status == 429) {
            circuit.recordFailure(host, retryAfterMs(response))
            return HopOutcome.Abort
        }
        if (status !in 200..299) {
            if (status >= 500) circuit.recordFailure(host) else circuit.recordSuccess(host)
            return HopOutcome.Abort
        }
        val bytes = response.readBoundedBytes(MAX_BODY_BYTES) ?: return HopOutcome.Abort
        return HopOutcome.Body(bytes)
    }

    // shortcut: numeric Retry-After only; HTTP-date falls back to exponential
    // backoff, upgrade if a provider sends date-only 429s.
    private fun retryAfterMs(response: HttpResponse): Long? =
        response.headers[HttpHeaders.RetryAfter]
            ?.toLongOrNull()
            ?.times(1_000L)

    /** https-only, parseable, and carrying a host — anything else is refused. */
    private fun parseSecureUrl(url: String): Url? {
        if (!url.startsWith("https://", ignoreCase = true)) return null
        // An empty authority ("https://", "https:///x") is no host to talk
        // to: Ktor normalizes it to a placeholder host, so it is refused by
        // hand here, before the circuit is consulted or a request is made.
        val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#'), startIndex = 8)
        val authority = url.substring(8, if (authorityEnd < 0) url.length else authorityEnd)
        if (authority.isEmpty()) return null
        return runCatching { Url(url) }.getOrNull()
    }

    /** Credential-like headers a redirect must not carry across a host change. */
    private fun Map<String, String>.withoutCredentials(): Map<String, String> = filterKeys { it.uppercase() !in CREDENTIAL_HEADERS }

    private fun resolveRedirect(
        base: Url,
        location: String,
    ): String? {
        if (location.isBlank()) return null
        if (location.startsWith("https://", ignoreCase = true)) return location
        if (location.startsWith("http://", ignoreCase = true)) return location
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
            if (n < 0) break
            if (n == 0) {
                // Zero bytes without EOF: wait for more instead of spinning.
                if (!channel.awaitContent()) break
                continue
            }
            total += n
            if (total > maxBytes) {
                // Abandon the rest of an oversized body: cancel the read so
                // the connection is released as the response closes.
                channel.cancel(cause = CancellationException("lyrics body past the size ceiling"))
                return null
            }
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

        /** Headers whose whole point is who sent them, so they stop at that host. */
        private val CREDENTIAL_HEADERS = setOf("AUTHORIZATION", "COOKIE", "PROXY-AUTHORIZATION")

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
