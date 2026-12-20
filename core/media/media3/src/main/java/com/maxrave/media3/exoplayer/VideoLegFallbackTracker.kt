package com.maxrave.media3.exoplayer

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory TTL tracker for tracks whose video leg failed (e.g. HTTP 403, expired
 * cipher, unsupported codec) so single-player fallback switches to cached audio
 * without retrying the broken video leg in a tight loop.
 */
internal class VideoLegFallbackTracker(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val failedUntilMs = ConcurrentHashMap<String, Long>()

    fun markUnreachable(trackId: String) {
        if (trackId.isBlank()) return
        failedUntilMs[trackId] = nowMs() + ttlMs
    }

    fun isUnreachable(trackId: String): Boolean {
        val expiresAt = failedUntilMs[trackId] ?: return false
        return if (nowMs() < expiresAt) {
            true
        } else {
            failedUntilMs.remove(trackId, expiresAt)
            false
        }
    }

    fun clear() {
        failedUntilMs.clear()
    }

    companion object {
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L
    }
}
