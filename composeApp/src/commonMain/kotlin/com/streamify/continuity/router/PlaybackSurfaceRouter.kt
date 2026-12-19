package com.streamify.continuity.router

import com.streamify.continuity.ConnectRole
import com.streamify.continuity.ConnectSessionCoordinator
import com.streamify.continuity.ConnectSessionState
import com.streamify.continuity.bridge.ConnectOnlineDevice
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock

/**
 * Virtualized UI-facing projection of [ConnectSessionCoordinator] for `MiniPlayer`,
 * `NowPlayingScreen`, and `SharedViewModel`.
 */
data class PlaybackSurfaceState(
    val isRemoteControlling: Boolean = false,
    val isDormant: Boolean = false,
    val hasOtherOnlineDevices: Boolean = false,
    val activeDeviceId: String? = null,
    val activeDeviceName: String? = null,
    val activeDevicePlatform: String? = null,
    val remoteTrack: ConnectQueueWindowItem? = null,
    val isPlaying: Boolean = false,
    val playheadMs: Long = 0L,
    val durationMs: Long = 0L,
    val volumePct: Int = 100,
    val shuffleEnabled: Boolean = false,
    val repeatMode: ConnectRepeatMode = ConnectRepeatMode.OFF,
    val windowTracks: List<ConnectQueueWindowItem> = emptyList(),
    val currentQueueItemId: String? = null,
) {
    val activeTargetBanner: String?
        get() = when {
            isRemoteControlling -> "Playing on ${activeDeviceName ?: "Remote device"}"
            isDormant -> "Last played on ${activeDeviceName ?: "Another device"}"
            else -> null
        }
}

/**
 * Single domain facade above UI surfaces (`App.kt`, `MiniPlayer`, `NowPlayingScreen`,
 * `SharedViewModel`) that routes transport and track-play actions to either the
 * remote active speaker (`ConnectSessionCoordinator`) or local playback.
 */
