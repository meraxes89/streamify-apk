package com.streamify.continuity.bridge

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.repository.ListenTogetherRepository
import com.streamify.continuity.ConnectRole
import com.streamify.continuity.ConnectSessionCoordinator
import com.streamify.continuity.ConnectTransportPort
import com.streamify.continuity.ContinuityEffect
import com.streamify.continuity.HandoffClaimOutcome
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.continuity.queue.FractionalQueueEngine
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.RealtimeEvent
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.PlaybackHandoffDto
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.time.Clock

data class ConnectOnlineDevice(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val isActiveSpeaker: Boolean = false,
)

/**
 * Seam over `core/`'s [MediaPlayerHandler] so `ConnectPlaybackBridge` stays testable
 * without Media3/libmpv runtimes and never edits `core/`.
 */
interface ConnectPlayerPort {
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun skipNext()
    fun skipPrev()
    fun setVolumePercent(volumePct: Int)
    fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean)
    fun loadTrackWithSummary(
        summary: ConnectQueueWindowItem,
        positionMs: Long,
        mutedPreBuffer: Boolean,
        onComplete: () -> Unit = {},
    ) {
        loadTrackWithSummary(summary, positionMs, mutedPreBuffer)
        onComplete()
    }
    fun applyQueueCommand(cmd: ConnectCommand, onComplete: () -> Unit) {
        applyQueueCommand(cmd)
        onComplete()
    }
    fun applyQueueCommand(cmd: ConnectCommand) = Unit
    fun setShuffle(enabled: Boolean) = Unit
    fun setRepeat(mode: ConnectRepeatMode) = Unit
}

