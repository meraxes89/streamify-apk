package com.streamify.wrapped.audio

import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.repository.StreamRepository
import com.streamify.wrapped.WrappedAudioCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [MainPlaybackBridge] backed by Streamify's [MediaPlayerHandler].
 */
class MediaHandlerPlaybackBridge(
    private val mediaPlayerHandler: MediaPlayerHandler,
    private val arbiter: PlaybackCommandArbiter? = null,
) : MainPlaybackBridge {
    override fun isPlaying(): Boolean = mediaPlayerHandler.controlState.value.isPlaying

    override fun onSessionEntered() {
        arbiter?.dispatch(
            CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.AcquireLease(PlaybackLease.WRAPPED_SOUNDTRACK)),
        )
    }

    override fun onSessionExited() {
        arbiter?.dispatch(
            CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.ReleaseLease(PlaybackLease.WRAPPED_SOUNDTRACK)),
        )
    }

    override suspend fun pause() {
        if (!mediaPlayerHandler.controlState.value.isPlaying) return
        val allowed =
            arbiter == null ||
                arbiter.dispatch(CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.Pause)) is CommandResult.Accepted
        if (allowed) {
            mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause)
        }
    }

    override suspend fun resume() {
        if (mediaPlayerHandler.controlState.value.isPlaying) return
        val allowed =
            arbiter == null ||
                arbiter.dispatch(CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.Play)) is CommandResult.Accepted
        if (allowed) {
            mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause)
        }
    }
}

/**
 * Pure `commonMain` coordinator for [WrappedSoundtrackEngine]:
 * - Snapshots & pauses main player on entry; restores deterministically on exit.
 * - Crossfades between two ephemeral slots (0 and 1) without polluting telemetry or history.
 * - Prefetches at most `current + 1` cue and degrades silently on offline / 403 / timeout.
 */
