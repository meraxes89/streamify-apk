package com.maxrave.data.mediaservice.coordinators

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.logger.Logger
import kotlinx.coroutines.Job

/**
 * Owns Android `LoudnessEnhancer` handles, system equalizer session intents, and
 * effects/sleep-timer jobs extracted from `MediaServiceHandlerImpl` (S06 Part 2 PR 5).
 */
internal class AudioEffectsCoordinator(
    private val context: Context,
) {
    var loudnessEnhancer: LoudnessEnhancer? = null
    var secondLoudnessEnhancer: LoudnessEnhancer? = null
    var volumeNormalizationJob: Job? = null
    var sleepTimerJob: Job? = null

    fun sendOpenEqualizerIntent(
        isRemote: Boolean,
        audioSessionId: Int,
    ) {
        // No local audio session to expose to an equalizer while casting (or before one exists).
        if (isRemote || audioSessionId == PlayerConstants.AUDIO_SESSION_ID_UNSET) return
        context.sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    fun sendCloseEqualizerIntent(
        isRemote: Boolean,
        audioSessionId: Int,
    ) {
        if (isRemote || audioSessionId == PlayerConstants.AUDIO_SESSION_ID_UNSET) return
        context.sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                // Mandatory per AudioEffect's javadoc: AOSP's MusicFX returns early on a null
                // package and closes sessions by package.
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            },
        )
    }

    fun releaseEffects() {
        runCatching {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        }.onFailure { e ->
            Logger.e("ServiceHandler", "Error releasing loudnessEnhancer: ${e.message}")
        }
        loudnessEnhancer = null

        runCatching {
            secondLoudnessEnhancer?.enabled = false
            secondLoudnessEnhancer?.release()
        }.onFailure { e ->
            Logger.e("ServiceHandler", "Error releasing secondLoudnessEnhancer: ${e.message}")
        }
        secondLoudnessEnhancer = null
    }

    fun cancelJobs() {
        volumeNormalizationJob?.cancel()
        volumeNormalizationJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }
}