class PlaybackSurfaceRouter(
    private val bridge: ConnectPlaybackBridge,
    private val realtimeClient: SupabaseRealtimeClient,
    private val nowLocalMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val coordinator: ConnectSessionCoordinator get() = bridge.coordinator
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private data class PendingSeek(
        val targetMs: Long,
        val anchorLocalMs: Long,
        val issuedAtSeq: Long,
        val expiresAtLocalMs: Long,
    )

    private val _state = MutableStateFlow(PlaybackSurfaceState())
    val state: StateFlow<PlaybackSurfaceState> = _state.asStateFlow()

    private var tickerJob: Job? = null
    private var swipeDebounceJob: Job? = null

    @OptIn(ExperimentalAtomicApi::class)
    private val pendingSeek = AtomicReference<PendingSeek?>(null)

    @Volatile
    private var isUserScrubbing: Boolean = false

    val isControllingNow: Boolean
        get() = coordinator.state.value.role == ConnectRole.CONTROLLER

    val currentActiveDeviceId: String?
        get() = coordinator.state.value.activeDeviceId

    val currentHandoffEpoch: Long
        get() = coordinator.state.value.handoffEpoch

    init {
        scope.launch {
            combine(coordinator.state, bridge.onlineDevices) { session, devices ->
                projectState(session, devices)
            }.collect { projected ->
                _state.value = projected
                updateTicker(projected.isRemoteControlling && projected.isPlaying)
            }
        }
    }

    private fun projectState(
        session: ConnectSessionState,
        devices: List<ConnectOnlineDevice>,
    ): PlaybackSurfaceState {
        val hasOthers = devices.any { it.deviceId != session.selfDeviceId }
        val isControlling = session.role == ConnectRole.CONTROLLER
        val isDormant = session.role == ConnectRole.DORMANT
        if (!isControlling && !isDormant) {
            return PlaybackSurfaceState(
                isRemoteControlling = false,
                isDormant = false,
                hasOtherOnlineDevices = hasOthers,
                activeDeviceId = session.activeDeviceId,
                isPlaying = session.isPlaying,
                volumePct = session.volumePct,
                shuffleEnabled = session.shuffleEnabled,
                repeatMode = session.repeatMode,
                windowTracks = session.windowTracks,
                currentQueueItemId = session.currentQueueItemId,
            )
        }
        val activeDev = devices.firstOrNull { it.deviceId == session.activeDeviceId }
        val track = session.windowTracks.firstOrNull { it.queueItemId == session.currentQueueItemId }
            ?: session.windowTracks.firstOrNull()
        val nowLocal = nowLocalMs()
        val serverNow = realtimeClient.clockFilter.currentServerTimeMs(nowLocal)
        val effectivePlayhead = if (isUserScrubbing) {
            _state.value.playheadMs
        } else if (isDormant) {
            session.anchorPosMs
        } else {
            resolvePlayheadWithPendingSeek(session, nowLocal, serverNow)
        }
        return PlaybackSurfaceState(
            isRemoteControlling = isControlling,
            isDormant = isDormant,
            hasOtherOnlineDevices = hasOthers,
            activeDeviceId = session.activeDeviceId,
            activeDeviceName = activeDev?.deviceName ?: if (isDormant) "Another device" else "Remote device",
            activeDevicePlatform = activeDev?.platform,
            remoteTrack = track,
            isPlaying = if (isDormant) false else session.isPlaying,
            playheadMs = effectivePlayhead,
            durationMs = session.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L),
            volumePct = session.volumePct,
            shuffleEnabled = session.shuffleEnabled,
            repeatMode = session.repeatMode,
            windowTracks = session.windowTracks,
            currentQueueItemId = session.currentQueueItemId,
        )
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun resolvePlayheadWithPendingSeek(
        session: ConnectSessionState,
        nowLocal: Long,
        serverNow: Long,
    ): Long {
        val pending = pendingSeek.load()
        if (pending != null) {
            if (session.stateSeq > pending.issuedAtSeq || nowLocal >= pending.expiresAtLocalMs) {
                pendingSeek.compareAndSet(pending, null)
            } else {
                val elapsed = if (session.isPlaying) (nowLocal - pending.anchorLocalMs).coerceAtLeast(0L) else 0L
                val maxDur = session.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                return (pending.targetMs + elapsed).coerceIn(0L, maxDur)
            }
        }
        return session.computePlayheadMs(serverNow)
    }

    private fun updateTicker(shouldTick: Boolean) {
        if (shouldTick) {
            if (tickerJob?.isActive == true) return
            tickerJob = scope.launch {
                while (isActive) {
                    delay(TICKER_INTERVAL_MS)
                    val cur = coordinator.state.value
                    if (cur.role == ConnectRole.CONTROLLER && cur.isPlaying && !isUserScrubbing) {
                        val nowLocal = nowLocalMs()
                        val serverNow = realtimeClient.clockFilter.currentServerTimeMs(nowLocal)
                        _state.value = _state.value.copy(
                            playheadMs = resolvePlayheadWithPendingSeek(cur, nowLocal, serverNow),
                        )
                    }
                }
            }
        } else {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    fun setUserScrubbing(scrubbing: Boolean, previewPositionMs: Long? = null) {
        isUserScrubbing = scrubbing
        if (scrubbing && previewPositionMs != null) {
            _state.value = _state.value.copy(playheadMs = previewPositionMs.coerceAtLeast(0L))
        }
    }

    /** Returns `true` if handled remotely as `CONTROLLER` or resumed from `DORMANT`. */
    fun onPlayPause(): Boolean {
        val session = coordinator.state.value
        if (session.role == ConnectRole.DORMANT) {
            coordinator.requestHandoffToSelf()
            return true
        }
        if (session.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(
            if (session.isPlaying) ConnectCommandType.PAUSE else ConnectCommandType.PLAY,
        )
        return true
    }

    fun onSkipNext(): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(ConnectCommandType.SKIP_NEXT)
        return true
    }

    fun onSkipPrevious(): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(ConnectCommandType.SKIP_PREV)
        return true
    }

    @OptIn(ExperimentalAtomicApi::class)
    fun onSeekTo(positionMs: Long): Boolean {
        val clamped = positionMs.coerceAtLeast(0L)
        val cur = coordinator.state.value
        if (cur.role != ConnectRole.CONTROLLER) {
            bridge.onLocalSeek(clamped)
            return false
        }
        val nowLocal = nowLocalMs()
        pendingSeek.store(
            PendingSeek(
                targetMs = clamped,
                anchorLocalMs = nowLocal,
                issuedAtSeq = cur.stateSeq,
                expiresAtLocalMs = nowLocal + PENDING_SEEK_TIMEOUT_MS,
            ),
        )
        _state.value = _state.value.copy(playheadMs = clamped)
        coordinator.sendCommand(ConnectCommandType.SEEK, positionMs = clamped)
        return true
    }

    fun onSetVolume(volumePct: Int): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(ConnectCommandType.SET_VOLUME, volumePct = volumePct.coerceIn(0, 100))
        return true
    }

    fun onToggleShuffle(): Boolean {
        val session = coordinator.state.value
        if (session.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(ConnectCommandType.SET_SHUFFLE, shuffleEnabled = !session.shuffleEnabled)
        return true
    }

    fun onCycleRepeat(): Boolean {
        val session = coordinator.state.value
        if (session.role != ConnectRole.CONTROLLER) return false
        val next = when (session.repeatMode) {
            ConnectRepeatMode.OFF -> ConnectRepeatMode.ALL
            ConnectRepeatMode.ALL -> ConnectRepeatMode.ONE
            ConnectRepeatMode.ONE -> ConnectRepeatMode.OFF
        }
        coordinator.sendCommand(ConnectCommandType.SET_REPEAT, repeatMode = next)
        return true
    }

    /**
     * Spotify rule: tapping a track while controlling a remote speaker routes `PLAY_TRACK`
     * to the active speaker instead of starting split-brain local audio.
     */
    fun onPlayTrackRequested(
        trackId: String,
        trackSummary: ConnectQueueWindowItem? = null,
    ): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        coordinator.sendCommand(
            type = ConnectCommandType.PLAY_TRACK,
            trackId = trackId,
            positionMs = 0L,
            trackSummary = trackSummary,
        )
        return true
    }

    /**
     * Dispatches an atomic `SET_QUEUE` command with an asymmetric 50-track window
     * (`-10` behind / `+39` ahead of [startTrackId]) and lightweight context metadata
     * so large playlists never exceed Supabase Realtime broadcast limits.
     */
    fun onSetQueueAndPlayRequested(
        queueTracks: List<ConnectQueueWindowItem>,
        startTrackId: String,
        sourceContext: String? = null,
        sourceId: String? = null,
        startIndex: Int? = null,
    ): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        if (queueTracks.isEmpty()) {
            return onPlayTrackRequested(startTrackId)
        }
        val window = sliceAsymmetricWindow(queueTracks, startTrackId, startIndex)
        val summary = if (startIndex != null && startIndex in queueTracks.indices) {
            val targetItem = queueTracks[startIndex]
            window.firstOrNull { it.queueItemId == targetItem.queueItemId }
                ?: window.firstOrNull { it.trackId == startTrackId }
                ?: window.first()
        } else {
            window.firstOrNull { it.trackId == startTrackId } ?: window.first()
        }
        coordinator.sendCommand(
            type = ConnectCommandType.SET_QUEUE,
            trackId = summary.trackId,
            positionMs = 0L,
            sourceContext = sourceContext,
            sourceId = sourceId,
            items = window,
            trackSummary = summary,
        )
        return true
    }

    /**
     * Routes `playNext` (`insertNext = true`) or `addToQueue` (`insertNext = false`)
     * to the active remote speaker when controlling.
     */
    fun onQueueInsertRequested(
        items: List<ConnectQueueWindowItem>,
        insertNext: Boolean,
    ): Boolean {
        if (coordinator.state.value.role != ConnectRole.CONTROLLER) return false
        if (items.isEmpty()) return true
        coordinator.sendCommand(
            type = ConnectCommandType.QUEUE_INSERT,
            sortKey = if (insertNext) QUEUE_INSERT_NEXT_MARKER else null,
            items = items,
        )
        return true
    }

    fun onQueueMoveRequested(fromIndex: Int, toIndex: Int): Boolean {
        val cur = coordinator.state.value
        if (cur.role != ConnectRole.CONTROLLER) return false
        val win = cur.windowTracks
        val moved = win.getOrNull(fromIndex) ?: return true
        if (fromIndex == toIndex || toIndex !in win.indices) return true
        val without = win.toMutableList().apply { removeAt(fromIndex) }
        val insertIdx = toIndex.coerceIn(0, without.size)
        val before = if (insertIdx > 0) without[insertIdx - 1].sortKey else null
        val after = if (insertIdx < without.size) without[insertIdx].sortKey else null
        val newSortKey = if (before != null && after != null && before >= after) {
            before
        } else {
            com.streamify.continuity.queue.FractionalQueueEngine.keyBetween(before, after)
        }
        coordinator.sendCommand(
            type = ConnectCommandType.QUEUE_MOVE,
            queueItemId = moved.queueItemId,
            trackId = moved.trackId,
            sortKey = newSortKey,
        )
        return true
    }

    fun onQueueMoveToPlayNextRequested(index: Int): Boolean {
        val cur = coordinator.state.value
        if (cur.role != ConnectRole.CONTROLLER) return false
        val win = cur.windowTracks
        if (index !in win.indices) return true
        val currentIdx = win.indexOfFirst { it.queueItemId == cur.currentQueueItemId }
            .takeIf { it >= 0 } ?: 0
        val targetIndex = if (index < currentIdx) currentIdx else (currentIdx + 1).coerceAtMost(win.lastIndex)
        return onQueueMoveRequested(fromIndex = index, toIndex = targetIndex)
    }

    fun onQueueDeleteRequested(index: Int): Boolean {
        val cur = coordinator.state.value
        if (cur.role != ConnectRole.CONTROLLER) return false
        val target = cur.windowTracks.getOrNull(index) ?: return true
        coordinator.sendCommand(
            type = ConnectCommandType.QUEUE_DELETE,
            queueItemId = target.queueItemId,
            trackId = target.trackId,
        )
        return true
    }

    /**
     * Routes a queue index tap (or debounced artwork pager swipe) to `PLAY_TRACK` on the speaker.
     */
    fun onPlayQueueIndexRequested(
        index: Int,
        debounced: Boolean = false,
    ): Boolean {
        val cur = coordinator.state.value
        if (cur.role != ConnectRole.CONTROLLER) return false
        val target = cur.windowTracks.getOrNull(index) ?: return true
        if (!debounced) {
            swipeDebounceJob?.cancel()
            coordinator.sendCommand(
                type = ConnectCommandType.PLAY_TRACK,
                trackId = target.trackId,
                positionMs = 0L,
                trackSummary = target,
            )
            return true
        }
        swipeDebounceJob?.cancel()
        swipeDebounceJob = scope.launch {
            delay(SWIPE_DEBOUNCE_MS)
            if (coordinator.state.value.role == ConnectRole.CONTROLLER) {
                coordinator.sendCommand(
                    type = ConnectCommandType.PLAY_TRACK,
                    trackId = target.trackId,
                    positionMs = 0L,
                    trackSummary = target,
                )
            }
        }
        return true
    }

    fun transferPlaybackToSelf() {
        coordinator.requestHandoffToSelf()
    }

    fun close() {
        swipeDebounceJob?.cancel()
        swipeDebounceJob = null
        tickerJob?.cancel()
        tickerJob = null
        scope.cancel()
    }

    companion object {
        const val TICKER_INTERVAL_MS = 250L
        const val PENDING_SEEK_TIMEOUT_MS = 1_500L
        const val SWIPE_DEBOUNCE_MS = 150L
        const val QUEUE_WINDOW_MAX = 50
        const val QUEUE_WINDOW_BEHIND = 10
        const val QUEUE_INSERT_NEXT_MARKER = "NEXT"

        fun sliceAsymmetricWindow(
            tracks: List<ConnectQueueWindowItem>,
            startTrackId: String,
            startIndex: Int? = null,
        ): List<ConnectQueueWindowItem> {
            if (tracks.size <= QUEUE_WINDOW_MAX) return tracks
            val idx = if (startIndex != null && startIndex in tracks.indices) {
                startIndex
            } else {
                tracks.indexOfFirst { it.trackId == startTrackId }.coerceAtLeast(0)
            }
            var start = (idx - QUEUE_WINDOW_BEHIND).coerceAtLeast(0)
            val endExclusive = (start + QUEUE_WINDOW_MAX).coerceAtMost(tracks.size)
            if (endExclusive - start < QUEUE_WINDOW_MAX) {
                start = (endExclusive - QUEUE_WINDOW_MAX).coerceAtLeast(0)
            }
            return tracks.subList(start, endExclusive)
        }
    }
}
