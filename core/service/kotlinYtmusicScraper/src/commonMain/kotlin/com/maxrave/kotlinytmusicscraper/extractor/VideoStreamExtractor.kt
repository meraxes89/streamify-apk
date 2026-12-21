package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube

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