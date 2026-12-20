package com.maxrave.media3.video

import com.maxrave.common.StreamLeg
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Quality cap bucket used as part of the single-flight cache key. */
enum class VideoQualityCap {
    AUTO,
    HD_720,
    FHD_1080,
}

data class VideoStreamCacheKey(
    val assetId: String,
    val leg: StreamLeg = StreamLeg.VIDEO,
    val qualityCap: VideoQualityCap = VideoQualityCap.AUTO,
)

data class ResolvedVideoStream(
    val url: String,
    val mimeType: String? = null,
    val itag: Int? = null,
    val durationMs: Long? = null,
    val expiresAtElapsedMs: Long,
    val requestHeaders: Map<String, String> = emptyMap(),
)

/**
 * Single-flight URL cache and deduplicator for companion video extraction.
 *
 * - Coalesces concurrent callers for the same [VideoStreamCacheKey] onto one
 *   upstream request executed in an engine-owned [SupervisorJob] so cancelling
 *   an obsolete caller does not abort a shared in-flight extraction.
 * - Treats cached entries as valid until [expiryMarginMs] before expiry.
 * - Supports explicit [invalidate] for bounded 403/410 self-healing retries.
 */
class SingleFlightVideoResolver(
    parentScope: CoroutineScope,
    private val elapsedRealtimeMs: () -> Long,
    private val fetcher: suspend (VideoStreamCacheKey) -> ResolvedVideoStream?,
    private val expiryMarginMs: Long = DEFAULT_EXPIRY_MARGIN_MS,
) {
    private val resolverScope = CoroutineScope(parentScope.coroutineContext + SupervisorJob())
    private val mutex = Mutex()
    private val entries = HashMap<VideoStreamCacheKey, Entry>()

    private sealed interface Entry {
        data class Cached(
            val stream: ResolvedVideoStream,
        ) : Entry

        data class InFlight(
            val deferred: CompletableDeferred<Result<ResolvedVideoStream?>>,
        ) : Entry
    }

    suspend fun resolve(key: VideoStreamCacheKey): Result<ResolvedVideoStream?> {
        val deferred =
            mutex.withLock {
                val now = elapsedRealtimeMs()
                when (val existing = entries[key]) {
                    is Entry.Cached -> {
                        if (now < existing.stream.expiresAtElapsedMs - expiryMarginMs) {
                            return Result.success(existing.stream)
                        }
                        entries.remove(key)
                    }

                    is Entry.InFlight -> {
                        return@withLock existing.deferred
                    }

                    null -> {
                        Unit
                    }
                }
                val created = CompletableDeferred<Result<ResolvedVideoStream?>>()
                entries[key] = Entry.InFlight(created)
                resolverScope.launch {
                    val result =
                        try {
                            Result.success(fetcher(key))
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                    mutex.withLock {
                        val current = entries[key]
                        if (current is Entry.InFlight && current.deferred === created) {
                            val stream = result.getOrNull()
                            if (stream != null) {
                                entries[key] = Entry.Cached(stream)
                            } else {
                                entries.remove(key)
                            }
                        }
                    }
                    created.complete(result)
                }
                created
            }
        return deferred.await()
    }

    suspend fun invalidate(key: VideoStreamCacheKey) {
        mutex.withLock {
            if (entries[key] is Entry.Cached) {
                entries.remove(key)
            }
        }
    }

    suspend fun clear() {
        mutex.withLock {
            entries.clear()
        }
    }

    companion object {
        /** 5-minute safety margin against YouTube googlevideo URL expiration. */
        const val DEFAULT_EXPIRY_MARGIN_MS = 300_000L
    }
}