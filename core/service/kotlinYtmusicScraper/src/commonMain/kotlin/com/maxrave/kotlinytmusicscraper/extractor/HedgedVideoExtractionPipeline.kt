package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlin.time.Clock

/**
 * Health-aware, hedged video extraction pipeline implementing [VideoStreamExtractor].
 *
 * - Runs [primaryExtractor] immediately (filtered by [healthScorer]).
 * - After [hedgeDelayMs] (or immediately if primary fails early), launches [hedgeExtractor]
 *   (typically the anonymous `VISIONOS_0_1` lane) in parallel.
 * - First winning [YouTube.PlayerClientResult] cancels the sibling lane immediately.
 * - If both fail, runs [fallbackExtractor] (e.g., NewPipe failsafe) at most once.
 * - Always flushes a compact release-visible `Logger.w` summary on failure or cancellation.
 */
class HedgedVideoExtractionPipeline(
    private val primaryExtractor: VideoStreamExtractor,
    private val hedgeExtractor: VideoStreamExtractor? = null,
    private val fallbackExtractor: VideoStreamExtractor? = null,
    val healthScorer: ClientHealthScorer = ClientHealthScorer(cooldownMs = DEFAULT_COOLDOWN_MS),
    private val hedgeDelayMs: Long = VISIONOS_HEDGE_DELAY_MS,
) : VideoStreamExtractor {
    override suspend fun resolveVideoStreams(
        videoId: String,
        skipClients: Set<String>,
        noLogIn: Boolean,
        preferredAudioLanguage: String?,
    ): Result<YouTube.PlayerClientResult> {
        val startedAtMs = Clock.System.now().toEpochMilliseconds()
        val demoted = healthScorer.demotedClients()
        val effectiveSkip = skipClients + demoted
        val laneNotes = mutableListOf<String>()
        var succeeded = false
        var cancelled = false

        try {
            val hedgedResult =
                runPrimaryAndHedge(
                    videoId = videoId,
                    skipClients = effectiveSkip,
                    noLogIn = noLogIn,
                    preferredAudioLanguage = preferredAudioLanguage,
                    laneNotes = laneNotes,
                )
            if (hedgedResult != null && hedgedResult.isSuccess) {
                val winner = hedgedResult.getOrThrow()
                healthScorer.recordTraces(winner.attempts, winningClientName = winner.client.clientName)
                succeeded = true
                return hedgedResult
            }

            // If every client was skipped solely due to cooldown, retry once without demotion filter.
            if (demoted.isNotEmpty()) {
                val retryPrimary =
                    safeCall(laneNotes, "primary_unfiltered") {
                        primaryExtractor.resolveVideoStreams(
                            videoId = videoId,
                            skipClients = skipClients,
                            noLogIn = noLogIn,
                            preferredAudioLanguage = preferredAudioLanguage,
                        )
                    }
                if (retryPrimary.isSuccess) {
                    val winner = retryPrimary.getOrThrow()
                    healthScorer.recordTraces(winner.attempts, winningClientName = winner.client.clientName)
                    succeeded = true
                    return retryPrimary
                }
            }

            // Last-resort failsafe runs at most once after primary + hedge both fail.
            if (fallbackExtractor != null) {
                val fallback =
                    safeCall(laneNotes, "fallback") {
                        fallbackExtractor.resolveVideoStreams(
                            videoId = videoId,
                            skipClients = skipClients,
                            noLogIn = noLogIn,
                            preferredAudioLanguage = preferredAudioLanguage,
                        )
                    }
                if (fallback.isSuccess) {
                    succeeded = true
                    return fallback
                }
                return fallback
            }

            return hedgedResult ?: Result.failure(
                YouTube.VideoExtractionException(
                    videoId = videoId,
                    attempts = listOf(YouTube.ClientAttemptTrace(clientName = "ALL_LANES_FAILED", error = laneNotes.joinToString("; "))),
                ),
            )
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            if (!succeeded) {
                val outcome = if (cancelled) "CANCELLED" else "FAILED"
                val elapsedMs = (Clock.System.now().toEpochMilliseconds() - startedAtMs).coerceAtLeast(0L)
                Logger.w(
                    TAG,
                    "HedgedVideoExtractionPipeline $outcome id=$videoId elapsedMs=$elapsedMs lanes=[${laneNotes.joinToString(" | ")}]",
                )
            }
        }
    }

    private suspend fun runPrimaryAndHedge(
        videoId: String,
        skipClients: Set<String>,
        noLogIn: Boolean,
        preferredAudioLanguage: String?,
        laneNotes: MutableList<String>,
    ): Result<YouTube.PlayerClientResult>? {
        if (hedgeExtractor == null) {
            return safeCall(laneNotes, "primary") {
                primaryExtractor.resolveVideoStreams(
                    videoId = videoId,
                    skipClients = skipClients,
                    noLogIn = noLogIn,
                    preferredAudioLanguage = preferredAudioLanguage,
                )
            }
        }

        return coroutineScope {
            val primaryDeferred = CompletableDeferred<Result<YouTube.PlayerClientResult>>()
            val hedgeDeferred = CompletableDeferred<Result<YouTube.PlayerClientResult>>()

            val primaryJob =
                launch {
                    val res =
                        safeCall(laneNotes, "primary") {
                            primaryExtractor.resolveVideoStreams(
                                videoId = videoId,
                                skipClients = skipClients,
                                noLogIn = noLogIn,
                                preferredAudioLanguage = preferredAudioLanguage,
                            )
                        }
                    primaryDeferred.complete(res)
                }

            val hedgeJob =
                launch {
                    // Start hedge after hedgeDelayMs, or immediately if primary finishes failing early.
                    val startImmediately =
                        select {
                            primaryDeferred.onAwait { it.isFailure }
                            launchTimer(hedgeDelayMs).onJoin { false }
                        }
                    if (!startImmediately && primaryDeferred.isCompleted && primaryDeferred.getCompleted().isSuccess) {
                        return@launch
                    }
                    val res =
                        safeCall(laneNotes, "visionos_hedge") {
                            hedgeExtractor.resolveVideoStreams(
                                videoId = videoId,
                                skipClients = skipClients,
                                noLogIn = noLogIn,
                                preferredAudioLanguage = preferredAudioLanguage,
                            )
                        }
                    hedgeDeferred.complete(res)
                }

            val firstWinner =
                select<Result<YouTube.PlayerClientResult>?> {
                    primaryDeferred.onAwait { primaryResult ->
                        if (primaryResult.isSuccess) {
                            hedgeJob.cancel()
                            primaryResult
                        } else {
                            null
                        }
                    }
                    hedgeDeferred.onAwait { hedgeResult ->
                        if (hedgeResult.isSuccess) {
                            primaryJob.cancel()
                            hedgeResult
                        } else {
                            null
                        }
                    }
                }
            if (firstWinner != null) {
                return@coroutineScope firstWinner
            }

            // First finished lane failed; await the sibling lane before returning failure.
            val primaryRes = if (primaryDeferred.isCompleted) primaryDeferred.getCompleted() else primaryDeferred.await()
            if (primaryRes.isSuccess) {
                hedgeJob.cancel()
                return@coroutineScope primaryRes
            }
            val hedgeRes = if (hedgeDeferred.isCompleted) hedgeDeferred.getCompleted() else hedgeDeferred.await()
            if (hedgeRes.isSuccess) {
                primaryJob.cancel()
                return@coroutineScope hedgeRes
            }
            primaryRes
        }
    }

    private suspend inline fun safeCall(
        laneNotes: MutableList<String>,
        laneName: String,
        block: () -> Result<YouTube.PlayerClientResult>,
    ): Result<YouTube.PlayerClientResult> {
        val t0 = Clock.System.now().toEpochMilliseconds()
        return try {
            val res = block()
            val dt = (Clock.System.now().toEpochMilliseconds() - t0).coerceAtLeast(0L)
            if (res.isSuccess) {
                laneNotes += "$laneName=OK(${res.getOrNull()?.client?.clientName},${dt}ms)"
            } else {
                val err = res.exceptionOrNull()?.message?.take(80).orEmpty()
                laneNotes += "$laneName=ERR($dt ms:$err)"
            }
            res
        } catch (e: CancellationException) {
            laneNotes += "$laneName=CANCELLED"
            throw e
        } catch (t: Throwable) {
            val dt = (Clock.System.now().toEpochMilliseconds() - t0).coerceAtLeast(0L)
            laneNotes += "$laneName=THROW(${t::class.simpleName},${dt}ms)"
            Result.failure(t)
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.launchTimer(durationMs: Long) =
        launch {
            delay(durationMs)
        }

    companion object {
        private const val TAG = "HedgedVideoExtractor"
        const val VISIONOS_HEDGE_DELAY_MS = 2_500L
        const val DEFAULT_COOLDOWN_MS = 120_000L
    }
}
