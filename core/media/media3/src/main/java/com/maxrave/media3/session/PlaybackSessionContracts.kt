package com.maxrave.media3.session

import com.maxrave.domain.data.player.GenericCommandButton
import kotlinx.coroutines.CoroutineScope

/**
 * Terminal lifecycle state machine for a service-owned playback session generation.
 * Transitions are strictly monotonic: CREATED -> ACTIVE -> RELEASING -> RELEASED.
 */
enum class SessionLifecycle {
    CREATED,
    ACTIVE,
    RELEASING,
    RELEASED,
}

/** Reason a playback session generation entered teardown. */
enum class ReleaseReason {
    TASK_REMOVED,
    SERVICE_DESTROYED,
    EXPLICIT_STOP,
    SESSION_REPLACED,
}

/** Session-bound callback for updating notification command buttons without overwriting handler vars. */
fun interface NotificationInvalidator {
    fun invalidate(buttons: List<GenericCommandButton>)
}

/** Public handle exposing the active generation's identity, lifecycle, and scope. */
interface PlaybackSessionHandle {
    val generation: Long
    val lifecycle: SessionLifecycle
    val sessionScope: CoroutineScope
    val notificationInvalidator: NotificationInvalidator?
        get() = null
}

/**
 * Narrow unidirectional bridge implemented by `MediaServiceHandlerImpl` (`core/data` androidMain)
 * and resolved by `SimpleMediaService` (`core/media/media3`) via Koin.
 */
interface PlaybackSessionHost {
    /** Called synchronously on Main Looper after `PlaybackSession` enters ACTIVE. */
    fun attachSession(session: PlaybackSessionHandle)

    /**
     * Called synchronously on Main Looper during RELEASING while adapter position,
     * metadata, and audioSessionId are still readable — BEFORE players or MediaSession
     * are released.
     */
    fun onSessionReleasing(
        generation: Long,
        reason: ReleaseReason,
    )

    /**
     * Generation-fenced CAS detach. MUST be a no-op if `activeGeneration != expectedGeneration`.
     */
    fun detachSession(expectedGeneration: Long)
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
