package com.maxrave.simpmusic.viewModel

import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.brain.adapter.TasteCapsuleUploadPort
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.supabase.v5.PlaneGPendingInviteDto
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.playlist.InMemoryPlaylistSyncStore
import com.streamify.sync.playlist.PlaylistSyncEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BlendInviteStateTest {
    private lateinit var testDispatcher: TestDispatcher

    private class FakeTasteCore(
        initial: TasteSnapshot,
    ) : TasteCore {
        override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(initial)

        override fun scoreArtist(id: ArtistId): Double = 0.0

        override fun scoreGenre(id: GenreId): Double = 0.0

        override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()

        override fun circadianBoost(
            artistIds: List<ArtistId>,
            genres: List<GenreId>,
            hourOfDay: Int,
        ): Double = 1.0

        override suspend fun ingest(signal: Signal) = Unit

        override suspend fun syncFromLog() = Unit

        override suspend fun rebuild() = Unit
    }

    private fun fakeExecutor(responseJson: String): SupabaseRpcExecutor {
        val rpcJson = Json { ignoreUnknownKeys = true }
        return object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
            override suspend fun <T> invoke(
                rpcName: String,
                bodyJson: String,
                deviceId: String?,
                decode: (JsonObject) -> T,
            ): RpcResult<T> {
                val root = rpcJson.decodeFromString(JsonObject.serializer(), responseJson)
                return RpcResult.Ok(decode(root))
            }
        }
    }

    private fun fakeResultExecutor(result: RpcResult<JsonObject>): SupabaseRpcExecutor =
        object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
            override suspend fun <T> invoke(
                rpcName: String,
                bodyJson: String,
                deviceId: String?,
                decode: (JsonObject) -> T,
            ): RpcResult<T> =
                when (result) {
                    is RpcResult.Ok -> RpcResult.Ok(decode(result.data), result.serverTimeMs)
                    is RpcResult.Unauthorized -> result
                    is RpcResult.TransientFailure -> result
                    is RpcResult.RateLimited -> result
                    is RpcResult.TerminalError -> result
                    is RpcResult.DeviceRevoked -> result
                    is RpcResult.CursorExpired -> result
                    is RpcResult.ClockSkew -> result
                }
        }

    @BeforeTest
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `createBlendInvite enters Error when blendClient is null instead of infinite spinner`() {
        val dummyClient = PlaneGPlaylistClient(fakeExecutor("""{"status":"OK"}"""))
        val sync = PlaylistSyncEngine(dummyClient, InMemoryPlaylistSyncStore())
        val vm = PlaylistCollaborationViewModel(dummyClient, sync, blendClient = null)

        vm.createBlendInvite()
        assertIs<BlendInviteUiState.Error>(vm.blendInviteState.value)

        vm.clearBlendInviteState()
        assertIs<BlendInviteUiState.Idle>(vm.blendInviteState.value)
    }

    @Test
    fun `createBlendInvite mints link immediately without waiting for background capsule upload`() =
        runTest(testDispatcher) {
            val executor =
                fakeExecutor(
                    """
                    {
                      "status": "OK",
                      "playlist_id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                      "invite_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
                      "raw_token": "tok_fast_12345"
                    }
                    """.trimIndent(),
                )
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)

            val uploadGate = CompletableDeferred<Unit>()
            val coordinator =
                CapsuleExportCoordinator(
                    tasteCore = FakeTasteCore(TasteSnapshot(cursor = 5L, trackScores = mapOf(TrackKey("dQw4w9WgXcQ") to 1.0))),
                    metadataPort =
                        object : CapsuleMetadataPort {
                            override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> =
                                keys.associateWith { TrackSeedMeta("T", "A", durationSec = 200) }
                        },
                    clock =
                        object : BrainClock {
                            override fun nowEpochMs(): Long = 1_700_000_000_000L

                            override fun localHourOfDay(): Int = 12

                            override fun regionCode(): String = "IN"
                        },
                    uploadPort =
                        TasteCapsuleUploadPort { _, _, _ ->
                            uploadGate.await()
                            Result.success(Unit)
                        },
                    syncScope = backgroundScope,
                )

            val vm =
                PlaylistCollaborationViewModel(
                    client = pgClient,
                    syncEngine = sync,
                    blendClient = bClient,
                    capsuleExportCoordinator = coordinator,
                )

            vm.createBlendInvite()
            advanceUntilIdle()

            val ready = assertIs<BlendInviteUiState.Ready>(vm.blendInviteState.value)
            assertEquals("https://${com.maxrave.simpmusic.utils.LINK_HOST}/blend#t=tok_fast_12345", ready.webUrl)
            assertTrue(ready.capsuleSyncingInBackground, "Ready state should render immediately while upload runs in background")

            uploadGate.complete(Unit)
            var attempts = 0
            while ((vm.blendInviteState.value as? BlendInviteUiState.Ready)?.capsuleSyncingInBackground == true && attempts < 100) {
                withContext(Dispatchers.Default) { delay(10L) }
                advanceUntilIdle()
                attempts++
            }

            val afterUpload = assertIs<BlendInviteUiState.Ready>(vm.blendInviteState.value)
            assertFalse(afterUpload.capsuleSyncingInBackground)
        }

    @Test
    fun `createBlendInvite enters Error on RPC failure`() =
        runTest(testDispatcher) {
            val executor = fakeExecutor("""{"status": "BLEND_CAP_REACHED"}""")
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.createBlendInvite()
            advanceUntilIdle()

            val err = assertIs<BlendInviteUiState.Error>(vm.blendInviteState.value)
            assertTrue(
                err.reason.contains("BLEND_CAP_REACHED"),
                "Expected BLEND_CAP_REACHED in error, got: ${err.reason}",
            )
        }

    @Test
    fun `createBlendInvite sanitizes raw PostgREST JSON TerminalError`() =
        runTest(testDispatcher) {
            val rawPostgrest =
                """{"code":"42883","details":null,"hint":"No function matches the given name.","message":"function uuid_generate_v4() does not exist"}"""
            val executor = fakeResultExecutor(RpcResult.TerminalError("HTTP_404", rawPostgrest))
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.createBlendInvite()
            advanceUntilIdle()

            val err = assertIs<BlendInviteUiState.Error>(vm.blendInviteState.value)
            assertEquals("Could not create invite link. Please try again.", err.reason)
            assertFalse(err.reason.contains("42883"))
            assertFalse(err.reason.contains("uuid_generate_v4"))
        }

    @Test
    fun `createBlendInvite preserves plain non-HTTP TerminalError message`() =
        runTest(testDispatcher) {
            val executor = fakeResultExecutor(RpcResult.TerminalError("BLEND_DISABLED", "Blend invites disabled"))
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.createBlendInvite()
            advanceUntilIdle()

            val err = assertIs<BlendInviteUiState.Error>(vm.blendInviteState.value)
            assertEquals("Blend invites disabled", err.reason)
        }

    @Test
    fun `inviteBlendCandidate and createBlendInvite converge on a single playlistId`() =
        runTest(testDispatcher) {
            val capturedCalls = mutableListOf<String>()
            val rpcJson = Json { ignoreUnknownKeys = true }
            val executor =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        capturedCalls += "$rpcName:$bodyJson"
                        val payload =
                            when (rpcName) {
                                "create_targeted_blend_invite" ->
                                    """{"status":"OK","playlist_id":"pl-shared-1","invite_id":"inv-1"}"""
                                "create_blend_invite" ->
                                    """{"status":"OK","playlist_id":"pl-shared-1","invite_id":"inv-2","raw_token":"tok_shared_123456"}"""
                                else -> """{"status":"OK"}"""
                            }
                        val root = rpcJson.decodeFromString(JsonObject.serializer(), payload)
                        return RpcResult.Ok(decode(root))
                    }
                }
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.inviteBlendCandidate("user-friend-1")
            advanceUntilIdle()
            assertEquals("pl-shared-1", vm.blendCandidateState.value.playlistId)
            assertTrue("user-friend-1" in vm.blendCandidateState.value.invitedUserIds)

            vm.createBlendInvite()
            advanceUntilIdle()
            val ready = assertIs<BlendInviteUiState.Ready>(vm.blendInviteState.value)
            assertEquals("pl-shared-1", ready.playlistId)
            assertTrue(
                capturedCalls.any { it.startsWith("create_blend_invite:") && it.contains("pl-shared-1") },
                "create_blend_invite should reuse playlist_id created by targeted invite",
            )
        }

    @Test
    fun `acceptPendingInvite dispatches Blend invites to accept_targeted_blend_invite`() =
        runTest(testDispatcher) {
            var calledTargetedBlend = false
            val rpcJson = Json { ignoreUnknownKeys = true }
            val executor =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        val payload =
                            if (rpcName == "accept_targeted_blend_invite") {
                                calledTargetedBlend = true
                                """{"status":"REDIRECTED_EXISTING","playlist_id":"pl-blend-9","requires_assembly":false}"""
                            } else {
                                """{"status":"OK"}"""
                            }
                        val root = rpcJson.decodeFromString(JsonObject.serializer(), payload)
                        return RpcResult.Ok(decode(root))
                    }
                }
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            var joinedPid: String? = null
            var joinedAsBlend = false
            vm.acceptPendingInvite(
                PlaneGPendingInviteDto(
                    inviteId = "inv-blend-1",
                    playlistId = "pl-blend-9",
                    playlistTitle = "Alice + Bob",
                    playlistKind = "blend",
                    role = "viewer",
                ),
            ) { pid, isBlend, _, _ ->
                joinedPid = pid
                joinedAsBlend = isBlend
            }
            advanceUntilIdle()

            assertTrue(calledTargetedBlend)
            assertTrue(joinedAsBlend)
            assertEquals("pl-blend-9", joinedPid)
        }

    @Test
    fun `requestGenericBlendInvite caches URL across dismiss and reuses via p_existing_invite_id`() =
        runTest(testDispatcher) {
            val capturedBodies = mutableListOf<String>()
            var callCount = 0
            val rpcJson = Json { ignoreUnknownKeys = true }
            val executor =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        callCount++
                        capturedBodies += bodyJson
                        val payload =
                            if (callCount == 1) {
                                """{"status":"OK","playlist_id":null,"invite_id":"inv-gen-1","raw_token":"tok_gen_1","reused":false,"expires_at":"2026-12-28T00:00:00Z"}"""
                            } else {
                                """{"status":"OK","playlist_id":null,"invite_id":"inv-gen-1","raw_token":null,"reused":true,"expires_at":"2026-12-28T00:00:00Z"}"""
                            }
                        val root = rpcJson.decodeFromString(JsonObject.serializer(), payload)
                        return RpcResult.Ok(decode(root))
                    }
                }
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val cache = InMemoryGenericBlendInviteCache()
            var activeUser: String? = "user-alice"
            val vm =
                PlaylistCollaborationViewModel(
                    client = pgClient,
                    syncEngine = sync,
                    blendClient = bClient,
                    genericBlendInviteCache = cache,
                    currentUserIdProvider = { activeUser },
                )

            var firstUrl: String? = null
            vm.requestGenericBlendInvite { firstUrl = it }
            advanceUntilIdle()
            assertEquals("https://${com.maxrave.simpmusic.utils.LINK_HOST}/blend#t=tok_gen_1", firstUrl)

            // Dismiss sheet: UI resets, cache stays warm
            vm.clearBlendInviteState()
            assertIs<BlendInviteUiState.Idle>(vm.blendInviteState.value)

            var secondUrl: String? = null
            vm.requestGenericBlendInvite { secondUrl = it }
            advanceUntilIdle()
            assertEquals(firstUrl, secondUrl)
            assertTrue(
                capturedBodies[1].contains("\"p_existing_invite_id\":\"inv-gen-1\""),
                "Expected p_existing_invite_id in second call, got: ${capturedBodies[1]}",
            )
            assertTrue(
                capturedBodies[1].contains("\"p_existing_token_hash\":"),
                "Expected p_existing_token_hash in second call, got: ${capturedBodies[1]}",
            )

            // Account switch evicts previous user's cached invite URL
            activeUser = "user-bob"
            assertEquals(null, cache.get("user-bob"))
            assertEquals(null, cache.get("user-alice"))
            vm.clearGenericBlendInviteCache()
            assertEquals(null, cache.get("user-bob"))
        }

    @Test
    fun `requestGenericBlendInvite persists cache but suppresses onReady after sheet dismiss`() =
        runTest(testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            val rpcJson = Json { ignoreUnknownKeys = true }
            val executor =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        gate.await()
                        val root =
                            rpcJson.decodeFromString(
                                JsonObject.serializer(),
                                """{"status":"OK","playlist_id":null,"invite_id":"inv-late-1","raw_token":"tok_late","reused":false}""",
                            )
                        return RpcResult.Ok(decode(root))
                    }
                }
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val cache = InMemoryGenericBlendInviteCache()
            val vm =
                PlaylistCollaborationViewModel(
                    client = pgClient,
                    syncEngine = sync,
                    blendClient = bClient,
                    genericBlendInviteCache = cache,
                    currentUserIdProvider = { "user-alice" },
                )

            var callbackFired = false
            vm.requestGenericBlendInvite { callbackFired = true }
            // User dismisses sheet while RPC is still in flight
            vm.clearBlendInviteState()
            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(callbackFired, "onReady must not fire after sheet dismiss")
            assertIs<BlendInviteUiState.Idle>(vm.blendInviteState.value)
            assertEquals("inv-late-1", cache.get("user-alice")?.inviteId)
        }

    @Test
    fun `requestGenericBlendInvite collapses concurrent double-taps into one RPC`() =
        runTest(testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            var calls = 0
            val rpcJson = Json { ignoreUnknownKeys = true }
            val executor =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (JsonObject) -> T,
                    ): RpcResult<T> {
                        calls++
                        gate.await()
                        val root =
                            rpcJson.decodeFromString(
                                JsonObject.serializer(),
                                """{"status":"OK","playlist_id":null,"invite_id":"inv-sf-1","raw_token":"tok_sf","reused":false}""",
                            )
                        return RpcResult.Ok(decode(root))
                    }
                }
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.requestGenericBlendInvite()
            vm.requestGenericBlendInvite()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, calls, "Expected single-flight dedup for concurrent generic invite requests")
        }

    @Test
    fun `sendDirectBlendInvite routes ALREADY_EXISTS to existing Blend callback`() =
        runTest(testDispatcher) {
            val executor = fakeExecutor("""{"status":"ALREADY_EXISTS","playlist_id":"pl-existing-2"}""")
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            var redirectedPid: String? = null
            vm.sendDirectBlendInvite("user-friend-2") { redirectedPid = it }
            advanceUntilIdle()

            assertEquals("pl-existing-2", redirectedPid)
            assertFalse("user-friend-2" in vm.blendCandidateState.value.invitingUserIds)
        }
}
