package com.maxrave.common

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Lightweight, allocation-free telemetry sink implemented by `composeApp` so `core/` player
 * handlers can forward raw playback callbacks without depending on `composeApp` or hosting
 * stateful tracking logic inside `core.patch`.
 */
interface PlaybackTelemetrySink {
    fun onTrackChanged(mediaId: String?, durationMs: Long)

    fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long)

    fun onTrackEnded(mediaId: String?, durationMs: Long)
}

@OptIn(ExperimentalAtomicApi::class)
object PlaybackTelemetryBridge {
    private sealed interface BufferedEvent {
        data class TrackChanged(val mediaId: String?, val durationMs: Long) : BufferedEvent
        data class IsPlayingChanged(val isPlaying: Boolean, val durationMs: Long) : BufferedEvent
        data class TrackEnded(val mediaId: String?, val durationMs: Long) : BufferedEvent
    }

    private const val MAX_BUFFERED_EVENTS = 64
    private val bufferLock = AtomicInt(0)
    private val pendingEvents = ArrayDeque<BufferedEvent>(MAX_BUFFERED_EVENTS)

    @Volatile
    private var sink: PlaybackTelemetrySink? = null

    /** True only once `composeApp`'s recorder is attached — prevents silent data loss on cold boot. */
    val externalAnalyticsActive: Boolean
        get() = sink != null

    fun attach(newSink: PlaybackTelemetrySink) {
        val drained = withLock {
            sink = newSink
            pendingEvents.toList().also { pendingEvents.clear() }
        }
        for (event in drained) {
            when (event) {
                is BufferedEvent.TrackChanged -> newSink.onTrackChanged(event.mediaId, event.durationMs)
                is BufferedEvent.IsPlayingChanged -> newSink.onIsPlayingChanged(event.isPlaying, event.durationMs)
                is BufferedEvent.TrackEnded -> newSink.onTrackEnded(event.mediaId, event.durationMs)
            }
        }
    }

    fun detach(expected: PlaybackTelemetrySink) {
        withLock {
            if (sink === expected) sink = null
        }
    }

    fun emitTrackChanged(mediaId: String?, durationMs: Long) {
        sink?.let { it.onTrackChanged(mediaId, durationMs); return }
        enqueue(BufferedEvent.TrackChanged(mediaId, durationMs))
    }

    fun emitIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {
        sink?.let { it.onIsPlayingChanged(isPlaying, durationMs); return }
        enqueue(BufferedEvent.IsPlayingChanged(isPlaying, durationMs))
    }

    fun emitTrackEnded(mediaId: String?, durationMs: Long) {
        sink?.let { it.onTrackEnded(mediaId, durationMs); return }
        enqueue(BufferedEvent.TrackEnded(mediaId, durationMs))
    }

    private fun enqueue(event: BufferedEvent) {
        val attached = withLock {
            val s = sink
            if (s != null) return@withLock s
            if (pendingEvents.size >= MAX_BUFFERED_EVENTS) pendingEvents.removeFirst()
            pendingEvents.addLast(event)
            null
        }
        if (attached != null) {
            when (event) {
                is BufferedEvent.TrackChanged -> attached.onTrackChanged(event.mediaId, event.durationMs)
                is BufferedEvent.IsPlayingChanged -> attached.onIsPlayingChanged(event.isPlaying, event.durationMs)
                is BufferedEvent.TrackEnded -> attached.onTrackEnded(event.mediaId, event.durationMs)
            }
        }
    }

    private inline fun <T> withLock(block: () -> T): T {
        while (!bufferLock.compareAndSet(0, 1)) { /* spin */ }
        try {
            return block()
        } finally {
            bufferLock.store(0)
        }
    }
}
