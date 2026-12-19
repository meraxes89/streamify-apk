package com.streamify.continuity.bridge

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.ConnectVisibility
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.common.MERGING_DATA_TYPE
import com.streamify.continuity.ConnectRole
import com.streamify.continuity.ConnectSessionCoordinator
import com.streamify.continuity.ConnectTransportPort
import com.streamify.continuity.ContinuityEffect
import com.streamify.continuity.HandoffClaimOutcome
import com.streamify.continuity.HardwarePlaybackSnapshot
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.continuity.queue.FractionalQueueEngine
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.RealtimeConnectionState
import com.streamify.supabase.realtime.RealtimeEvent
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.PlaybackHandoffDto
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Clock

/**
 * Composite publish deduplication key anchored on canonical `queueItemId` occurrence
 * rather than `trackId`, so back-to-back duplicate tracks always emit a transition.
 */
data class LocalPublishIdentityKey(
    val queueItemId: String,
    val trackId: String,
    val queueVersion: Long,
    val handoffEpoch: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val repeatMode: ConnectRepeatMode,
    val shuffleEnabled: Boolean,
    val playbackSpeed: Float,
)

/**
 * RAII guard encapsulating in-flight remote mutation ref-counting and deferred resync.
 * Guarantees `resyncPending` drains cleanly even on early return or exception, never
 * underflows across `reset()`, and fences stale callbacks via a generation counter.
 */
@OptIn(ExperimentalAtomicApi::class)
class RemoteMutationGate(
    private val onResyncNeeded: () -> Unit,
) {
    private val inFlight = AtomicInt(0)
    private val resyncPending = AtomicBoolean(false)
    private val generation = AtomicInt(0)

    val isActive: Boolean
        get() = inFlight.load() > 0

    fun markResyncPending() {
        resyncPending.store(true)
        if (inFlight.load() == 0 && resyncPending.compareAndSet(true, false)) {
            onResyncNeeded()
        }
    }

    /**
     * Bumps the generation and clears pending resync WITHOUT zeroing `inFlight`, so
     * unwinding coroutines after `stop()` / `cancel()` never underflow `inFlight` to `-1`.
     */
    fun reset() {
        generation.incrementAndFetch()
        resyncPending.store(false)
    }

    suspend inline fun <T> runGuarded(block: () -> T): T {
        val gen = begin()
        return try {
            block()
        } finally {
            end(gen)
        }
    }

    fun begin(): Int {
        inFlight.incrementAndFetch()
        return generation.load()
    }

    fun end(capturedGeneration: Int) {
        val remaining = inFlight.decrementAndFetch()
        check(remaining >= 0) { "RemoteMutationGate underflow ($remaining)" }
        if (remaining == 0 &&
            generation.load() == capturedGeneration &&
            resyncPending.compareAndSet(true, false)
        ) {
            onResyncNeeded()
        }
    }

    fun decrementAndMaybeDrain() {
        end(generation.load())
    }
}

/**
 * Asymmetric edge debouncer for buffering state transitions:
 * - `false -> true`: waits [enterDebounceMs] (200 ms) so brief seek/track-switch stalls don't spam.
 * - `true -> false`: cancels pending enter debounce and emits immediately (0 ms) to unfreeze controllers.
 */
class BufferingEdgeDebouncer(
    private val scope: CoroutineScope,
    private val enterDebounceMs: Long = BUFFERING_ENTER_DEBOUNCE_MS,
    private val onEdge: (isBuffering: Boolean) -> Unit,
) {
    private var lastReportedBuffering: Boolean = false
    private var pendingEnterJob: Job? = null

    fun onBufferingSample(isBuffering: Boolean) {
        if (isBuffering) {
            if (lastReportedBuffering || pendingEnterJob?.isActive == true) return
            pendingEnterJob = scope.launch {
                delay(enterDebounceMs)
                lastReportedBuffering = true
                onEdge(true)
            }
        } else {
            pendingEnterJob?.cancel()
            pendingEnterJob = null
            if (lastReportedBuffering) {
                lastReportedBuffering = false
                onEdge(false)
            }
        }
    }

    fun reset() {
        pendingEnterJob?.cancel()
        pendingEnterJob = null
        lastReportedBuffering = false
    }
}

data class ConnectOnlineDevice(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val isActiveSpeaker: Boolean = false,
)

/**
 * Lifecycle phase of a two-phase muted handoff pre-buffer.
 */
enum class PreBufferPhase {
    IDLE,
    RESOLVING_AND_SEEKING,
    READY_AT_TARGET,
    FAILED,
    CANCELLED,
}

/**
 * Epoch-fenced target descriptor for a handoff pre-buffer so cutover can join
 * an in-flight prepare instead of cancelling and discarding warm-up work.
 */
data class HandoffTarget(
    val handoffEpoch: Long,
    val queueItemId: String,
    val trackId: String,
    val initialTargetPosMs: Long,
)

/**
 * Pure readiness barrier predicate for two-phase handoff pre-buffering.
 * Requires matching occurrence ID, non-buffering `STATE_READY`, seek tolerance,
 * and minimum buffered lead (clamped to remaining track duration).
 */
fun isPreBufferReady(
    snapshot: HardwarePlaybackSnapshot,
    target: HandoffTarget,
    targetPosMs: Long,
    isStateReady: Boolean,
): Boolean {
    val itemMatches = if (target.queueItemId.isNotBlank() && snapshot.queueItemId.isNotBlank()) {
        snapshot.queueItemId == target.queueItemId
    } else {
        snapshot.trackId == target.trackId
    }
    if (!itemMatches) return false
    if (snapshot.isBuffering || !isStateReady) return false
    if (kotlin.math.abs(snapshot.positionMs - targetPosMs) > PREBUFFER_SEEK_TOLERANCE_MS) return false
    val minLeadMs = if (snapshot.durationMs > 0L) {
        minOf(PREBUFFER_MIN_LEAD_MS, (snapshot.durationMs - snapshot.positionMs).coerceAtLeast(0L))
    } else {
        PREBUFFER_MIN_LEAD_MS
    }
    return snapshot.bufferedPositionMs >= snapshot.positionMs + minLeadMs
}

/**
 * Two-phase pre-buffer handle for handoffs: silently resolves and buffers at volume 0,
 * then commits unmute + intra-buffer catch-up seek + play atomically.
 */
interface PreBufferHandle {
    val target: HandoffTarget? get() = null
    val phase: PreBufferPhase get() = PreBufferPhase.IDLE
    suspend fun awaitReady(timeoutMs: Long = 4_500L): Boolean
    suspend fun commitUnmuteAndPlay(adjustedPosMs: Long, targetVolumePct: Int)
    suspend fun abort()
}

/**
 * Explicit outcome of an idempotent `play()` command during handoff cutover.
 */
sealed interface PlayOutcome {
    data object Started : PlayOutcome
    data object DeferredWaitingForFocus : PlayOutcome
    data object DeniedAudioFocus : PlayOutcome
    data object RejectedEmptyQueue : PlayOutcome
    data object RejectedSessionInactive : PlayOutcome
}

/**
 * Seam over `core/`'s [MediaPlayerHandler] so `ConnectPlaybackBridge` stays testable
 * without Media3/libmpv runtimes and never edits `core/`.
 */
interface ConnectPlayerPort {
    suspend fun play()
    suspend fun pause()
    suspend fun playIdempotent(): PlayOutcome {
        play()
        return PlayOutcome.Started
    }
    suspend fun pauseIdempotent() {
        pause()
    }
    suspend fun seekTo(positionMs: Long)
    suspend fun skipNext()
    suspend fun skipPrev()
    suspend fun setVolumePercent(volumePct: Int)
    /**
     * Orthogonal epoch-fenced handoff mute gate. Must NEVER mutate persistent user volume.
     */
    suspend fun muteForHandoff(handoffEpoch: Long) = Unit
    suspend fun releaseHandoffMute(expectedEpoch: Long? = null) = Unit
    suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean)
    suspend fun loadTrackWithSummary(
        summary: ConnectQueueWindowItem,
        positionMs: Long,
        mutedPreBuffer: Boolean,
    ) {
        loadTrackAndPlay(summary.trackId, positionMs, mutedPreBuffer)
    }

    /**
     * Atomically wakes the playback service (if cold) and loads the track directly at
     * [startPositionMs] with [playWhenReady], eliminating the `setMediaItem` + `seekTo` race.
     */
    suspend fun loadTrackAtPositionForHandoff(
        trackId: String,
        summary: ConnectQueueWindowItem?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        if (summary != null) {
            loadTrackWithSummary(summary, startPositionMs, mutedPreBuffer = !playWhenReady)
        } else {
            loadTrackAndPlay(trackId, startPositionMs, mutedPreBuffer = !playWhenReady)
        }
        return true
    }
    suspend fun applyQueueCommand(cmd: ConnectCommand) = Unit
    suspend fun moveQueueItemAfter(trackId: String, afterTrackId: String?) = Unit
    suspend fun setShuffle(enabled: Boolean) = Unit
    suspend fun setRepeat(mode: ConnectRepeatMode) = Unit
    suspend fun startPreBuffer(
        trackId: String,
        summary: ConnectQueueWindowItem?,
        positionMs: Long,
    ): PreBufferHandle {
        if (summary != null) {
            loadTrackWithSummary(summary, positionMs, mutedPreBuffer = true)
        } else {
            loadTrackAndPlay(trackId, positionMs, mutedPreBuffer = true)
        }
        return object : PreBufferHandle {
            override suspend fun awaitReady(timeoutMs: Long): Boolean = true
            override suspend fun commitUnmuteAndPlay(adjustedPosMs: Long, targetVolumePct: Int) {
                releaseHandoffMute(null)
                seekTo(adjustedPosMs)
                play()
            }
            override suspend fun abort() {
                pause()
                releaseHandoffMute(null)
            }
        }
    }
    suspend fun clearLocalSession() = pause()
}

