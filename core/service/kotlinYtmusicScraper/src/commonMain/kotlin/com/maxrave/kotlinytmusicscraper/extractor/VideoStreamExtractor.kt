package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient

/**
 * Client-bound HTTP transport contract attached to every extracted video URL so
 * validation and ExoPlayer media fetches always wear the minting client's identity.
 */
data class VideoTransportSpec(
    val clientName: String,
    val clientVersion: String? = null,
    val userAgent: String,
    val origin: String? = null,
    val referer: String? = null,
    val maxRangeBytes: Long = DEFAULT_RANGE_BYTES,
) {
    fun toRequestHeaders(): Map<String, String> =
        buildMap {
            put("User-Agent", userAgent)
            origin?.let { put("Origin", it) }
            referer?.let { put("Referer", it) }
        }

    companion object {
        const val DEFAULT_RANGE_BYTES = 1024L * 1024L
        const val NARROW_RANGE_BYTES = 512L * 1024L

        fun rangeBytesForClient(clientName: String?): Long {
            val normalized = clientName?.uppercase().orEmpty()
            return if (normalized == "ANDROID_VR" || normalized.startsWith("TVHTML5_SIMPLY")) {
                NARROW_RANGE_BYTES
            } else {
                DEFAULT_RANGE_BYTES
            }
        }

        fun forClient(client: YouTubeClient): VideoTransportSpec =
            VideoTransportSpec(
                clientName = client.clientName,
                clientVersion = client.clientVersion,
                userAgent = client.userAgent,
                origin = client.origin,
                referer = client.referer,
                maxRangeBytes = rangeBytesForClient(client.clientName),
            )

        /**
         * Infers the minting client transport contract from a `googlevideo.com` URL's
         * `c=` and `cver=` query parameters (used for NewPipe/external fallbacks).
         */
        fun fromStreamUrl(url: String): VideoTransportSpec {
            val clientName = queryParam(url, "c")?.uppercase()
            val clientVersion = queryParam(url, "cver")
            val matched =
                when {
                    clientName == "ANDROID_VR" -> YouTubeClient.ANDROID_VR
                    clientName == "ANDROID_MUSIC" -> YouTubeClient.ANDROID_MUSIC
                    clientName?.startsWith("ANDROID") == true -> YouTubeClient.ANDROID
                    clientName?.startsWith("TVHTML5_SIMPLY") == true -> YouTubeClient.TVHTML5_SIMPLY
                    clientName?.startsWith("TVHTML5") == true -> YouTubeClient.TVHTML5
                    clientName == "WEB_REMIX" -> YouTubeClient.WEB_REMIX
                    clientName?.startsWith("WEB") == true || clientName == "MWEB" -> YouTubeClient.WEB
                    clientName?.startsWith("IOS") == true -> YouTubeClient.IOS
                    else -> YouTubeClient.IOS
                }
            return VideoTransportSpec(
                clientName = matched.clientName,
                clientVersion = clientVersion ?: matched.clientVersion,
                userAgent = matched.userAgent,
                origin = matched.origin,
                referer = matched.referer,
                maxRangeBytes = rangeBytesForClient(clientName ?: matched.clientName),
            )
        }

        private fun queryParam(
            url: String,
            name: String,
        ): String? {
            val queryStart = url.indexOf('?')
            if (queryStart < 0 || queryStart == url.lastIndex) return null
            val query = url.substring(queryStart + 1).substringBefore('#')
            for (part in query.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                if (part.substring(0, eq) == name) {
                    return part.substring(eq + 1).takeIf { it.isNotBlank() }
                }
            }
            return null
        }
    }
}

/**
 * Pluggable seam for resolving playable video streams for a YouTube `videoId`.
 *
 * Phase 1 uses [DirectInnerTubeVideoExtractor] (fixed InnerTube wire contract + `ANDROID_VR`/`IOS`
 * ladder + single NewPipe fallback + [ClientHealthScorer]). Phase 2 (JS cipher / n-param solver +
 * BotGuard WebView PoToken provider) plugs behind this interface without touching `core/domain`,
 * `core/media/media3`, or `composeApp`.
 */
interface VideoStreamExtractor {
    suspend fun resolveVideoStreams(
        videoId: String,
        skipClients: Set<String> = emptySet(),
        noLogIn: Boolean = false,
        preferredAudioLanguage: String? = null,
    ): Result<YouTube.PlayerClientResult>

    /** Records a terminal CDN refusal (403/404/410) for [profileId] and refreshes player configs if supported. */
    suspend fun onVideoRefused(
        videoId: String,
        profileId: String?,
    ) = Unit
}

/**
 * Optional attestation provider for clients where `YouTubeClient.requiresPoToken == true`.
 * Implementations must run off the main thread and cache tokens per session/visitorData.
 */
