package com.maxrave.media3.session

/**
 * Terminal lifecycle state machine for a service-owned playback session generation.
 * Transitions are strictly monotonic: CREATED -> ACTIVE -> RELEASING -> RELEASED.
 */
internal enum class SessionLifecycle {
    CREATED,
    ACTIVE,
    RELEASING,
    RELEASED,
}

/** Reason a playback session generation entered teardown. */
internal enum class ReleaseReason {
    TASK_REMOVED,
    SERVICE_DESTROYED,
    EXPLICIT_STOP,
    SESSION_REPLACED,
}

/** Fixed mixer slots for active and crossfade/transition players. */
internal enum class PlayerSlot {
    PRIMARY,
    SECONDARY,
}

/**
 * Wraps a single ExoPlayer instance (or pure-JVM fake in unit tests).
 * All calls must execute synchronously on the session's application looper (Main Thread).
 */
internal interface PlayerTransport {
    val slotId: String
    var playWhenReady: Boolean
    val playbackState: Int
    val currentPositionMs: Long

    fun setVolume(volume: Float)

    fun play()

    fun pause()

    fun stop()

    fun seekTo(positionMs: Long)

    fun release()
}

/** Creates [PlayerTransport] instances bound to a specific slot and shared audio session id. */
internal interface PlayerTransportFactory {
    fun create(
        slotId: String,
        audioSessionId: Int,
    ): PlayerTransport
}

/** Result of a synchronous system audio-focus request. */
internal enum class FocusGrant {
    GRANTED,
    DELAYED,
    FAILED,
}

/** Normalized audio-focus transitions delivered to the session focus controller. */
internal enum class FocusEvent {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK,
}

/**
 * Platform-independent seam over system audio focus so focus transitions and
 * crossfade/pause interactions can be verified in pure JVM tests.
 */
internal interface AudioFocusPort {
    fun requestFocus(listener: (FocusEvent) -> Unit): FocusGrant

    fun abandonFocus()
}

/** Injectable monotonic clock for deterministic JVM tests of timers and timeouts. */
internal interface PlaybackClock {
    fun monotonicMillis(): Long
}

/** Default JVM monotonic clock backed by [System.nanoTime]. */
internal object MonotonicPlaybackClock : PlaybackClock {
    override fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
}
