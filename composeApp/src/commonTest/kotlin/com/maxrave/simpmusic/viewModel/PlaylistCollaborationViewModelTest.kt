package com.maxrave.simpmusic.viewModel

import com.maxrave.simpmusic.utils.PlaylistJoinDeepLink
import com.maxrave.simpmusic.utils.parsePlaylistJoinDeepLink
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.sync.playlist.InMemoryPlaylistSyncStore
import com.streamify.sync.playlist.PlaylistSyncAccessState
import com.streamify.sync.playlist.PlaylistSyncEngine
import com.streamify.sync.playlist.QueuedPlaylistOp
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
    private lateinit var testDispatcher: TestDispatcher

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
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)

            val link = PlaylistJoinDeepLink("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1", "a".repeat(32))
            vm.handleIncomingJoinLink(link, isAuthenticated = false)
            assertEquals(link, vm.uiState.value.pendingJoinStash)
            assertNull(vm.uiState.value.previewCard)

            vm.resumePendingJoinIfSignedIn(isAuthenticated = true)
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.previewCard != null }
            assertNull(vm.uiState.value.pendingJoinStash)
            assertEquals("Shared Mix", vm.uiState.value.previewCard?.playlistName)
        }

    @Test
    fun keepCopyOfRevokedResetsAccessStateToActive() =
        runTest(testDispatcher) {
            val engine = MockEngine { error("unexpected network") }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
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
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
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
            awaitCondition { store.getPendingOps("pl-1").isEmpty() && vm.uiState.value.isCollaborative }

            assertTrue(store.getPendingOps("pl-1").isEmpty())
            assertTrue(vm.uiState.value.isCollaborative)
            assertEquals(2, vm.uiState.value.memberCount)
        }

    @Test
    fun phase3ActionsLoadActivitySearchCandidatesManageInboxRestoreTrashAndReport() =
        runTest(testDispatcher) {
            val engine =
                MockEngine { req ->
                    val path = req.url.encodedPath
                    val body =
                        when {
                            path.endsWith("pull_playlist_activity") ->
                                """{"status":"OK","entries":[{"seq":"5","actor_id":"u1","actor_name":"Alice","op_kind":"track_added","target_key":"v1","payload":{},"occurred_hlc":"100"}],"has_more":false}"""
                            path.endsWith("search_collaborator_candidates") ->
                                """{"status":"OK","candidates":[{"user_id":"u2","display_name":"Bob","avatar_url":null}]}"""
                            path.endsWith("create_targeted_playlist_invite") ->
                                """{"status":"OK","invite_id":"inv-1","expires_at":"2026-12-23T00:00:00Z"}"""
                            path.endsWith("get_my_playlist_invites") ->
                                """{"status":"OK","invites":[{"invite_id":"inv-1","playlist_id":"pl-2","playlist_title":"Roadtrip","track_count":4,"role":"editor","inviter_name":"Alice"}]}"""
                            path.endsWith("accept_targeted_playlist_invite") ->
                                """{"status":"OK","playlist_id":"pl-2","role":"editor","head_seq":"1"}"""
                            path.endsWith("pull_playlist_snapshot") ->
                                """{"status":"OK","role":"editor","snapshot_seq":"1","playlist":{"id":"pl-2","owner_id":"u1","name":"Roadtrip","is_collaborative":true,"member_count":2},"members":[],"tracks":[]}"""
                            path.endsWith("get_deleted_collaborative_playlists") ->
                                """{"status":"OK","playlists":[{"playlist_id":"pl-3","title":"Trashed","member_count":1,"track_count":2}]}"""
                            path.endsWith("restore_playlist") ->
                                """{"status":"OK","head_seq":"2"}"""
                            path.endsWith("report_playlist") ->
                                """{"status":"OK","report_id":"rep-1"}"""
                            else -> """{"status":"OK"}"""
                        }
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)

            vm.loadActivity("pl-1")
            vm.searchCandidates("pl-1", "Bo")
            vm.inviteCandidate("pl-1", "u2", "editor")
            vm.loadPendingInvites()
            vm.loadTrashedPlaylists()
            vm.reportPlaylist("pl-1", "spam", "test")
            advanceUntilIdle()
            awaitCondition {
                vm.uiState.value.activityEntries.isNotEmpty() &&
                    vm.uiState.value.candidates.isNotEmpty() &&
                    "u2" in vm.uiState.value.invitedUserIds &&
                    vm.uiState.value.pendingInvites.isNotEmpty() &&
                    vm.uiState.value.trashedPlaylists.isNotEmpty() &&
                    vm.uiState.value.reportSubmitted
            }

            assertEquals(1, vm.uiState.value.activityEntries.size)
            assertEquals("Bob", vm.uiState.value.candidates.single().displayName)
            assertTrue("u2" in vm.uiState.value.invitedUserIds)
            assertEquals(1, vm.uiState.value.pendingInvites.size)
            assertEquals(1, vm.uiState.value.trashedPlaylists.size)
            assertTrue(vm.uiState.value.reportSubmitted)

            var joinedId: String? = null
            vm.acceptTargetedInvite("inv-1") { joinedId = it }
            var restored = false
            vm.restoreTrashedPlaylist("pl-3") { restored = true }
            advanceUntilIdle()
            awaitCondition { joinedId != null && restored }

            assertEquals("pl-2", joinedId)
            assertTrue(vm.uiState.value.pendingInvites.isEmpty())
            assertTrue(restored)
            assertTrue(vm.uiState.value.trashedPlaylists.isEmpty())
        }

    @Test
    fun refreshPlaylistUsesDeltaSyncWithoutRedundantSnapshotPullAndReflectsDeadLetterCount() =
        runTest(testDispatcher) {
            val calledRpcs = mutableListOf<String>()
            val engine =
                MockEngine { req ->
                    val path = req.url.encodedPath
                    calledRpcs.add(path)
                    respond(
                        content = """{"status":"OK","head_seq":"11","has_more":false,"ops":[]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val store = InMemoryPlaylistSyncStore()
            store.setCursor("pl-1", 10L, 1L)
            store.setAccessState("pl-1", PlaylistSyncAccessState.REVOKED, role = "editor", isCollaborative = true, memberCount = 2)
            store.enqueueOp(
                QueuedPlaylistOp(
                    mutationId = "m-dead",
                    playlistSyncId = "pl-1",
                    opKind = "track_added",
                    targetKey = "trk-1",
                    payloadJson = "{}",
                    hlc = 1L,
                    deviceId = "dev-1",
                    status = QueuedPlaylistOp.STATUS_DEAD_LETTER,
                    errorCode = "FORBIDDEN_TRACK",
                ),
            )
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, store)
            val vm = PlaylistCollaborationViewModel(client, sync)

            vm.refreshPlaylist("pl-1")
            advanceUntilIdle()
            awaitCondition { !vm.uiState.value.isSyncing && vm.uiState.value.deadLetterCount == 1 }

            assertTrue(calledRpcs.any { it.endsWith("pull_playlist_delta") })
            assertFalse(calledRpcs.any { it.endsWith("pull_playlist_snapshot") })
            assertEquals(1, vm.uiState.value.deadLetterCount)
        }

    @Test
    fun searchCandidatesDebouncesAndCancelsStaleQueries() =
        runTest(testDispatcher) {
            val queries = mutableListOf<String>()
            val engine =
                MockEngine { req ->
                    queries.add(req.url.encodedPath)
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "candidates": [
                                { "user_id": "u9", "display_name": "Alex" }
                              ]
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)

            vm.searchCandidates("pl-1", "Al")
            vm.searchCandidates("pl-1", "Alex")
            testScheduler.advanceTimeBy(350L)
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.candidates.isNotEmpty() }

            assertEquals(1, queries.size)
            assertEquals("Alex", vm.uiState.value.candidates.single().displayName)
        }

    @Test
    fun inFlightGuardDropsDuplicateAcceptInviteCalls() =
        runTest(testDispatcher) {
            var acceptCalls = 0
            val gate = CompletableDeferred<Unit>()
            val engine =
                MockEngine {
                    acceptCalls++
                    gate.await()
                    respond(
                        content = """{"status":"INVALID_TOKEN"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)
            val link = PlaylistJoinDeepLink(playlistId = "pl-1", rawToken = "a".repeat(32))

            vm.acceptInvite(link)
            vm.acceptInvite(link)
            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.previewError == "INVALID_TOKEN" }

            assertEquals(1, acceptCalls)
        }

    @Test
    fun canRemoveMemberAndCanChangeMemberRoleProtectOwnerAndRestrictNonOwners() {
        val ownerRow = PlaneGMemberDto(userId = "u-owner", role = "owner", displayName = "Owner")
        val editorRow = PlaneGMemberDto(userId = "u-editor", role = "editor", displayName = "Editor")

        val asOwner = PlaylistCollabUiState(role = "owner")
        assertFalse(asOwner.canRemoveMember(ownerRow))
        assertFalse(asOwner.canChangeMemberRole(ownerRow))
        assertTrue(asOwner.canRemoveMember(editorRow))
        assertTrue(asOwner.canChangeMemberRole(editorRow))

        val asEditor = PlaylistCollabUiState(role = "editor")
        assertFalse(asEditor.canRemoveMember(editorRow))
        assertFalse(asEditor.canChangeMemberRole(editorRow))
    }

    @Test
    fun targetedInviteInFlightGuardTracksKeyAndDeclineRemovesInvite() =
        runTest(testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            var acceptCalls = 0
            val engine =
                MockEngine { req ->
                    val path = req.url.encodedPath
                    val body =
                        when {
                            path.endsWith("get_my_playlist_invites") ->
                                """{"status":"OK","invites":[{"invite_id":"inv-1","playlist_id":"pl-1","playlist_title":"One","track_count":2,"role":"editor"},{"invite_id":"inv-2","playlist_id":"pl-2","playlist_title":"Two","track_count":3,"role":"viewer"}]}"""
                            path.endsWith("accept_targeted_playlist_invite") -> {
                                acceptCalls++
                                gate.await()
                                """{"status":"OK","playlist_id":"pl-1","role":"editor","head_seq":"1"}"""
                            }
                            path.endsWith("pull_playlist_snapshot") ->
                                """{"status":"OK","role":"editor","snapshot_seq":"1","playlist":{"id":"pl-1","owner_id":"u1","name":"One","is_collaborative":true,"member_count":2},"members":[],"tracks":[]}"""
                            path.endsWith("decline_playlist_invite") ->
                                """{"status":"OK"}"""
                            else -> """{"status":"OK"}"""
                        }
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))
            val sync = PlaylistSyncEngine(client, InMemoryPlaylistSyncStore())
            val vm = PlaylistCollaborationViewModel(client, sync)

            vm.loadPendingInvites()
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.pendingInvites.size == 2 }

            vm.acceptTargetedInvite("inv-1")
            vm.acceptTargetedInvite("inv-1")
            advanceUntilIdle()
            assertTrue("accept_targeted:inv-1" in vm.uiState.value.inFlightActions)
            gate.complete(Unit)
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.pendingInvites.size == 1 }
            assertEquals(1, acceptCalls)

            vm.declineTargetedInvite("inv-2")
            advanceUntilIdle()
            awaitCondition { vm.uiState.value.pendingInvites.isEmpty() }
            assertTrue(vm.uiState.value.pendingInvites.isEmpty())
        }
}
