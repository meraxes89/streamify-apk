package com.streamify.sync.blend

import com.streamify.brain.adapter.BlendPlaylistRegistry
import com.streamify.supabase.v5.BlendOverlayRowDto
import com.streamify.supabase.v5.PlaneHBlendClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class BlendSessionOverlay(
    val playlistId: String,
    val status: String = "active",
    val blendEpoch: Long = 0L,
    val matchPct: Int? = null,
    val overlayV1: JsonObject = JsonObject(emptyMap()),
    val lastAssembledAt: String? = null,
)

interface BlendOverlayPersistence {
    suspend fun load(): Map<String, BlendSessionOverlay>

    suspend fun save(overlays: Map<String, BlendSessionOverlay>)
}

class DataStoreBlendOverlayPersistence(
    private val readSnapshot: suspend () -> String?,
    private val writeSnapshot: suspend (String) -> Unit,
) : BlendOverlayPersistence {
    override suspend fun load(): Map<String, BlendSessionOverlay> {
        val raw = readSnapshot()?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return BlendOverlayStore.decodeMap(raw)
    }

    override suspend fun save(overlays: Map<String, BlendSessionOverlay>) {
        writeSnapshot(BlendOverlayStore.encodeMap(overlays))
    }
}

class InMemoryBlendOverlayPersistence : BlendOverlayPersistence {
    private var state: Map<String, BlendSessionOverlay> = emptyMap()

    override suspend fun load(): Map<String, BlendSessionOverlay> = state

    override suspend fun save(overlays: Map<String, BlendSessionOverlay>) {
        state = overlays
    }
}

/**
 * Sync-v5 local cache for Plane H `blend_sessions` overlays (`match_pct`, `overlay_v1`,
 * `blend_epoch`) without touching `core/` Room v29. Keeps [BlendPlaylistRegistry] in sync.
 */
class BlendOverlayStore(
    private val client: PlaneHBlendClient? = null,
    private val registry: BlendPlaylistRegistry = BlendPlaylistRegistry(),
    private val persistence: BlendOverlayPersistence = InMemoryBlendOverlayPersistence(),
) {
    private val mutex = Mutex()
    private val _overlays = MutableStateFlow<Map<String, BlendSessionOverlay>>(emptyMap())
    val overlays: StateFlow<Map<String, BlendSessionOverlay>> = _overlays.asStateFlow()

    private val _hiddenTracksByPlaylist = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val hiddenTracksByPlaylist: StateFlow<Map<String, Set<String>>> = _hiddenTracksByPlaylist.asStateFlow()

    fun observeOverlay(playlistSyncId: String): Flow<BlendSessionOverlay?> = overlays.map { it[playlistSyncId] }

    fun observeHiddenTracks(playlistSyncId: String): Flow<Set<String>> =
        hiddenTracksByPlaylist.map { it[playlistSyncId].orEmpty() }

    fun hideTrackLocally(
        playlistSyncId: String,
        trackId: String,
    ) {
        _hiddenTracksByPlaylist.update { current ->
            val updated = current[playlistSyncId].orEmpty() + trackId
            current + (playlistSyncId to updated)
        }
    }

    fun unhideTrackLocally(
        playlistSyncId: String,
        trackId: String,
    ) {
        _hiddenTracksByPlaylist.update { current ->
            val updated = current[playlistSyncId].orEmpty() - trackId
            if (updated.isEmpty()) current - playlistSyncId else current + (playlistSyncId to updated)
        }
    }

    suspend fun warmFromDisk() {
        mutex.withLock {
            val loaded = persistence.load()
            _overlays.value = loaded
            syncRegistryLocked(loaded)
        }
    }

    suspend fun registerKnownBlend(
        playlistSyncId: String,
        localId: Long? = null,
    ) {
        registry.registerBlendPlaylist(localId = localId, syncUuid = playlistSyncId)
    }

    suspend fun upsertOverlay(overlay: BlendSessionOverlay) {
        mutex.withLock {
            val next = _overlays.value.toMutableMap()
            next[overlay.playlistId] = overlay
            _overlays.value = next
            persistence.save(next)
            syncRegistryLocked(next)
        }
    }

    suspend fun refreshFromServer(playlistIds: List<String>): Result<Unit> {
        val c = client ?: return Result.success(Unit)
        if (playlistIds.isEmpty()) return Result.success(Unit)
        return c.getBlendOverlaysBatch(playlistIds).map { rows ->
            mutex.withLock {
                val next = _overlays.value.toMutableMap()
                for (row in rows) {
                    next[row.playlistId] = row.toOverlay()
                }
                _overlays.value = next
                persistence.save(next)
                syncRegistryLocked(next)
            }
        }
    }

    suspend fun clear() {
        mutex.withLock {
            _overlays.value = emptyMap()
            _hiddenTracksByPlaylist.value = emptyMap()
            registry.replaceAll(emptySet(), emptySet())
        }
    }

    suspend fun removeOverlay(playlistSyncId: String) {
        mutex.withLock {
            val next = _overlays.value.toMutableMap()
            if (next.remove(playlistSyncId) != null) {
                _overlays.value = next
                persistence.save(next)
                syncRegistryLocked(next)
            }
        }
    }

    private fun syncRegistryLocked(map: Map<String, BlendSessionOverlay>) {
        val activeSyncIds =
            map.values
                .filter { it.status == "active" }
                .map { it.playlistId }
                .toSet()
        registry.replaceAll(
            localIds = registry.blendLocalIds.value,
            syncUuids = activeSyncIds,
        )
    }

    private fun BlendOverlayRowDto.toOverlay(): BlendSessionOverlay =
        BlendSessionOverlay(
            playlistId = playlistId,
            status = status,
            blendEpoch = blendEpoch,
            matchPct = matchPct,
            overlayV1 = overlayV1,
            lastAssembledAt = lastAssembledAt,
        )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun encodeMap(map: Map<String, BlendSessionOverlay>): String =
            json.encodeToString(MapSerializer(String.serializer(), BlendSessionOverlay.serializer()), map)

        fun decodeMap(raw: String): Map<String, BlendSessionOverlay> =
            runCatching {
                json.decodeFromString(MapSerializer(String.serializer(), BlendSessionOverlay.serializer()), raw)
            }.getOrDefault(emptyMap())
    }
}