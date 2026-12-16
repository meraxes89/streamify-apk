package com.maxrave.simpmusic.viewModel

import com.maxrave.simpmusic.utils.PlaylistJoinDeepLink
import com.maxrave.simpmusic.utils.parsePlaylistJoinDeepLink
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.playlist.InMemoryPlaylistSyncStore
import com.streamify.sync.playlist.PlaylistSyncAccessState
import com.streamify.sync.playlist.PlaylistSyncEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistCollaborationViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        SupabaseClient.resetTestingEnvironment()
    }

    @Test
    fun parsePlaylistJoinDeepLinkAcceptsFragmentTokenAndRejectsQueryToken() {
        val validToken = "a".repeat(32)
        val custom = parsePlaylistJoinDeepLink("simpmusic://join/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1#t=$validToken")
        assertNotNull(custom)
        assertEquals("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1", custom.playlistId)
        assertEquals(validToken, custom.rawToken)

        val https = parsePlaylistJoinDeepLink("https://simpmusic.org/app/join/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1#t=$validToken")
        assertNotNull(https)
        assertEquals("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1", https.playlistId)

        // Query-string tokens must be rejected (fragment-only hygiene)
        assertNull(parsePlaylistJoinDeepLink("https://simpmusic.org/app/join/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1?t=$validToken"))
        // Invalid UUID must be rejected
        assertNull(parsePlaylistJoinDeepLink("simpmusic://join/not-a-uuid#t=$validToken"))
        // Short token must be rejected
        assertNull(parsePlaylistJoinDeepLink("simpmusic://join/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1#t=short"))
    }

    @Test
    fun rolePermissionsAnd50EditorWarningAreEnforced() {
        val owner = PlaylistCollabUiState(role = "owner", memberCount = 51)
        assertTrue(owner.canEditTracks)
        assertTrue(owner.canEditMeta)
        assertTrue(owner.canManageMembers)
        assertTrue(owner.show50EditorWarning)

        val editor = PlaylistCollabUiState(role = "editor", memberCount = 10)
        assertTrue(editor.canEditTracks)
        assertFalse(editor.canEditMeta)
        assertFalse(editor.canManageMembers)
        assertFalse(editor.show50EditorWarning)

        val viewer = PlaylistCollabUiState(role = "viewer", memberCount = 10)
        assertFalse(viewer.canEditTracks)
        assertFalse(viewer.canEditMeta)
        assertFalse(viewer.canManageMembers)
    }

    @Test
    fun incomingJoinLinkStashesWhenSignedOutAndPreviewsAfterSignIn() =
        runTest(testDispatcher) {
            val engine =
                MockEngine {
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "playlist_id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                              "preview": {
                                "playlist_name": "Shared Mix",
                                "owner_display_name": "Alice",
                                "track_count": 12,
                                "member_count": 2,
                                "granted_role": "editor",
                                "expires_at": "2026-12-23T00:00:00Z"
                              }
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setTestingEnvironment(HttpClient(engine), tokenProvider = { "jwt" })
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor())
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)

            val link = PlaylistJoinDeepLink("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1", "a".repeat(32))
            vm.handleIncomingJoinLink(link, isAuthenticated = false)
            assertEquals(link, vm.uiState.value.pendingJoinStash)
            assertNull(vm.uiState.value.previewCard)

            vm.resumePendingJoinIfSignedIn(isAuthenticated = true)
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingJoinStash)
            assertEquals("Shared Mix", vm.uiState.value.previewCard?.playlistName)
        }

    @Test
    fun keepCopyOfRevokedResetsAccessStateToActive() =
        runTest(testDispatcher) {
            val engine = MockEngine { error("unexpected network") }
            SupabaseClient.setTestingEnvironment(HttpClient(engine), tokenProvider = { "jwt" })
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor())
            val store = InMemoryPlaylistSyncStore()
            val sync = PlaylistSyncEngine(client, store)
            val vm = PlaylistCollaborationViewModel(client, sync)

            var done = false
            vm.keepCopyOfRevoked("pl-1", "pl-copy", "user-b", "My Copy") { done = true }
            advanceUntilIdle()

            assertTrue(done)
            assertEquals(PlaylistSyncAccessState.ACTIVE, vm.uiState.value.accessState)
            assertEquals(listOf("pl-copy"), store.clonedPersonalPlaylists)
        }

    @Test
    fun refreshPlaylistDrainsPendingOutboxAndRefreshesState() =
        runTest(testDispatcher) {
            var calls = 0
            val engine =
                MockEngine {
                    calls++
                    if (calls == 1) {
                        respond(
                            content =
                                """
                                {
                                  "status": "OK",
                                  "head_seq": "5",
                                  "rebalanced": false,
                                  "results": [{ "mutation_id": "m-1", "status": "applied", "seq": "5" }]
                                }
                                """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    } else {
                        respond(
                            content =
                                """
                                {
                                  "status": "OK",
                                  "role": "owner",
                                  "snapshot_seq": "5",
                                  "playlist": {
                                    "id": "pl-1",
                                    "owner_id": "u1",
                                    "name": "Existing Solo",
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
            SupabaseClient.setTestingEnvironment(HttpClient(engine), tokenProvider = { "jwt" })
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor())
            val store = InMemoryPlaylistSyncStore()
            store.enqueueOp(
                com.streamify.sync.playlist.QueuedPlaylistOp(
                    mutationId = "m-1",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-1",
                    payloadJson = """{"sort_key":"V"}""",
                    hlc = 100L,
                    deviceId = "dev-1",
                ),
            )
            val sync = PlaylistSyncEngine(client, store)
            val vm = PlaylistCollaborationViewModel(client, sync)

            vm.refreshPlaylist("pl-1")
            advanceUntilIdle()

            assertTrue(store.getPendingOps("pl-1").isEmpty())
            assertTrue(vm.uiState.value.isCollaborative)
            assertEquals(2, vm.uiState.value.memberCount)
        }
}
