package com.streamify.wrapped.audio

import com.streamify.wrapped.WrappedAudioCue
import kotlinx.coroutines.flow.StateFlow

/**
 * Isolated ephemeral chapter soundtrack engine for Wrapped.
 *
 * Never writes to `AnalyticsRepository`, `HomeBrain`, `MonthlyTelemetryLedger`, or
 * `SimpleMediaService` history.
 */
interface WrappedSoundtrackEngine {
    val isMuted: StateFlow<Boolean>
    val activeCueId: StateFlow<String?>
    val isSessionActive: StateFlow<Boolean>

    suspend fun enterWrappedSession()

    suspend fun playChapterCue(
        cue: WrappedAudioCue,
        crossfadeMs: Long = DEFAULT_CROSSFADE_MS,
    )

    suspend fun prefetchNextCue(cue: WrappedAudioCue?)

    suspend fun startDesktopExcerptCycle(cues: List<WrappedAudioCue>)

    fun setMuted(muted: Boolean)

    suspend fun onAppBackground()

    suspend fun exitWrappedSession()

    companion object {
        const val DEFAULT_CROSSFADE_MS = 650L
        const val EXIT_FADEOUT_MS = 180L
        const val MAX_CACHE_BYTES = 32L * 1024 * 1024
        const val CACHE_DIR_NAME = "wrapped_audio"
    }
}

/**
 * Abstraction over main-player pause/resume so [WrappedSoundtrackCoordinator] stays testable
 * in `commonTest` without requiring a live `MediaPlayerHandler`.
 */
interface MainPlaybackBridge {
    fun isPlaying(): Boolean

    suspend fun pause()

    suspend fun resume()

    fun onSessionEntered() = Unit

    fun onSessionExited() = Unit
}

/**
 * Platform-specific ephemeral audio backend (dual ExoPlayer + 32 MiB SimpleCache on Android;
 * lightweight preview/no-op backend on other KMP targets).
 */
interface WrappedSoundtrackBackend {
    val cacheSizeBytes: Long

    suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean

    fun abandonFocus()

    suspend fun prepareAndPlay(
        slot: Int,
        streamUrl: String,
        startOffsetMs: Long,
        initialVolume: Float,
    ): Boolean

    suspend fun setVolume(slot: Int, volume: Float)

    suspend fun stopSlot(slot: Int)

    suspend fun pauseAll()

    suspend fun releaseAll()

    suspend fun purgeCache()
}

expect fun createWrappedSoundtrackBackend(): WrappedSoundtrackBackend

expect suspend fun sweepWrappedAudioOrphanCache()
