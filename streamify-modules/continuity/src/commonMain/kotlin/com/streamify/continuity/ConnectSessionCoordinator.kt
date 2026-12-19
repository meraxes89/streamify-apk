package com.streamify.continuity

import com.streamify.continuity.arbiter.PlaybackCommandArbitrator
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectEventNames
import com.streamify.continuity.protocol.ConnectHandoffClaim
import com.streamify.continuity.protocol.ConnectHandoffIntent
import com.streamify.continuity.protocol.ConnectQueueDeltaBatch
import com.streamify.continuity.protocol.ConnectQueueFullRequest
import com.streamify.continuity.protocol.ConnectQueueFullResponse
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.continuity.protocol.ConnectStateSync
import com.streamify.continuity.queue.FractionalQueueEngine
import com.streamify.continuity.queue.QueueWindowProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

enum class ConnectRole {
    IDLE,
    CLAIMING_EPOCH,
    CONTROLLER,
    ACTIVE_SPEAKER,
    HANDOFF_PENDING,
    DORMANT,
    QUARANTINED,
}

sealed interface HandoffClaimOutcome {
    data class Won(val newEpoch: Long) : HandoffClaimOutcome
    data class Conflict(val winnerDeviceId: String, val winnerEpoch: Long) : HandoffClaimOutcome
    data class Failed(val reason: String) : HandoffClaimOutcome
}

interface ConnectTransportPort {
    fun broadcast(eventName: String, payload: JsonObject): Boolean
    suspend fun claimEpoch(
        expectedEpoch: Long,
        deviceId: String,
        trackId: String?,
        positionMs: Long,
        durationMs: Long?,
        sourceContext: String,
        sourceId: String?,
        trackTitle: String? = null,
        artistName: String? = null,
        artworkUrl: String? = null,
    ): HandoffClaimOutcome
}

/**
 * Self-contained authoritative payload carried on `UnmuteAndPlay` / `HANDOFF_CLAIM` so a cold
 * receiver with empty `windowTracks` can load inline before unmuting (never plays an empty queue).
 */
data class HandoffTrackPayload(
    val handoffEpoch: Long,
    val queueItemId: String,
    val trackId: String,
    val trackSnapshot: ConnectQueueWindowItem? = null,
    val anchorPositionMs: Long,
    val anchorServerTimeMs: Long,
    val shouldPlay: Boolean,
    val queueVersion: Long,
)

sealed interface ContinuityEffect {
    data class ApplyInboundCommand(val command: ConnectCommand, val causalToken: Long) : ContinuityEffect
    data class PreMuteForHandoff(val intentId: String) : ContinuityEffect
    data class RestoreAudioAfterRollback(val intentId: String) : ContinuityEffect
    data class StartMutedPreBuffer(val trackId: String?, val positionMs: Long) : ContinuityEffect
    data class UnmuteAndPlay(
        val epoch: Long,
        val positionMs: Long,
        val payload: HandoffTrackPayload? = null,
    ) : ContinuityEffect
    data object AbortMutedPreBuffer : ContinuityEffect
    data object YieldAndPauseLocalAudio : ContinuityEffect
}

enum class QueueWindowHydration {
    EMPTY,
    PREVIEW_ONLY,
    FULL,
}

/**
 * Synchronous hardware-truth sample read on the playback control thread (Main on Android).
 * Active Speakers sample this directly for heartbeats and buffering transitions rather than
 * echoing their own dead-reckoned clock.
 */
data class HardwarePlaybackSnapshot(
    val queueItemId: String,
    val trackId: String,
    val queueVersion: Long,
    val positionMs: Long,
    val bufferedPositionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: ConnectRepeatMode = ConnectRepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val sampledAtMonoMs: Long = 0L,
) {
    val effectiveRate: Float
        get() = if (isPlaying && !isBuffering) playbackSpeed else 0f
}

data class ConnectSessionState(
    val selfDeviceId: String = "",
    val role: ConnectRole = ConnectRole.IDLE,
    val activeDeviceId: String? = null,
    val handoffEpoch: Long = 0L,
    val stateSeq: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val playbackRate: Float = 1.0f,
    val volumePct: Int = 100,
    val anchorPosMs: Long = 0L,
    val anchorServerMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentQueueItemId: String? = null,
    val sourceContext: String = "unknown",
    val sourceId: String? = null,
    val continuationToken: String? = null,
    val shuffleEnabled: Boolean = false,
    val repeatMode: ConnectRepeatMode = ConnectRepeatMode.OFF,
    val queueVersion: Long = 0L,
    val queueHash: String = "0",
    val windowTracks: List<ConnectQueueWindowItem> = emptyList(),
    val windowHydration: QueueWindowHydration = QueueWindowHydration.EMPTY,
    val pendingCmdId: String? = null,
    val quarantineReason: String? = null,
) {
    fun computePlayheadMs(nowServerMs: Long): Long {
        val effectiveRate = if (isPlaying && !isBuffering) playbackRate else 0f
        val elapsed = (nowServerMs - anchorServerMs).coerceAtLeast(0L)
        val raw = anchorPosMs + (elapsed * effectiveRate).toLong()
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }
}

/**
 * Pure-KMP deterministic state machine for `S29` Streamify Connect.
 */
