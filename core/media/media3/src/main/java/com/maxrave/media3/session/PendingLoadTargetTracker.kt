package com.maxrave.media3.session

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class PendingLoadTarget(
    val epoch: Long,
    val startPositionMs: Long,
    val playWhenReady: Boolean,
)

/**
 * Epoch-fenced coalescing target for async `setMediaItem(item, startPositionMs, playWhenReady)`.
 * If `seekTo` or `play`/`pause` arrives while the stream URL is still resolving, it updates the
 * active target in place so playback starts at the latest position and intent without resetting to 0.
 */
internal class PendingLoadTargetTracker {
    private val epochCounter = AtomicLong(0L)
    private val current = AtomicReference<PendingLoadTarget?>(null)

    fun begin(
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Long {
        val epoch = epochCounter.incrementAndGet()
        current.set(
            PendingLoadTarget(
                epoch = epoch,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                playWhenReady = playWhenReady,
            ),
        )
        return epoch
    }

    fun updateStartPosition(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        while (true) {
            val prev = current.get() ?: return
            val next = prev.copy(startPositionMs = clamped)
            if (current.compareAndSet(prev, next)) return
        }
    }

    fun updatePlayWhenReady(playWhenReady: Boolean) {
        while (true) {
            val prev = current.get() ?: return
            val next = prev.copy(playWhenReady = playWhenReady)
            if (current.compareAndSet(prev, next)) return
        }
    }

    /**
     * Returns the coalesced target iff [epoch] is still the latest load epoch, WITHOUT
     * clearing it so mid-resolve `seekTo` / `play` / `pause` updates keep coalescing.
     */
    fun peekIfCurrent(epoch: Long): PendingLoadTarget? {
        val prev = current.get() ?: return null
        return if (prev.epoch == epoch) prev else null
    }

    /**
     * Clears the active target iff [epoch] is still the latest load epoch.
     */
    fun clearIfCurrent(epoch: Long) {
        while (true) {
            val prev = current.get() ?: return
            if (prev.epoch != epoch) return
            if (current.compareAndSet(prev, null)) return
        }
    }

    /**
     * Returns and clears the coalesced target iff [epoch] is still the latest load epoch.
     */
    fun consumeIfCurrent(epoch: Long): PendingLoadTarget? {
        while (true) {
            val prev = current.get() ?: return null
            if (prev.epoch != epoch) return null
            if (current.compareAndSet(prev, null)) return prev
        }
    }

    fun clear() {
        current.set(null)
    }
}
