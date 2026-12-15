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
    context: Context,
    private val bridge: MediaSessionBridge,
    /** Live playing state of whichever engine is active — evaluated per event. */
    private val isPlaying: () -> Boolean,
    /** Live armed state (buffering counts) — evaluated per event. */
    private val isPlayWhenReady: () -> Boolean = isPlaying,
    /** Live position for the SKIP_PREVIOUS >3 s restart convention. */
    private val positionMs: () -> Long = { 0L },
) {
    /** Application context only: a long-lived bridge must never retain an Activity. */
    private val appContext: Context = context.applicationContext

    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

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
        // Permanent loss drops our request: the next Play must re-request
        // instead of playing over whoever took focus.
        if (state == AudioFocusState.LOSS_PERMANENT) {
            focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            focusRequest = null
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

    /**
     * Starts observing noisy-output events. Idempotent. Focus is NOT requested
     * here: an eager request at idle steals focus from other apps (and would
     * duck them indefinitely) — focus is requested lazily by the first Play
     * transport command via [ensureFocus], and abandoned on user pause/stop
     * and permanent loss, mirroring the legacy per-play request lifecycle.
     */
    fun start() {
        if (!noisyRegistered) {
            appContext.registerReceiver(
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                Context.RECEIVER_NOT_EXPORTED,
            )
            noisyRegistered = true
        }
    }

    /**
     * Requests (or reuses) media audio focus. Returns false only when the
     * system refuses outright — the caller must then not start playback over
     * whoever holds focus. `REQUEST_DELAYED` counts as accepted: playback
     * starts and the listener will duck/pause when focus actually lands.
     */
    private fun ensureFocus(): Boolean {
        if (focusRequest != null) return true
        val request =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(mediaAudioAttributes)
                // Ducking is an engine-level gain decision (EngineIntent.Duck), not a
                // driver pause: we must hear the CAN_DUCK loss to apply it.
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
        val result = audioManager.requestAudioFocus(request)
        focusRequest =
            request.takeIf {
                result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                    result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
            }
        return focusRequest != null
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    /** Abandon focus and stop observing. Safe to call repeatedly. */
    fun stop() {
        abandonFocus()
        if (noisyRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            noisyRegistered = false
        }
        bridge.resetFocusState()
    }

    // ── MediaSession transport command entry points ──

    fun onTransportCommand(command: MediaTransportCommand) {
        // Play paths (re)request focus first and never play over a refusal;
        // pause/stop paths abandon after emitting (legacy per-play lifecycle).
        val willPlay =
            command == MediaTransportCommand.PLAY ||
                (command == MediaTransportCommand.PLAY_PAUSE && !isPlayWhenReady())
        if (willPlay && !ensureFocus()) return
        emit(MediaSystemEvent.TransportCommand(command))
        if (command == MediaTransportCommand.PAUSE || command == MediaTransportCommand.STOP) {
            abandonFocus()
        }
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
        bridge.onSystemEvent(
            event,
            BridgeContext(
                isPlaying = isPlaying(),
                playWhenReady = isPlayWhenReady(),
                positionMs = positionMs(),
            ),
        )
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
