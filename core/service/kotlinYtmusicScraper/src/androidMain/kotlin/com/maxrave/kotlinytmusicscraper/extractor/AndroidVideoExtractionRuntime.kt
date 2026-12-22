package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single Koin-managed Android video extraction runtime.
 *
 * Owns one [InnerTubeXVideoExtractor] instance (sharing the app's DI `OkHttpClient`,
 * disk `playerCacheDir`, and persistent `PlayerConfigCacheStore`), one canonical
 * [VisitorDataSession], and an optional lazy [PoTokenProvider].
 */
class AndroidVideoExtractionRuntime(
    val extractor: InnerTubeXVideoExtractor,
    val visitorData: VisitorDataSession,
    val poTokenProvider: PoTokenProvider? = null,
    private val ioScope: CoroutineScope,
) : Closeable {
    private val prewarmed = AtomicBoolean(false)

    /** Schedules one non-blocking prewarm on [ioScope] after [delayMs]. */
    fun schedulePrewarm(delayMs: Long = DEFAULT_PREWARM_DELAY_MS) {
        if (!prewarmed.compareAndSet(false, true)) return
        ioScope.launch {
            delay(delayMs)
            try {
                visitorData.ensureVisitorData()
                extractor.prewarm()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.w(TAG, "InnerTubeX prewarm failed: ${t.message}")
            }
        }
    }

    /** Returns a 2-tier extractor: Tier 1 ([extractor]) -> Tier 2 ([fallbackExtractor]). */
    fun createTieredExtractor(fallbackExtractor: VideoStreamExtractor): VideoStreamExtractor =
        TieredVideoStreamExtractor(
            primary = extractor,
            fallback = fallbackExtractor,
        )

    override fun close() {
        (poTokenProvider as? Closeable)?.close()
    }

    companion object {
        private const val TAG = "AndroidVideoRuntime"
        const val DEFAULT_PREWARM_DELAY_MS = 2_000L
    }
}

/** Minimal 2-tier video extraction pipeline with zero duplicate InnerTubeX instances. */
class TieredVideoStreamExtractor(
    private val primary: VideoStreamExtractor,
    private val fallback: VideoStreamExtractor,
) : VideoStreamExtractor {
    override suspend fun resolveVideoStreams(
        videoId: String,
        skipClients: Set<String>,
        noLogIn: Boolean,
        preferredAudioLanguage: String?,
    ): Result<YouTube.PlayerClientResult> {
        val primaryResult =
            try {
                primary.resolveVideoStreams(
                    videoId = videoId,
                    skipClients = skipClients,
                    noLogIn = noLogIn,
                    preferredAudioLanguage = preferredAudioLanguage,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        if (primaryResult.isSuccess) return primaryResult
        return fallback.resolveVideoStreams(
            videoId = videoId,
            skipClients = skipClients,
            noLogIn = noLogIn,
            preferredAudioLanguage = preferredAudioLanguage,
        )
    }

    override suspend fun onVideoRefused(
        videoId: String,
        profileId: String?,
    ) {
        primary.onVideoRefused(videoId, profileId)
    }
}
