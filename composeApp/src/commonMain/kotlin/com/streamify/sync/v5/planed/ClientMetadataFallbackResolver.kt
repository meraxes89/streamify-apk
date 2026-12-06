package com.streamify.sync.v5.planed

import com.streamify.supabase.MetadataSanitizer
import com.streamify.supabase.v5.CatalogContributeTrackDto
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

sealed interface FallbackResolveResult {
    data class Resolved(
        val trackId: String,
        val title: String,
        val artistName: String,
        val albumName: String? = null,
        val durationSec: Int = 0,
        val thumbUrl: String? = null,
        val authority: Int = 10,
    ) : FallbackResolveResult

    data object NotFound : FallbackResolveResult
    data object RateLimited : FallbackResolveResult
}

/**
 * Bounded, backoff-guarded client-side YouTube metadata fallback.
 * Resolves residual missing/placeholder tracks after Supabase lookup, repairs Room via [SongCatalogStore],
 * and contributes clean metadata back to Supabase.
 */
class ClientMetadataFallbackResolver(
    private val store: SongCatalogStore,
    private val backoffStore: LocalRepairBackoffStore = LocalRepairBackoffStore(),
    private val nowMs: () -> Long,
    private val pacingDelayMs: Long = DEFAULT_PACING_MS,
    private val maxBurstSize: Int = DEFAULT_MAX_BURST,
    private val maxConcurrency: Int = DEFAULT_CONCURRENCY,
    private val fetcher: suspend (rawTrackId: String) -> FallbackResolveResult,
) {
    data class BurstOutcome(
        val attempted: Int,
        val succeeded: Int,
        val rateLimited: Boolean,
        val contributions: List<CatalogContributeTrackDto>,
    )

    suspend fun resolveMissingTracks(trackIds: List<String>): BurstOutcome {
        val now = nowMs()
        if (backoffStore.isCircuitOpen(now)) {
            return BurstOutcome(attempted = 0, succeeded = 0, rateLimited = true, contributions = emptyList())
        }

        val eligible = trackIds.asSequence()
            .map { RoomBackedSongCatalogStore.stripSourcePrefix(it.trim()) }
            .filter { it.isNotBlank() && !it.startsWith("trk_") }
            .distinct()
            .filter { backoffStore.isEligible(it, now) }
            .take(maxBurstSize)
            .toList()

        if (eligible.isEmpty()) {
            return BurstOutcome(attempted = 0, succeeded = 0, rateLimited = false, contributions = emptyList())
        }

        val semaphore = Semaphore(maxConcurrency)
        val contributions = mutableListOf<CatalogContributeTrackDto>()
        var attempted = 0
        var succeeded = 0
        var rateLimited = false

        coroutineScope {
            val jobs = eligible.mapIndexed { idx, videoId ->
                async {
                    if (backoffStore.isCircuitOpen(nowMs())) return@async null
                    if (idx > 0 && pacingDelayMs > 0L) {
                        delay(pacingDelayMs)
                    }
                    semaphore.withPermit {
                        if (backoffStore.isCircuitOpen(nowMs())) return@withPermit null
                        videoId to fetcher(videoId)
                    }
                }
            }
            for (result in jobs.awaitAll()) {
                if (result == null) continue
                val (videoId, outcome) = result
                attempted++
                val ts = nowMs()
                when (outcome) {
                    is FallbackResolveResult.Resolved -> {
                        val cleanTitle = MetadataSanitizer.cleanTitleOrNull(outcome.title)
                        if (cleanTitle == null) {
                            backoffStore.recordFailure(videoId, ts)
                            continue
                        }
                        val cleanArtist = MetadataSanitizer.cleanArtistOrNull(outcome.artistName) ?: "Unknown Artist"
                        backoffStore.recordSuccess(videoId)
                        store.upsertMonotonic(
                            LocalSongCatalogRecord(
                                id = "yt:$videoId",
                                title = cleanTitle,
                                artistName = cleanArtist,
                                albumName = outcome.albumName,
                                durationSec = outcome.durationSec,
                                thumbUrl = outcome.thumbUrl,
                                catalogAuthority = outcome.authority,
                                catalogVersion = 1,
                                enrichmentStatus = "pending",
                                hydratedAtMs = ts,
                            ),
                        )
                        contributions.add(
                            CatalogContributeTrackDto(
                                trackId = "yt:$videoId",
                                title = cleanTitle,
                                artistName = cleanArtist,
                                albumName = outcome.albumName,
                                durationSec = outcome.durationSec.takeIf { it > 0 },
                                thumbUrl = outcome.thumbUrl,
                            ),
                        )
                        succeeded++
                    }
                    FallbackResolveResult.NotFound -> backoffStore.recordFailure(videoId, ts)
                    FallbackResolveResult.RateLimited -> {
                        backoffStore.tripCircuitBreaker(ts)
                        rateLimited = true
                    }
                }
            }
        }

        return BurstOutcome(
            attempted = attempted,
            succeeded = succeeded,
            rateLimited = rateLimited,
            contributions = contributions,
        )
    }

    companion object {
        const val DEFAULT_CONCURRENCY: Int = 2
        const val DEFAULT_PACING_MS: Long = 400L
        const val DEFAULT_MAX_BURST: Int = 25

        fun createOEmbedFetcher(
            httpClient: HttpClient,
            json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
        ): suspend (String) -> FallbackResolveResult = { videoId ->
            try {
                val resp = httpClient.get("https://www.youtube.com/oembed") {
                    parameter("url", "https://www.youtube.com/watch?v=$videoId")
                    parameter("format", "json")
                }
                when (resp.status) {
                    HttpStatusCode.TooManyRequests -> FallbackResolveResult.RateLimited
                    HttpStatusCode.NotFound, HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden ->
                        FallbackResolveResult.NotFound
                    else -> if (resp.status.value in 200..299) {
                        val obj = runCatching { json.parseToJsonElement(resp.bodyAsText()).jsonObject }.getOrNull()
                        val rawTitle = obj?.get("title")?.jsonPrimitive?.contentOrNull
                        val cleanTitle = MetadataSanitizer.cleanTitleOrNull(rawTitle)
                        if (cleanTitle == null) {
                            FallbackResolveResult.NotFound
                        } else {
                            val rawAuthor = obj?.get("author_name")?.jsonPrimitive?.contentOrNull
                                ?.removeSuffix(" - Topic")
                                ?.trim()
                            val cleanArtist = MetadataSanitizer.cleanArtistOrNull(rawAuthor) ?: "Unknown Artist"
                            val thumb = obj?.get("thumbnail_url")?.jsonPrimitive?.contentOrNull
                            FallbackResolveResult.Resolved(
                                trackId = videoId,
                                title = cleanTitle,
                                artistName = cleanArtist,
                                thumbUrl = thumb,
                                authority = 10,
                            )
                        }
                    } else {
                        FallbackResolveResult.NotFound
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FallbackResolveResult.NotFound
            }
        }
    }
}