class MediaPlayerHandlerConnectPort(
    private val handler: MediaPlayerHandler,
    private val portScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val commandArbiter: PlaybackCommandArbiter? = null,
) : ConnectPlayerPort {
    private val txMutex = Mutex()
    private val portContext = portScope.coroutineContext.minusKey(Job)

    private inline fun dispatchConnect(
        command: PlaybackCommand,
        crossinline block: () -> Unit,
    ): Boolean {
        val arbiter = commandArbiter ?: return run { block(); true }
        return arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, command)) { block() } is CommandResult.Accepted
    }

    override suspend fun play() {
        playIdempotent()
    }

    override suspend fun pause() {
        pauseIdempotent()
    }

    override suspend fun playIdempotent(): PlayOutcome = txMutex.withLock {
        withContext(portContext) {
            if (handler.player.mediaItemCount == 0 && handler.queueData.value?.data?.listTracks.isNullOrEmpty()) {
                return@withContext PlayOutcome.RejectedEmptyQueue
            }
            val allowed = dispatchConnect(PlaybackCommand.Play) {
                handler.player.play()
            }
            if (allowed) PlayOutcome.Started else PlayOutcome.RejectedSessionInactive
        }
    }

    override suspend fun pauseIdempotent() = txMutex.withLock {
        withContext(portContext) {
            dispatchConnect(PlaybackCommand.Pause) {
                handler.player.pause()
            }
            Unit
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        txMutex.withLock {
            // Confined to Main/portContext: Media3 throws if touched off its application thread.
            withContext(portContext) {
                val target = positionMs.coerceAtLeast(0L)
                dispatchConnect(PlaybackCommand.SeekTo(target)) {
                    handler.player.seekTo(target)
                }
            }
        }
    }

    override suspend fun skipNext() = txMutex.withLock {
        withContext(portContext) {
            if (dispatchConnect(PlaybackCommand.SkipNext) {}) {
                handler.onPlayerEvent(PlayerEvent.Next)
            }
        }
    }

    override suspend fun skipPrev() = txMutex.withLock {
        withContext(portContext) {
            if (dispatchConnect(PlaybackCommand.SkipPrevious) {}) {
                handler.onPlayerEvent(PlayerEvent.Previous)
            }
        }
    }

    override suspend fun setVolumePercent(volumePct: Int) {
        txMutex.withLock {
            withContext(portContext) {
                val vol = volumePct.coerceIn(0, 100) / 100f
                dispatchConnect(PlaybackCommand.SetVolume(vol)) {
                    handler.player.volume = vol
                }
            }
        }
    }

    override suspend fun muteForHandoff(handoffEpoch: Long) {
        txMutex.withLock {
            withContext(portContext) {
                handler.player.muteForHandoff(handoffEpoch)
            }
        }
    }

    override suspend fun releaseHandoffMute(expectedEpoch: Long?) {
        txMutex.withLock {
            withContext(portContext) {
                handler.player.releaseHandoffMute(expectedEpoch)
            }
        }
    }

    override suspend fun setShuffle(enabled: Boolean) = txMutex.withLock {
        withContext(portContext) {
            if (handler.controlState.value.isShuffle != enabled &&
                dispatchConnect(PlaybackCommand.SetShuffleMode(enabled)) {}
            ) {
                handler.onPlayerEvent(PlayerEvent.Shuffle)
            }
        }
    }

    override suspend fun setRepeat(mode: ConnectRepeatMode) = txMutex.withLock {
        withContext(portContext) {
            val target = when (mode) {
                ConnectRepeatMode.OFF -> PlayerConstants.REPEAT_MODE_OFF
                ConnectRepeatMode.ALL -> PlayerConstants.REPEAT_MODE_ALL
                ConnectRepeatMode.ONE -> PlayerConstants.REPEAT_MODE_ONE
            }
            if (handler.player.repeatMode != target) {
                dispatchConnect(PlaybackCommand.SetRepeatMode(target)) {
                    handler.player.repeatMode = target
                }
            }
        }
    }

    override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
        loadTrackInternal(
            track = Track(
                album = null,
                artists = null,
                duration = null,
                durationSeconds = null,
                isAvailable = true,
                isExplicit = false,
                likeStatus = null,
                thumbnails = null,
                title = trackId,
                videoId = trackId,
                videoType = null,
                category = null,
                feedbackTokens = null,
                resultType = null,
            ),
            positionMs = positionMs,
            mutedPreBuffer = mutedPreBuffer,
        )
    }

    override suspend fun loadTrackWithSummary(
        summary: ConnectQueueWindowItem,
        positionMs: Long,
        mutedPreBuffer: Boolean,
    ) {
        loadTrackInternal(summary.toCatalogTrack(), positionMs, mutedPreBuffer)
    }

    override suspend fun applyQueueCommand(cmd: ConnectCommand) = txMutex.withLock {
        withContext(portContext) {
            when (cmd.type) {
                ConnectCommandType.QUEUE_INSERT -> {
                    val tracks = ArrayList(cmd.items.map { it.toCatalogTrack() })
                    if (tracks.isNotEmpty()) {
                        if (cmd.sortKey == com.streamify.continuity.router.PlaybackSurfaceRouter.QUEUE_INSERT_NEXT_MARKER) {
                            tracks.asReversed().forEach { handler.playNext(it) }
                        } else {
                            handler.loadMoreCatalog(tracks, isAddToQueue = true)
                        }
                    }
                }
                ConnectCommandType.QUEUE_DELETE -> {
                    val queue = handler.queueData.value?.data?.listTracks ?: return@withContext
                    val targetId = cmd.trackId ?: cmd.queueItemId ?: return@withContext
                    val idx = queue.indexOfFirst { it.videoId == targetId }
                    if (idx >= 0) {
                        dispatchConnect(PlaybackCommand.RemoveItem(idx)) {
                            handler.removeMediaItem(idx)
                        }
                    }
                }
                ConnectCommandType.SET_QUEUE -> {
                    val tracks = cmd.items.map { it.toCatalogTrack() }
                    val items = cmd.items.map { it.toGenericMediaItem() }
                    if (items.isNotEmpty()) {
                        val startIdx = cmd.trackId?.let { tid ->
                            cmd.items.indexOfFirst { it.trackId == tid }.takeIf { it >= 0 }
                        } ?: 0
                        dispatchConnect(PlaybackCommand.ReplaceQueue(items, startIdx, playWhenReady = true)) {
                            handler.clearMediaItems()
                            handler.setQueueData(
                                com.maxrave.domain.mediaservice.handler.QueueData.Data(
                                    listTracks = ArrayList(tracks),
                                    firstPlayedTrack = tracks.getOrNull(startIdx),
                                    playlistId = cmd.sourceId,
                                ),
                            )
                            handler.addMediaItemList(items)
                            handler.playMediaItemInMediaSource(startIdx)
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    override suspend fun moveQueueItemAfter(trackId: String, afterTrackId: String?) = txMutex.withLock {
        withContext(portContext) {
            val queue = handler.queueData.value?.data?.listTracks ?: return@withContext
            val fromIdx = queue.indexOfFirst { it.videoId == trackId }
            if (fromIdx < 0) return@withContext
            val targetIdx = if (afterTrackId == null) {
                0
            } else {
                val afterIdx = queue.indexOfFirst { it.videoId == afterTrackId }
                if (afterIdx < 0) return@withContext
                if (fromIdx < afterIdx) afterIdx else afterIdx + 1
            }.coerceIn(0, queue.lastIndex)
            var curIdx = fromIdx
            while (curIdx < targetIdx) {
                handler.moveItemDown(curIdx)
                curIdx++
            }
            while (curIdx > targetIdx) {
                handler.moveItemUp(curIdx)
                curIdx--
            }
        }
    }

    override suspend fun startPreBuffer(
        trackId: String,
        summary: ConnectQueueWindowItem?,
        positionMs: Long,
    ): PreBufferHandle {
        val targetPosMs = (positionMs + EXPECTED_HANDOFF_LEAD_MS).coerceAtLeast(0L)
        val prepareTarget = HandoffTarget(
            handoffEpoch = 0L,
            queueItemId = summary?.queueItemId ?: trackId,
            trackId = trackId,
            initialTargetPosMs = targetPosMs,
        )
        var currentPhase = PreBufferPhase.RESOLVING_AND_SEEKING
        val track = summary?.toCatalogTrack() ?: Track(
            album = null,
            artists = null,
            duration = null,
            durationSeconds = null,
            isAvailable = true,
            isExplicit = false,
            likeStatus = null,
            thumbnails = null,
            title = trackId,
            videoId = trackId,
            videoType = null,
            category = null,
            feedbackTokens = null,
            resultType = null,
        )
        loadTrackInternal(track, targetPosMs, mutedPreBuffer = true)

        return object : PreBufferHandle {
            override val target: HandoffTarget = prepareTarget
            override val phase: PreBufferPhase get() = currentPhase

            override suspend fun awaitReady(timeoutMs: Long): Boolean {
                // Poll bufferedPosition periodically so readiness completes promptly after STATE_READY
                // even when no further simpleMediaState/nowPlayingState emissions arrive.
                val ready = withTimeoutOrNull(timeoutMs) {
                    while (isActive) {
                        val nowPlaying = handler.nowPlayingState.value
                        val mediaState = handler.simpleMediaState.value
                        val activeTrackId = nowPlaying.songEntity?.videoId ?: nowPlaying.mediaItem?.mediaId ?: ""
                        val isBuffering = handler.player.playbackState == PlayerConstants.STATE_BUFFERING ||
                            mediaState is SimpleMediaState.Buffering ||
                            mediaState is SimpleMediaState.Loading
                        val isStateReady = handler.player.playbackState == PlayerConstants.STATE_READY &&
                            mediaState !is SimpleMediaState.Loading
                        val snapshot = HardwarePlaybackSnapshot(
                            queueItemId = if (activeTrackId == trackId) prepareTarget.queueItemId else "",
                            trackId = activeTrackId,
                            queueVersion = 0L,
                            positionMs = handler.getProgress().coerceAtLeast(0L),
                            bufferedPositionMs = handler.player.bufferedPosition.coerceAtLeast(0L),
                            durationMs = handler.getPlayerDuration().coerceAtLeast(0L),
                            isPlaying = handler.controlState.value.isPlaying,
                            isBuffering = isBuffering,
                        )
                        if (isPreBufferReady(snapshot, prepareTarget, targetPosMs, isStateReady)) {
                            return@withTimeoutOrNull true
                        }
                        delay(PREBUFFER_POLL_INTERVAL_MS)
                    }
                    false
                } ?: false
                currentPhase = if (ready) PreBufferPhase.READY_AT_TARGET else PreBufferPhase.FAILED
                return ready
            }

            override suspend fun commitUnmuteAndPlay(adjustedPosMs: Long, targetVolumePct: Int) {
                txMutex.withLock {
                    withContext(portContext) {
                        val targetPos = adjustedPosMs.coerceAtLeast(0L)
                        // Intra-buffer catch-up seek only when hardware position drifted beyond tolerance.
                        if (kotlin.math.abs(handler.getProgress().coerceAtLeast(0L) - targetPos) > CUTOVER_CATCHUP_SEEK_TOLERANCE_MS) {
                            dispatchConnect(PlaybackCommand.SeekTo(targetPos)) {
                                handler.player.seekTo(targetPos)
                            }
                        }
                        // Device-local volume sovereignty: release handoffGate instead of copying remote volumePct.
                        handler.player.releaseHandoffMute(null)
                        dispatchConnect(PlaybackCommand.Play) {
                            handler.player.play()
                        }
                    }
                }
                withTimeoutOrNull(1_500L) {
                    handler.controlState.first { it.isPlaying }
                }
            }

            override suspend fun abort() {
                currentPhase = PreBufferPhase.CANCELLED
                txMutex.withLock {
                    withContext(portContext) {
                        dispatchConnect(PlaybackCommand.Pause) {
                            handler.player.pause()
                        }
                        handler.player.releaseHandoffMute(null)
                    }
                }
            }
        }
    }

    override suspend fun clearLocalSession() {
        txMutex.withLock {
            withContext(portContext) {
                dispatchConnect(PlaybackCommand.Pause) {
                    handler.player.pause()
                }
                dispatchConnect(PlaybackCommand.ClearQueue) {
                    handler.clearMediaItems()
                }
                handler.player.releaseHandoffMute(null)
            }
        }
    }

    override suspend fun loadTrackAtPositionForHandoff(
        trackId: String,
        summary: ConnectQueueWindowItem?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        val track = summary?.toCatalogTrack() ?: Track(
            album = null,
            artists = null,
            duration = null,
            durationSeconds = null,
            isAvailable = true,
            isExplicit = false,
            likeStatus = null,
            thumbnails = null,
            title = trackId,
            videoId = trackId,
            videoType = null,
            category = null,
            feedbackTokens = null,
            resultType = null,
        )
        loadTrackInternal(track, startPositionMs.coerceAtLeast(0L), mutedPreBuffer = !playWhenReady)
        return true
    }

    private suspend fun loadTrackInternal(
        track: Track,
        positionMs: Long,
        mutedPreBuffer: Boolean,
    ) = txMutex.withLock {
        withContext(portContext) {
            val currentId = handler.nowPlayingState.value.songEntity?.videoId
                ?: handler.nowPlayingState.value.mediaItem?.mediaId
            if (currentId == track.videoId) {
                val targetPos = positionMs.coerceAtLeast(0L)
                dispatchConnect(PlaybackCommand.SeekTo(targetPos)) {
                    handler.player.seekTo(targetPos)
                }
                if (!mutedPreBuffer) {
                    dispatchConnect(PlaybackCommand.Play) {
                        handler.player.play()
                    }
                }
            } else {
                val item = track.toGenericMediaItem()
                val targetPos = positionMs.coerceAtLeast(0L)
                dispatchConnect(PlaybackCommand.ReplaceQueue(listOf(item), startIndex = 0, playWhenReady = !mutedPreBuffer)) {
                    handler.addMediaItem(item, startPositionMs = targetPos, playWhenReady = !mutedPreBuffer)
                }
            }
        }
    }
}

class SupabaseConnectTransport(
    private val realtimeClient: SupabaseRealtimeClient,
    private val presenceClient: PlaneCPresenceClient,
    private val deviceInfo: PlatformDeviceInfo,
    private val monotonicMs: () -> Long = { realtimeClient.clockFilter.nowMonotonicMs() },
) : ConnectTransportPort {
    override fun broadcast(eventName: String, payload: JsonObject): Boolean =
        realtimeClient.sendBroadcast(eventName, payload)

    override suspend fun claimEpoch(
        expectedEpoch: Long,
        deviceId: String,
        trackId: String?,
        positionMs: Long,
        durationMs: Long?,
        sourceContext: String,
        sourceId: String?,
        trackTitle: String?,
        artistName: String?,
        artworkUrl: String?,
    ): HandoffClaimOutcome {
        val t0 = monotonicMs()
        val res = presenceClient.claimActivePlaybackEpoch(
            expectedEpoch = expectedEpoch,
            deviceId = deviceId,
            deviceName = deviceInfo.deviceModel,
            platform = deviceInfo.platform,
            trackId = trackId,
            positionMs = positionMs,
            durationMs = durationMs,
            sourceContext = sourceContext,
            sourceId = sourceId,
            trackTitle = trackTitle,
            artistName = artistName,
            artworkUrl = artworkUrl,
        )
        val t1 = monotonicMs()
        return when (res) {
            is RpcResult.Ok -> {
                res.data.serverTimeMs?.let { serverMs ->
                    realtimeClient.clockFilter.recordRpcSample(t0, serverMs, t1)
                }
                if (res.data.status == "OK") {
                    HandoffClaimOutcome.Won(res.data.handoffEpoch)
                } else {
                    HandoffClaimOutcome.Conflict(
                        winnerDeviceId = res.data.activeDeviceId ?: "unknown",
                        winnerEpoch = res.data.handoffEpoch,
                    )
                }
            }
            is RpcResult.DeviceRevoked -> HandoffClaimOutcome.Failed("Device revoked")
            is RpcResult.CursorExpired -> HandoffClaimOutcome.Failed("Cursor expired")
            is RpcResult.ClockSkew -> HandoffClaimOutcome.Failed("Clock skew: ${res.deltaMs}ms")
            is RpcResult.RateLimited -> HandoffClaimOutcome.Failed("Rate limited: ${res.retryAfterMs}ms")
            is RpcResult.Unauthorized -> HandoffClaimOutcome.Failed(res.reason)
            is RpcResult.TransientFailure -> HandoffClaimOutcome.Failed(res.message)
            is RpcResult.TerminalError -> HandoffClaimOutcome.Failed(res.message)
        }
    }
}

/**
 * Bridges [ConnectSessionCoordinator] (`S29`), [SupabaseRealtimeClient], [MediaPlayerHandler],
 * and the `VAULT_PRIVATE` (`S28`) / `ListenTogether` quarantine gates.
 */
class ConnectPlaybackBridge(
    val coordinator: ConnectSessionCoordinator,
    private val realtimeClient: SupabaseRealtimeClient,
    private val playerPort: ConnectPlayerPort,
    private val deviceInfo: PlatformDeviceInfo,
    private val originGate: PlaybackOriginGate? = null,
    private val listenTogetherRepository: ListenTogetherRepository? = null,
    private val mediaPlayerHandler: MediaPlayerHandler? = null,
    private val rpcExecutor: SupabaseRpcExecutor? = null,
    private val presenceClient: PlaneCPresenceClient? = null,
    private val commandArbiter: PlaybackCommandArbiter? = null,
    private val nowLocalMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val monotonicMs: () -> Long = { realtimeClient.clockFilter.nowMonotonicMs() },
    private val hardwareDebounceMs: Long = HARDWARE_DEBOUNCE_MS,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    // Player-touching jobs (effects, handler observers) run here, not on [dispatcher]:
    // Media3 players are confined to their application thread, and reading
    // `getPlayerDuration()`/`player.volume` or seeking from Dispatchers.Default
    // throws IllegalStateException ("Player is accessed on the wrong thread").
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val _onlineDevices = MutableStateFlow<List<ConnectOnlineDevice>>(emptyList())
    val onlineDevices: StateFlow<List<ConnectOnlineDevice>> = _onlineDevices.asStateFlow()

    private val _dormantHandoff = MutableStateFlow<PlaybackHandoffDto?>(null)
    val dormantHandoff: StateFlow<PlaybackHandoffDto?> = _dormantHandoff.asStateFlow()

    private val hardwareDirtySignal = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val mutationGate: RemoteMutationGate = RemoteMutationGate {
        if (!started) return@RemoteMutationGate
        val session = coordinator.state.value
        val handler = mediaPlayerHandler
        if (session.role == ConnectRole.ACTIVE_SPEAKER) {
            hardwareDirtySignal.tryEmit(Unit)
        } else if (session.role == ConnectRole.CONTROLLER && handler?.controlState?.value?.isPlaying == true) {
            bridgeScope?.launch(mainDispatcher) {
                if (started &&
                    coordinator.state.value.role == ConnectRole.CONTROLLER &&
                    mediaPlayerHandler?.controlState?.value?.isPlaying == true
                ) {
                    mutationGate.runGuarded {
                        playerPort.pause()
                    }
                }
            }
        }
    }
    private var lastPublishedIdentityKey: LocalPublishIdentityKey? = null
    private var activePreBufferHandle: PreBufferHandle? = null
    private var activePreBufferTarget: HandoffTarget? = null
    private var preBufferJob: Job? = null
    private var handoffMuteWatchdogJob: Job? = null

    @Volatile
    private var started: Boolean = false

    @Volatile
    private var activeSelfDeviceId: String? = null

    @Volatile
    private var lastPauseCheckpointAtMs: Long = 0L

    // Serializes every checkpoint lane (debounce, pause, lifecycle flush) so two RPCs
    // can never race: the server upserts unconditionally on epoch match, so a late
    // older checkpoint would rewind the saved position. Latest-wins, never queued FIFO.
    private val checkpointMutex = Mutex()

    private var bridgeScope: CoroutineScope? = null

    fun start(selfDeviceId: String) {
        if (started && activeSelfDeviceId == selfDeviceId) return
        if (started) stop()
        started = true
        activeSelfDeviceId = selfDeviceId
        val activeScope = CoroutineScope(SupervisorJob() + dispatcher)
        bridgeScope = activeScope
        coordinator.initialize(selfDeviceId)

        rpcExecutor?.let { exec ->
            realtimeClient.clockFilter.seedOffsetMs(exec.estimatedClockOffsetMs.value)
            activeScope.launch {
                exec.estimatedClockOffsetMs.collect { offset ->
                    realtimeClient.clockFilter.seedOffsetMs(offset)
                }
            }
        }

        // 1. Quarantine air-gap: policy-driven from PlaybackLease.connectVisibility,
        //    plus originGate / ListenTogether fallback when no arbiter is attached.
        if (commandArbiter != null || originGate != null || listenTogetherRepository != null) {
            activeScope.launch {
                val leaseFlow = commandArbiter?.activeLease ?: MutableStateFlow(PlaybackLease.NONE)
                val originFlow = originGate?.origin ?: MutableStateFlow(PlaybackOrigin.CATALOG)
                val roomFlow = listenTogetherRepository?.room?.map { it.inRoom }?.distinctUntilChanged()
                    ?: MutableStateFlow(false)
                combine(leaseFlow, originFlow, roomFlow) { lease, origin, inRoom ->
                    when {
                        lease.connectVisibility == ConnectVisibility.QUARANTINED_LOCAL -> lease.name
                        origin == PlaybackOrigin.VAULT_PRIVATE -> "VAULT_PRIVATE"
                        inRoom -> "LISTEN_TOGETHER"
                        else -> null
                    }
                }.distinctUntilChanged().collect { reason ->
                    coordinator.setQuarantined(reason != null, reason)
                }
            }
        }

        // 2. Inbound Realtime events -> ConnectSessionCoordinator & Presence roster
        activeScope.launch {
            realtimeClient.events.collect { ev ->
                when (ev) {
                    is RealtimeEvent.Connected -> {
                        announcePresence(selfDeviceId)
                        activeScope.launch {
                            hydrateFromLivePresence(selfDeviceId)
                        }
                        activeScope.launch {
                            syncClockBurst()
                        }
                    }
                    is RealtimeEvent.BroadcastMessage -> {
                        coordinator.onBroadcastReceived(ev.event, ev.payload)
                    }
                    is RealtimeEvent.PostgresChange -> {
                        if (ev.table == "user_playback_handoff") {
                            val owner = ev.record["device_id"]?.jsonPrimitive?.contentOrNull
                            val epoch = ev.record["handoff_epoch"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                            if (owner != null && epoch != null) {
                                coordinator.onAuthoritativeHandoffRow(owner, epoch)
                            }
                        }
                    }
                    is RealtimeEvent.PresenceState -> {
                        updatePresenceRoster(ev.state)
                    }
                    is RealtimeEvent.PresenceDiff -> {
                        applyPresenceDiff(ev.joins, ev.leaves)
                        if (ev.joins.isNotEmpty()) {
                            coordinator.onRemoteDeviceJoined(ev.joins.keys)
                        }
                    }
                    else -> Unit
                }
            }
        }

        // 2b. Reactive Presence publisher: keeps is_active_speaker & epoch accurate across all role transitions.
        activeScope.launch {
            var prevRole = ConnectRole.IDLE
            coordinator.state
                .map { Triple(it.role, it.handoffEpoch, it.activeDeviceId) }
                .distinctUntilChanged()
                .collect { (role, _, _) ->
                    if (role == ConnectRole.ACTIVE_SPEAKER && prevRole != ConnectRole.ACTIVE_SPEAKER) {
                        // Force fresh publish on every entry to ACTIVE_SPEAKER (including A->B->A swap-back).
                        lastPublishedIdentityKey = null
                    }
                    prevRole = role
                    if (realtimeClient.connectionState.value == RealtimeConnectionState.CONNECTED) {
                        announcePresence(selfDeviceId)
                    }
                }
        }

        // 3. Coordinator effects -> MediaPlayerHandler (serialized suspend transactions on mainDispatcher)
        activeScope.launch(mainDispatcher) {
            coordinator.effects.collect { effect ->
                handleEffect(effect)
            }
        }

        // 4. Observe local player transitions when ACTIVE_SPEAKER (sole hardware-truth emitter)
        // On mainDispatcher: the collectors read getProgress()/getPlayerDuration()/player.volume.
        mediaPlayerHandler?.let { handler ->
            @OptIn(FlowPreview::class)
            activeScope.launch(mainDispatcher) {
                val flow = if (hardwareDebounceMs > 0L) {
                    hardwareDirtySignal.debounce(hardwareDebounceMs)
                } else {
                    hardwareDirtySignal
                }
                flow.collect {
                    if (coordinator.state.value.role != ConnectRole.ACTIVE_SPEAKER) return@collect
                    publishHardwareSnapshot(handler, lastCmdId = null)
                }
            }

            activeScope.launch(mainDispatcher) {
                val bufferingDebouncer = BufferingEdgeDebouncer(this) { _ ->
                    if (mutationGate.isActive) {
                        mutationGate.markResyncPending()
                        return@BufferingEdgeDebouncer
                    }
                    if (coordinator.state.value.role == ConnectRole.ACTIVE_SPEAKER) {
                        publishHardwareSnapshot(handler, lastCmdId = null)
                    }
                }
                try {
                    handler.simpleMediaState
                        .map { it is SimpleMediaState.Buffering || it is SimpleMediaState.Loading }
                        .distinctUntilChanged()
                        .collect { isBuffering ->
                            bufferingDebouncer.onBufferingSample(
                                isBuffering || handler.player.playbackState == PlayerConstants.STATE_BUFFERING,
                            )
                        }
                } finally {
                    bufferingDebouncer.reset()
                }
            }

            activeScope.launch(mainDispatcher) {
                handler.controlState
                    .map { Triple(it.isPlaying, it.isShuffle, it.repeatState.toConnectRepeatMode()) }
                    .distinctUntilChanged()
                    .collect { (isPlaying, _, _) ->
                        if (mutationGate.isActive) {
                            mutationGate.markResyncPending()
                            return@collect
                        }
                        val session = coordinator.state.value
                        if (session.role == ConnectRole.CONTROLLER && isPlaying) {
                            mutationGate.runGuarded {
                                playerPort.pause()
                            }
                            if (!session.isPlaying) {
                                coordinator.sendCommand(ConnectCommandType.PLAY)
                            }
                            return@collect
                        }
                        if (session.role == ConnectRole.ACTIVE_SPEAKER) {
                            hardwareDirtySignal.tryEmit(Unit)
                        }
                    }
            }

            activeScope.launch(mainDispatcher) {
                handler.nowPlayingState
                    .map { it.songEntity?.videoId to it.songEntity?.title }
                    .distinctUntilChanged()
                    .collect { (videoId, title) ->
                        if (mutationGate.isActive) {
                            mutationGate.markResyncPending()
                            return@collect
                        }
                        if (videoId == null || coordinator.state.value.role == ConnectRole.QUARANTINED) return@collect
                        val song = handler.nowPlayingState.value.songEntity
                        val item = ConnectQueueWindowItem(
                            queueItemId = FractionalQueueEngine.generateUuidV7(Clock.System.now().toEpochMilliseconds()),
                            sortKey = FractionalQueueEngine.keyBetween(null, null),
                            trackId = videoId,
                            title = title.orEmpty(),
                            artist = song?.artistName?.joinToString(", ").orEmpty(),
                            artworkUrl = song?.thumbnails,
                            durationMs = (song?.durationSeconds ?: 0) * 1000L,
                        )
                        when (coordinator.state.value.role) {
                            ConnectRole.IDLE, ConnectRole.DORMANT -> {
                                coordinator.startSoloPlayback(
                                    track = item,
                                    isPlaying = handler.controlState.value.isPlaying,
                                    positionMs = handler.getProgress().coerceAtLeast(0L),
                                )
                            }
                            ConnectRole.ACTIVE_SPEAKER -> {
                                publishHardwareSnapshot(handler, currentTrack = item, lastCmdId = null)
                            }
                            ConnectRole.CONTROLLER -> {
                                if (handler.controlState.value.isPlaying) {
                                    mutationGate.runGuarded {
                                        playerPort.pause()
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
            }
        }

        // 5. HandoffCheckpointWorker: debounced track/context checkpoints + immediate pause flush
        if (presenceClient != null) {
            @OptIn(FlowPreview::class)
            activeScope.launch {
                coordinator.state
                    .map { s ->
                        val activeTrack = s.windowTracks.firstOrNull { it.queueItemId == s.currentQueueItemId }
                            ?: s.windowTracks.firstOrNull()
                        Triple(s.role, activeTrack?.trackId to s.sourceContext, s.handoffEpoch to s.durationMs)
                    }
                    .distinctUntilChanged()
                    .debounce(CHECKPOINT_DEBOUNCE_MS)
                    .collect { (role, _, _) ->
                        if (role == ConnectRole.ACTIVE_SPEAKER) {
                            checkpointActiveSpeakerIfValid(selfDeviceId)
                        }
                    }
            }

            activeScope.launch {
                var wasPlaying = false
                coordinator.state
                    .map { it.role to it.isPlaying }
                    .distinctUntilChanged()
                    .collect { (role, isPlaying) ->
                        if (role == ConnectRole.ACTIVE_SPEAKER && wasPlaying && !isPlaying) {
                            val now = nowLocalMs()
                            if (now - lastPauseCheckpointAtMs >= MIN_PAUSE_FLUSH_INTERVAL_MS) {
                                lastPauseCheckpointAtMs = now
                                checkpointActiveSpeakerIfValid(selfDeviceId)
                            }
                        }
                        wasPlaying = (role == ConnectRole.ACTIVE_SPEAKER && isPlaying)
                    }
            }
        }

        // 6. Reconciliation heartbeat on ACTIVE_SPEAKER (10s playing / 30s paused)
        // Samples real hardware position on mainDispatcher — never echoes dead-reckoned math.
        activeScope.launch {
            while (isActive) {
                val cur = coordinator.state.value
                val intervalMs = if (cur.role == ConnectRole.ACTIVE_SPEAKER && cur.isPlaying) {
                    RECONCILIATION_PLAYING_MS
                } else {
                    RECONCILIATION_PAUSED_MS
                }
                delay(intervalMs)
                if (coordinator.state.value.role == ConnectRole.ACTIVE_SPEAKER) {
                    val handler = mediaPlayerHandler
                    if (handler != null) {
                        val snapshot = withContext(mainDispatcher) {
                            sampleHardwareSnapshot(handler)
                        }
                        coordinator.emitReconciliationHeartbeat(snapshot)
                    } else {
                        coordinator.emitReconciliationHeartbeat()
                    }
                }
            }
        }
    }

    /**
     * Foreground wake-up hook (`ON_START`): re-hydrates live presence and refreshes clock
     * calibration so backgrounded controllers snap to live playback immediately.
     */
    fun onAppForegrounded() {
        val activeScope = bridgeScope ?: return
        val selfId = activeSelfDeviceId ?: return
        if (!started) return
        activeScope.launch {
            hydrateFromLivePresence(selfId)
        }
        activeScope.launch {
            syncClockBurst()
        }
    }

    /**
     * Immediate lifecycle flush (e.g., `ON_STOP`) for solo `ACTIVE_SPEAKER` sessions.
     */
    fun flushCheckpointNow() {
        val activeScope = bridgeScope ?: return
        val state = coordinator.state.value
        if (!started || state.role != ConnectRole.ACTIVE_SPEAKER) return
        val selfId = state.selfDeviceId.ifBlank { return }
        val now = nowLocalMs()
        if (now - lastPauseCheckpointAtMs < MIN_PAUSE_FLUSH_INTERVAL_MS) return
        lastPauseCheckpointAtMs = now
        activeScope.launch {
            checkpointActiveSpeakerIfValid(selfId)
        }
    }

    // Best-effort, expendable by design (Spotify Connect / YTM model): playback state is
    // local truth, the checkpoint is only a resume hint for a second device. It must
    // never block or crash playback — failures retry a bounded number of times with
    // backoff, stale snapshots are dropped (latest state wins), and nothing throws
    // except CancellationException. A dropped checkpoint self-heals on the next
    // track/context/pause/lifecycle trigger.
    private suspend fun checkpointActiveSpeakerIfValid(selfDeviceId: String) {
        val client = presenceClient ?: return
        checkpointMutex.withLock {
            var attempt = 0
            while (true) {
                val s = coordinator.state.value
                if (s.role != ConnectRole.ACTIVE_SPEAKER) return
                val activeTrack = s.windowTracks.firstOrNull { it.queueItemId == s.currentQueueItemId }
                    ?: s.windowTracks.firstOrNull()
                    ?: return
                if (activeTrack.title.isBlank()) return
                val dur = s.durationMs.takeIf { it > 0L } ?: activeTrack.durationMs.takeIf { it > 0L } ?: return
                val attemptRole = s.role
                val attemptEpoch = s.handoffEpoch
                val attemptQueueItemId = activeTrack.queueItemId
                val serverNow = realtimeClient.clockFilter.currentServerTimeMs(nowLocalMs())
                val t0 = monotonicMs()
                val res = try {
                    client.checkpointActivePlayback(
                        expectedEpoch = s.handoffEpoch,
                        deviceId = selfDeviceId,
                        trackId = activeTrack.trackId,
                        positionMs = s.computePlayheadMs(serverNow),
                        durationMs = dur,
                        sourceContext = s.sourceContext,
                        sourceId = s.sourceId,
                        trackTitle = activeTrack.title,
                        artistName = activeTrack.artist.takeIf { it.isNotBlank() },
                        artworkUrl = activeTrack.artworkUrl,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // SupabaseRpcExecutor already maps transport errors to TransientFailure;
                    // this guards executors that throw instead. Never crash playback here.
                    RpcResult.TransientFailure(null, e.message ?: "checkpoint transport failure")
                }
                val t1 = monotonicMs()
                when (res) {
                    is RpcResult.Ok -> {
                        res.data.serverTimeMs?.let { serverMs ->
                            realtimeClient.clockFilter.recordRpcSample(t0, serverMs, t1)
                        }
                        return
                    }
                    is RpcResult.TransientFailure, is RpcResult.RateLimited -> Unit // retryable, below
                    else -> return // terminal/auth/revoked: the next trigger re-attempts
                }
                attempt++
                if (attempt >= CHECKPOINT_MAX_ATTEMPTS) return
                // Superseded while in flight: state moved on, and the queued lane
                // invocation behind the mutex will send the freshest snapshot.
                val current = coordinator.state.value
                val currentQueueItemId = current.windowTracks.firstOrNull { it.queueItemId == current.currentQueueItemId }?.queueItemId
                    ?: current.windowTracks.firstOrNull()?.queueItemId
                if (
                    current.role != attemptRole ||
                    current.handoffEpoch != attemptEpoch ||
                    currentQueueItemId != attemptQueueItemId
                ) {
                    return
                }
                val backoffMs = if (res is RpcResult.RateLimited) {
                    res.retryAfterMs.coerceIn(CHECKPOINT_RETRY_BASE_MS, CHECKPOINT_RETRY_MAX_MS)
                } else {
                    (CHECKPOINT_RETRY_BASE_MS * (1L shl (attempt - 1))).coerceAtMost(CHECKPOINT_RETRY_MAX_MS)
                }
                delay(backoffMs)
            }
        }
    }

    /**
     * Publishes a local seek discontinuity when this device is [ConnectRole.ACTIVE_SPEAKER].
     */
    fun onLocalSeek(positionMs: Long) {
        if (coordinator.state.value.role != ConnectRole.ACTIVE_SPEAKER) return
        val handler = mediaPlayerHandler
        val control = handler?.controlState?.value
        coordinator.publishLocalPlayerState(
            isPlaying = control?.isPlaying ?: coordinator.state.value.isPlaying,
            isBuffering = false,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = coordinator.state.value.durationMs,
            volumePct = coordinator.state.value.volumePct,
            currentQueueItemId = coordinator.state.value.currentQueueItemId,
            shuffleEnabled = control?.isShuffle ?: coordinator.state.value.shuffleEnabled,
            repeatMode = control?.repeatState?.toConnectRepeatMode() ?: coordinator.state.value.repeatMode,
        )
    }

    fun stop() {
        handoffMuteWatchdogJob?.cancel()
        handoffMuteWatchdogJob = null
        preBufferJob?.cancel()
        preBufferJob = null
        val staleHandle = activePreBufferHandle
        activePreBufferHandle = null
        activePreBufferTarget = null
        started = false
        activeSelfDeviceId = null
        mutationGate.reset()
        lastPublishedIdentityKey = null
        lastPauseCheckpointAtMs = 0L
        bridgeScope?.cancel()
        bridgeScope = null
        // Run abort + unconditional handoff unmute on a dedicated non-cancelled scope so
        // cancelling bridgeScope never drops the unmute and leaves handoffGate latched at 0f.
        CoroutineScope(SupervisorJob() + mainDispatcher).launch {
            runCatching { staleHandle?.abort() }
            runCatching { playerPort.releaseHandoffMute(null) }
        }
        _onlineDevices.value = emptyList()
        _dormantHandoff.value = null
        coordinator.shutdown()
    }

    private fun sampleHardwareSnapshot(
        handler: MediaPlayerHandler,
        currentTrack: ConnectQueueWindowItem? = null,
    ): HardwarePlaybackSnapshot {
        val control = handler.controlState.value
        val curState = coordinator.state.value
        val mediaState = handler.simpleMediaState.value
        val isBuffering = handler.player.playbackState == PlayerConstants.STATE_BUFFERING ||
            mediaState is SimpleMediaState.Buffering ||
            mediaState is SimpleMediaState.Loading
        val dur = handler.getPlayerDuration().takeIf { it > 0L }
            ?: currentTrack?.durationMs
            ?: curState.durationMs
        val pos = handler.getProgress().coerceAtLeast(0L)
        val bufferedPos = handler.player.bufferedPosition.coerceAtLeast(0L)
        val effectiveTrackId = currentTrack?.trackId
            ?: handler.nowPlayingState.value.songEntity?.videoId
            ?: curState.windowTracks.firstOrNull { it.queueItemId == curState.currentQueueItemId }?.trackId
            ?: ""
        val effectiveQueueItemId = currentTrack?.queueItemId ?: curState.currentQueueItemId ?: ""
        return HardwarePlaybackSnapshot(
            queueItemId = effectiveQueueItemId,
            trackId = effectiveTrackId,
            queueVersion = curState.queueVersion,
            positionMs = pos,
            bufferedPositionMs = bufferedPos,
            durationMs = dur,
            isPlaying = control.isPlaying,
            isBuffering = isBuffering,
            playbackSpeed = curState.playbackRate,
            repeatMode = control.repeatState.toConnectRepeatMode(),
            shuffleEnabled = control.isShuffle,
            sampledAtMonoMs = monotonicMs(),
        )
    }

    private fun publishHardwareSnapshot(
        handler: MediaPlayerHandler,
        currentTrack: ConnectQueueWindowItem? = null,
        lastCmdId: String? = null,
    ) {
        val snapshot = sampleHardwareSnapshot(handler, currentTrack)
        val curState = coordinator.state.value
        val identityKey = LocalPublishIdentityKey(
            queueItemId = snapshot.queueItemId,
            trackId = snapshot.trackId,
            queueVersion = snapshot.queueVersion,
            handoffEpoch = curState.handoffEpoch,
            durationMs = snapshot.durationMs,
            isPlaying = snapshot.isPlaying,
            isBuffering = snapshot.isBuffering,
            repeatMode = snapshot.repeatMode,
            shuffleEnabled = snapshot.shuffleEnabled,
            playbackSpeed = snapshot.playbackSpeed,
        )
        val driftMs = kotlin.math.abs(
            snapshot.positionMs - curState.computePlayheadMs(
                realtimeClient.clockFilter.currentServerTimeMs(nowLocalMs()),
            ),
        )
        // Skip duplicate non-command emissions for the exact same queue occurrence & state
        // unless hardware position drifted beyond the re-anchor threshold.
        if (lastCmdId == null &&
            currentTrack == null &&
            identityKey == lastPublishedIdentityKey &&
            driftMs <= DRIFT_REANCHOR_THRESHOLD_MS
        ) {
            return
        }
        lastPublishedIdentityKey = identityKey

        val vol = (handler.player.volume * 100f).toInt().coerceIn(0, 100)
        coordinator.publishLocalPlayerState(
            isPlaying = snapshot.isPlaying,
            isBuffering = snapshot.isBuffering,
            positionMs = snapshot.positionMs,
            durationMs = snapshot.durationMs,
            volumePct = vol,
            currentQueueItemId = currentTrack?.queueItemId ?: curState.currentQueueItemId,
            lastCmdId = lastCmdId,
            shuffleEnabled = snapshot.shuffleEnabled,
            repeatMode = snapshot.repeatMode,
            currentTrack = currentTrack,
        )
    }

    private suspend fun handleEffect(effect: ContinuityEffect) {
        when (effect) {
            is ContinuityEffect.ApplyInboundCommand -> {
                val cmd = effect.command
                if (cmd.type == ConnectCommandType.TRANSFER_TO_DEVICE) return

                mutationGate.runGuarded {
                    when (cmd.type) {
                        ConnectCommandType.PLAY -> playerPort.play()
                        ConnectCommandType.PAUSE -> playerPort.pause()
                        ConnectCommandType.SEEK -> cmd.positionMs?.let { playerPort.seekTo(it) }
                        ConnectCommandType.SKIP_NEXT -> playerPort.skipNext()
                        ConnectCommandType.SKIP_PREV -> playerPort.skipPrev()
                        ConnectCommandType.SET_VOLUME -> cmd.volumePct?.let { playerPort.setVolumePercent(it) }
                        ConnectCommandType.SET_SHUFFLE -> cmd.shuffleEnabled?.let { playerPort.setShuffle(it) }
                        ConnectCommandType.SET_REPEAT -> cmd.repeatMode?.let { playerPort.setRepeat(it) }
                        ConnectCommandType.PLAY_TRACK -> cmd.trackId?.let { tid ->
                            val summary = cmd.trackSummary
                                ?: coordinator.state.value.windowTracks.firstOrNull { it.trackId == tid }
                            if (summary != null) {
                                playerPort.loadTrackWithSummary(
                                    summary = summary,
                                    positionMs = cmd.positionMs ?: 0L,
                                    mutedPreBuffer = false,
                                )
                            } else {
                                playerPort.loadTrackAndPlay(tid, cmd.positionMs ?: 0L, mutedPreBuffer = false)
                            }
                        }
                        ConnectCommandType.QUEUE_MOVE -> {
                            val ordered = coordinator.queueEngine.orderedItems()
                            val movedIdx = ordered.indexOfFirst {
                                (cmd.queueItemId != null && it.queueItemId == cmd.queueItemId) ||
                                    (cmd.trackId != null && it.trackId == cmd.trackId)
                            }
                            val movedTrackId = cmd.trackId ?: ordered.getOrNull(movedIdx)?.trackId
                            if (movedTrackId != null && movedIdx >= 0) {
                                val afterTrackId = if (movedIdx > 0) ordered[movedIdx - 1].trackId else null
                                playerPort.moveQueueItemAfter(movedTrackId, afterTrackId)
                            }
                        }
                        ConnectCommandType.QUEUE_INSERT,
                        ConnectCommandType.QUEUE_DELETE,
                        ConnectCommandType.SET_QUEUE,
                        -> {
                            val resolved = if (cmd.type == ConnectCommandType.QUEUE_DELETE && cmd.trackId == null && cmd.queueItemId != null) {
                                val tid = coordinator.state.value.windowTracks
                                    .firstOrNull { it.queueItemId == cmd.queueItemId }
                                    ?.trackId
                                if (tid != null) cmd.copy(trackId = tid) else cmd
                            } else {
                                cmd
                            }
                            playerPort.applyQueueCommand(resolved)
                        }
                        ConnectCommandType.TRANSFER_TO_DEVICE -> return@runGuarded
                    }

                    // Publish settled hardware truth (with lastCmdId) inside the mutation guard
                    // so observer debounces cannot race ahead with lastCmdId = null.
                    val handler = mediaPlayerHandler
                    if (handler != null) {
                        val settledTrack = if (cmd.type == ConnectCommandType.PLAY_TRACK) {
                            cmd.trackSummary
                        } else {
                            null
                        }
                        publishHardwareSnapshot(handler, currentTrack = settledTrack, lastCmdId = cmd.cmdId)
                    } else {
                        coordinator.publishLocalPlayerState(
                            isPlaying = when (cmd.type) {
                                ConnectCommandType.PLAY, ConnectCommandType.PLAY_TRACK -> true
                                ConnectCommandType.PAUSE -> false
                                else -> coordinator.state.value.isPlaying
                            },
                            isBuffering = false,
                            positionMs = cmd.positionMs ?: coordinator.state.value.anchorPosMs,
                            durationMs = cmd.trackSummary?.durationMs?.takeIf { it > 0L }
                                ?: coordinator.state.value.durationMs,
                            volumePct = cmd.volumePct ?: coordinator.state.value.volumePct,
                            currentQueueItemId = cmd.trackSummary?.queueItemId ?: coordinator.state.value.currentQueueItemId,
                            lastCmdId = cmd.cmdId,
                            shuffleEnabled = cmd.shuffleEnabled ?: coordinator.state.value.shuffleEnabled,
                            repeatMode = cmd.repeatMode ?: coordinator.state.value.repeatMode,
                            currentTrack = cmd.trackSummary,
                        )
                    }
                }
            }
            is ContinuityEffect.PreMuteForHandoff -> {
                val epoch = coordinator.state.value.handoffEpoch
                mutationGate.runGuarded {
                    playerPort.muteForHandoff(epoch)
                    armHandoffMuteWatchdog(epoch)
                    playerPort.pause()
                }
            }
            is ContinuityEffect.RestoreAudioAfterRollback -> {
                handoffMuteWatchdogJob?.cancel()
                handoffMuteWatchdogJob = null
                mutationGate.runGuarded {
                    playerPort.releaseHandoffMute(null)
                    playerPort.play()
                }
            }
            is ContinuityEffect.StartMutedPreBuffer -> {
                preBufferJob?.cancel()
                preBufferJob = null
                activePreBufferHandle?.abort()
                activePreBufferHandle = null
                activePreBufferTarget = null
                val tid = effect.trackId ?: return
                val cur = coordinator.state.value
                val summary = cur.windowTracks.firstOrNull { it.queueItemId == cur.currentQueueItemId }
                    ?: cur.windowTracks.firstOrNull { it.trackId == tid }
                val target = HandoffTarget(
                    handoffEpoch = cur.handoffEpoch,
                    queueItemId = summary?.queueItemId ?: tid,
                    trackId = tid,
                    initialTargetPosMs = effect.positionMs,
                )
                playerPort.muteForHandoff(cur.handoffEpoch)
                armHandoffMuteWatchdog(cur.handoffEpoch)
                val handle = playerPort.startPreBuffer(tid, summary, effect.positionMs)
                activePreBufferTarget = target
                activePreBufferHandle = handle
                preBufferJob = bridgeScope?.launch {
                    handle.awaitReady()
                }
            }
            is ContinuityEffect.UnmuteAndPlay -> {
                val matchingTarget = activePreBufferTarget
                // Require strict epoch alignment so rapid ping-pong never joins a stale pre-buffer handle.
                val isSamePrepare = matchingTarget != null && (
                    matchingTarget.handoffEpoch == effect.epoch ||
                        matchingTarget.handoffEpoch + 1L == effect.epoch
                    )
                val inFlightJob = preBufferJob
                val handle = activePreBufferHandle
                preBufferJob = null
                activePreBufferHandle = null
                activePreBufferTarget = null

                if (isSamePrepare && inFlightJob != null && inFlightJob.isActive) {
                    // Join the matching in-flight pre-buffer instead of discarding warm-up work.
                    val joined = withTimeoutOrNull(CUTOVER_JOIN_BUDGET_MS) {
                        inFlightJob.join()
                        true
                    } ?: false
                    if (!joined) {
                        inFlightJob.cancel()
                    }
                } else if (!isSamePrepare) {
                    inFlightJob?.cancel()
                    handle?.abort()
                }

                handoffMuteWatchdogJob?.cancel()
                handoffMuteWatchdogJob = null
                mutationGate.runGuarded {
                    val claimPayload = effect.payload
                    val shouldPlay = claimPayload?.shouldPlay ?: true
                    val liveTargetPosMs = if (shouldPlay) {
                        coordinator.state.value.computePlayheadMs(
                            realtimeClient.clockFilter.currentServerTimeMs(nowLocalMs()),
                        )
                    } else {
                        claimPayload?.anchorPositionMs ?: effect.positionMs
                    }

                    // Zero-empty-player guarantee: if no matching warm pre-buffer handle exists,
                    // load inline atomically with playWhenReady = shouldPlay before unmuting.
                    if (isSamePrepare && handle != null) {
                        if (shouldPlay) {
                            // commitUnmuteAndPlay performs catch-up seek BEFORE releasing handoffGate.
                            handle.commitUnmuteAndPlay(liveTargetPosMs, coordinator.state.value.volumePct)
                            playerPort.releaseHandoffMute(effect.epoch)
                        } else {
                            handle.abort()
                            playerPort.seekTo(liveTargetPosMs)
                            playerPort.pauseIdempotent()
                            playerPort.releaseHandoffMute(effect.epoch)
                        }
                    } else if (claimPayload != null && claimPayload.trackId.isNotBlank()) {
                        playerPort.muteForHandoff(effect.epoch)
                        playerPort.loadTrackAtPositionForHandoff(
                            trackId = claimPayload.trackId,
                            summary = claimPayload.trackSnapshot,
                            startPositionMs = liveTargetPosMs,
                            playWhenReady = shouldPlay,
                        )
                        playerPort.releaseHandoffMute(effect.epoch)
                        if (!shouldPlay) {
                            playerPort.pauseIdempotent()
                        }
                    } else {
                        playerPort.releaseHandoffMute(effect.epoch)
                        if (shouldPlay) {
                            playerPort.seekTo(liveTargetPosMs)
                            playWithFocusRetry()
                        } else {
                            playerPort.pauseIdempotent()
                        }
                    }
                    mediaPlayerHandler?.let { publishHardwareSnapshot(it) }
                }
            }
            ContinuityEffect.AbortMutedPreBuffer -> {
                handoffMuteWatchdogJob?.cancel()
                handoffMuteWatchdogJob = null
                preBufferJob?.cancel()
                preBufferJob = null
                activePreBufferTarget = null
                mutationGate.runGuarded {
                    val handle = activePreBufferHandle
                    activePreBufferHandle = null
                    if (handle != null) {
                        handle.abort()
                    } else {
                        playerPort.pause()
                    }
                    playerPort.releaseHandoffMute(null)
                }
            }
            ContinuityEffect.YieldAndPauseLocalAudio -> {
                handoffMuteWatchdogJob?.cancel()
                handoffMuteWatchdogJob = null
                preBufferJob?.cancel()
                preBufferJob = null
                activePreBufferTarget = null
                mutationGate.runGuarded {
                    activePreBufferHandle?.abort()
                    activePreBufferHandle = null
                    playerPort.clearLocalSession()
                    playerPort.releaseHandoffMute(null)
                }
            }
        }
    }

    private suspend fun playWithFocusRetry(): PlayOutcome {
        val first = playerPort.playIdempotent()
        if (first !is PlayOutcome.DeniedAudioFocus) return first
        // Single bounded retry handles transient BT/headset route transitions.
        delay(FOCUS_DENIED_RETRY_DELAY_MS)
        val second = playerPort.playIdempotent()
        if (second is PlayOutcome.DeniedAudioFocus) {
            playerPort.pauseIdempotent()
            coordinator.publishLocalPlayerState(
                isPlaying = false,
                isBuffering = false,
                positionMs = coordinator.state.value.anchorPosMs,
                durationMs = coordinator.state.value.durationMs,
                volumePct = coordinator.state.value.volumePct,
                currentQueueItemId = coordinator.state.value.currentQueueItemId,
            )
        }
        return second
    }

    private fun armHandoffMuteWatchdog(epoch: Long) {
        handoffMuteWatchdogJob?.cancel()
        handoffMuteWatchdogJob = bridgeScope?.launch(mainDispatcher) {
            delay(HANDOFF_MUTE_WATCHDOG_MS)
            playerPort.releaseHandoffMute(expectedEpoch = epoch)
        }
    }

    private suspend fun syncClockBurst() {
        val client = presenceClient ?: return
        repeat(CLOCK_BURST_PROBES) { idx ->
            val t0 = monotonicMs()
            val res = runCatching { client.getServerTimeMs() }.getOrNull()
            val t1 = monotonicMs()
            if (res is RpcResult.Ok) {
                realtimeClient.clockFilter.recordRpcSample(t0, res.data.serverTimeMs, t1)
            }
            if (idx < CLOCK_BURST_PROBES - 1) {
                delay(CLOCK_BURST_SPACING_MS)
            }
        }
    }

    private suspend fun hydrateFromLivePresence(selfDeviceId: String) {
        val client = presenceClient ?: return
        val t0 = monotonicMs()
        val res = client.getLivePresence(excludeDeviceId = selfDeviceId)
        val t1 = monotonicMs()
        if (res !is RpcResult.Ok) return
        val data = res.data
        data.serverTimeMs?.let { serverMs ->
            realtimeClient.clockFilter.recordRpcSample(t0, serverMs, t1)
        }
        val serverNow = data.serverTimeMs ?: realtimeClient.clockFilter.currentServerTimeMs(nowLocalMs())
        val handoff = data.handoff ?: return
        if (handoff.deviceId == selfDeviceId) return

        val liveOwner = data.liveDevices.firstOrNull { it.deviceId == handoff.deviceId }
        if (liveOwner != null) {
            _dormantHandoff.value = null
            coordinator.hydrateFromRemoteSnapshot(
                activeDeviceId = handoff.deviceId,
                handoffEpoch = handoff.handoffEpoch,
                trackId = liveOwner.trackId ?: handoff.trackId,
                trackTitle = liveOwner.trackTitle ?: handoff.trackTitle,
                artistName = liveOwner.artistName ?: handoff.artistName,
                artworkUrl = liveOwner.artworkUrl ?: handoff.artworkUrl,
                positionMs = liveOwner.effectivePositionMs,
                durationMs = liveOwner.durationMs ?: handoff.durationMs,
                isPlaying = liveOwner.isPlaying,
                capturedServerMs = serverNow,
                sourceContext = handoff.sourceContext,
                sourceId = handoff.sourceId,
            )
        } else {
            // Active owner is offline/crashed: hydrate as DORMANT so user can resume in one tap.
            _dormantHandoff.value = handoff
            coordinator.hydrateDormantSnapshot(
                lastDeviceId = handoff.deviceId,
                handoffEpoch = handoff.handoffEpoch,
                trackId = handoff.trackId,
                trackTitle = handoff.trackTitle,
                artistName = handoff.artistName,
                artworkUrl = handoff.artworkUrl,
                positionMs = handoff.positionMs,
                durationMs = handoff.durationMs,
                capturedServerMs = serverNow,
                sourceContext = handoff.sourceContext,
                sourceId = handoff.sourceId,
            )
        }
    }

    private fun announcePresence(selfDeviceId: String) {
        val state = coordinator.state.value
        val isActive = state.role == ConnectRole.ACTIVE_SPEAKER || state.role == ConnectRole.CLAIMING_EPOCH
        realtimeClient.trackPresence(
            buildJsonObject {
                put("device_id", selfDeviceId)
                put("device_name", deviceInfo.deviceModel)
                put("platform", deviceInfo.platform)
                put("is_active_speaker", isActive)
                put("handoff_epoch", state.handoffEpoch)
            },
        )
    }

    private fun updatePresenceRoster(stateObj: JsonObject) {
        val parsed = mutableListOf<ConnectOnlineDevice>()
        for ((key, value) in stateObj) {
            val metas = value.jsonObject["metas"]?.jsonArray ?: continue
            val first = metas.firstOrNull()?.jsonObject ?: continue
            parsed.add(
                ConnectOnlineDevice(
                    deviceId = first["device_id"]?.jsonPrimitive?.contentOrNull ?: key,
                    deviceName = first["device_name"]?.jsonPrimitive?.contentOrNull ?: "Unknown Device",
                    platform = first["platform"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                    isActiveSpeaker = first["is_active_speaker"]?.jsonPrimitive?.booleanOrNull ?: false,
                ),
            )
        }
        _onlineDevices.value = parsed
    }

    private fun applyPresenceDiff(joins: JsonObject, leaves: JsonObject) {
        val map = _onlineDevices.value.associateBy { it.deviceId }.toMutableMap()
        for ((key, _) in leaves) {
            map.remove(key)
        }
        for ((key, value) in joins) {
            val metas = value.jsonObject["metas"]?.jsonArray ?: continue
            val first = metas.firstOrNull()?.jsonObject ?: continue
            val devId = first["device_id"]?.jsonPrimitive?.contentOrNull ?: key
            map[devId] = ConnectOnlineDevice(
                deviceId = devId,
                deviceName = first["device_name"]?.jsonPrimitive?.contentOrNull ?: "Unknown Device",
                platform = first["platform"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                isActiveSpeaker = first["is_active_speaker"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
        _onlineDevices.value = map.values.toList()
    }
}

private fun RepeatState.toConnectRepeatMode(): ConnectRepeatMode =
    when (this) {
        RepeatState.None -> ConnectRepeatMode.OFF
        RepeatState.All -> ConnectRepeatMode.ALL
        RepeatState.One -> ConnectRepeatMode.ONE
    }

private fun ConnectQueueWindowItem.toCatalogTrack(): com.maxrave.domain.data.model.browse.album.Track =
    com.maxrave.domain.data.model.browse.album.Track(
        album = null,
        artists = if (artist.isBlank()) {
            null
        } else {
            listOf(
                com.maxrave.domain.data.model.searchResult.songs.Artist(
                    id = null,
                    name = artist,
                ),
            )
        },
        duration = null,
        durationSeconds = (durationMs / 1000L).toInt().takeIf { it > 0 },
        isAvailable = true,
        isExplicit = false,
        likeStatus = null,
        thumbnails = artworkUrl?.let {
            listOf(com.maxrave.domain.data.model.searchResult.songs.Thumbnail(height = 544, width = 544, url = it))
        },
        title = title.ifBlank { trackId },
        videoId = trackId,
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = null,
    )

private fun Track.toGenericMediaItem(): GenericMediaItem =
    GenericMediaItem(
        mediaId = videoId,
        uri = videoId,
        metadata = GenericMediaMetadata(
            title = title,
            artist = artists?.joinToString(", ") { it.name }.orEmpty(),
            albumTitle = album?.name,
            artworkUri = thumbnails?.lastOrNull()?.url,
            description = MERGING_DATA_TYPE.SONG,
        ),
        customCacheKey = videoId,
    )

private fun ConnectQueueWindowItem.toGenericMediaItem(): GenericMediaItem =
    GenericMediaItem(
        mediaId = trackId,
        uri = trackId,
        metadata = GenericMediaMetadata(
            title = title.ifBlank { trackId },
            artist = artist,
            artworkUri = artworkUrl,
            description = MERGING_DATA_TYPE.SONG,
        ),
        customCacheKey = trackId,
    )

private const val CHECKPOINT_DEBOUNCE_MS = 500L
private const val CHECKPOINT_MAX_ATTEMPTS = 3
private const val CHECKPOINT_RETRY_BASE_MS = 500L
private const val CHECKPOINT_RETRY_MAX_MS = 5_000L
private const val MIN_PAUSE_FLUSH_INTERVAL_MS = 2_000L
private const val HARDWARE_DEBOUNCE_MS = 60L
private const val BUFFERING_ENTER_DEBOUNCE_MS = 200L
private const val DRIFT_REANCHOR_THRESHOLD_MS = 250L
private const val EXPECTED_HANDOFF_LEAD_MS = 500L
private const val PREBUFFER_SEEK_TOLERANCE_MS = 1_500L
private const val PREBUFFER_MIN_LEAD_MS = 1_500L
private const val PREBUFFER_POLL_INTERVAL_MS = 50L
private const val CUTOVER_JOIN_BUDGET_MS = 3_000L
private const val CUTOVER_CATCHUP_SEEK_TOLERANCE_MS = 400L
private const val FOCUS_DENIED_RETRY_DELAY_MS = 250L
private const val HANDOFF_MUTE_WATCHDOG_MS = 5_000L
private const val RECONCILIATION_PLAYING_MS = 10_000L
private const val RECONCILIATION_PAUSED_MS = 30_000L
private const val CLOCK_BURST_PROBES = 3
private const val CLOCK_BURST_SPACING_MS = 250L
