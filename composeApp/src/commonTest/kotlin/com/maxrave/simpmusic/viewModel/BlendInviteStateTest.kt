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
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.playlist.InMemoryPlaylistSyncStore
import com.streamify.sync.playlist.PlaylistSyncEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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

    @BeforeTest
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        SupabaseClient.clearSession()
    }

    private suspend fun awaitCondition(predicate: suspend () -> Boolean) {
        withContext(Dispatchers.Default) {
            withTimeout(5_000L) {
                while (!predicate()) {
                    delay(10L)
                }
            }
        }
    }

    @Test
    fun `createBlendInvite enters Error when blendClient is null instead of infinite spinner`() {
        val dummyClient = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { error("unused") })))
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
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val engine =
                MockEngine {
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "playlist_id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                              "invite_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
                              "raw_token": "tok_fast_12345"
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val executor = SupabaseRpcExecutor(httpClient = HttpClient(engine))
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
            runCurrent()
            awaitCondition { vm.blendInviteState.value is BlendInviteUiState.Ready }

            val ready = assertIs<BlendInviteUiState.Ready>(vm.blendInviteState.value)
            assertEquals("https://streamify.app/blend#t=tok_fast_12345", ready.webUrl)
            assertTrue(ready.capsuleSyncingInBackground, "Ready state should render immediately while upload runs in background")

            uploadGate.complete(Unit)
            advanceUntilIdle()
            awaitCondition {
                val s = vm.blendInviteState.value
                s is BlendInviteUiState.Ready && !s.capsuleSyncingInBackground
            }
            val afterUpload = assertIs<BlendInviteUiState.Ready>(vm.blendInviteState.value)
            assertFalse(afterUpload.capsuleSyncingInBackground)
        }

    @Test
    fun `createBlendInvite enters Error on RPC failure`() =
        runTest(testDispatcher) {
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val engine =
                MockEngine {
                    respond(
                        content = """{"status": "BLEND_CAP_REACHED"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val executor = SupabaseRpcExecutor(httpClient = HttpClient(engine))
            val pgClient = PlaneGPlaylistClient(executor)
            val sync = PlaylistSyncEngine(pgClient, InMemoryPlaylistSyncStore())
            val bClient = PlaneHBlendClient(executor = executor)
            val vm = PlaylistCollaborationViewModel(pgClient, sync, blendClient = bClient)

            vm.createBlendInvite()
            runCurrent()
            awaitCondition { vm.blendInviteState.value is BlendInviteUiState.Error }

            val err = assertIs<BlendInviteUiState.Error>(vm.blendInviteState.value)
            assertTrue(err.reason.contains("BLEND_CAP_REACHED"))
        }
}
