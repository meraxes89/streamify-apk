package com.maxrave.simpmusic.viewModel

import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AdminListenerDetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeExecutor : SupabaseRpcExecutor(
        httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
    ) {
        val calls = mutableListOf<Pair<String, String>>()
        var listenerDevices: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(DEVICES_JSON)) }
        var activity: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(ACTIVITY_JSON)) }
        var top: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(TOP_JSON)) }
        var library: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(LIBRARY_JSON)) }
        var presence: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(PRESENCE_LIVE_JSON)) }
        var history: (offset: Int) -> RpcResult<JsonObject> = { offset ->
            RpcResult.Ok(parse(if (offset == 0) HISTORY_PAGE1_JSON else HISTORY_PAGE2_JSON))
        }

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            calls += rpcName to bodyJson
            val result = when (rpcName) {
                "get_admin_listener_devices" -> listenerDevices()
                "get_admin_listener_activity" -> activity()
                "get_admin_listener_top" -> top()
                "get_admin_listener_library" -> library()
                "get_admin_listener_presence" -> presence()
                else -> history(Regex(""""p_offset"\s*:\s*(\d+)""").find(bodyJson)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
            }
            return when (result) {
                is RpcResult.Ok -> RpcResult.Ok(decode(result.data))
                else -> {
                    @Suppress("UNCHECKED_CAST")
                    result as RpcResult<T>
                }
            }
        }

        companion object {
            fun parse(body: String): JsonObject =
                SupabaseRpcExecutor.DefaultJson.parseToJsonElement(body).let { it as JsonObject }

            const val DEVICES_JSON =
                """{"user_id":"u-ada","devices":[{"device_id":"d1","device_name":"Pixel 9","platform":"android","app_version":"2.0.0","version_code":72,"build_flavor":"standard","git_sha":"abc123","device_model":"Pixel 9","os_version":"16","architecture":"arm64-v8a","first_seen_at":"2026-12-01T10:00:00Z","last_active_at":"2026-12-14T09:50:00Z","is_revoked":false,"revoked_at":null,"revoke_reason":null},{"device_id":"d2","platform":"ios","app_version":"1.9.0","version_code":65,"build_flavor":"standard","last_active_at":"2026-11-20T08:00:00Z","is_revoked":true}]}"""

            const val ACTIVITY_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","window_days":30,"activity":[{"date":"2026-12-15","plays":12,"listening_seconds":2400,"distinct_tracks":9},{"date":"2026-12-16","plays":3,"listening_seconds":500,"distinct_tracks":3}],"totals":{"plays":15,"listening_seconds":2900,"active_days":2},"busiest_day":{"date":"2026-12-15","plays":12,"listening_seconds":2400}}"""

            const val HISTORY_PAGE1_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","total_count":3,"items":[{"client_event_id":"e1","track_id":"t1","title":"Song One","artist_name":"Artist A","artwork_url":null,"duration_sec":214,"listened_duration_sec":200,"played_at":"2026-12-16T09:00:00Z","play_counted":true,"source_context":"search"},{"client_event_id":"e2","track_id":"t2","title":"Song Two","artist_name":"Artist B","artwork_url":null,"duration_sec":null,"listened_duration_sec":12,"played_at":"2026-12-16T08:00:00Z","play_counted":false,"source_context":"queue"}]}"""

            const val HISTORY_PAGE2_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","total_count":3,"items":[{"client_event_id":"e3","track_id":"t3","title":"Song Three","artist_name":"Artist C","artwork_url":"https://img/3.jpg","duration_sec":187,"listened_duration_sec":187,"played_at":"2026-12-15T22:00:00Z","play_counted":true,"source_context":"playlist"}]}"""

            const val TOP_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","window_days":30,"tracks":[{"track_id":"t1","title":"Song One","artist_name":"Artist A","thumb_url":null,"duration_sec":214,"metadata_authority":83,"play_count":41,"total_listened_sec":8200,"last_played_at":"2026-12-16T09:00:00Z"}],"artists":[{"artist_name":"Artist A","play_count":41,"total_listened_sec":8200,"thumb_url":null}]}"""

            const val LIBRARY_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","likes_count":17,"favorites_by_type":[{"item_type":"artist","count":5},{"item_type":"album","count":2}],"library_tracks_count":120,"podcasts_in_progress":3,"playlists":[{"id":"p1","name":"Morning","track_count":25,"is_public":true,"updated_at":"2026-12-10T10:00:00Z"}]}"""

            const val PRESENCE_LIVE_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","is_live":true,"device_id":"d1","device_name":"Pixel 9","platform":"android","track_id":"t1","track_title":"Song One","artist_name":"Artist A","artwork_url":null,"position_ms":61000,"duration_ms":214000,"is_playing":true,"captured_at":"2026-12-16T09:59:30Z"}"""

            const val PRESENCE_IDLE_JSON =
                """{"user_id":"u-ada","computed_at":"2026-12-16T10:00:00Z","is_live":false}"""
        }
    }

    private val listenerAda = UserProfile(
        id = "u-ada",
        email = "ada@streamify.app",
        displayName = "Ada",
        isPrivate = true,
        createdAt = "2026-01-15T10:00:00Z",
    )

    private fun viewModel(
        executor: FakeExecutor = FakeExecutor(),
        isAdmin: Boolean = true,
        profile: UserProfile? = listenerAda,
        profileLoaderCalls: MutableList<String> = mutableListOf(),
        roleSetter: suspend (String, Boolean) -> Result<Boolean> = { _, _ -> Result.success(true) },
        auditEntries: List<com.streamify.supabase.AdminAuditLogEntryDto> = emptyList(),
        auditLog: MutableList<Pair<String, String>> = mutableListOf(),
        currentUserId: String? = "u-admin-self",
    ): AdminListenerDetailViewModel = AdminListenerDetailViewModel(
        planeF = PlaneFCompanionClient(executor),
        isAdminProvider = { isAdmin },
        profileLoader = { userId ->
            profileLoaderCalls += userId
            Result.success(profile)
        },
        roleSetter = roleSetter,
        auditLoader = { Result.success(auditEntries) },
        auditLogger = { action, targetId -> auditLog += action to targetId },
        currentUserIdProvider = { currentUserId },
    )

    @Test
    fun nonAdminIsForbiddenAndFiresNoCalls() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val profileCalls = mutableListOf<String>()
        val vm = viewModel(executor = executor, isAdmin = false, profileLoaderCalls = profileCalls)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
        assertTrue(executor.calls.isEmpty())
        assertTrue(profileCalls.isEmpty())
    }

    @Test
    fun loadsProfileAndFullDeviceList() = runTest(testDispatcher) {
        val vm = viewModel()

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.forbidden)
        val profile = state.profile as AdminSectionState.Content
        assertEquals("Ada", profile.data.displayName)
        assertTrue(profile.data.isPrivate)
        assertNotNull(profile.requestDurationMs)
        val devices = state.devices as AdminSectionState.Content
        assertEquals(2, devices.data.size)
        assertEquals("Pixel 9", devices.data[0].deviceName)
        assertTrue(devices.data[1].isRevoked)
    }

    @Test
    fun sameUserIdDoesNotReload() = runTest(testDispatcher) {
        val profileCalls = mutableListOf<String>()
        val vm = viewModel(profileLoaderCalls = profileCalls)

        vm.updateUserId("u-ada")
        advanceUntilIdle()
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertEquals(listOf("u-ada"), profileCalls)
    }

    @Test
    fun missingProfileSetsNotFound() = runTest(testDispatcher) {
        val vm = viewModel(profile = null)

        vm.updateUserId("u-gone")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.profileNotFound)
    }

    @Test
    fun devicesForbiddenMapsToForbidden() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            listenerDevices = {
                RpcResult.TerminalError("HTTP_403", """{"code":"42501","message":"admin privileges required"}""")
            }
        }
        val vm = viewModel(executor = executor)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun profileAdminRequiredMapsToForbidden() = runTest(testDispatcher) {
        val vm = AdminListenerDetailViewModel(
            planeF = PlaneFCompanionClient(FakeExecutor()),
            isAdminProvider = { true },
            profileLoader = { Result.failure(IllegalStateException("Admin privileges required")) },
            auditLoader = { Result.success(emptyList()) },
            auditLogger = { _, _ -> },
            currentUserIdProvider = { "u-admin-self" },
        )

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun confirmPromoteFlipsProfileAndEmitsEvent() = runTest(testDispatcher) {
        val roleCalls = mutableListOf<Pair<String, Boolean>>()
        val vm = viewModel(
            roleSetter = { id, isAdmin ->
                roleCalls += id to isAdmin
                Result.success(true)
            },
        )
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        vm.requestRoleChange(newIsAdmin = true)
        assertEquals(PendingRoleChange(listenerAda, true), vm.uiState.value.pendingRoleChange)

        val event = async { vm.events.first() }
        vm.confirmRoleChange()
        advanceUntilIdle()

        assertEquals(listOf("u-ada" to true), roleCalls)
        assertEquals(AdminEvent.RolePromoted(userId = "u-ada", name = "Ada"), event.await())
        val profile = vm.uiState.value.profile as AdminSectionState.Content
        assertTrue(profile.data.isAdmin)
        assertNull(vm.uiState.value.pendingRoleChange)
    }

    @Test
    fun undoDemotesAndEmitsRemoved() = runTest(testDispatcher) {
        val roleCalls = mutableListOf<Pair<String, Boolean>>()
        val vm = viewModel(
            roleSetter = { id, isAdmin ->
                roleCalls += id to isAdmin
                Result.success(true)
            },
        )
        vm.updateUserId("u-ada")
        advanceUntilIdle()
        vm.requestRoleChange(newIsAdmin = true)
        vm.confirmRoleChange()
        advanceUntilIdle()
        assertTrue((vm.uiState.value.profile as AdminSectionState.Content).data.isAdmin)

        val event = async { vm.events.first() }
        runCurrent()
        vm.undoRoleChange("u-ada", "Ada")
        advanceUntilIdle()

        assertEquals(AdminEvent.RoleRemoved(name = "Ada"), event.await())
        assertFalse((vm.uiState.value.profile as AdminSectionState.Content).data.isAdmin)
        assertEquals(listOf("u-ada" to true, "u-ada" to false), roleCalls)
    }

    @Test
    fun selfDemotionIsBlocked() = runTest(testDispatcher) {
        val self = listenerAda.copy(isAdmin = true)
        val vm = viewModel(profile = self, currentUserId = "u-ada")
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isSelf)
        vm.requestRoleChange(newIsAdmin = false)
        assertNull(vm.uiState.value.pendingRoleChange)
    }

    @Test
    fun failedRoleChangeEmitsFailureAndLeavesProfileUnchanged() = runTest(testDispatcher) {
        val vm = viewModel(roleSetter = { _, _ -> Result.failure(Exception("HTTP 500")) })
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        vm.requestRoleChange(newIsAdmin = true)
        val event = async { vm.events.first() }
        vm.confirmRoleChange()
        advanceUntilIdle()

        assertEquals(AdminEvent.RoleChangeFailed(name = "Ada"), event.await())
        assertFalse((vm.uiState.value.profile as AdminSectionState.Content).data.isAdmin)
        assertFalse(vm.uiState.value.roleActionInFlight)
    }

    @Test
    fun showAllDevicesToggleFlipsState() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showAllDevices)
        vm.setShowAllDevices(true)
        assertTrue(vm.uiState.value.showAllDevices)
    }

    @Test
    fun refreshFailureKeepsProfileMarkedStale() = runTest(testDispatcher) {
        var fail = false
        val vm = AdminListenerDetailViewModel(
            planeF = PlaneFCompanionClient(FakeExecutor()),
            isAdminProvider = { true },
            profileLoader = {
                if (fail) {
                    Result.failure(Exception("HTTP 503"))
                } else {
                    Result.success(listenerAda)
                }
            },
            // Hermetic fakes: the defaults hit SupabaseAdminClient, which gates on
            // the global SupabaseClient.isAdmin and dispatches on the real IO
            // dispatcher outside the test scheduler - a race that flips `forbidden`
            // mid-test.
            auditLoader = { Result.success(emptyList()) },
            auditLogger = { _, _ -> },
            currentUserIdProvider = { "u-admin-self" },
        )
        vm.updateUserId("u-ada")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.profile is AdminSectionState.Content)

        fail = true
        vm.refresh()
        advanceUntilIdle()

        val profile = vm.uiState.value.profile as AdminSectionState.Content
        assertEquals("Ada", profile.data.displayName)
        assertTrue(profile.isStaleRefresh)
    }

    @Test
    fun activityLoadsAndWindowChangeReloadsOnce() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor = executor)
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val activity = vm.uiState.value.activity as AdminSectionState.Content
        assertEquals(2, activity.data.activity.size)
        assertEquals(12L, activity.data.activity.first().plays)
        assertEquals(30, vm.uiState.value.activityWindowDays)
        val callsAfterLoad = executor.calls.count { it.first == "get_admin_listener_activity" }

        vm.setActivityWindowDays(30)
        advanceUntilIdle()
        assertEquals(callsAfterLoad, executor.calls.count { it.first == "get_admin_listener_activity" })

        vm.setActivityWindowDays(7)
        advanceUntilIdle()
        assertEquals(7, vm.uiState.value.activityWindowDays)
        assertTrue(
            executor.calls.any {
                it.first == "get_admin_listener_activity" && it.second.contains("\"p_days\":7")
            },
        )
    }

    @Test
    fun activityForbiddenMapsToForbidden() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            activity = {
                RpcResult.TerminalError("HTTP_403", """{"code":"42501","message":"admin privileges required"}""")
            }
        }
        val vm = viewModel(executor = executor)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun historyLoadsFirstPageAndLoadMoreAppends() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        var content = vm.uiState.value.history as AdminSectionState.Content
        assertEquals(2, content.data.items.size)
        assertEquals(3L, content.data.totalCount)
        assertFalse(content.data.items[1].playCounted)

        vm.loadMoreHistory()
        advanceUntilIdle()

        content = vm.uiState.value.history as AdminSectionState.Content
        assertEquals(listOf("e1", "e2", "e3"), content.data.items.map { it.clientEventId })
        assertFalse(vm.uiState.value.historyLoadingMore)
        assertFalse(vm.uiState.value.historyLoadMoreFailed)
    }

    @Test
    fun historyLoadMoreFailureKeepsRowsAndFlagsRetry() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            history = { offset ->
                if (offset == 0) {
                    RpcResult.Ok(FakeExecutor.parse(FakeExecutor.HISTORY_PAGE1_JSON))
                } else {
                    RpcResult.TransientFailure(503, "backend down")
                }
            }
        }
        val vm = viewModel(executor = executor)
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        vm.loadMoreHistory()
        advanceUntilIdle()

        val content = vm.uiState.value.history as AdminSectionState.Content
        assertEquals(2, content.data.items.size)
        assertTrue(vm.uiState.value.historyLoadMoreFailed)
        assertFalse(vm.uiState.value.historyLoadingMore)
    }

    @Test
    fun historyForbiddenMapsToForbidden() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            history = {
                RpcResult.TerminalError("HTTP_403", """{"code":"42501","message":"admin privileges required"}""")
            }
        }
        val vm = viewModel(executor = executor)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun topLoadsAndWindowChangeReloads() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor = executor)
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val top = vm.uiState.value.top as AdminSectionState.Content
        assertEquals(1, top.data.tracks.size)
        assertEquals(41L, top.data.tracks.single().playCount)
        assertEquals("Artist A", top.data.artists.single().artistName)
        assertEquals(30, vm.uiState.value.topWindowDays)

        vm.setTopWindowDays(7)
        advanceUntilIdle()

        assertEquals(7, vm.uiState.value.topWindowDays)
        assertTrue(
            executor.calls.any {
                it.first == "get_admin_listener_top" && it.second.contains("\"p_window_days\":7")
            },
        )
    }

    @Test
    fun topForbiddenMapsToForbidden() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            top = {
                RpcResult.TerminalError("HTTP_403", """{"code":"42501","message":"admin privileges required"}""")
            }
        }
        val vm = viewModel(executor = executor)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun libraryAndPresenceLoad() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val library = vm.uiState.value.library as AdminSectionState.Content
        assertEquals(17L, library.data.likesCount)
        assertEquals(120L, library.data.libraryTracksCount)
        assertEquals("Morning", library.data.playlists.single().name)

        val presence = vm.uiState.value.presence as AdminSectionState.Content
        assertTrue(presence.data.isLive)
        assertEquals("Song One", presence.data.trackTitle)
    }

    @Test
    fun presenceIdleWhenNoLiveLease() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            presence = { RpcResult.Ok(FakeExecutor.parse(FakeExecutor.PRESENCE_IDLE_JSON)) }
        }
        val vm = viewModel(executor = executor)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val presence = vm.uiState.value.presence as AdminSectionState.Content
        assertFalse(presence.data.isLive)
    }

    @Test
    fun auditTrailLoadsEntries() = runTest(testDispatcher) {
        val entries = listOf(
            com.streamify.supabase.AdminAuditLogEntryDto(
                id = 7L,
                actorId = "u-root",
                action = "admin_promoted",
                targetId = "u-ada",
                createdAt = "2026-12-10T10:00:00Z",
            ),
        )
        val vm = viewModel(auditEntries = entries)

        vm.updateUserId("u-ada")
        advanceUntilIdle()

        val trail = vm.uiState.value.auditTrail as AdminSectionState.Content
        assertEquals(1, trail.data.size)
        assertEquals("admin_promoted", trail.data.single().action)
    }

    @Test
    fun forbiddenGateRecoversWhenProviderNowAllows() = runTest(testDispatcher) {
        var admin = false
        val vm = AdminListenerDetailViewModel(
            planeF = PlaneFCompanionClient(FakeExecutor()),
            isAdminProvider = { admin },
            profileLoader = { Result.success(listenerAda) },
            auditLoader = { Result.success(emptyList()) },
            auditLogger = { _, _ -> },
            currentUserIdProvider = { "u-admin-self" },
        )
        vm.updateUserId("u-ada")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.forbidden)

        admin = true
        vm.updateUserId("u-bo")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.forbidden)
        assertTrue(vm.uiState.value.profile is AdminSectionState.Content)
    }

    @Test
    fun profileViewIsLoggedOncePerUser() = runTest(testDispatcher) {
        val auditLog = mutableListOf<Pair<String, String>>()
        val vm = viewModel(auditLog = auditLog)

        vm.updateUserId("u-ada")
        advanceUntilIdle()
        vm.updateUserId("u-ada")
        advanceUntilIdle()

        assertEquals(listOf("listener_profile_viewed" to "u-ada"), auditLog)
    }
}