class WrappedSoundtrackCoordinator(
    private val backend: WrappedSoundtrackBackend,
    private val mainPlayback: MainPlaybackBridge,
    private val resolveStreamUrl: suspend (videoId: String) -> String?,
) : WrappedSoundtrackEngine {

    private val _isMuted = MutableStateFlow(false)
    override val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _activeCueId = MutableStateFlow<String?>(null)
    override val activeCueId: StateFlow<String?> = _activeCueId.asStateFlow()

    private val _isSessionActive = MutableStateFlow(false)
    override val isSessionActive: StateFlow<Boolean> = _isSessionActive.asStateFlow()

    private val sessionMutex = Mutex()
    private val resolvedUrlCache = LinkedHashMap<String, String>()
    private var sessionScope: CoroutineScope? = null
    private var cueJob: Job? = null
    private var cycleJob: Job? = null
    private var prefetchJob: Job? = null

    private var wasMainPlaying = false
    private var userExplicitlyMuted = false
    private var activeSlot = 0
    private var activeVideoId: String? = null

    override suspend fun enterWrappedSession() {
        sessionMutex.withLock {
            if (_isSessionActive.value) return
            mainPlayback.onSessionEntered()
            wasMainPlaying = mainPlayback.isPlaying()
            if (wasMainPlaying) {
                runCatching { mainPlayback.pause() }
            }
            userExplicitlyMuted = false
            _isMuted.value = false
            sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            backend.requestTransientFocus {
                sessionScope?.launch { onAppBackground() }
            }
            _isSessionActive.value = true
        }
    }

    override suspend fun playChapterCue(
        cue: WrappedAudioCue,
        crossfadeMs: Long,
    ) {
        if (!_isSessionActive.value) return
        if (activeVideoId == cue.videoId && _activeCueId.value == cue.chapterId) return

        cueJob?.cancel()
        val scope = sessionScope ?: return
        cueJob = scope.launch {
            val url = resolveCachedUrl(cue.videoId) ?: return@launch
            val nextSlot = 1 - activeSlot
            val targetGain = if (_isMuted.value) 0f else 1f
            val prepared = try {
                backend.prepareAndPlay(
                    slot = nextSlot,
                    streamUrl = url,
                    startOffsetMs = cue.startOffsetMs,
                    initialVolume = if (crossfadeMs > 0L) 0f else targetGain,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!prepared) return@launch

            val oldSlot = activeSlot
            activeSlot = nextSlot
            activeVideoId = cue.videoId
            _activeCueId.value = cue.chapterId

            if (crossfadeMs > 0L && !_isMuted.value) {
                val steps = CROSSFADE_STEPS
                val stepDelay = (crossfadeMs / steps).coerceAtLeast(16L)
                for (step in 1..steps) {
                    val t = step.toFloat() / steps.toFloat()
                    backend.setVolume(nextSlot, t * targetGain)
                    backend.setVolume(oldSlot, (1f - t) * targetGain)
                    delay(stepDelay)
                }
            } else {
                backend.setVolume(nextSlot, targetGain)
            }
            backend.stopSlot(oldSlot)
        }
        cueJob?.join()
    }

    override suspend fun prefetchNextCue(cue: WrappedAudioCue?) {
        if (cue == null || !_isSessionActive.value) return
        prefetchJob?.cancel()
        val scope = sessionScope ?: return
        prefetchJob = scope.launch {
            resolveCachedUrl(cue.videoId)
        }
    }

    override suspend fun startDesktopExcerptCycle(cues: List<WrappedAudioCue>) {
        if (!_isSessionActive.value || cues.isEmpty()) return
        cycleJob?.cancel()
        val scope = sessionScope ?: return
        val topCues = cues.distinctBy { it.videoId }.take(MAX_DESKTOP_EXCERPT_CUES)
        if (topCues.isEmpty()) return

        cycleJob = scope.launch {
            var idx = 0
            while (_isSessionActive.value) {
                val cue = topCues[idx % topCues.size]
                playChapterCue(cue, crossfadeMs = WrappedSoundtrackEngine.DEFAULT_CROSSFADE_MS)
                delay(cue.excerptDurationMs.coerceAtLeast(5_000L))
                idx++
            }
        }
    }

    override fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        if (muted) userExplicitlyMuted = true
        sessionScope?.launch {
            backend.setVolume(activeSlot, if (muted) 0f else 1f)
        }
    }

    override suspend fun onAppBackground() {
        cueJob?.cancel()
        cycleJob?.cancel()
        runCatching { backend.pauseAll() }
    }

    override suspend fun exitWrappedSession() {
        sessionMutex.withLock {
            if (!_isSessionActive.value) return
            _isSessionActive.value = false
            cueJob?.cancel()
            cycleJob?.cancel()
            prefetchJob?.cancel()

            if (!_isMuted.value) {
                val steps = 6
                val stepDelay = WrappedSoundtrackEngine.EXIT_FADEOUT_MS / steps
                for (step in 1..steps) {
                    val gain = 1f - (step.toFloat() / steps.toFloat())
                    runCatching { backend.setVolume(activeSlot, gain) }
                    delay(stepDelay)
                }
            }

            runCatching { backend.releaseAll() }
            runCatching { backend.abandonFocus() }
            runCatching { backend.purgeCache() }

            sessionScope?.cancel()
            sessionScope = null
            resolvedUrlCache.clear()
            activeVideoId = null
            _activeCueId.value = null

            if (wasMainPlaying && !userExplicitlyMuted) {
                runCatching { mainPlayback.resume() }
            }
            wasMainPlaying = false
            mainPlayback.onSessionExited()
        }
    }

    private suspend fun resolveCachedUrl(videoId: String): String? {
        resolvedUrlCache[videoId]?.let { return it }
        val resolved = try {
            withTimeoutOrNull(STREAM_RESOLVE_TIMEOUT_MS) {
                resolveStreamUrl(videoId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (!resolved.isNullOrBlank()) {
            resolvedUrlCache[videoId] = resolved
        }
        return resolved
    }

    companion object {
        private const val CROSSFADE_STEPS = 10
        private const val MAX_DESKTOP_EXCERPT_CUES = 4
        private const val STREAM_RESOLVE_TIMEOUT_MS = 6_000L

        fun createDefault(
            mediaPlayerHandler: MediaPlayerHandler,
            streamRepository: StreamRepository,
            dataStoreManager: DataStoreManager,
            arbiter: PlaybackCommandArbiter? = null,
        ): WrappedSoundtrackCoordinator = WrappedSoundtrackCoordinator(
            backend = createWrappedSoundtrackBackend(),
            mainPlayback = MediaHandlerPlaybackBridge(mediaPlayerHandler, arbiter),
            resolveStreamUrl = { videoId ->
                streamRepository
                    .getStream(
                        dataStoreManager = dataStoreManager,
                        videoId = videoId,
                        isDownloading = false,
                        isVideo = false,
                    ).firstOrNull()
            },
        )
    }
}
