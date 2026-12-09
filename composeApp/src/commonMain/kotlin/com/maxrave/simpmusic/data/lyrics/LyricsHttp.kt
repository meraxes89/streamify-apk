package com.maxrave.simpmusic.data.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.serialization.json.Json

/**
 * Shared plumbing for the lyric providers, which are all raced against each
 * other: a provider that hangs holds up the whole lookup. The deadlines are
 * therefore far shorter than streaming timeouts elsewhere — a lyric that
 * arrives after the second chorus is of no use to anyone, and the fallbacks
 * behind it are the better answer.
 */
internal class LyricsHttp(
    private val client: HttpClient = defaultClient(),
) {
    /** Body of a successful GET, or null for any failure at all. */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String? =
        runCatching {
            val response =
                client.get(url) {
                    header("User-Agent", USER_AGENT)
                    header("Accept", "application/json")
                    headers.forEach { (name, value) -> header(name, value) }
                }
            if (response.status.value in 200..299) response.bodyAsText() else null
        }.getOrNull()

    companion object {
        const val USER_AGENT = "Streamify (https://github.com/meraxes89/streamify-apk)"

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