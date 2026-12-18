package com.maxrave.media3.exoplayer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.maxrave.logger.Logger

private const val FOCUS_TAG = "AudioFocusCoordinator"

/**
 * Platform abstraction over [AudioManager] audio focus requests so focus policy
 * can be unit-tested in pure JVM without Android framework mocks.
 */
internal interface AudioFocusGate {
    val hasAudioFocus: Boolean

    fun requestFocus(): Boolean

    fun abandonFocus()
}

/** Actions returned by [AudioFocusCoordinator.onFocusChange] for the adapter to execute. */
internal enum class AudioFocusAction {
    NONE,
    GAIN_NO_RESUME,
    GAIN_AND_RESUME,
    PAUSE_TRANSIENT,
    PAUSE_PERMANENT,
    DUCK,
}

/**
 * Centralizes manual session-scoped audio focus state transitions:
 * - Explicit user `pause()`, `stop()`, and `release()` synchronously abandon focus.
 * - `AUDIOFOCUS_LOSS_TRANSIENT` pauses without abandoning focus and remembers [resumeOnFocusGain].
 * - `AUDIOFOCUS_LOSS` synchronously abandons focus and clears [resumeOnFocusGain].
 */
internal class AudioFocusCoordinator(
    private val gate: AudioFocusGate,
) {
    @Volatile
    var resumeOnFocusGain: Boolean = false
        private set

    val hasAudioFocus: Boolean
        get() = gate.hasAudioFocus

    fun onPlayRequested(): Boolean = gate.requestFocus()

    fun onUserPause() {
        resumeOnFocusGain = false
        gate.abandonFocus()
    }

    fun onStopOrRelease() {
        resumeOnFocusGain = false
        gate.abandonFocus()
    }

    fun onFocusChange(
        focusChange: Int,
        isCurrentlyPlaying: Boolean,
    ): AudioFocusAction =
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    AudioFocusAction.GAIN_AND_RESUME
                } else {
                    AudioFocusAction.GAIN_NO_RESUME
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                gate.abandonFocus()
                AudioFocusAction.PAUSE_PERMANENT
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = isCurrentlyPlaying
                AudioFocusAction.PAUSE_TRANSIENT
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                AudioFocusAction.DUCK
            }

            else -> {
                AudioFocusAction.NONE
            }
        }
}

/**
 * Android [AudioManager] implementation of [AudioFocusGate] holding a single
 * [AudioFocusRequest] across ExoPlayer swaps.
 */
internal class AndroidAudioFocusGate(
    private val context: Context,
    private val onFocusChangeListener: AudioManager.OnAudioFocusChangeListener,
) : AudioFocusGate {
    private val audioManager: AudioManager? by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    @Volatile
    override var hasAudioFocus: Boolean = false
        private set

    private val audioFocusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            ).setOnAudioFocusChangeListener(onFocusChangeListener)
            .setWillPauseWhenDucked(false)
            .build()
    }

    override fun requestFocus(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        val granted = am.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        Logger.d(FOCUS_TAG, "requestAudioFocus -> granted=$granted")
        return granted
    }

    override fun abandonFocus() {
        val am = audioManager ?: run {
            hasAudioFocus = false
            return
        }
        if (!hasAudioFocus) return
        am.abandonAudioFocusRequest(audioFocusRequest)
        hasAudioFocus = false
        Logger.d(FOCUS_TAG, "abandonAudioFocus")
    }
}
