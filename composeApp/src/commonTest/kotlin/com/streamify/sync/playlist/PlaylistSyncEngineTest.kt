package com.streamify.sync.playlist

import com.maxrave.domain.sync.PlaylistSyncWriteGuard
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneGPlaylistMetaDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.PlaneGTrackDto
import com.streamify.supabase.v5.SupabaseRpcExecutor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistSyncEngineTest {
    @AfterTest
    fun tearDown() {
        SupabaseClient.clearSession()
    }

    @Test
    fun accessRevokedMovesPendingOpsToDeadLetterAndSupportsKeepACopy() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "head_seq": "12",
                              "rebalanced": false,
                              "results": [
                                { "mutation_id": "m-1", "status": "rejected", "error_code": "FORBIDDEN_TRACK" }
                              ]
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            store.enqueueOp(
                QueuedPlaylistOp(
                    mutationId = "m-1",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-1",
                    payloadJson = """{"sort_key":"V"}""",
                    hlc = 100L,
                    deviceId = "dev-1",
                ),
            )
            val sync = PlaylistSyncEngine(PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))), store)

            val ok = sync.pushPendingForPlaylist("pl-1")
            assertFalse(ok)
            assertEquals(1, store.getDeadLetterCount("pl-1"))
            assertEquals(PlaylistSyncAccessState.REVOKED, store.accessStates["pl-1"])

            assertTrue(sync.keepCopyOfRevokedPlaylist("pl-1", "pl-copy", "user-b", "Roadtrip (Copy)"))
            assertEquals(0, store.getDeadLetterCount("pl-1"))
            assertEquals(listOf("pl-copy"), store.clonedPersonalPlaylists)
        }

    @Test
    fun seqExpiredTriggersFullSnapshotHydration() =
        runTest {
            var step = 0
            val engine =
                MockEngine {
                    step++
                    if (step == 1) {
                        respond(
                            content = """{"status":"SEQ_EXPIRED","head_seq":"90","min_available_seq":"50"}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    } else {
                        respond(
                            content =
                                """
                                {
                                  "status": "OK",
                                  "role": "editor",
                                  "snapshot_seq": "90",
                                  "playlist": {
                                    "id": "pl-1",
                                    "owner_id": "user-a",
                                    "name": "Roadtrip",
                                    "is_collaborative": true,
                                    "member_count": 2
                                  },
                                  "members": [],
                                  "tracks": []
                                }
                                """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            store.setCursor("pl-1", 10L, 1L)
            val sync = PlaylistSyncEngine(PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))), store)

            assertTrue(sync.syncPlaylist("pl-1"))
            assertEquals(90L, store.getCursor("pl-1"))
            assertEquals("Roadtrip", store.snapshots["pl-1"]?.playlist?.name)
        }

    @Test
    fun writeGuardIsActiveInsideCoroutineContextAndClearOutside() =
        runTest {
            assertFalse(PlaylistSyncWriteGuard.isActive())
            withContext(PlaylistSyncWriteGuard("test")) {
                assertTrue(PlaylistSyncWriteGuard.isActive())
            }
            assertFalse(PlaylistSyncWriteGuard.isActive())
        }

    @Test
    fun accountSwitchWipesCursorsAndOutboxState() =
        runTest {
            val engine = MockEngine { error("unexpected network") }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            store.setCursor("pl-1", 42L, 1L)
            store.enqueueOp(
                QueuedPlaylistOp(
                    mutationId = "m-2",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-2",
                    payloadJson = """{"sort_key":"V"}""",
                    hlc = 200L,
                    deviceId = "dev-1",
                ),
            )
            val sync = PlaylistSyncEngine(PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))), store)

            sync.resetForAccountSwitch("user-b")
            assertEquals(0L, store.getCursor("pl-1"))
            assertTrue(store.getAllPendingPlaylistIds().isEmpty())
        }

    @Test
    fun concurrentSyncPlaylistCallsCoalesceIntoSingleNetworkCall() =
        runTest {
            var networkCalls = 0
            val gate = CompletableDeferred<Unit>()
            val engine =
                MockEngine {
                    networkCalls++
                    gate.await()
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "role": "editor",
                              "snapshot_seq": "15",
                              "playlist": {
                                "id": "pl-1",
                                "owner_id": "user-a",
                                "name": "Coalesced",
                                "is_collaborative": true,
                                "member_count": 2
                              },
                              "members": [],
                              "tracks": []
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            val sync = PlaylistSyncEngine(PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))), store)

            val first = async { sync.syncPlaylist("pl-1") }
            val second = async { sync.syncPlaylist("pl-1") }
            testScheduler.advanceUntilIdle()
            gate.complete(Unit)

            assertTrue(first.await())
            assertTrue(second.await())
            assertEquals(1, networkCalls)
            assertEquals(15L, store.getCursor("pl-1"))
        }

    @Test
    fun circuitBreakerOpensAfterThreeTransientFailures() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        content = """{"error":"upstream"}""",
                        status = HttpStatusCode.InternalServerError,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            var now = 1_000L
            val store = InMemoryPlaylistSyncStore()
            val sync =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))),
                    store = store,
                    nowMs = { now },
                )

            assertFalse(sync.syncPlaylist("pl-1"))
            assertFalse(sync.isCircuitOpen())
            assertFalse(sync.syncPlaylist("pl-1"))
            assertFalse(sync.isCircuitOpen())
            assertFalse(sync.syncPlaylist("pl-1"))
            assertTrue(sync.isCircuitOpen())
        }

    @Test
    fun pushOverridesLocalDeviceIdAndPullsDeltaWhenDuplicateMasksGap() =
        runTest {
            val capturedRpcBodies = mutableListOf<Pair<String, String>>()
            var deltaPulled = false
            val engine =
                MockEngine { request ->
                    val rpcName = request.url.encodedPath.substringAfterLast("/")
                    val bodyText = (request.body as? io.ktor.http.content.TextContent)?.text ?: ""
                    capturedRpcBodies.add(rpcName to bodyText)
                    when (rpcName) {
                        "push_playlist_ops" ->
                            respond(
                                content =
                                    """
                                    {
                                      "status": "OK",
                                      "head_seq": "4",
                                      "rebalanced": false,
                                      "results": [
                                        { "mutation_id": "m-dup", "status": "duplicate" },
                                        { "mutation_id": "m-new", "status": "applied" }
                                      ]
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        "pull_playlist_delta" -> {
                            deltaPulled = true
                            respond(
                                content =
                                    """
                                    {
                                      "status": "OK",
                                      "head_seq": "4",
                                      "entries": [],
                                      "has_more": false
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                        else ->
                            respond(
                                content = """{"status":"OK","heads":[]}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                    }
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            store.setCursor("pl-1", 2L, 100L)
            store.enqueueOp(
                QueuedPlaylistOp(
                    mutationId = "m-dup",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-1",
                    payloadJson = """{"sort_key":"U"}""",
                    hlc = 1000L shl 22,
                    deviceId = "local",
                ),
            )
            store.enqueueOp(
                QueuedPlaylistOp(
                    mutationId = "m-new",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-2",
                    payloadJson = """{"sort_key":"V"}""",
                    hlc = 1001L shl 22,
                    deviceId = "local",
                ),
            )

            val sync =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))),
                    store = store,
                    deviceIdProvider = { "android-real-device-1" },
                )

            assertTrue(sync.pushPendingForPlaylist("pl-1"))
            val pushBody = capturedRpcBodies.first { it.first == "push_playlist_ops" }.second
            assertTrue(pushBody.contains("android-real-device-1"), "Expected resolved deviceId in $pushBody")
            assertTrue(deltaPulled, "Expected pull_playlist_delta when duplicate masked seq=3 gap")
            assertEquals(4L, store.getCursor("pl-1"))
        }

    @Test
    fun collaborativeSnapshotAndTrackAddedDeltaInvokeOnHydrateMissingTracks() =
        runTest {
            val hydratedBatches = mutableListOf<List<String>>()
            val engine =
                MockEngine { request ->
                    when (request.url.encodedPath.substringAfterLast("/")) {
                        "pull_playlist_snapshot" ->
                            respond(
                                content =
                                    """
                                    {
                                      "status": "OK",
                                      "role": "editor",
                                      "snapshot_seq": "5",
                                      "playlist": { "id": "pl-collab", "owner_id": "u1", "name": "Og PL", "playlist_kind": "standard", "is_collaborative": true },
                                      "members": [],
                                      "tracks": [
                                        { "track_id": "yt-vid-1", "sort_key": "U", "entry_epoch": "1" },
                                        { "track_id": "saavn:12345", "sort_key": "V", "entry_epoch": "2" }
                                      ]
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        "pull_playlist_delta" ->
                            respond(
                                content =
                                    """
                                    {
                                      "status": "OK",
                                      "head_seq": "6",
                                      "has_more": false,
                                      "ops": [
                                        { "seq": "6", "op_kind": "track_added", "target_key": "yt-vid-2", "payload": { "sort_key": "W", "entry_epoch": "3" } }
                                      ]
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else ->
                            respond(
                                content = """{"status":"OK","heads":[]}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                    }
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u2", email = "u2@test.local", displayName = "Collab"))
            val store = InMemoryPlaylistSyncStore()
            val sync =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))),
                    store = store,
                    onHydrateMissingTracks = { ids -> hydratedBatches.add(ids) },
                )

            assertTrue(sync.syncPlaylist("pl-collab"))
            assertTrue(sync.syncPlaylist("pl-collab"))
            assertEquals(listOf(listOf("yt-vid-1", "saavn:12345"), listOf("yt-vid-2")), hydratedBatches)
        }

    @Test
    fun `observeForegroundPlaylist triggers hydration for already-synced tracks on open`() =
        runTest {
            val hydratedBatches = mutableListOf<List<String>>()
            val engine =
                MockEngine {
                    respond(
                        content = "{}",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val store = InMemoryPlaylistSyncStore()
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    snapshotSeq = 10L,
                    role = "editor",
                    playlist =
                        PlaneGPlaylistMetaDto(
                            id = "pl-existing",
                            ownerId = "u1",
                            name = "Og PL",
                            isCollaborative = true,
                        ),
                    tracks =
                        listOf(
                            PlaneGTrackDto(trackId = "cvLavGNYtX8", sortKey = "a", entryEpoch = 1L),
                            PlaneGTrackDto(trackId = "d-41RXtIrho", sortKey = "b", entryEpoch = 1L),
                        ),
                ),
            )
            val sync =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))),
                    store = store,
                    onHydrateMissingTracks = { ids -> hydratedBatches.add(ids) },
                )

            val job =
                launch {
                    sync.observeForegroundPlaylist("pl-existing").collect {}
                }
            runCurrent()
            job.cancel()

            assertEquals(listOf(listOf("cvLavGNYtX8", "d-41RXtIrho")), hydratedBatches)
        }

    @Test
    fun `observeForegroundPlaylist skips hydration when store reports no unresolved tracks`() =
        runTest {
            val hydratedBatches = mutableListOf<List<String>>()
            val engine =
                MockEngine {
                    respond(
                        content = "{}",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val store =
                object : PlaylistSyncStore by InMemoryPlaylistSyncStore() {
                    override suspend fun getPlaylistTrackIds(playlistSyncId: String): List<String> = emptyList()
                }
            val sync =
                PlaylistSyncEngine(
                    client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine))),
                    store = store,
                    onHydrateMissingTracks = { ids -> hydratedBatches.add(ids) },
                )

            val job =
                launch {
                    sync.observeForegroundPlaylist("pl-healthy").collect {}
                }
            runCurrent()
            job.cancel()

            assertEquals(emptyList(), hydratedBatches)
        }
}
