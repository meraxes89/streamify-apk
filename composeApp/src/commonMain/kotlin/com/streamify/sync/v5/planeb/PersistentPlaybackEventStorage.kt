package com.streamify.sync.v5.planeb

import com.streamify.supabase.v5.LongAsStringSerializer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class PersistedPlaybackEventRow(
    val clientEventId: String,
    val trackId: String,
    val playedAtIso: String,
    val listenedSec: Int,
    val ackedSec: Int = 0,
    val trackDurationSec: Int? = null,
    val sourceContext: String = "unknown",
    val sourceId: String? = null,
    val trackTitle: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val artworkUrl: String? = null,
    val state: String = PlaybackQueueState.PENDING.name,
    val retryCount: Int = 0,
    @Serializable(with = LongAsStringSerializer::class)
    val nextRetryAtMs: Long = 0L,
)

@Serializable
internal data class PersistedPlaybackEventSnapshot(
    val rows: List<PersistedPlaybackEventRow> = emptyList(),
)

/**
 * Durable [PlaybackEventStorage] backed by platform persistent key-value storage
 * so process kills (`SIGKILL`/jetsam) never drop un-flushed listening checkpoints.
 */
class PersistentPlaybackEventStorage(
    private val readSnapshot: suspend () -> String?,
    private val writeSnapshot: suspend (String) -> Unit,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) : PlaybackEventStorage {
    private val mutex = Mutex()
    private val delegate = InMemoryPlaybackEventStorage()
    private var loaded = false

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = runCatching { readSnapshot() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val snapshot = runCatching { json.decodeFromString<PersistedPlaybackEventSnapshot>(raw) }.getOrNull() ?: return
        for (row in snapshot.rows) {
            val state = runCatching { PlaybackQueueState.valueOf(row.state) }
                .getOrDefault(PlaybackQueueState.PENDING)
            // Any row left IN_FLIGHT across a process kill is reset to PENDING for immediate retry.
            val recoveredState = if (state == PlaybackQueueState.IN_FLIGHT) PlaybackQueueState.PENDING else state
            delegate.upsert(
                PendingPlaybackEvent(
                    clientEventId = row.clientEventId,
                    trackId = row.trackId,
                    playedAtIso = row.playedAtIso,
                    listenedSec = row.listenedSec,
                    ackedSec = row.ackedSec,
                    trackDurationSec = row.trackDurationSec,
                    sourceContext = row.sourceContext,
                    sourceId = row.sourceId,
                    trackTitle = row.trackTitle,
                    artistName = row.artistName,
                    albumName = row.albumName,
                    artworkUrl = row.artworkUrl,
                    state = recoveredState,
                    retryCount = row.retryCount,
                    nextRetryAtMs = row.nextRetryAtMs,
                ),
            )
        }
    }

    private suspend fun persistLocked() {
        val rows = delegate.snapshot().map { ev ->
            PersistedPlaybackEventRow(
                clientEventId = ev.clientEventId,
                trackId = ev.trackId,
                playedAtIso = ev.playedAtIso,
                listenedSec = ev.listenedSec,
                ackedSec = ev.ackedSec,
                trackDurationSec = ev.trackDurationSec,
                sourceContext = ev.sourceContext,
                sourceId = ev.sourceId,
                trackTitle = ev.trackTitle,
                artistName = ev.artistName,
                albumName = ev.albumName,
                artworkUrl = ev.artworkUrl,
                state = ev.state.name,
                retryCount = ev.retryCount,
                nextRetryAtMs = ev.nextRetryAtMs,
            )
        }
        val encoded = json.encodeToString(PersistedPlaybackEventSnapshot(rows))
        runCatching { writeSnapshot(encoded) }
    }

    override suspend fun getById(clientEventId: String): PendingPlaybackEvent? = mutex.withLock {
        ensureLoadedLocked()
        delegate.getById(clientEventId)
    }

    override suspend fun upsert(event: PendingPlaybackEvent) = mutex.withLock {
        ensureLoadedLocked()
        delegate.upsert(event)
        persistLocked()
    }

    override suspend fun getPendingBatch(limit: Int, nowMs: Long): List<PendingPlaybackEvent> = mutex.withLock {
        ensureLoadedLocked()
        delegate.getPendingBatch(limit, nowMs)
    }

    override suspend fun delete(clientEventId: String) = mutex.withLock {
        ensureLoadedLocked()
        delegate.delete(clientEventId)
        persistLocked()
    }

    override suspend fun pendingCount(): Int = mutex.withLock {
        ensureLoadedLocked()
        delegate.pendingCount()
    }
}