class ConnectSessionCoordinator(
    private val transport: ConnectTransportPort,
    private val nowServerMs: () -> Long,
    private val idGenerator: () -> String = { FractionalQueueEngine.generateUuidV7(nowServerMs()) },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var scope = CoroutineScope(SupervisorJob() + dispatcher)
    val arbitrator = PlaybackCommandArbitrator()
    val queueEngine = FractionalQueueEngine()

    private val _state = MutableStateFlow(ConnectSessionState())
    val state: StateFlow<ConnectSessionState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ContinuityEffect>(extraBufferCapacity = 64)
    val effects: SharedFlow<ContinuityEffect> = _effects.asSharedFlow()

    private data class PendingMutation(
        val cmdId: String,
        val baseEpoch: Long,
        val expiresAtServerMs: Long,
        val transform: (ConnectSessionState) -> ConnectSessionState,
    )

    private val lock = CoordinatorLock()
    private var confirmedRemoteState: ConnectSessionState = ConnectSessionState()
    private val pendingMutations = ArrayDeque<PendingMutation>()
    private var lastQueueFullRequestAtMs: Long = 0L
    private var rollbackJob: Job? = null
    private var preMuteRollbackJob: Job? = null
    private var roleBeforeQuarantine: ConnectRole = ConnectRole.IDLE

    fun initialize(selfDeviceId: String) = lock.withLock {
        rollbackJob?.cancel()
        rollbackJob = null
        preMuteRollbackJob?.cancel()
        preMuteRollbackJob = null
        if (!scope.isActive) {
            scope = CoroutineScope(SupervisorJob() + dispatcher)
        }
        pendingMutations.clear()
        lastQueueFullRequestAtMs = 0L
        arbitrator.reset()
        queueEngine.replaceAll(emptyList(), newVersion = 0L)
        roleBeforeQuarantine = ConnectRole.IDLE
        val init = ConnectSessionState(selfDeviceId = selfDeviceId)
        confirmedRemoteState = init
        _state.value = init
    }

    fun shutdown() = lock.withLock {
        rollbackJob?.cancel()
        rollbackJob = null
        preMuteRollbackJob?.cancel()
        preMuteRollbackJob = null
        scope.cancel()
        pendingMutations.clear()
        lastQueueFullRequestAtMs = 0L
        arbitrator.reset()
        queueEngine.replaceAll(emptyList(), newVersion = 0L)
        roleBeforeQuarantine = ConnectRole.IDLE
        val reset = ConnectSessionState()
        confirmedRemoteState = reset
        _state.value = reset
    }

    fun setQuarantined(quarantined: Boolean, reason: String? = null) = lock.withLock {
        val cur = _state.value
        if (quarantined) {
            if (cur.role != ConnectRole.QUARANTINED) {
                roleBeforeQuarantine = when (cur.role) {
                    ConnectRole.HANDOFF_PENDING, ConnectRole.ACTIVE_SPEAKER, ConnectRole.CLAIMING_EPOCH ->
                        if (cur.activeDeviceId != null && cur.activeDeviceId != cur.selfDeviceId) {
                            ConnectRole.CONTROLLER
                        } else {
                            ConnectRole.IDLE
                        }
                    else -> cur.role
                }
            }
            if (cur.role == ConnectRole.HANDOFF_PENDING || preMuteRollbackJob?.isActive == true) {
                _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
            }
            rollbackJob?.cancel()
            preMuteRollbackJob?.cancel()
            pendingMutations.clear()
            val quarantined = cur.copy(
                role = ConnectRole.QUARANTINED,
                quarantineReason = reason ?: "quarantined",
                pendingCmdId = null,
            )
            confirmedRemoteState = quarantined
            _state.value = quarantined
        } else if (cur.role == ConnectRole.QUARANTINED) {
            val restored = cur.copy(
                role = roleBeforeQuarantine,
                quarantineReason = null,
            )
            confirmedRemoteState = confirmedRemoteState.copy(
                role = roleBeforeQuarantine,
                quarantineReason = null,
            )
            _state.value = restored
        }
    }

    /**
     * Marks this device as the active speaker for an initial solo/local session or after handoff.
     */
    fun becomeActiveSpeaker(
        epoch: Long,
        track: ConnectQueueWindowItem?,
        isPlaying: Boolean,
        positionMs: Long,
        volumePct: Int = _state.value.volumePct,
        sourceContext: String = "unknown",
        sourceId: String? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role == ConnectRole.QUARANTINED) return
        if (track != null && queueEngine.orderedItems().none { it.queueItemId == track.queueItemId }) {
            queueEngine.replaceAll(listOf(track), newVersion = 1L)
        }
        val next = cur.copy(
            role = ConnectRole.ACTIVE_SPEAKER,
            activeDeviceId = cur.selfDeviceId,
            handoffEpoch = epoch,
            stateSeq = 1L,
            isPlaying = isPlaying,
            anchorPosMs = positionMs,
            anchorServerMs = nowServerMs(),
            durationMs = track?.durationMs ?: cur.durationMs,
            volumePct = volumePct,
            currentQueueItemId = track?.queueItemId,
            sourceContext = sourceContext,
            sourceId = sourceId,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(track?.queueItemId, QueueWindowProfile.FULL_UI),
            windowHydration = if (queueEngine.version > 0L) QueueWindowHydration.FULL else QueueWindowHydration.EMPTY,
            pendingCmdId = null,
        )
        pendingMutations.clear()
        confirmedRemoteState = next
        _state.value = next
        broadcastStateSync(lastCmdId = null)
    }

    /**
     * Optimistic solo playback start fenced by Postgres `claim_active_playback_epoch`.
     * Local audio plays immediately in [ConnectRole.CLAIMING_EPOCH]; on win it promotes to
     * [ConnectRole.ACTIVE_SPEAKER], and on conflict with another device it yields.
     */
    fun startSoloPlayback(
        track: ConnectQueueWindowItem?,
        isPlaying: Boolean,
        positionMs: Long,
        volumePct: Int = _state.value.volumePct,
        sourceContext: String = "unknown",
        sourceId: String? = null,
    ) {
        val (cur, expectedEpoch) = lock.withLock {
            val state = _state.value
            if (state.role == ConnectRole.QUARANTINED ||
                state.role == ConnectRole.CLAIMING_EPOCH ||
                state.role == ConnectRole.HANDOFF_PENDING
            ) {
                return
            }
            val epoch = state.handoffEpoch
            if (track != null && queueEngine.orderedItems().none { it.queueItemId == track.queueItemId }) {
                queueEngine.replaceAll(listOf(track), newVersion = (queueEngine.version + 1L).coerceAtLeast(1L))
            }
            val claiming = state.copy(
                role = ConnectRole.CLAIMING_EPOCH,
                activeDeviceId = state.selfDeviceId,
                isPlaying = isPlaying,
                anchorPosMs = positionMs,
                anchorServerMs = nowServerMs(),
                durationMs = track?.durationMs ?: state.durationMs,
                volumePct = volumePct,
                currentQueueItemId = track?.queueItemId,
                sourceContext = sourceContext,
                sourceId = sourceId,
                queueVersion = queueEngine.version,
                queueHash = queueEngine.queueHash(),
                windowTracks = queueEngine.windowAround(track?.queueItemId, QueueWindowProfile.FULL_UI),
                windowHydration = if (queueEngine.version > 0L) QueueWindowHydration.FULL else QueueWindowHydration.EMPTY,
                pendingCmdId = null,
            )
            _state.value = claiming
            state to epoch
        }

        scope.launch {
            val outcome = transport.claimEpoch(
                expectedEpoch = expectedEpoch,
                deviceId = cur.selfDeviceId,
                trackId = track?.trackId,
                positionMs = positionMs,
                durationMs = track?.durationMs?.takeIf { it > 0L } ?: cur.durationMs.takeIf { it > 0L },
                sourceContext = sourceContext,
                sourceId = sourceId,
                trackTitle = track?.title?.takeIf { it.isNotBlank() },
                artistName = track?.artist?.takeIf { it.isNotBlank() },
                artworkUrl = track?.artworkUrl,
            )
            lock.withLock {
                val latest = _state.value
                if (latest.role != ConnectRole.CLAIMING_EPOCH) return@withLock

                when (outcome) {
                    is HandoffClaimOutcome.Won -> {
                        val won = latest.copy(
                            role = ConnectRole.ACTIVE_SPEAKER,
                            activeDeviceId = cur.selfDeviceId,
                            handoffEpoch = outcome.newEpoch,
                            stateSeq = 1L,
                            anchorPosMs = latest.computePlayheadMs(nowServerMs()),
                            anchorServerMs = nowServerMs(),
                            pendingCmdId = null,
                        )
                        pendingMutations.clear()
                        confirmedRemoteState = won
                        _state.value = won
                        broadcastStateSync(lastCmdId = null)
                    }
                    is HandoffClaimOutcome.Conflict -> {
                        if (outcome.winnerDeviceId == cur.selfDeviceId) {
                            val won = latest.copy(
                                role = ConnectRole.ACTIVE_SPEAKER,
                                activeDeviceId = cur.selfDeviceId,
                                handoffEpoch = outcome.winnerEpoch,
                                stateSeq = 1L,
                                pendingCmdId = null,
                            )
                            pendingMutations.clear()
                            confirmedRemoteState = won
                            _state.value = won
                            broadcastStateSync(lastCmdId = null)
                        } else {
                            _effects.tryEmit(ContinuityEffect.YieldAndPauseLocalAudio)
                            val yielded = latest.copy(
                                role = ConnectRole.CONTROLLER,
                                activeDeviceId = outcome.winnerDeviceId,
                                handoffEpoch = outcome.winnerEpoch,
                                stateSeq = 0L,
                                pendingCmdId = null,
                            )
                            pendingMutations.clear()
                            confirmedRemoteState = yielded
                            _state.value = yielded
                        }
                    }
                    is HandoffClaimOutcome.Failed -> {
                        // Offline/transient failure: keep local playback running in IDLE without a stale epoch.
                        _state.value = latest.copy(role = ConnectRole.IDLE)
                    }
                }
            }
        }
    }

    fun sendCommand(
        type: ConnectCommandType,
        positionMs: Long? = null,
        volumePct: Int? = null,
        shuffleEnabled: Boolean? = null,
        repeatMode: ConnectRepeatMode? = null,
        trackId: String? = null,
        queueItemId: String? = null,
        sortKey: String? = null,
        sourceContext: String? = null,
        sourceId: String? = null,
        items: List<ConnectQueueWindowItem> = emptyList(),
        trackSummary: ConnectQueueWindowItem? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role != ConnectRole.CONTROLLER) return
        val target = cur.activeDeviceId ?: return

        val cmdId = idGenerator()
        val cmd = ConnectCommand(
            cmdId = cmdId,
            controllerDeviceId = cur.selfDeviceId,
            targetDeviceId = target,
            expectedEpoch = cur.handoffEpoch,
            cmdSeq = arbitrator.nextCmdSeq(),
            type = type,
            positionMs = positionMs,
            volumePct = volumePct,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            trackId = trackId,
            queueItemId = queueItemId,
            sortKey = sortKey,
            sourceContext = sourceContext,
            sourceId = sourceId,
            items = items,
            trackSummary = trackSummary,
        )

        val now = nowServerMs()
        val transform: (ConnectSessionState) -> ConnectSessionState = when (type) {
            ConnectCommandType.PLAY -> { base ->
                base.copy(
                    isPlaying = true,
                    anchorPosMs = base.computePlayheadMs(now),
                    anchorServerMs = now,
                )
            }
            ConnectCommandType.PAUSE -> { base ->
                base.copy(
                    isPlaying = false,
                    anchorPosMs = base.computePlayheadMs(now),
                    anchorServerMs = now,
                )
            }
            ConnectCommandType.SEEK -> { base ->
                base.copy(
                    anchorPosMs = positionMs ?: base.anchorPosMs,
                    anchorServerMs = now,
                )
            }
            ConnectCommandType.SET_VOLUME -> { base ->
                base.copy(volumePct = (volumePct ?: base.volumePct).coerceIn(0, 100))
            }
            ConnectCommandType.SET_SHUFFLE -> { base ->
                base.copy(shuffleEnabled = shuffleEnabled ?: base.shuffleEnabled)
            }
            ConnectCommandType.SET_REPEAT -> { base ->
                base.copy(repeatMode = repeatMode ?: base.repeatMode)
            }
            ConnectCommandType.PLAY_TRACK -> { base ->
                if (trackSummary != null) {
                    base.copy(
                        isPlaying = true,
                        anchorPosMs = positionMs ?: 0L,
                        anchorServerMs = now,
                        durationMs = trackSummary.durationMs.takeIf { it > 0L } ?: base.durationMs,
                        currentQueueItemId = trackSummary.queueItemId,
                        windowTracks = listOf(trackSummary) + base.windowTracks.filterNot {
                            it.queueItemId == trackSummary.queueItemId
                        }.take(3),
                    )
                } else {
                    base
                }
            }
            ConnectCommandType.SET_QUEUE -> { base ->
                if (items.isNotEmpty()) {
                    val active = trackId?.let { tid -> items.firstOrNull { it.trackId == tid } }
                        ?: trackSummary
                        ?: items.first()
                    base.copy(
                        isPlaying = true,
                        anchorPosMs = positionMs ?: 0L,
                        anchorServerMs = now,
                        durationMs = active.durationMs.takeIf { it > 0L } ?: base.durationMs,
                        currentQueueItemId = active.queueItemId,
                        sourceContext = sourceContext ?: base.sourceContext,
                        sourceId = sourceId ?: base.sourceId,
                        windowTracks = items,
                    )
                } else {
                    base
                }
            }
            else -> { base -> base }
        }
        if (pendingMutations.size >= MAX_PENDING_MUTATIONS) {
            pendingMutations.removeFirst()
        }
        pendingMutations.addLast(
            PendingMutation(
                cmdId = cmdId,
                baseEpoch = cur.handoffEpoch,
                expiresAtServerMs = now + HANDOFF_ROLLBACK_MS,
                transform = transform,
            ),
        )
        _state.value = projectState()
        armOptimisticRollback(cmdId)

        arbitrator.dispatchOutbound(scope, cmd) { toSend ->
            transport.broadcast(
                ConnectEventNames.CMD,
                json.parseToJsonElement(json.encodeToString(toSend)).jsonObject,
            )
        }
    }

    /**
     * Transfers playback to [targetDeviceId] (either self via [requestHandoffToSelf],
     * or a remote online device via `TRANSFER_TO_DEVICE` command).
     */
    fun requestTransferToDevice(targetDeviceId: String) {
        lock.withLock {
            val cur = _state.value
            if (cur.role == ConnectRole.QUARANTINED) return@withLock
            if (targetDeviceId == cur.selfDeviceId) {
                requestHandoffToSelf()
                return@withLock
            }
            val cmd = ConnectCommand(
                cmdId = idGenerator(),
                controllerDeviceId = cur.selfDeviceId,
                targetDeviceId = targetDeviceId,
                expectedEpoch = cur.handoffEpoch,
                cmdSeq = arbitrator.nextCmdSeq(),
                type = ConnectCommandType.TRANSFER_TO_DEVICE,
            )
            transport.broadcast(
                ConnectEventNames.CMD,
                json.parseToJsonElement(json.encodeToString(cmd)).jsonObject,
            )
        }
    }

    /**
     * Two-phase instant handoff:
     * 1. Broadcast `HANDOFF_INTENT` (~25ms pre-mute) + start muted pre-buffer.
     * 2. Execute atomic `claimEpoch` CAS in Postgres; unmute on win or revert on conflict.
     */
    fun requestHandoffToSelf() {
        val (cur, baseEpoch, currentTrack, currentTrackId, targetPos) = lock.withLock {
            val state = _state.value
            if (state.role == ConnectRole.QUARANTINED ||
                state.role == ConnectRole.ACTIVE_SPEAKER ||
                state.role == ConnectRole.CLAIMING_EPOCH ||
                state.role == ConnectRole.HANDOFF_PENDING
            ) {
                return
            }
            val epoch = state.handoffEpoch
            val intentId = idGenerator()
            val now = nowServerMs()
            val pos = state.computePlayheadMs(now)
            val track = state.windowTracks.firstOrNull { it.queueItemId == state.currentQueueItemId }
                ?: state.windowTracks.firstOrNull()
            val trackId = track?.trackId

            _state.value = state.copy(role = ConnectRole.HANDOFF_PENDING)
            transport.broadcast(
                ConnectEventNames.HANDOFF_INTENT,
                json.parseToJsonElement(
                    json.encodeToString(
                        ConnectHandoffIntent(
                            intentId = intentId,
                            provisionalOwnerDeviceId = state.selfDeviceId,
                            baseEpoch = epoch,
                            sentServerMs = now,
                        ),
                    ),
                ).jsonObject,
            )
            _effects.tryEmit(ContinuityEffect.StartMutedPreBuffer(trackId, pos))
            HandoffLaunchContext(state, epoch, track, trackId, pos)
        }

        scope.launch {
            val outcome = transport.claimEpoch(
                expectedEpoch = baseEpoch,
                deviceId = cur.selfDeviceId,
                trackId = currentTrackId,
                positionMs = targetPos,
                durationMs = currentTrack?.durationMs?.takeIf { it > 0L } ?: cur.durationMs.takeIf { it > 0L },
                sourceContext = cur.sourceContext,
                sourceId = cur.sourceId,
                trackTitle = currentTrack?.title?.takeIf { it.isNotBlank() },
                artistName = currentTrack?.artist?.takeIf { it.isNotBlank() },
                artworkUrl = currentTrack?.artworkUrl,
            )
            lock.withLock {
                if (_state.value.role == ConnectRole.QUARANTINED) {
                    _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
                    return@withLock
                }
                when (outcome) {
                    is HandoffClaimOutcome.Won -> {
                        val nowWon = nowServerMs()
                        val latest = _state.value
                        val resumePos = latest.computePlayheadMs(nowWon)
                        // Read post-RPC state so a pause arriving while claimEpoch was in flight is honoured.
                        val shouldPlayOnCutover = latest.isPlaying ||
                            (cur.role == ConnectRole.DORMANT || cur.role == ConnectRole.IDLE)
                        val won = latest.copy(
                            role = ConnectRole.ACTIVE_SPEAKER,
                            activeDeviceId = cur.selfDeviceId,
                            handoffEpoch = outcome.newEpoch,
                            stateSeq = 1L,
                            isPlaying = shouldPlayOnCutover,
                            anchorPosMs = resumePos,
                            anchorServerMs = nowWon,
                            pendingCmdId = null,
                        )
                        val claimPayload = currentTrackId?.let { tid ->
                            HandoffTrackPayload(
                                handoffEpoch = outcome.newEpoch,
                                queueItemId = currentTrack?.queueItemId ?: tid,
                                trackId = tid,
                                trackSnapshot = currentTrack,
                                anchorPositionMs = resumePos,
                                anchorServerTimeMs = nowWon,
                                shouldPlay = shouldPlayOnCutover,
                                queueVersion = won.queueVersion,
                            )
                        }
                        pendingMutations.clear()
                        confirmedRemoteState = won
                        _state.value = won
                        transport.broadcast(
                            ConnectEventNames.HANDOFF_CLAIM,
                            json.parseToJsonElement(
                                json.encodeToString(
                                    ConnectHandoffClaim(
                                        newOwnerDeviceId = cur.selfDeviceId,
                                        newEpoch = outcome.newEpoch,
                                        sentServerMs = nowWon,
                                        trackId = currentTrackId,
                                        queueItemId = currentTrack?.queueItemId,
                                        trackSummary = currentTrack,
                                        anchorPosMs = resumePos,
                                        shouldPlay = shouldPlayOnCutover,
                                        queueVersion = won.queueVersion,
                                    ),
                                ),
                            ).jsonObject,
                        )
                        broadcastStateSync(lastCmdId = null)
                        _effects.tryEmit(ContinuityEffect.UnmuteAndPlay(outcome.newEpoch, resumePos, claimPayload))
                    }
                    is HandoffClaimOutcome.Conflict -> {
                        _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
                        val isSelf = outcome.winnerDeviceId == cur.selfDeviceId
                        val next = _state.value.copy(
                            role = if (isSelf) ConnectRole.ACTIVE_SPEAKER else ConnectRole.CONTROLLER,
                            activeDeviceId = outcome.winnerDeviceId,
                            handoffEpoch = outcome.winnerEpoch,
                        )
                        pendingMutations.clear()
                        confirmedRemoteState = next
                        _state.value = next
                    }
                    is HandoffClaimOutcome.Failed -> {
                        _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
                        val fallbackRole = if (cur.activeDeviceId != null && cur.activeDeviceId != cur.selfDeviceId) {
                            ConnectRole.CONTROLLER
                        } else {
                            ConnectRole.IDLE
                        }
                        _state.value = _state.value.copy(role = fallbackRole)
                    }
                }
            }
        }
    }

    private data class HandoffLaunchContext(
        val cur: ConnectSessionState,
        val baseEpoch: Long,
        val currentTrack: ConnectQueueWindowItem?,
        val currentTrackId: String?,
        val targetPos: Long,
    )

    fun onBroadcastReceived(eventName: String, payload: JsonObject) = lock.withLock {
        val cur = _state.value
        if (cur.role == ConnectRole.QUARANTINED) return

        when (eventName) {
            ConnectEventNames.CMD -> {
                val cmd = runCatching { json.decodeFromJsonElement<ConnectCommand>(payload) }.getOrNull() ?: return
                if (cmd.targetDeviceId != cur.selfDeviceId) return
                if (cmd.type == ConnectCommandType.TRANSFER_TO_DEVICE) {
                    if (cur.role != ConnectRole.ACTIVE_SPEAKER &&
                        cur.role != ConnectRole.HANDOFF_PENDING &&
                        arbitrator.shouldAcceptInbound(cmd, cur.handoffEpoch)
                    ) {
                        requestHandoffToSelf()
                    }
                    return
                }
                if (cur.role != ConnectRole.ACTIVE_SPEAKER) return
                if (!arbitrator.shouldAcceptInbound(cmd, cur.handoffEpoch)) return
                val resolvedCmd =
                    if ((cmd.type == ConnectCommandType.QUEUE_DELETE || cmd.type == ConnectCommandType.QUEUE_MOVE) &&
                        cmd.trackId == null &&
                        cmd.queueItemId != null
                    ) {
                        val resolvedTrackId = queueEngine.orderedItems()
                            .firstOrNull { it.queueItemId == cmd.queueItemId }
                            ?.trackId
                        if (resolvedTrackId != null) cmd.copy(trackId = resolvedTrackId) else cmd
                    } else {
                        cmd
                    }
                applyAuthoritativeQueueCommandIfNeeded(resolvedCmd)
                val token = arbitrator.nextCausalMutationToken()
                _effects.tryEmit(ContinuityEffect.ApplyInboundCommand(resolvedCmd, token))
            }
            ConnectEventNames.STATE_SYNC -> {
                val sync = runCatching { json.decodeFromJsonElement<ConnectStateSync>(payload) }.getOrNull() ?: return
                handleInboundStateSync(sync)
            }
            ConnectEventNames.HANDOFF_INTENT -> {
                val intent = runCatching { json.decodeFromJsonElement<ConnectHandoffIntent>(payload) }.getOrNull() ?: return
                if (cur.role == ConnectRole.ACTIVE_SPEAKER &&
                    intent.provisionalOwnerDeviceId != cur.selfDeviceId &&
                    intent.baseEpoch == cur.handoffEpoch
                ) {
                    _effects.tryEmit(ContinuityEffect.PreMuteForHandoff(intent.intentId))
                    preMuteRollbackJob?.cancel()
                    preMuteRollbackJob = scope.launch {
                        delay(HANDOFF_ROLLBACK_MS)
                        lock.withLock {
                            if (_state.value.role == ConnectRole.ACTIVE_SPEAKER && _state.value.handoffEpoch == intent.baseEpoch) {
                                _effects.tryEmit(ContinuityEffect.RestoreAudioAfterRollback(intent.intentId))
                            }
                        }
                    }
                }
            }
            ConnectEventNames.HANDOFF_CLAIM -> {
                val claim = runCatching { json.decodeFromJsonElement<ConnectHandoffClaim>(payload) }.getOrNull() ?: return
                if (claim.newOwnerDeviceId != cur.selfDeviceId && claim.newEpoch > cur.handoffEpoch) {
                    preMuteRollbackJob?.cancel()
                    rollbackJob?.cancel()
                    if (cur.role == ConnectRole.ACTIVE_SPEAKER || cur.role == ConnectRole.CLAIMING_EPOCH) {
                        _effects.tryEmit(ContinuityEffect.YieldAndPauseLocalAudio)
                    } else if (cur.role == ConnectRole.HANDOFF_PENDING) {
                        _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
                    }
                    val next = cur.copy(
                        role = ConnectRole.CONTROLLER,
                        activeDeviceId = claim.newOwnerDeviceId,
                        handoffEpoch = claim.newEpoch,
                        stateSeq = 0L,
                        pendingCmdId = null,
                    )
                    pendingMutations.clear()
                    confirmedRemoteState = next
                    _state.value = next
                }
            }
            ConnectEventNames.QUEUE_DELTA -> {
                if (cur.role == ConnectRole.ACTIVE_SPEAKER) return
                val batch = runCatching { json.decodeFromJsonElement<ConnectQueueDeltaBatch>(payload) }.getOrNull() ?: return
                if (batch.handoffEpoch < cur.handoffEpoch) return
                batch.ops.forEach { queueEngine.applyDelta(it) }
                _state.value = _state.value.copy(
                    queueVersion = queueEngine.version,
                    queueHash = queueEngine.queueHash(),
                    windowTracks = queueEngine.windowAround(_state.value.currentQueueItemId, QueueWindowProfile.FULL_UI),
                )
            }
            ConnectEventNames.QUEUE_FULL_REQUEST -> {
                val req = runCatching { json.decodeFromJsonElement<ConnectQueueFullRequest>(payload) }.getOrNull() ?: return
                if (cur.role == ConnectRole.ACTIVE_SPEAKER && req.handoffEpoch == cur.handoffEpoch) {
                    val ordered = queueEngine.orderedItems()
                    val curIdx = cur.currentQueueItemId?.let { id ->
                        ordered.indexOfFirst { it.queueItemId == id }
                    }?.takeIf { it >= 0 } ?: 0
                    val fromIdx = (curIdx - QUEUE_WINDOW_BEHIND).coerceAtLeast(0)
                    val toIdx = (curIdx + QUEUE_WINDOW_AHEAD).coerceAtMost(ordered.size)
                    val res = ConnectQueueFullResponse(
                        targetDeviceId = req.requesterDeviceId,
                        handoffEpoch = cur.handoffEpoch,
                        queueVersion = queueEngine.version,
                        queueHash = queueEngine.queueHash(),
                        items = if (fromIdx < toIdx) ordered.subList(fromIdx, toIdx) else emptyList(),
                    )
                    transport.broadcast(
                        ConnectEventNames.QUEUE_FULL_RESPONSE,
                        json.parseToJsonElement(json.encodeToString(res)).jsonObject,
                    )
                }
            }
            ConnectEventNames.QUEUE_FULL_RESPONSE -> {
                if (cur.role == ConnectRole.ACTIVE_SPEAKER) return
                val res = runCatching { json.decodeFromJsonElement<ConnectQueueFullResponse>(payload) }.getOrNull() ?: return
                if (res.targetDeviceId == cur.selfDeviceId && res.handoffEpoch >= cur.handoffEpoch) {
                    // Fence stale responses whose queueVersion no longer matches the active session version.
                    if (confirmedRemoteState.queueVersion != 0L && res.queueVersion != confirmedRemoteState.queueVersion) {
                        return
                    }
                    queueEngine.replaceAll(res.items, res.queueVersion)
                    confirmedRemoteState = confirmedRemoteState.copy(
                        queueVersion = queueEngine.version,
                        queueHash = queueEngine.queueHash(),
                        windowTracks = queueEngine.windowAround(
                            confirmedRemoteState.currentQueueItemId,
                            QueueWindowProfile.FULL_UI,
                        ),
                        windowHydration = if (res.items.isNotEmpty()) QueueWindowHydration.FULL else QueueWindowHydration.EMPTY,
                    )
                    _state.value = projectState()
                }
            }
        }
    }

    /**
     * Hydrates [ConnectRole.CONTROLLER] from a durable DB checkpoint (`get_live_presence`)
     * on cold boot. Uses `stateSeq = 0L` so any live WebSocket `STATE_SYNC` (`stateSeq >= 1L`)
     * for the same epoch takes precedence under `(epoch, seq)` fencing.
     */
    fun hydrateFromRemoteSnapshot(
        activeDeviceId: String,
        handoffEpoch: Long,
        trackId: String?,
        trackTitle: String?,
        artistName: String?,
        artworkUrl: String?,
        positionMs: Long,
        durationMs: Long?,
        isPlaying: Boolean,
        capturedServerMs: Long,
        sourceContext: String = "unknown",
        sourceId: String? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role == ConnectRole.QUARANTINED) return
        if (activeDeviceId == cur.selfDeviceId) return
        if (handoffEpoch < cur.handoffEpoch) return
        if (handoffEpoch == cur.handoffEpoch && cur.stateSeq > 0L) return
        if (cur.role == ConnectRole.ACTIVE_SPEAKER && handoffEpoch == cur.handoffEpoch) return

        val item = trackId?.let { tid ->
            ConnectQueueWindowItem(
                queueItemId = idGenerator(),
                sortKey = FractionalQueueEngine.keyBetween(null, null),
                trackId = tid,
                title = trackTitle.orEmpty(),
                artist = artistName.orEmpty(),
                artworkUrl = artworkUrl,
                durationMs = (durationMs ?: 0L).coerceAtLeast(0L),
            )
        }
        if (item != null) {
            queueEngine.replaceAll(listOf(item), newVersion = 1L)
        }

        val hydrated = cur.copy(
            role = ConnectRole.CONTROLLER,
            activeDeviceId = activeDeviceId,
            handoffEpoch = handoffEpoch,
            stateSeq = 0L,
            isPlaying = isPlaying,
            isBuffering = false,
            anchorPosMs = positionMs.coerceAtLeast(0L),
            anchorServerMs = capturedServerMs,
            durationMs = (durationMs ?: 0L).coerceAtLeast(0L),
            currentQueueItemId = item?.queueItemId,
            sourceContext = sourceContext,
            sourceId = sourceId,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(item?.queueItemId, QueueWindowProfile.SYNC_PREVIEW),
            windowHydration = if (item != null) QueueWindowHydration.PREVIEW_ONLY else QueueWindowHydration.EMPTY,
            pendingCmdId = null,
        )
        pendingMutations.clear()
        confirmedRemoteState = hydrated
        _state.value = hydrated
    }

    /**
     * Hydrates [ConnectRole.DORMANT] when a durable DB handoff exists but the previous
     * speaker is offline, preserving `handoffEpoch` so a one-tap resume claims `epoch + 1`.
     */
    fun hydrateDormantSnapshot(
        lastDeviceId: String,
        handoffEpoch: Long,
        trackId: String?,
        trackTitle: String?,
        artistName: String?,
        artworkUrl: String?,
        positionMs: Long,
        durationMs: Long?,
        capturedServerMs: Long,
        sourceContext: String = "unknown",
        sourceId: String? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role == ConnectRole.QUARANTINED ||
            cur.role == ConnectRole.ACTIVE_SPEAKER ||
            cur.role == ConnectRole.CLAIMING_EPOCH ||
            cur.role == ConnectRole.HANDOFF_PENDING
        ) {
            return
        }
        if (handoffEpoch < cur.handoffEpoch) return
        if (handoffEpoch == cur.handoffEpoch && cur.stateSeq > 0L) return

        val item = trackId?.let { tid ->
            ConnectQueueWindowItem(
                queueItemId = idGenerator(),
                sortKey = FractionalQueueEngine.keyBetween(null, null),
                trackId = tid,
                title = trackTitle.orEmpty(),
                artist = artistName.orEmpty(),
                artworkUrl = artworkUrl,
                durationMs = (durationMs ?: 0L).coerceAtLeast(0L),
            )
        }
        if (item != null) {
            queueEngine.replaceAll(listOf(item), newVersion = 1L)
        }

        val dormant = cur.copy(
            role = ConnectRole.DORMANT,
            activeDeviceId = lastDeviceId,
            handoffEpoch = handoffEpoch,
            stateSeq = 0L,
            isPlaying = false,
            isBuffering = false,
            anchorPosMs = positionMs.coerceAtLeast(0L),
            anchorServerMs = capturedServerMs,
            durationMs = (durationMs ?: 0L).coerceAtLeast(0L),
            currentQueueItemId = item?.queueItemId,
            sourceContext = sourceContext,
            sourceId = sourceId,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(item?.queueItemId, QueueWindowProfile.SYNC_PREVIEW),
            windowHydration = if (item != null) QueueWindowHydration.PREVIEW_ONLY else QueueWindowHydration.EMPTY,
            pendingCmdId = null,
        )
        pendingMutations.clear()
        confirmedRemoteState = dormant
        _state.value = dormant
    }

    /**
     * Re-broadcasts the current authoritative `STATE_SYNC` when another device joins Presence
     * so late-joining devices catch up immediately.
     */
    fun onRemoteDeviceJoined(joinedDeviceIds: Set<String>) = lock.withLock {
        val cur = _state.value
        if (cur.role != ConnectRole.ACTIVE_SPEAKER) return
        if (joinedDeviceIds.any { it != cur.selfDeviceId }) {
            broadcastStateSync(lastCmdId = null)
        }
    }

    /**
     * Partition self-fencing: called when Postgres `user_playback_handoff` mirror arrives or on reconnect.
     */
    fun onAuthoritativeHandoffRow(ownerDeviceId: String, remoteEpoch: Long) = lock.withLock {
        val cur = _state.value
        if (cur.role == ConnectRole.QUARANTINED) return
        if (remoteEpoch > cur.handoffEpoch && ownerDeviceId != cur.selfDeviceId) {
            preMuteRollbackJob?.cancel()
            rollbackJob?.cancel()
            if (cur.role == ConnectRole.ACTIVE_SPEAKER) {
                _effects.tryEmit(ContinuityEffect.YieldAndPauseLocalAudio)
            } else if (cur.role == ConnectRole.HANDOFF_PENDING) {
                _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
            }
            val next = cur.copy(
                role = ConnectRole.CONTROLLER,
                activeDeviceId = ownerDeviceId,
                handoffEpoch = remoteEpoch,
                stateSeq = 0L,
                pendingCmdId = null,
            )
            _state.value = next
            pendingMutations.clear()
            confirmedRemoteState = next
        }
    }

    fun publishLocalPlayerState(
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        volumePct: Int,
        currentQueueItemId: String?,
        lastCmdId: String? = null,
        shuffleEnabled: Boolean = _state.value.shuffleEnabled,
        repeatMode: ConnectRepeatMode = _state.value.repeatMode,
        currentTrack: ConnectQueueWindowItem? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role != ConnectRole.ACTIVE_SPEAKER) return
        val effectiveQueueItemId = if (currentTrack != null) {
            val existing = queueEngine.orderedItems().firstOrNull { it.queueItemId == currentTrack.queueItemId }
            if (existing != null) {
                existing.queueItemId
            } else {
                queueEngine.insert(currentTrack)
                currentTrack.queueItemId
            }
        } else {
            currentQueueItemId ?: cur.currentQueueItemId
        }
        val nextSeq = cur.stateSeq + 1L
        val next = cur.copy(
            stateSeq = nextSeq,
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            anchorPosMs = positionMs,
            anchorServerMs = nowServerMs(),
            durationMs = durationMs,
            volumePct = volumePct.coerceIn(0, 100),
            currentQueueItemId = effectiveQueueItemId,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(effectiveQueueItemId, QueueWindowProfile.FULL_UI),
            windowHydration = if (queueEngine.version > 0L) QueueWindowHydration.FULL else QueueWindowHydration.EMPTY,
        )
        pendingMutations.clear()
        confirmedRemoteState = next
        _state.value = next
        broadcastStateSync(lastCmdId = lastCmdId)
    }

    private fun applyAuthoritativeQueueCommandIfNeeded(cmd: ConnectCommand) {
        val mutated = when (cmd.type) {
            ConnectCommandType.QUEUE_INSERT -> {
                cmd.items.forEach { queueEngine.insert(it) }
                cmd.items.isNotEmpty()
            }
            ConnectCommandType.QUEUE_MOVE -> {
                val qid = cmd.queueItemId
                val sk = cmd.sortKey
                qid != null && sk != null && queueEngine.move(qid, sk) != null
            }
            ConnectCommandType.QUEUE_DELETE -> {
                val qid = cmd.queueItemId
                qid != null && queueEngine.delete(qid) != null
            }
            ConnectCommandType.SET_QUEUE -> {
                queueEngine.replaceAll(cmd.items)
                true
            }
            else -> false
        }
        if (!mutated) return
        val cur = _state.value
        val nextSeq = cur.stateSeq + 1L
        val next = cur.copy(
            stateSeq = nextSeq,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(cur.currentQueueItemId, QueueWindowProfile.FULL_UI),
            windowHydration = QueueWindowHydration.FULL,
        )
        pendingMutations.clear()
        confirmedRemoteState = next
        _state.value = next
        broadcastStateSync(lastCmdId = cmd.cmdId)
    }

    /**
     * Emits a periodic reconciliation `STATE_SYNC` from the `ACTIVE_SPEAKER` so any dropped
     * `ack=false` broadcast self-heals on controllers. When [hardwareSnapshot] is supplied,
     * the heartbeat broadcasts sampled hardware truth rather than dead-reckoned receiver math.
     */
    fun emitReconciliationHeartbeat(
        hardwareSnapshot: HardwarePlaybackSnapshot? = null,
    ) = lock.withLock {
        val cur = _state.value
        if (cur.role != ConnectRole.ACTIVE_SPEAKER) return
        val now = nowServerMs()
        val next = if (hardwareSnapshot != null) {
            cur.copy(
                stateSeq = cur.stateSeq + 1L,
                isPlaying = hardwareSnapshot.isPlaying,
                isBuffering = hardwareSnapshot.isBuffering,
                playbackRate = hardwareSnapshot.playbackSpeed,
                anchorPosMs = hardwareSnapshot.positionMs.coerceAtLeast(0L),
                anchorServerMs = now,
                durationMs = hardwareSnapshot.durationMs.takeIf { it > 0L } ?: cur.durationMs,
                currentQueueItemId = hardwareSnapshot.queueItemId.ifBlank { cur.currentQueueItemId },
                shuffleEnabled = hardwareSnapshot.shuffleEnabled,
                repeatMode = hardwareSnapshot.repeatMode,
            )
        } else {
            cur.copy(
                stateSeq = cur.stateSeq + 1L,
                anchorPosMs = cur.computePlayheadMs(now),
                anchorServerMs = now,
            )
        }
        confirmedRemoteState = next
        _state.value = next
        broadcastStateSync(lastCmdId = null)
    }

    /**
     * Replaces the authoritative queue snapshot on `ACTIVE_SPEAKER` when local queue items change.
     */
    fun syncLocalQueue(items: List<ConnectQueueWindowItem>) = lock.withLock {
        val cur = _state.value
        if (cur.role != ConnectRole.ACTIVE_SPEAKER) return
        queueEngine.replaceAll(items)
        val next = cur.copy(
            stateSeq = cur.stateSeq + 1L,
            queueVersion = queueEngine.version,
            queueHash = queueEngine.queueHash(),
            windowTracks = queueEngine.windowAround(cur.currentQueueItemId, QueueWindowProfile.FULL_UI),
            windowHydration = QueueWindowHydration.FULL,
        )
        confirmedRemoteState = next
        _state.value = next
        broadcastStateSync(lastCmdId = null)
    }

    private fun handleInboundStateSync(sync: ConnectStateSync) {
        val cur = _state.value
        if (sync.activeDeviceId == cur.selfDeviceId) return
        if (sync.handoffEpoch < cur.handoffEpoch) return
        if (sync.handoffEpoch == cur.handoffEpoch && sync.stateSeq <= cur.stateSeq) return
        if (cur.role == ConnectRole.HANDOFF_PENDING && sync.handoffEpoch == cur.handoffEpoch) return

        if ((cur.role == ConnectRole.ACTIVE_SPEAKER || cur.role == ConnectRole.CLAIMING_EPOCH) &&
            sync.handoffEpoch > cur.handoffEpoch
        ) {
            _effects.tryEmit(ContinuityEffect.YieldAndPauseLocalAudio)
        } else if (cur.role == ConnectRole.HANDOFF_PENDING && sync.handoffEpoch > cur.handoffEpoch) {
            _effects.tryEmit(ContinuityEffect.AbortMutedPreBuffer)
        }

        val now = nowServerMs()
        if (sync.handoffEpoch > cur.handoffEpoch) {
            pendingMutations.clear()
        } else if (sync.lastCmdId != null) {
            val ackIdx = pendingMutations.indexOfFirst { it.cmdId == sync.lastCmdId }
            if (ackIdx >= 0) {
                repeat(ackIdx + 1) { pendingMutations.removeFirst() }
            }
        }
        while (pendingMutations.isNotEmpty() && pendingMutations.first().expiresAtServerMs <= now) {
            pendingMutations.removeFirst()
        }
        if (pendingMutations.isEmpty()) {
            rollbackJob?.cancel()
        }

        // Version-fenced receiver merge: never let a compact SYNC_PREVIEW overwrite a hydrated FULL_UI
        // window of the same queueVersion while the active cursor still resides in that window.
        val sameVersion = sync.queueVersion == confirmedRemoteState.queueVersion
        val cursorIdxInLocal = sync.currentQueueItemId?.let { id ->
            confirmedRemoteState.windowTracks.indexOfFirst { it.queueItemId == id }
        } ?: -1
        val keepFullWindow = sameVersion &&
            confirmedRemoteState.windowHydration == QueueWindowHydration.FULL &&
            cursorIdxInLocal >= 0

        val mergedWindowTracks: List<ConnectQueueWindowItem>
        val mergedHydration: QueueWindowHydration
        val needsFullQueueRefresh: Boolean

        if (keepFullWindow) {
            mergedWindowTracks = confirmedRemoteState.windowTracks
            mergedHydration = QueueWindowHydration.FULL
            val remainingLookahead = confirmedRemoteState.windowTracks.lastIndex - cursorIdxInLocal
            val hashMismatch = sync.queueHash != "0" && sync.queueHash != queueEngine.queueHash()
            // Only slide the window at LOOKAHEAD_WATERMARK when the cached window is actually truncated
            // (a small queue with <= LOOKAHEAD_WATERMARK total tracks already fits completely).
            val likelyHasMoreTail = confirmedRemoteState.windowTracks.size >= QueueWindowProfile.FULL_UI.nextCount + 1
            needsFullQueueRefresh = (remainingLookahead < LOOKAHEAD_WATERMARK && likelyHasMoreTail) || hashMismatch
        } else {
            mergedWindowTracks = sync.windowTracks
            mergedHydration = if (sync.windowTracks.isNotEmpty()) {
                QueueWindowHydration.PREVIEW_ONLY
            } else {
                QueueWindowHydration.EMPTY
            }
            val hashMismatch = sync.queueHash != "0" && sync.queueHash != queueEngine.queueHash()
            val versionMismatch = sync.queueVersion > 0L && sync.queueVersion != confirmedRemoteState.queueVersion
            needsFullQueueRefresh = hashMismatch || versionMismatch || mergedHydration == QueueWindowHydration.PREVIEW_ONLY
        }

        confirmedRemoteState = confirmedRemoteState.copy(
            role = ConnectRole.CONTROLLER,
            activeDeviceId = sync.activeDeviceId,
            handoffEpoch = sync.handoffEpoch,
            stateSeq = sync.stateSeq,
            isPlaying = sync.isPlaying,
            isBuffering = sync.isBuffering,
            playbackRate = sync.playbackRate,
            volumePct = sync.volumePct,
            anchorPosMs = sync.anchorPosMs,
            anchorServerMs = sync.anchorServerMs,
            durationMs = sync.durationMs,
            currentQueueItemId = sync.currentQueueItemId,
            sourceContext = sync.sourceContext,
            sourceId = sync.sourceId,
            continuationToken = sync.continuationToken,
            shuffleEnabled = sync.shuffleEnabled,
            repeatMode = sync.repeatMode,
            queueVersion = sync.queueVersion,
            queueHash = sync.queueHash,
            windowTracks = mergedWindowTracks,
            windowHydration = mergedHydration,
            pendingCmdId = null,
        )
        _state.value = projectState()

        if (needsFullQueueRefresh && now - lastQueueFullRequestAtMs >= QUEUE_FULL_REQUEST_COOLDOWN_MS) {
            lastQueueFullRequestAtMs = now
            val req = ConnectQueueFullRequest(
                requesterDeviceId = cur.selfDeviceId,
                handoffEpoch = sync.handoffEpoch,
            )
            transport.broadcast(
                ConnectEventNames.QUEUE_FULL_REQUEST,
                json.parseToJsonElement(json.encodeToString(req)).jsonObject,
            )
        }
    }

    private fun projectState(): ConnectSessionState {
        val now = nowServerMs()
        while (pendingMutations.isNotEmpty() && pendingMutations.first().expiresAtServerMs <= now) {
            pendingMutations.removeFirst()
        }
        val folded = pendingMutations.fold(confirmedRemoteState) { acc, mut -> mut.transform(acc) }
        return folded.copy(pendingCmdId = pendingMutations.lastOrNull()?.cmdId)
    }

    private fun broadcastStateSync(lastCmdId: String?) {
        val cur = _state.value
        val previewWindow = queueEngine.windowAround(cur.currentQueueItemId, QueueWindowProfile.SYNC_PREVIEW)
            .ifEmpty { cur.windowTracks }
        val payload = ConnectStateSync(
            activeDeviceId = cur.selfDeviceId,
            handoffEpoch = cur.handoffEpoch,
            stateSeq = cur.stateSeq,
            isPlaying = cur.isPlaying,
            isBuffering = cur.isBuffering,
            playbackRate = cur.playbackRate,
            volumePct = cur.volumePct,
            anchorPosMs = cur.anchorPosMs,
            anchorServerMs = cur.anchorServerMs,
            durationMs = cur.durationMs,
            currentQueueItemId = cur.currentQueueItemId,
            sourceContext = cur.sourceContext,
            sourceId = cur.sourceId,
            continuationToken = cur.continuationToken,
            queueVersion = cur.queueVersion,
            queueHash = cur.queueHash,
            shuffleEnabled = cur.shuffleEnabled,
            repeatMode = cur.repeatMode,
            windowTracks = previewWindow,
            lastCmdId = lastCmdId,
        )
        transport.broadcast(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(json.encodeToString(payload)).jsonObject,
        )
    }

    private fun armOptimisticRollback(cmdId: String) {
        rollbackJob?.cancel()
        rollbackJob = scope.launch {
            delay(HANDOFF_ROLLBACK_MS)
            lock.withLock {
                val removed = pendingMutations.removeAll { it.cmdId == cmdId || it.expiresAtServerMs <= nowServerMs() }
                if (removed) {
                    _state.value = projectState()
                }
            }
        }
    }

    companion object {
        const val HANDOFF_ROLLBACK_MS = 1_500L
        const val MAX_PENDING_MUTATIONS = 16
        const val QUEUE_FULL_REQUEST_COOLDOWN_MS = 500L
        const val QUEUE_WINDOW_BEHIND = 5
        const val QUEUE_WINDOW_AHEAD = 50
        const val LOOKAHEAD_WATERMARK = 10
    }
}
