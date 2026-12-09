package com.maxrave.simpmusic.viewModel

import com.streamify.supabase.AdminUsersPage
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AdminViewModelTest {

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
        var dashboard: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(DASHBOARD_JSON)) }
        var topTracks: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(TOP_TRACKS_JSON)) }

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            calls += rpcName to bodyJson
            val result = if (rpcName == "get_admin_dashboard_stats") dashboard() else topTracks()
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

            const val DASHBOARD_JSON =
                """{"computed_at":"2026-12-09T09:41:00Z","users":{"online_5m":42,"playing_now":7,"dau_24h":310,"wau_7d":1200,"mau_30d":5400,"stickiness_dau_mau_pct":5.7,"total_profiles":8123},"devices":{"online_5m":40,"playing_now":7,"active_24h":512,"total_registered":9011,"revoked":3},"playback":{"plays_24h":1823,"listening_seconds_24h":411000,"plays_7d":10240,"listening_seconds_7d":2300000,"plays_30d":40210,"listening_seconds_30d":9100000,"lifetime_plays":812345,"lifetime_listening_seconds":180000000},"catalog":{"total_tracks":52310,"verified_tracks":40112,"zero_duration_tracks":318,"avg_quality_score":87.5},"trend_14d":[{"date":"2026-12-09","dau":310,"plays":1823,"listening_seconds":411000}]}"""

            const val TOP_TRACKS_JSON =
                """{"computed_at":"2026-12-09T09:41:00Z","window_days":7,"items":[{"track_id":"t1","title":"Song One","artist_name":"Artist A","album_name":"Album A","duration_sec":214,"thumb_url":null,"metadata_authority":83,"play_count":954,"unique_listeners":301,"total_listened_sec":181000,"last_played_at":"2026-12-09T08:15:00Z"}]}"""
        }
    }

    private fun viewModel(
        executor: FakeExecutor,
        isAdmin: Boolean = true,
    ): AdminViewModel = AdminViewModel(
        planeF = PlaneFCompanionClient(executor),
        isAdminProvider = { isAdmin },
        usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = emptyList(), totalCount = 0)) },
    )

    @Test
    fun nonAdminIsForbiddenAndFiresNoRpcCalls() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor, isAdmin = false)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
        assertTrue(executor.calls.isEmpty())
    }

    @Test
    fun successfulLoadPopulatesSectionsWithMeasuredDuration() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.forbidden)
        val overview = state.overview as AdminSectionState.Content
        assertEquals(310, overview.data.users.dau24h)
        assertEquals(812345L, overview.data.playback.lifetimePlays)
        assertTrue(overview.requestDurationMs != null)
        val topTracks = state.topTracks as AdminSectionState.Content
        assertEquals(1, topTracks.data.items.size)
        assertEquals("t1", topTracks.data.items[0].trackId)
        assertEquals(7, state.topWindowDays)
        assertTrue(executor.calls.any { it.first == "get_admin_dashboard_stats" })
        assertTrue(executor.calls.any { it.first == "get_admin_top_tracks" && it.second.contains("\"p_window_days\":7") })
    }

    @Test
    fun adminRequiredTerminalErrorMapsToForbidden() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            dashboard = { RpcResult.TerminalError("HTTP_403", """{"code":"42501","message":"admin privileges required"}""") }
        }
        val vm = viewModel(executor)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.forbidden)
    }

    @Test
    fun transientFailureWithoutPreviousDataIsSectionErrorThenRetrySucceeds() = runTest(testDispatcher) {
        val executor = FakeExecutor().apply {
            dashboard = { RpcResult.TransientFailure(503, "backend down") }
        }
        val vm = viewModel(executor)
        advanceUntilIdle()
        assertEquals(AdminErrorKind.Server, (vm.uiState.value.overview as AdminSectionState.Error).kind)

        executor.dashboard = { RpcResult.Ok(FakeExecutor.parse(FakeExecutor.DASHBOARD_JSON)) }
        vm.retryOverview()
        advanceUntilIdle()
        val overview = vm.uiState.value.overview as AdminSectionState.Content
        assertEquals(310, overview.data.users.dau24h)
        assertFalse(overview.isStaleRefresh)
    }

    @Test
    fun refreshFailureWithPreviousDataKeepsContentMarkedStale() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.overview is AdminSectionState.Content)

        executor.dashboard = { RpcResult.TransientFailure(503, "backend down") }
        vm.refresh()
        advanceUntilIdle()

        val overview = vm.uiState.value.overview as AdminSectionState.Content
        assertEquals(310, overview.data.users.dau24h)
        assertTrue(overview.isStaleRefresh)
    }

    @Test
    fun windowChangeReloadsTopTracksAndSameWindowIsNoOp() = runTest(testDispatcher) {
        val executor = FakeExecutor()
        val vm = viewModel(executor)
        advanceUntilIdle()
        val callsAfterLoad = executor.calls.size

        vm.setTopWindowDays(7)
        advanceUntilIdle()
        assertEquals(callsAfterLoad, executor.calls.size)

        vm.setTopWindowDays(30)
        advanceUntilIdle()
        assertEquals(30, vm.uiState.value.topWindowDays)
        assertTrue(executor.calls.any { it.first == "get_admin_top_tracks" && it.second.contains("\"p_window_days\":30") })
    }

    private val listenerAda = UserProfile(id = "u-ada", email = "ada@streamify.app", displayName = "Ada")
    private val listenerBo = UserProfile(id = "u-bo", email = "bo@streamify.app", displayName = "Bo", isAdmin = true)
    private val listenerCy = UserProfile(id = "u-cy", email = "cy@streamify.app", displayName = "Cy")

    private fun listenersViewModel(
        executor: FakeExecutor,
        usersLoader: suspend (String, Int, Int) -> Result<AdminUsersPage>,
        roleSetter: suspend (String, Boolean) -> Result<Boolean> = { _, _ -> Result.success(true) },
        currentUserId: String? = "u-admin-self",
    ): AdminViewModel = AdminViewModel(
        planeF = PlaneFCompanionClient(executor),
        isAdminProvider = { true },
        usersLoader = usersLoader,
        roleSetter = roleSetter,
        currentUserIdProvider = { currentUserId },
    )

    @Test
    fun listenersSearchIsDebounced() = runTest(testDispatcher) {
        val queries = mutableListOf<String>()
        val vm = listenersViewModel(FakeExecutor()) { query, _, _ ->
            queries += query
            Result.success(AdminUsersPage(users = listOf(listenerAda), totalCount = 1))
        }
        advanceUntilIdle()
        queries.clear()

        vm.onListenersQueryChange("a")
        vm.onListenersQueryChange("ada")
        runCurrent()
        assertTrue(queries.isEmpty(), "search must not fire before the debounce window")

        advanceUntilIdle()
        assertEquals(listOf("ada"), queries)
        val content = vm.uiState.value.listeners as AdminSectionState.Content
        assertEquals("ada", content.data.query)
    }

    @Test
    fun listenersLoadMoreAppendsUntilTotal() = runTest(testDispatcher) {
        val vm = listenersViewModel(FakeExecutor()) { _, offset, _ ->
            val page = when (offset) {
                0 -> listOf(listenerAda, listenerBo)
                else -> listOf(listenerCy)
            }
            Result.success(AdminUsersPage(users = page, totalCount = 3))
        }
        advanceUntilIdle()
        var content = vm.uiState.value.listeners as AdminSectionState.Content
        assertEquals(2, content.data.users.size)
        assertEquals(3L, content.data.totalCount)

        vm.loadMoreListeners()
        advanceUntilIdle()
        content = vm.uiState.value.listeners as AdminSectionState.Content
        assertEquals(listOf("u-ada", "u-bo", "u-cy"), content.data.users.map { it.id })
        assertFalse(vm.uiState.value.listenersLoadingMore)
    }

    @Test
    fun confirmPromoteFlipsRoleAndEmitsEvent() = runTest(testDispatcher) {
        val roleCalls = mutableListOf<Pair<String, Boolean>>()
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = listOf(listenerAda), totalCount = 1)) },
            roleSetter = { id, isAdmin ->
                roleCalls += id to isAdmin
                Result.success(true)
            },
        )
        advanceUntilIdle()

        vm.openListenerDetail(listenerAda)
        vm.requestRoleChange(listenerAda, newIsAdmin = true)
        assertEquals(PendingRoleChange(listenerAda, true), vm.uiState.value.pendingRoleChange)

        val event = async { vm.events.first() }
        vm.confirmRoleChange()
        advanceUntilIdle()

        assertEquals(listOf("u-ada" to true), roleCalls)
        assertEquals(AdminEvent.RolePromoted(userId = "u-ada", name = "Ada"), event.await())
        val content = vm.uiState.value.listeners as AdminSectionState.Content
        assertTrue(content.data.users.single().isAdmin)
        assertTrue(vm.uiState.value.detailUser?.isAdmin == true)
        assertEquals(null, vm.uiState.value.pendingRoleChange)
    }

    @Test
    fun selfDemotionIsBlockedInViewModel() = runTest(testDispatcher) {
        val self = listenerAda.copy(id = "u-admin-self", isAdmin = true)
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = listOf(self), totalCount = 1)) },
            currentUserId = "u-admin-self",
        )
        advanceUntilIdle()

        vm.openListenerDetail(self)
        assertTrue(vm.uiState.value.detailIsSelf)

        vm.requestRoleChange(self, newIsAdmin = false)
        assertEquals(null, vm.uiState.value.pendingRoleChange)
    }

    @Test
    fun failedRoleChangeEmitsFailureAndLeavesStateUnchanged() = runTest(testDispatcher) {
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = listOf(listenerAda), totalCount = 1)) },
            roleSetter = { _, _ -> Result.failure(Exception("HTTP 500")) },
        )
        advanceUntilIdle()

        vm.requestRoleChange(listenerAda, newIsAdmin = true)
        val event = async { vm.events.first() }
        vm.confirmRoleChange()
        advanceUntilIdle()

        assertEquals(AdminEvent.RoleChangeFailed(name = "Ada"), event.await())
        val content = vm.uiState.value.listeners as AdminSectionState.Content
        assertFalse(content.data.users.single().isAdmin)
        assertFalse(vm.uiState.value.roleActionInFlight)
    }
}
