package com.streamify.sync.blend

import com.streamify.brain.adapter.BlendPlaylistRegistry
import com.streamify.brain.api.PlaybackOriginKind
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneGPlaylistMetaDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.PlaneGTrackDto
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.playlist.InMemoryPlaylistSyncStore
import com.streamify.sync.playlist.PlaylistDoorbellPing
import com.streamify.sync.playlist.PlaylistRealtimeDoorbell
import com.streamify.sync.playlist.PlaylistSyncEngine
import com.streamify.sync.playlist.QueuedPlaylistOp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BlendOverlayStoreTest {
    @Test
    fun `BlendOverlayStore updates BlendPlaylistRegistry and persists overlays`() =
        runTest {
            val registry = BlendPlaylistRegistry()
            val store = BlendOverlayStore(registry = registry)
            val overlay =
                BlendSessionOverlay(
                    playlistId = "blend-uuid-1",
                    status = "active",
                    blendEpoch = 3L,
                    matchPct = 88,
                    overlayV1 = buildJsonObject { put("v", 1) },
                )
            store.upsertOverlay(overlay)
            assertTrue(registry.isBlendPlaylist("blend-uuid-1"))
            assertEquals(PlaybackOriginKind.BLEND, registry.resolveOrigin("blend-uuid-1").kind)
            assertEquals(88, store.overlays.value["blend-uuid-1"]?.matchPct)

            // Warm from disk + registerKnownBlend must tag LOCAL_PLAYLIST_ID+<id> as BLEND
            val persistence = InMemoryBlendOverlayPersistence()
            persistence.save(mapOf("blend-uuid-1" to overlay))
            val coldRegistry = BlendPlaylistRegistry()
            val coldStore = BlendOverlayStore(registry = coldRegistry, persistence = persistence)
            coldStore.warmFromDisk()
            coldStore.registerKnownBlend("blend-uuid-1", 42L)
            assertEquals(
                PlaybackOriginKind.BLEND,
                coldRegistry.resolveOrigin(com.maxrave.common.LOCAL_PLAYLIST_ID + "42").kind,
            )

            // Sign-out clear() clears in-memory state & registry without wiping persisted disk cache
            coldStore.clear()
            assertEquals(0, coldStore.overlays.value.size)
            assertEquals(PlaybackOriginKind.STANDARD_PLAYLIST, coldRegistry.resolveOrigin("blend-uuid-1").kind)
            assertEquals(1, persistence.load().size)
        }

    @Test
    fun `PlaylistSyncEngine observeForegroundPlaylist triggers snapshot pull and immediate hydration on Blend`() =
        runTest {
            val store = InMemoryPlaylistSyncStore()
            var hydratedIds = emptyList<String>()
            var blendApplied = false

            val fakeExec =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        val payload =
                            when (rpcName) {
                                "pull_playlist_delta" -> {
                                    """{"status":"SEQ_EXPIRED","head_seq":"5"}"""
                                }
                                "pull_playlist_snapshot" -> {
                                    """{
                        "status":"OK",
                        "role":"viewer",
                        "snapshot_seq":"5",
                        "playlist":{
                            "id":"blend-1","owner_id":"u1","name":"A + B",
                            "is_collaborative":true,"playlist_kind":"blend","member_count":2
                        },
                        "members":[],
                        "tracks":[{"track_id":"dQw4w9WgXcQ","sort_key":"A0","entry_epoch":"5","added_by":"u1"}]
                    }"""
                                }
                                else -> {
                                    """{"status":"OK"}"""
                                }
                            }
                        val obj = DefaultJson.decodeFromString(JsonObject.serializer(), payload)
                        return RpcResult.Ok(decode(obj), serverTimeMs = 1_734_400_000_000L)
                    }
                }
            val doorbell =
                object : PlaylistRealtimeDoorbell {
                    override fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing> =
                        flowOf(PlaylistDoorbellPing("blend-1", headSeq = 5L))

                    override suspend fun unsubscribe() = Unit
                }
            val engine =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(executor = fakeExec),
                    store = store,
                    doorbell = doorbell,
                    isReadOnlyBlend = { it == "blend-1" },
                    onHydrateMissingTracks = { ids -> hydratedIds = ids },
                    onBlendSnapshotApplied = { snap: PlaneGSnapshotResponse ->
                        blendApplied = snap.playlist?.playlistKind == "blend"
                    },
                )

            val events = engine.observeForegroundPlaylist("blend-1").take(1).toList()
            assertEquals(1, events.size)
            assertEquals(listOf("dQw4w9WgXcQ"), hydratedIds)
            assertTrue(blendApplied)
            assertEquals(5L, store.getCursor("blend-1"))

            // Outbox guard drops local ops on read-only Blend without hitting RPC
            val pushed =
                engine.enqueueAndPushOp(
                    QueuedPlaylistOp(
                        mutationId = "m1",
                        playlistSyncId = "blend-1",
                        deviceId = "dev1",
                        opKind = "track_added",
                        targetKey = "k1",
                        hlc = 100L,
                        payloadJson = "{}",
                    ),
                )
            assertTrue(pushed)
            assertEquals(0, store.getPendingOps("blend-1").size)
        }

    @Test
    fun `PlaylistSyncEngine observeForegroundPlaylist survives transient sync failure`() =
        runTest {
            val store = InMemoryPlaylistSyncStore()
            var callCount = 0
            val fakeExec =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        callCount++
                        if (callCount == 1) {
                            return RpcResult.TransientFailure(503, "transient")
                        }
                        val payload =
                            """{
                                "status":"OK",
                                "role":"viewer",
                                "snapshot_seq":"7",
                                "playlist":{
                                    "id":"blend-1","owner_id":"u1","name":"Us",
                                    "is_collaborative":true,"playlist_kind":"blend","member_count":2
                                },
                                "members":[],
                                "tracks":[]
                            }"""
                        val obj =
                            kotlinx.serialization.json.Json.parseToJsonElement(payload) as JsonObject
                        return RpcResult.Ok(decode(obj))
                    }
                }
            val doorbell =
                object : PlaylistRealtimeDoorbell {
                    override fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing> =
                        flowOf(
                            PlaylistDoorbellPing("blend-1", headSeq = 6L),
                            PlaylistDoorbellPing("blend-1", headSeq = 7L),
                        )

                    override suspend fun unsubscribe() = Unit
                }
            val engine =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(executor = fakeExec),
                    store = store,
                    doorbell = doorbell,
                )
            val events = engine.observeForegroundPlaylist("blend-1").take(2).toList()
            assertEquals(2, events.size)
            assertEquals(7L, store.getCursor("blend-1"))
        }
}