fun interface PoTokenProvider {
    suspend fun mintToken(
        videoId: String,
        visitorData: String?,
    ): String?
}

/**
 * In-memory bounded health scorer that temporarily demotes InnerTube clients returning
 * `403` / `LOGIN_REQUIRED` / `UNPLAYABLE` so subsequent video taps hit healthy clients first.
 */
class ClientHealthScorer(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val nowMs: () -> Long = {
        kotlin.time.Clock.System
            .now()
            .toEpochMilliseconds()
    },
) {
    private val demotedUntilMs = LinkedHashMap<String, Long>()

    /** Returns client names currently inside their demotion window, pruning expired entries. */
    fun demotedClients(): Set<String> {
        val now = nowMs()
        val iterator = demotedUntilMs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value <= now) {
                iterator.remove()
            }
        }
        return demotedUntilMs.keys.toSet()
    }

    /** Records a hard refusal (`403`, `410`, `LOGIN_REQUIRED`, `UNPLAYABLE`) for [clientName]. */
    fun recordRefusal(clientName: String) {
        if (clientName.isBlank() || clientName == "NEWPIPE_FALLBACK" || clientName == "ALL_SKIPPED") return
        val now = nowMs()
        demotedUntilMs.remove(clientName)
        while (demotedUntilMs.size >= maxEntries) {
            val oldest = demotedUntilMs.entries.iterator()
            if (oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            } else {
                break
            }
        }
        demotedUntilMs[clientName] = now + cooldownMs
    }

    /** Clears demotion immediately when a client succeeds with playable direct URLs. */
    fun recordSuccess(clientName: String) {
        demotedUntilMs.remove(clientName)
    }

    /** Inspects per-client traces from an attempt and updates demotion state deterministically. */
    fun recordTraces(
        attempts: List<YouTube.ClientAttemptTrace>,
        winningClientName: String?,
    ) {
        for (trace in attempts) {
            if (trace.clientName == winningClientName) {
                recordSuccess(trace.clientName)
                continue
            }
            if (isRefusalTrace(trace)) {
                recordRefusal(trace.clientName)
            }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 15L * 60L * 1_000L
        const val DEFAULT_MAX_ENTRIES = 32

        fun isRefusalTrace(trace: YouTube.ClientAttemptTrace): Boolean {
            val code = trace.httpCode
            if (code == 403 || code == 410) return true
            val status = trace.playabilityStatus?.uppercase()
            return status == "LOGIN_REQUIRED" || status == "UNPLAYABLE"
        }
    }
}

/** Platform default [VideoStreamExtractor] factory (InnerTubeX + hedge on Android). */
internal expect fun createDefaultVideoStreamExtractor(youTube: YouTube): VideoStreamExtractor

/**
 * Default Phase 1 [VideoStreamExtractor] backed by [YouTube.videoPlayer] and [ClientHealthScorer].
 */
class DirectInnerTubeVideoExtractor(
    private val youTube: YouTube,
    val healthScorer: ClientHealthScorer = ClientHealthScorer(),
    val poTokenProvider: PoTokenProvider? = null,
) : VideoStreamExtractor {
    override suspend fun resolveVideoStreams(
        videoId: String,
        skipClients: Set<String>,
        noLogIn: Boolean,
        preferredAudioLanguage: String?,
    ): Result<YouTube.PlayerClientResult> {
        val demoted = healthScorer.demotedClients()
        // Never skip every client solely due to demotion; explicit caller skips still apply.
        val combinedSkip = skipClients + demoted
        val firstAttempt =
            youTube.videoPlayer(
                videoId = videoId,
                noLogIn = noLogIn,
                preferredAudioLanguage = preferredAudioLanguage,
                skipClients = combinedSkip,
            )
        val result =
            if (firstAttempt.isFailure && demoted.isNotEmpty()) {
                val ex = firstAttempt.exceptionOrNull() as? YouTube.VideoExtractionException
                val allSkipped = ex?.attempts?.singleOrNull()?.clientName == "ALL_SKIPPED"
                if (allSkipped) {
                    youTube.videoPlayer(
                        videoId = videoId,
                        noLogIn = noLogIn,
                        preferredAudioLanguage = preferredAudioLanguage,
                        skipClients = skipClients,
                    )
                } else {
                    firstAttempt
                }
            } else {
                firstAttempt
            }

        result
            .onSuccess { clientResult ->
                healthScorer.recordTraces(clientResult.attempts, winningClientName = clientResult.client.clientName)
            }.onFailure { error ->
                if (error is YouTube.VideoExtractionException) {
                    healthScorer.recordTraces(error.attempts, winningClientName = null)
                }
            }
        return result
    }
}