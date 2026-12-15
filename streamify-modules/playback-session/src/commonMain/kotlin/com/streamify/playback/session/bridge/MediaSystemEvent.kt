package com.streamify.playback.session.bridge

import com.streamify.playback.session.queue.RepeatMode

/**
 * The four `OnAudioFocusChangeListener` states that matter to playback, named
 * framework-agnostically so the mapping is unit-testable in `commonTest`.
 */
enum class AudioFocusState {
    /** Focus (re)gained: ducking stops, and playback resumes if a transient loss paused it. */
    GAINED,

    /** Short interruption (a call): pause, and auto-resume on the next [GAINED]. */
    LOSS_TRANSIENT,

    /** Short interruption that may duck instead of pausing (a notification beep). */
    LOSS_TRANSIENT_CAN_DUCK,

    /** Focus lost for good (another app owns the output): pause, never auto-resume. */
    LOSS_PERMANENT,
}

/** Transport commands a `MediaSession` can receive (media buttons + controller UI). */
enum class MediaTransportCommand {
    PLAY,
    PAUSE,
    PLAY_PAUSE,
    SKIP_NEXT,
    SKIP_PREVIOUS,
    STOP,
}

/**
 * Framework-agnostic system events the media-session bridge observes and maps
 * onto the pure playback world (`PlaybackEngine` intents + `QueueOrchestrator`
 * operations). The Android shell ([com.streamify.playback.session] `androidMain`)
 * produces these from `AudioFocusRequest` changes, `ACTION_AUDIO_BECOMING_NOISY`,
 * `MediaSession` transport commands and notification artwork requests.
 */
sealed interface MediaSystemEvent {
    data class AudioFocusChanged(
        val focus: AudioFocusState,
    ) : MediaSystemEvent

    /** `AudioManager.ACTION_AUDIO_BECOMING_NOISY` — headphones unplugged / BT dropped: pause. */
    data object AudioBecomingNoisy : MediaSystemEvent

    data class TransportCommand(
        val command: MediaTransportCommand,
    ) : MediaSystemEvent

    /** A seek target from the session UI / media buttons. */
    data class PositionSeekRequested(
        val positionMs: Long,
    ) : MediaSystemEvent

    data class ShuffleModeRequested(
        val enabled: Boolean,
    ) : MediaSystemEvent

    data class RepeatModeRequested(
        val mode: RepeatMode,
    ) : MediaSystemEvent

    /** Notification / MediaSession artwork should be (re)loaded for [mediaId]. */
    data class ArtworkRequested(
        val mediaId: String,
        val widthPx: Int,
        val heightPx: Int,
    ) : MediaSystemEvent
}
