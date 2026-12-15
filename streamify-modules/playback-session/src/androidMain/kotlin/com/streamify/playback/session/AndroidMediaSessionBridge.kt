package com.streamify.playback.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.streamify.playback.session.bridge.AudioFocusState
import com.streamify.playback.session.bridge.BridgeContext
import com.streamify.playback.session.bridge.MediaSessionBridge
import com.streamify.playback.session.bridge.MediaSystemEvent
import com.streamify.playback.session.bridge.MediaTransportCommand
import com.streamify.playback.session.queue.RepeatMode

/**
 * The Android half of the S06 media-session bridge (RFC-009 Phase 2B, issue
 * #657 deliverable 1): it owns the framework objects — an [AudioFocusRequest]
 * with a media-content [AudioAttributes], the `ACTION_AUDIO_BECOMING_NOISY`
 * receiver (Bluetooth disconnect / headphone unplug), and the entry points the
 * `MediaSession` shell calls for transport commands and notification artwork —
 * and forwards everything as [MediaSystemEvent]s into the pure [MediaSessionBridge],
 * which maps them onto `PlaybackEngine` intents and `QueueOrchestrator` operations.
 *
 * Mode ownership:
 *  - **FSM_V2** — the slot driver's players disable ExoPlayer's built-in audio
 *    focus handling; this class is the one requesting focus.
 *  - **LEGACY / Shadow Mode** — `CrossfadeExoPlayerAdapter` keeps its internal
 *    focus handling; this class still observes the same framework events and
 *    feeds them to the shadow engine (read-only), so Shadow Mode sees the
 *    attention behaviour the FSM would have applied.
 */
class AndroidMediaSessionBridge(
    private val context: Context,
    private val bridge: MediaSessionBridge,
    /** Live playing state of whichever engine is active — evaluated per event. */
    private val isPlaying: () -> Boolean,
) {
    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var focusRequest: AudioFocusRequest? = null
    private var noisyRegistered = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val state =
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> AudioFocusState.GAINED
                AudioManager.AUDIOFOCUS_LOSS -> AudioFocusState.LOSS_PERMANENT
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusState.LOSS_TRANSIENT
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusState.LOSS_TRANSIENT_CAN_DUCK
                else -> null
            }
        state?.let { emit(MediaSystemEvent.AudioFocusChanged(it)) }
    }

    private val noisyReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                receiverContext: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    emit(MediaSystemEvent.AudioBecomingNoisy)
                }
            }
        }

    /** Request media audio focus and start observing noisy-output events. Idempotent. */
    fun start() {
        if (focusRequest == null) {
            val request =
                AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(mediaAudioAttributes)
                    // Ducking is an engine-level gain decision (EngineIntent.Duck), not a
                    // driver pause: we must hear the CAN_DUCK loss to apply it.
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
            audioManager.requestAudioFocus(request)
            focusRequest = request
        }
        if (!noisyRegistered) {
            context.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyRegistered = true
        }
    }

    /** Abandon focus and stop observing. Safe to call repeatedly. */
    fun stop() {
        focusRequest?.let {
            audioManager.abandonAudioFocusRequest(it)
            focusRequest = null
        }
        if (noisyRegistered) {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            noisyRegistered = false
        }
        bridge.resetFocusState()
    }

    // ── MediaSession transport command entry points ──

    fun onTransportCommand(command: MediaTransportCommand) {
        emit(MediaSystemEvent.TransportCommand(command))
    }

    fun onSeekRequested(positionMs: Long) {
        emit(MediaSystemEvent.PositionSeekRequested(positionMs))
    }

    fun onShuffleModeRequested(enabled: Boolean) {
        emit(MediaSystemEvent.ShuffleModeRequested(enabled))
    }

    fun onRepeatModeRequested(mode: RepeatMode) {
        emit(MediaSystemEvent.RepeatModeRequested(mode))
    }

    // ── Notification / session artwork ──

    fun requestArtwork(
        mediaId: String,
        widthPx: Int,
        heightPx: Int,
    ) {
        emit(MediaSystemEvent.ArtworkRequested(mediaId, widthPx, heightPx))
    }

    private fun emit(event: MediaSystemEvent) {
        bridge.onSystemEvent(event, BridgeContext(isPlaying = isPlaying()))
    }

    private companion object {
        /** The one focus/audio-attributes flavour a music player requests. */
        val mediaAudioAttributes: AudioAttributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
    }
}