class MediaPlayerHandlerConnectPort(
    private val handler: MediaPlayerHandler,
    private val portScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) : ConnectPlayerPort {
    override fun play() {
        portScope.launch {
            if (!handler.controlState.value.isPlaying) {
                handler.onPlayerEvent(com.maxrave.domain.mediaservice.handler.PlayerEvent.PlayPause)
            }
        }
    }

    override fun pause() {
        portScope.launch {
            if (handler.controlState.value.isPlaying) {
                handler.onPlayerEvent(com.maxrave.domain.mediaservice.handler.PlayerEvent.PlayPause)
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        // Main, like play/pause above: Media3 throws if the player is touched off its
        // application thread, and callers here may be on any dispatcher.
        portScope.launch {
            handler.player.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    override fun skipNext() {
        portScope.launch {
            handler.onPlayerEvent(com.maxrave.domain.mediaservice.handler.PlayerEvent.Next)
        }
    }

    override fun skipPrev() {
        portScope.launch {
            handler.onPlayerEvent(com.maxrave.domain.mediaservice.handler.PlayerEvent.Previous)
        }
    }

    override fun setVolumePercent(volumePct: Int) {
        portScope.launch {
            handler.player.volume = (volumePct.coerceIn(0, 100) / 100f)
        }
    }

    override fun setShuffle(enabled: Boolean) {
        portScope.launch {
            if (handler.controlState.value.isShuffle != enabled) {
                handler.onPlayerEvent(PlayerEvent.Shuffle)
            }
        }
    }

    override fun setRepeat(mode: ConnectRepeatMode) {
        portScope.launch {
            val target = when (mode) {
                ConnectRepeatMode.OFF -> RepeatState.None
                ConnectRepeatMode.ALL -> RepeatState.All
                ConnectRepeatMode.ONE -> RepeatState.One
            }
            var steps = 0
            while (handler.controlState.value.repeatState != target && steps < 3) {
                handler.onPlayerEvent(PlayerEvent.Repeat)
                steps++
            }
        }
    }

    override fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
        loadTrackInternal(
            track = com.maxrave.domain.data.model.browse.album.Track(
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

    override fun loadTrackWithSummary(
        summary: ConnectQueueWindowItem,
        positionMs: Long,
        mutedPreBuffer: Boolean,
        onComplete: () -> Unit,
    ) {
        loadTrackInternal(summary.toCatalogTrack(), positionMs, mutedPreBuffer, onComplete)
    }

    override fun applyQueueCommand(cmd: ConnectCommand, onComplete: () -> Unit) {
        portScope.launch {
            try {
                when (cmd.type) {
                    ConnectCommandType.QUEUE_INSERT -> {
                        val tracks = ArrayList(cmd.items.map { it.toCatalogTrack() })
                        if (tracks.isNotEmpty()) {
                            handler.loadMoreCatalog(tracks, isAddToQueue = true)
                        }
                    }
                    ConnectCommandType.QUEUE_DELETE -> {
                        val queue = handler.queueData.value?.data?.listTracks ?: return@launch
                        val targetId = cmd.trackId ?: cmd.queueItemId ?: return@launch
                        val idx = queue.indexOfFirst { it.videoId == targetId }
                        if (idx >= 0) {
                            handler.removeMediaItem(idx)
                        }
                    }
                    ConnectCommandType.SET_QUEUE -> {
                        val tracks = ArrayList(cmd.items.map { it.toCatalogTrack() })
                        if (tracks.isNotEmpty()) {
                            handler.loadMoreCatalog(tracks, isAddToQueue = false)
                        }
                    }
                    else -> Unit
                }
            } finally {
                onComplete()
            }
        }
    }

    private fun loadTrackInternal(
        track: com.maxrave.domain.data.model.browse.album.Track,
        positionMs: Long,
        mutedPreBuffer: Boolean,
        onComplete: () -> Unit = {},
    ) {
        // Whole body on Main (see seekTo): volume/seek touch the player directly.
        portScope.launch {
            try {
                handler.player.volume = if (mutedPreBuffer) 0f else 1f
                val currentId = handler.nowPlayingState.value.songEntity?.videoId
                if (currentId == track.videoId) {
                    handler.player.seekTo(positionMs.coerceAtLeast(0L))
                    if (!mutedPreBuffer) play()
                } else {
                    handler.loadMoreCatalog(arrayListOf(track), isAddToQueue = false)
                    if (positionMs > 0L) {
                        handler.player.seekTo(positionMs)
                    }
                }
            } finally {
                onComplete()
            }
        }
    }
}

class SupabaseConnectTransport(
    private val realtimeClient: SupabaseRealtimeClient,
    private val presenceClient: PlaneCPresenceClient,
    private val deviceInfo: PlatformDeviceInfo,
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
        return when (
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
        ) {
            is RpcResult.Ok -> {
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
    private val nowLocalMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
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

    @Volatile
    private var activeCausalToken: Long = 0L

    @Volatile
    private var isApplyingRemoteQueueMutation: Boolean = false

    @Volatile
    private var started: Boolean = false

    @Volatile
    private var activeSelfDeviceId: String? = null

    @Volatile
    private var lastPauseCheckpointAtMs: Long = 0L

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

        // 1. Quarantine air-gap: VAULT_PRIVATE or ListenTogether detaches S29 before serialization.
        if (originGate != null || listenTogetherRepository != null) {
            activeScope.launch {
                val originFlow = originGate?.origin ?: MutableStateFlow(PlaybackOrigin.CATALOG)
                val roomFlow = listenTogetherRepository?.room?.map { it.inRoom }?.distinctUntilChanged()
                    ?: MutableStateFlow(false)
                combine(originFlow, roomFlow) { origin, inRoom ->
                    when {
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

        // 3. Coordinator effects -> MediaPlayerHandler (with causal token tagging)
        // On mainDispatcher: handleEffect seeks/volumes and reads player position/duration.
        activeScope.launch(mainDispatcher) {
            coordinator.effects.collect { effect ->
                handleEffect(effect)
            }
        }

        // 4. Observe local player transitions when ACTIVE_SPEAKER
        // On mainDispatcher: the collectors read getProgress()/getPlayerDuration()/player.volume.
        mediaPlayerHandler?.let { handler ->
            activeScope.launch(mainDispatcher) {
                handler.controlState
                    .map { Triple(it.isPlaying, it.isShuffle, it.repeatState.toConnectRepeatMode()) }
                    .distinctUntilChanged()
                    .collect { (isPlaying, isShuffle, repeatMode) ->
                        if (isApplyingRemoteQueueMutation) return@collect
                        if (activeCausalToken != 0L) {
                            activeCausalToken = 0L
                            return@collect
                        }
                        if (coordinator.state.value.role == ConnectRole.ACTIVE_SPEAKER) {
                            val pos = handler.getProgress().coerceAtLeast(0L)
                            val dur = handler.getPlayerDuration().coerceAtLeast(0L)
                            val vol = (handler.player.volume * 100f).toInt().coerceIn(0, 100)
                            coordinator.publishLocalPlayerState(
                                isPlaying = isPlaying,
                                isBuffering = false,
                                positionMs = pos,
                                durationMs = dur,
                                volumePct = vol,
                                currentQueueItemId = coordinator.state.value.currentQueueItemId,
                                shuffleEnabled = isShuffle,
                                repeatMode = repeatMode,
                            )
                        }
                    }
            }

            activeScope.launch(mainDispatcher) {
                handler.nowPlayingState
                    .map { it.songEntity?.videoId to it.songEntity?.title }
                    .distinctUntilChanged()
                    .collect { (videoId, title) ->
                        if (isApplyingRemoteQueueMutation) return@collect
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
                            ConnectRole.IDLE -> {
                                coordinator.becomeActiveSpeaker(
                                    epoch = coordinator.state.value.handoffEpoch.coerceAtLeast(1L),
                                    track = item,
                                    isPlaying = handler.controlState.value.isPlaying,
                                    positionMs = handler.getProgress().coerceAtLeast(0L),
                                )
                                announcePresence(selfDeviceId)
                            }
                            ConnectRole.ACTIVE_SPEAKER -> {
                                val control = handler.controlState.value
                                val dur = handler.getPlayerDuration().takeIf { it > 0L } ?: item.durationMs
                                val pos = handler.getProgress().coerceAtLeast(0L)
                                val vol = (handler.player.volume * 100f).toInt().coerceIn(0, 100)
                                coordinator.publishLocalPlayerState(
                                    isPlaying = control.isPlaying,
                                    isBuffering = false,
                                    positionMs = pos,
                                    durationMs = dur,
                                    volumePct = vol,
                                    currentQueueItemId = item.queueItemId,
                                    shuffleEnabled = control.isShuffle,
                                    repeatMode = control.repeatState.toConnectRepeatMode(),
                                    currentTrack = item,
                                )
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

    private suspend fun checkpointActiveSpeakerIfValid(selfDeviceId: String) {
        val client = presenceClient ?: return
        val s = coordinator.state.value
        if (s.role != ConnectRole.ACTIVE_SPEAKER) return
        val activeTrack = s.windowTracks.firstOrNull { it.queueItemId == s.currentQueueItemId }
            ?: s.windowTracks.firstOrNull()
            ?: return
        if (activeTrack.title.isBlank()) return
        val dur = s.durationMs.takeIf { it > 0L } ?: activeTrack.durationMs.takeIf { it > 0L } ?: return
        val serverNow = realtimeClient.clockFilter.currentServerTimeMs(nowLocalMs())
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
        bridgeScope?.cancel()
        bridgeScope = null
        started = false
        activeSelfDeviceId = null
        activeCausalToken = 0L
        isApplyingRemoteQueueMutation = false
        lastPauseCheckpointAtMs = 0L
        _onlineDevices.value = emptyList()
        _dormantHandoff.value = null
    }

    private fun handleEffect(effect: ContinuityEffect) {
        when (effect) {
            is ContinuityEffect.ApplyInboundCommand -> {
                val cmd = effect.command
                val mutatesControlState = cmd.type == ConnectCommandType.PLAY ||
                    cmd.type == ConnectCommandType.PAUSE ||
                    cmd.type == ConnectCommandType.SET_SHUFFLE ||
                    cmd.type == ConnectCommandType.SET_REPEAT
                if (mutatesControlState) {
                    activeCausalToken = effect.causalToken
                }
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
                        isApplyingRemoteQueueMutation = true
                        if (summary != null) {
                            playerPort.loadTrackWithSummary(
                                summary = summary,
                                positionMs = cmd.positionMs ?: 0L,
                                mutedPreBuffer = false,
                                onComplete = { isApplyingRemoteQueueMutation = false },
                            )
                        } else {
                            playerPort.loadTrackAndPlay(tid, cmd.positionMs ?: 0L, mutedPreBuffer = false)
                            isApplyingRemoteQueueMutation = false
                        }
                    }
                    ConnectCommandType.QUEUE_INSERT,
                    ConnectCommandType.QUEUE_MOVE,
                    ConnectCommandType.QUEUE_DELETE,
                    ConnectCommandType.SET_QUEUE,
                    -> {
                        isApplyingRemoteQueueMutation = true
                        playerPort.applyQueueCommand(
                            cmd = cmd,
                            onComplete = { isApplyingRemoteQueueMutation = false },
                        )
                        return
                    }
                    ConnectCommandType.TRANSFER_TO_DEVICE -> return
                }
                val handler = mediaPlayerHandler
                coordinator.publishLocalPlayerState(
                    isPlaying = if (cmd.type == ConnectCommandType.PLAY) true else if (cmd.type == ConnectCommandType.PAUSE) false else handler?.controlState?.value?.isPlaying ?: false,
                    isBuffering = false,
                    positionMs = cmd.positionMs ?: handler?.getProgress()?.coerceAtLeast(0L) ?: 0L,
                    durationMs = handler?.getPlayerDuration()?.coerceAtLeast(0L) ?: coordinator.state.value.durationMs,
                    volumePct = cmd.volumePct ?: coordinator.state.value.volumePct,
                    currentQueueItemId = coordinator.state.value.currentQueueItemId,
                    lastCmdId = cmd.cmdId,
                    shuffleEnabled = cmd.shuffleEnabled ?: coordinator.state.value.shuffleEnabled,
                    repeatMode = cmd.repeatMode ?: coordinator.state.value.repeatMode,
                )
            }
            is ContinuityEffect.PreMuteForHandoff -> {
                activeCausalToken = coordinator.arbitrator.nextCausalMutationToken()
                playerPort.setVolumePercent(0)
                playerPort.pause()
            }
            is ContinuityEffect.RestoreAudioAfterRollback -> {
                activeCausalToken = coordinator.arbitrator.nextCausalMutationToken()
                playerPort.setVolumePercent(coordinator.state.value.volumePct)
                playerPort.play()
            }
            is ContinuityEffect.StartMutedPreBuffer -> {
                effect.trackId?.let { playerPort.loadTrackAndPlay(it, effect.positionMs, mutedPreBuffer = true) }
            }
            is ContinuityEffect.UnmuteAndPlay -> {
                activeCausalToken = coordinator.arbitrator.nextCausalMutationToken()
                playerPort.setVolumePercent(coordinator.state.value.volumePct)
                playerPort.seekTo(effect.positionMs)
                playerPort.play()
            }
            ContinuityEffect.AbortMutedPreBuffer -> {
                playerPort.pause()
                playerPort.setVolumePercent(coordinator.state.value.volumePct)
            }
            ContinuityEffect.YieldAndPauseLocalAudio -> {
                activeCausalToken = coordinator.arbitrator.nextCausalMutationToken()
                playerPort.pause()
            }
        }
    }

    private suspend fun hydrateFromLivePresence(selfDeviceId: String) {
        val client = presenceClient ?: return
        val res = client.getLivePresence(excludeDeviceId = selfDeviceId)
        if (res !is RpcResult.Ok) return
        val data = res.data
        val serverNow = data.serverTimeMs ?: Clock.System.now().toEpochMilliseconds()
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
            // Active owner is offline/crashed: keep as dormant resumable checkpoint instead of fake-live speaker.
            _dormantHandoff.value = handoff
        }
    }

    private fun announcePresence(selfDeviceId: String) {
        val isActive = coordinator.state.value.role == ConnectRole.ACTIVE_SPEAKER
        realtimeClient.trackPresence(
            buildJsonObject {
                put("device_id", selfDeviceId)
                put("device_name", deviceInfo.deviceModel)
                put("platform", deviceInfo.platform)
                put("is_active_speaker", isActive)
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

private const val CHECKPOINT_DEBOUNCE_MS = 500L
private const val MIN_PAUSE_FLUSH_INTERVAL_MS = 2_000L
