package com.streamify.wrapped.external

import com.streamify.wrapped.ExternalTrackPlay
import com.streamify.wrapped.WrappedSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.ExperimentalTime

/**
 * Read-only port for optional external listening history sources (Tier 2).
 *
 * Implementations never mutate playback history, telemetry, or SQLite; their output feeds
 * [com.streamify.wrapped.WrappedCompiler]'s per-`(canonicalTrackKey, localDay)` excess-count
 * envelope.
 */
interface WrappedExternalHistoryPort {
    val source: WrappedSource

    suspend fun fetchYearHistory(year: Int): List<ExternalTrackPlay>
}

/**
 * Read-only Last.fm `user.getRecentTracks` adapter:
 * - Bounded to the target calendar year `[Jan 1 00:00:00Z .. Dec 31 23:59:59Z]`
 * - `200` tracks/page, capped at `15` pages (`3,000` tracks/sync) with `300 ms` pacing
 * - Ignores `@attr.nowplaying == "true"` entries
 */
@OptIn(ExperimentalTime::class)
class LastFmWrappedHistoryAdapter(
    private val usernameProvider: suspend () -> String?,
    private val apiKeyProvider: () -> String?,
    private val paceDelayMs: Long = DEFAULT_PACE_DELAY_MS,
    private val httpGet: suspend (url: String) -> String? = defaultHttpGet(),
) : WrappedExternalHistoryPort {

    override val source: WrappedSource = WrappedSource.LAST_FM

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchYearHistory(year: Int): List<ExternalTrackPlay> {
        val username = usernameProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val apiKey = apiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()

        val fromSec = LocalDateTime(year, 1, 1, 0, 0, 0).toInstant(TimeZone.UTC).epochSeconds
        val toSec = LocalDateTime(year, 12, 31, 23, 59, 59).toInstant(TimeZone.UTC).epochSeconds

        val collected = mutableListOf<ExternalTrackPlay>()
        var page = 1
        while (page <= MAX_PAGES) {
            val url = buildUrl(username, apiKey, fromSec, toSec, page)
            val body = try {
                withTimeoutOrNull(REQUEST_TIMEOUT_MS) { httpGet(url) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: break

            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: break
            val recentTracks = root["recenttracks"]?.jsonObject ?: break
            val tracksArray = recentTracks["track"]?.jsonArray ?: break
            if (tracksArray.isEmpty()) break

            for (el in tracksArray) {
                val obj = el as? JsonObject ?: continue
                val attrs = obj["@attr"]?.jsonObject
                if (attrs?.get("nowplaying")?.jsonPrimitive?.content == "true") continue

                val utsSec = obj["date"]?.jsonObject?.get("uts")?.jsonPrimitive?.content?.toLongOrNull() ?: continue
                val title = obj["name"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val artist = obj["artist"]?.jsonObject?.get("#text")?.jsonPrimitive?.content?.trim()
                    ?: obj["artist"]?.jsonPrimitive?.content?.trim()
                    ?: ""
                val album = obj["album"]?.jsonObject?.get("#text")?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }

                collected += ExternalTrackPlay(
                    source = WrappedSource.LAST_FM,
                    videoId = null,
                    title = title,
                    artistName = artist,
                    albumTitle = album,
                    utcMs = utsSec * 1000L,
                )
            }

            val totalPages = recentTracks["@attr"]?.jsonObject?.get("totalPages")?.jsonPrimitive?.content?.toIntOrNull() ?: 1
            if (page >= totalPages) break
            page++
            if (paceDelayMs > 0L) delay(paceDelayMs)
        }
        return collected
    }

    private fun buildUrl(
        username: String,
        apiKey: String,
        fromSec: Long,
        toSec: Long,
        page: Int,
    ): String =
        "https://ws.audioscrobbler.com/2.0/?method=user.getrecenttracks" +
            "&user=${username.encodeURLParameter()}" +
            "&api_key=${apiKey.encodeURLParameter()}" +
            "&from=$fromSec&to=$toSec" +
            "&limit=$PAGE_SIZE&page=$page&format=json"

    companion object {
        const val PAGE_SIZE = 200
        const val MAX_PAGES = 15
        const val DEFAULT_PACE_DELAY_MS = 300L
        private const val REQUEST_TIMEOUT_MS = 8_000L

        private fun defaultHttpGet(): suspend (String) -> String? {
            val client = HttpClient(CIO)
            return { url ->
                client.get(url).bodyAsText()
            }
        }
    }
}

/**
 * Read-only adapter converting YouTube Music history entries supplied by [fetchEntries] into
 * [ExternalTrackPlay] records for Tier 2 excess-count merging.
 */
class YouTubeMusicWrappedHistoryAdapter(
    private val fetchEntries: suspend (year: Int) -> List<YtmHistoryEntry>,
) : WrappedExternalHistoryPort {

    data class YtmHistoryEntry(
        val videoId: String,
        val title: String,
        val artistName: String,
        val albumId: String? = null,
        val albumTitle: String? = null,
        val thumbUrl: String? = null,
        val utcMs: Long,
    )

    override val source: WrappedSource = WrappedSource.YOUTUBE_MUSIC_HISTORY

    override suspend fun fetchYearHistory(year: Int): List<ExternalTrackPlay> {
        val entries = try {
            fetchEntries(year)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        return entries.map { entry ->
            ExternalTrackPlay(
                source = WrappedSource.YOUTUBE_MUSIC_HISTORY,
                videoId = entry.videoId,
                title = entry.title,
                artistName = entry.artistName,
                albumId = entry.albumId,
                albumTitle = entry.albumTitle,
                thumbUrl = entry.thumbUrl,
                utcMs = entry.utcMs,
            )
        }
    }
}

/**
 * Runs all registered [WrappedExternalHistoryPort]s concurrently with a hard timeout so
 * external history enrichment never blocks or fails the main Wrapped reel.
 */
class CompositeExternalHistoryProvider(
    private val ports: List<WrappedExternalHistoryPort>,
    private val timeoutMs: Long = 12_000L,
) {
    suspend fun fetchAll(year: Int): List<ExternalTrackPlay> {
        if (ports.isEmpty()) return emptyList()
        return coroutineScope {
            ports.map { port ->
                async {
                    try {
                        withTimeoutOrNull(timeoutMs) { port.fetchYearHistory(year) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }
    }
}
