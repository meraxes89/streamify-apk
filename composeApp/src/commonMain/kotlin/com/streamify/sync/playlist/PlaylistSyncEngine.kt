package com.streamify.sync.playlist

import com.maxrave.domain.sync.PlaylistSyncWriteGuard
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneGPushOpDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.RpcResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.math.min
import kotlin.time.Clock

data class PlaylistSyncDiagnostic(
    val timestampMs: Long,
    val playlistSyncId: String,
    val rpcName: String,
    val resultCode: String,
    val localSeqBefore: Long,
    val localSeqAfter: Long,
    val serverHeadSeq: Long,
)

/**
 * Unified Plane G playlist sync coordinator:
 * - Pull-first (`sync_playlist_heads` + `pull_playlist_delta` / `pull_playlist_snapshot`)
 * - Isolated outbox drain (`push_playlist_ops`) with zero `DataStoreSyncV5Store` cliff
 * - Non-evicting dead-letter recovery (`Keep a Copy` / `Discard`)
 * - Circuit breaker on consecutive 429/5xx responses
 * - Bounded 50-entry privacy-safe diagnostic ring buffer
 */
class PlaylistSyncEngine(
    private val client: PlaneGPlaylistClient,
    private val store: PlaylistSyncStore,
    private val doorbell: PlaylistRealtimeDoorbell = NoOpPlaylistRealtimeDoorbell(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val deviceIdProvider: suspend () -> String = { "local" },
    private val isReadOnlyBlend: (String) -> Boolean = { false },
    private val onHydrateMissingTracks: (suspend (List<String>) -> Unit)? = null,
    private val onBlendSnapshotApplied: (suspend (PlaneGSnapshotResponse) -> Unit)? = null,
) {
    private data class EngineHealthState(
        val consecutiveFailures: Int = 0,
        val circuitOpenUntilMs: Long = 0L,
        val hlcOffsetMs: Long = 0L,
    )

    private val _diagnostics = MutableStateFlow<List<PlaylistSyncDiagnostic>>(emptyList())
    val diagnostics: StateFlow<List<PlaylistSyncDiagnostic>> = _diagnostics.asStateFlow()

    private val healthState = MutableStateFlow(EngineHealthState())
    private val registryMutex = Mutex()
    private val playlistMutexes = mutableMapOf<String, Mutex>()
    private val inFlightSyncs = mutableMapOf<String, CompletableDeferred<Boolean>>()
    private val repairedOwnerCacheIds = mutableSetOf<String>()

    fun isCircuitOpen(): Boolean = nowMs() < healthState.value.circuitOpenUntilMs

    fun estimatedClockOffsetMs(): Long = healthState.value.hlcOffsetMs

    fun observeCollabState(playlistSyncId: String): Flow<PlaylistCollabStoreState?> =
        store.observeCollabState(playlistSyncId)

    fun observeDeadLetterCount(playlistSyncId: String): Flow<Int> =
        store.observeDeadLetterCount(playlistSyncId)

    /**
     * Foreground-only Plane G/H doorbell consumer: subscribes [doorbell] while the playlist
     * screen is STARTED..STOPPED and triggers [syncPlaylist] whenever `head_seq` advances.
     */
    fun observeForegroundPlaylist(playlistSyncId: String): Flow<Unit> =
        flow {
            val existingIds = store.getPlaylistTrackIds(playlistSyncId)
            if (existingIds.isNotEmpty()) {
                onHydrateMissingTracks?.invoke(existingIds)
            }
            doorbell.observePings(setOf(playlistSyncId)).collect { ping ->
                if (ping.playlistId == playlistSyncId && ping.headSeq > store.getCursor(playlistSyncId)) {
                    try {
                        syncPlaylist(playlistSyncId)
                        emit(Unit)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep doorbell stream alive across transient sync failures.
                    }
                }
            }
        }.catch { err ->
            if (err is CancellationException) throw err
        }

    suspend fun enqueueAndPushOp(op: QueuedPlaylistOp): Boolean {
        store.enqueueOp(op)
        return pushPendingForPlaylist(op.playlistSyncId)
    }

    private suspend fun <T> withPlaylistLock(
        playlistSyncId: String,
        block: suspend () -> T,
    ): T {
        val mutex =
            registryMutex.withLock {
                playlistMutexes.getOrPut(playlistSyncId) { Mutex() }
            }
        return mutex.withLock { block() }
    }

    suspend fun syncHeadsAndCatchUp(): Boolean {
        if (isCircuitOpen()) return false

        // Drain local outbox before pulling heads so snapshots/rebalances do not race ahead of unpushed edits.
        for (pendingPlaylistId in store.getAllPendingPlaylistIds()) {
            pushPendingForPlaylist(pendingPlaylistId)
        }

        when (val res = client.syncPlaylistHeads()) {
            is RpcResult.Ok -> {
                resetCircuit()
                val heads = res.data.heads
                for (head in heads) {
                    val localSeq = store.getCursor(head.playlistId)
                    if (head.deleted) {
                        store.setAccessState(
                            playlistSyncId = head.playlistId,
                            state = PlaylistSyncAccessState.TRASHED,
                            role = head.role,
                            isCollaborative = head.isCollaborative,
                            memberCount = head.memberCount,
                        )
                    } else if (head.headSeq > localSeq || localSeq == 0L) {
                        syncPlaylist(head.playlistId)
                    }
                }
                for (pendingPlaylistId in store.getAllPendingPlaylistIds()) {
                    pushPendingForPlaylist(pendingPlaylistId)
                }
                return true
            }
            is RpcResult.RateLimited -> {
                tripCircuit(res.retryAfterMs)
                return false
            }
            is RpcResult.TransientFailure -> {
                recordFailure()
                return false
            }
            else -> return false
        }
    }

    suspend fun syncPlaylist(playlistSyncId: String): Boolean {
        if (isCircuitOpen()) return false
        val existingOrLeader =
            registryMutex.withLock {
                val existing = inFlightSyncs[playlistSyncId]
                if (existing != null && existing.isActive) {
                    existing to false
                } else {
                    val deferred = CompletableDeferred<Boolean>()
                    inFlightSyncs[playlistSyncId] = deferred
                    deferred to true
                }
            }
        val deferred = existingOrLeader.first
        val isLeader = existingOrLeader.second
        if (!isLeader) {
            return deferred.await()
        }
        return try {
            val result = withPlaylistLock(playlistSyncId) { syncPlaylistLocked(playlistSyncId) }
            deferred.complete(result)
            result
        } catch (e: kotlinx.coroutines.CancellationException) {
            deferred.complete(false)
            throw e
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            registryMutex.withLock {
                if (inFlightSyncs[playlistSyncId] === deferred) {
                    inFlightSyncs.remove(playlistSyncId)
                }
            }
        }
    }

    private suspend fun syncPlaylistLocked(playlistSyncId: String): Boolean {
        if (isCircuitOpen()) return false
        val localSeq = store.getCursor(playlistSyncId)
        if (localSeq == 0L) {
            return pullSnapshot(playlistSyncId)
        }
        // Self-heal devices that hydrated before ownerCache was persisted in playlist_member_cache
        // (delta ops do not include owner_display_name / owner_avatar_url).
        if (playlistSyncId !in repairedOwnerCacheIds) {
            val localState = store.observeCollabState(playlistSyncId).firstOrNull()
            if (localState != null &&
                localState.isCollaborative &&
                !localState.ownerId.isNullOrBlank() &&
                localState.ownerDisplayName == null &&
                localState.ownerAvatarUrl == null
            ) {
                repairedOwnerCacheIds.add(playlistSyncId)
                return pullSnapshot(playlistSyncId)
            }
        }

        var cursor = localSeq
        while (true) {
            when (val res = client.pullPlaylistDelta(playlistSyncId, cursor)) {
                is RpcResult.Ok -> {
                    resetCircuit()
                    val body = res.data
                    when (body.status) {
                        "SEQ_EXPIRED" -> return pullSnapshot(playlistSyncId)
                        "ACCESS_REVOKED" -> {
                            handleAccessRevoked(playlistSyncId, "ACCESS_REVOKED")
                            return false
                        }
                        "OK" -> {
                            if (body.headSeq < cursor) {
                                recordDiagnostic(playlistSyncId, "pull_playlist_delta", "cursor_regression_detected", cursor, cursor, body.headSeq)
                                return pullSnapshot(playlistSyncId)
                            }
                            var needsSnapshot = false
                            val addedTrackIds = mutableListOf<String>()
                            withContext(PlaylistSyncWriteGuard("plane_g_delta")) {
                                for (op in body.ops) {
                                    val applied = store.applyDeltaOp(playlistSyncId, op)
                                    if (!applied) {
                                        needsSnapshot = true
                                        break
                                    }
                                    if (op.opKind == "track_added" && op.targetKey.isNotBlank()) {
                                        addedTrackIds.add(op.targetKey)
                                    }
                                    cursor = op.seq
                                }
                            }
                            if (needsSnapshot) {
                                return pullSnapshot(playlistSyncId)
                            }
                            if (addedTrackIds.isNotEmpty()) {
                                onHydrateMissingTracks?.invoke(addedTrackIds)
                            }
                            val nextCursor = maxOf(cursor, body.headSeq)
                            store.setCursor(playlistSyncId, nextCursor, nowMs())
                            recordDiagnostic(playlistSyncId, "pull_playlist_delta", "OK", localSeq, nextCursor, body.headSeq)
                            if (!body.hasMore) return true
                            cursor = nextCursor
                        }
                        else -> return false
                    }
                }
                is RpcResult.CursorExpired -> return pullSnapshot(playlistSyncId)
                is RpcResult.RateLimited -> {
                    tripCircuit(res.retryAfterMs)
                    return false
                }
                is RpcResult.TransientFailure -> {
                    recordFailure()
                    return false
                }
                else -> return false
            }
        }
    }

    suspend fun pushPendingForPlaylist(playlistSyncId: String): Boolean =
        withPlaylistLock(playlistSyncId) {
            pushPendingForPlaylistLocked(playlistSyncId)
        }

    private suspend fun pushPendingForPlaylistLocked(playlistSyncId: String): Boolean {
        if (isCircuitOpen()) return false
        val pending = store.getPendingOps(playlistSyncId)
        if (pending.isEmpty()) return true
        if (isReadOnlyBlend(playlistSyncId)) {
            pending.forEach { store.markAcked(it.mutationId) }
            return true
        }

        val localBefore = store.getCursor(playlistSyncId)
        val batch = pending.take(200)
        val rawDeviceId = batch.first().deviceId
        val deviceId = if (rawDeviceId == "local" || rawDeviceId.isBlank()) deviceIdProvider() else rawDeviceId
        val dtos =
            batch.map { op ->
                PlaneGPushOpDto(
                    mutationId = op.mutationId,
                    opKind = op.opKind,
                    targetKey = op.targetKey,
                    hlc = op.hlc,
                    payload = json.parseToJsonElement(op.payloadJson).jsonObject,
                    expectedEntryEpoch = op.expectedEntryEpoch?.toString(),
                )
            }

        when (val res = client.pushPlaylistOps(playlistSyncId, deviceId, dtos)) {
            is RpcResult.Ok -> {
                resetCircuit()
                val body = res.data
                if (body.status == "ACCESS_REVOKED") {
                    handleAccessRevoked(playlistSyncId, "ACCESS_REVOKED")
                    return false
                }
                if (body.status == "BLEND_READ_ONLY") {
                    batch.forEach { store.markAcked(it.mutationId) }
                    return true
                }

                var needsDelta = body.rebalanced
                var newlyAppliedCount = 0
                for (item in body.results) {
                    when (item.status) {
                        "applied" -> {
                            store.markAcked(item.mutationId)
                            newlyAppliedCount++
                        }
                        "duplicate" -> {
                            store.markAcked(item.mutationId)
                        }
                        "stale", "stale_move" -> {
                            store.markAcked(item.mutationId)
                            needsDelta = true
                        }
                        "rejected" -> {
                            when (item.errorCode) {
                                "FORBIDDEN_TRACK", "FORBIDDEN_META", "ACCESS_REVOKED", "NOT_OWNER" -> {
                                    handleAccessRevoked(playlistSyncId, item.errorCode ?: "FORBIDDEN")
                                    return false
                                }
                                "PLAYLIST_DELETED" -> {
                                    store.markPlaylistDeadLetter(playlistSyncId, "PLAYLIST_DELETED")
                                    store.setAccessState(playlistSyncId, PlaylistSyncAccessState.TRASHED)
                                    recordDiagnostic(playlistSyncId, "push_playlist_ops", "PLAYLIST_DELETED", localBefore, localBefore, body.headSeq)
                                    return false
                                }
                                "CLOCK_SKEW_EXCESSIVE" -> {
                                    val srvMs = item.serverTimeMs ?: body.serverTimeMs
                                    if (srvMs != null) {
                                        val offset = srvMs - nowMs()
                                        healthState.update { it.copy(hlcOffsetMs = offset) }
                                    }
                                    recordDiagnostic(playlistSyncId, "push_playlist_ops", "CLOCK_SKEW_EXCESSIVE", localBefore, localBefore, body.headSeq)
                                    return false
                                }
                                else -> store.markAcked(item.mutationId)
                            }
                        }
                    }
                }

                if (needsDelta || body.headSeq > localBefore + newlyAppliedCount) {
                    syncPlaylistLocked(playlistSyncId)
                } else if (body.headSeq > localBefore) {
                    store.setCursor(playlistSyncId, body.headSeq, nowMs())
                }
                recordDiagnostic(playlistSyncId, "push_playlist_ops", "OK", localBefore, store.getCursor(playlistSyncId), body.headSeq)
                return true
            }
            is RpcResult.RateLimited -> {
                tripCircuit(res.retryAfterMs)
                return false
            }
            is RpcResult.TransientFailure -> {
                recordFailure()
                return false
            }
            else -> return false
        }
    }

    suspend fun keepCopyOfRevokedPlaylist(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
    ): Boolean = store.cloneRevokedToPersonal(revokedSyncId, newSyncId, newOwnerId, newTitle)

    suspend fun discardRevokedPlaylist(revokedSyncId: String) {
        store.discardRevoked(revokedSyncId)
    }

    suspend fun resetForAccountSwitch(newUserId: String?) {
        doorbell.unsubscribe()
        store.resetForAccountSwitch(newUserId)
        repairedOwnerCacheIds.clear()
        healthState.value = EngineHealthState()
    }

    private suspend fun pullSnapshot(playlistSyncId: String): Boolean =
        when (val res = client.pullPlaylistSnapshot(playlistSyncId)) {
            is RpcResult.Ok -> {
                resetCircuit()
                val body = res.data
                if (body.status == "ACCESS_REVOKED") {
                    handleAccessRevoked(playlistSyncId, "ACCESS_REVOKED")
                    false
                } else {
                    withContext(PlaylistSyncWriteGuard("plane_g_snapshot")) {
                        store.applySnapshot(body)
                    }
                    val trackIds = body.tracks.map { it.trackId }.filter { it.isNotBlank() }
                    if (trackIds.isNotEmpty()) {
                        onHydrateMissingTracks?.invoke(trackIds)
                    }
                    if (body.playlist?.playlistKind == "blend") {
                        onBlendSnapshotApplied?.invoke(body)
                    }
                    recordDiagnostic(playlistSyncId, "pull_playlist_snapshot", body.status, 0L, body.snapshotSeq, body.snapshotSeq)
                    true
                }
            }
            is RpcResult.RateLimited -> {
                tripCircuit(res.retryAfterMs)
                false
            }
            is RpcResult.TransientFailure -> {
                recordFailure()
                false
            }
            else -> false
        }

    private suspend fun handleAccessRevoked(
        playlistSyncId: String,
        errorCode: String,
    ) {
        store.markPlaylistDeadLetter(playlistSyncId, errorCode)
        store.setAccessState(playlistSyncId, PlaylistSyncAccessState.REVOKED)
        val seq = store.getCursor(playlistSyncId)
        recordDiagnostic(playlistSyncId, "access_revoked", errorCode, seq, seq, seq)
    }

    private fun resetCircuit() {
        healthState.update { it.copy(consecutiveFailures = 0, circuitOpenUntilMs = 0L) }
    }

    private fun recordFailure() {
        healthState.update { cur ->
            val nextFailures = cur.consecutiveFailures + 1
            val nextOpenUntil =
                if (nextFailures >= 3) {
                    val expShift = min(nextFailures - 3, 5)
                    val backoffMs = min(60_000L, 2_000L shl expShift)
                    nowMs() + backoffMs
                } else {
                    cur.circuitOpenUntilMs
                }
            cur.copy(consecutiveFailures = nextFailures, circuitOpenUntilMs = nextOpenUntil)
        }
    }

    private fun tripCircuit(retryAfterMs: Long) {
        healthState.update { cur ->
            cur.copy(
                consecutiveFailures = maxOf(cur.consecutiveFailures + 1, 3),
                circuitOpenUntilMs = nowMs() + retryAfterMs.coerceIn(2_000L, 60_000L),
            )
        }
    }

    private fun recordDiagnostic(
        playlistSyncId: String,
        rpcName: String,
        resultCode: String,
        localBefore: Long,
        localAfter: Long,
        serverHeadSeq: Long,
    ) {
        val entry =
            PlaylistSyncDiagnostic(
                timestampMs = nowMs(),
                playlistSyncId = playlistSyncId,
                rpcName = rpcName,
                resultCode = resultCode,
                localSeqBefore = localBefore,
                localSeqAfter = localAfter,
                serverHeadSeq = serverHeadSeq,
            )
        val updated = (_diagnostics.value + entry).takeLast(50)
        _diagnostics.value = updated
    }
}
