package com.maxrave.simpmusic.viewModel

import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.BrainDiagnosticsSnapshot
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.affect.AffectDiagnosticsSnapshot
import com.streamify.brain.affect.GoalPosterior
import com.streamify.brain.affect.IsoPhase
import com.streamify.brain.affect.RegulationGoal
import com.streamify.brain.config.HomeBrainConfig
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
        var fleetOverview: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(FLEET_JSON)) }
        var listenerDevices: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(LISTENER_DEVICES_JSON)) }
        var topTracks: () -> RpcResult<JsonObject> = { RpcResult.Ok(parse(TOP_TRACKS_JSON)) }

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            calls += rpcName to bodyJson
            val result = when (rpcName) {
                "get_admin_dashboard_stats" -> dashboard()
                "get_admin_fleet_overview" -> fleetOverview()
                "get_admin_listener_devices" -> listenerDevices()
                else -> topTracks()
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
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { query, _, _ ->
                queries += query
                Result.success(AdminUsersPage(users = listOf(listenerAda), totalCount = 1))
            },
        )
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
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { _, offset, _ ->
                val page = when (offset) {
                    0 -> listOf(listenerAda, listenerBo)
                    else -> listOf(listenerCy)
                }
                Result.success(AdminUsersPage(users = page, totalCount = 3))
            },
        )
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

    private class FakeHomeBrain : HomeBrain {
        var config: HomeBrainConfig = HomeBrainConfig()
        var brainFixture: BrainDiagnosticsSnapshot? = BrainDiagnosticsSnapshot(
            priorVersion = 7,
            priorLoadMs = 120,
            priorRamBytes = 2048,
            droppedSignalCount = 3,
            examinedImpressionRate = 0.42,
            activePolicyArm = "ucb",
            rollingEss30d = 812.0,
            drEstimateVsBaseline = 0.012,
            forceStaticPolicyV1 = false,
        )
        var affectFixture: AffectDiagnosticsSnapshot? = AffectDiagnosticsSnapshot(
            goalPosterior = GoalPosterior(
                distribution = mapOf(RegulationGoal.FOCUS to 0.7, RegulationGoal.COMFORT to 0.3),
                confidence = 0.7,
            ),
            psychologyWeight = 0.0,
            moodAwareRankingEnabled = true,
            cravingTraps = emptyList(),
            safeHarbors = emptyList(),
            dormantNostalgiaCount = 2,
            lastSession = null,
            isoPhase = IsoPhase.PROBE,
            antiRuminationActive = false,
        )

        override val feed: StateFlow<HomeFeedSnapshot> = MutableStateFlow(HomeFeedSnapshot.Empty)
        override val tasteCore: TasteCore = object : TasteCore {
            override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(TasteSnapshot())
            override fun scoreArtist(id: ArtistId): Double = 0.0
            override fun scoreGenre(id: GenreId): Double = 0.0
            override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()
            override fun circadianBoost(artistIds: List<ArtistId>, genres: List<GenreId>, hourOfDay: Int): Double = 0.0
            override suspend fun ingest(signal: Signal) = Unit
            override suspend fun syncFromLog() = Unit
            override suspend fun rebuild() = Unit
        }

        override fun currentConfig(): HomeBrainConfig = config
        override fun onEvent(event: HomeEvent) = Unit
        override suspend fun refresh(forceRemote: Boolean) = Unit
        override suspend fun applyStagedRefresh() = Unit
        override suspend fun saveCalibration(artists: List<AnchorArtist>, genres: List<GenreId>) = Unit
        override fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig) {
            config = transform(config)
        }
        override fun affectDiagnostics(): AffectDiagnosticsSnapshot? = affectFixture
        override suspend fun brainDiagnostics(): BrainDiagnosticsSnapshot? = brainFixture
    }

    private fun diagnosticsViewModel(fakeBrain: FakeHomeBrain): AdminViewModel = AdminViewModel(
        planeF = PlaneFCompanionClient(FakeExecutor()),
        isAdminProvider = { true },
        usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = emptyList(), totalCount = 0)) },
        homeBrain = fakeBrain,
    )

    @Test
    fun refreshDiagnosticsPopulatesSnapshotsAndDefaults() = runTest(testDispatcher) {
        val fakeBrain = FakeHomeBrain()
        val vm = diagnosticsViewModel(fakeBrain)

        vm.refreshDiagnostics()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.diagnosticsLoaded)
        assertEquals(7L, state.brainDiagnostics?.priorVersion)
        assertEquals("ucb", state.brainDiagnostics?.activePolicyArm)
        assertEquals(RegulationGoal.FOCUS, state.affectDiagnostics?.goalPosterior?.dominant())
        assertFalse(state.forceStaticPolicyV1)
        assertFalse(state.affectEnabled)
        assertTrue(state.sduiScreenEnabled.isNotEmpty())
        assertTrue(state.sduiScreenEnabled.values.all { it })
    }

    @Test
    fun forceStaticToggleUpdatesConfigAndAnnounces() = runTest(testDispatcher) {
        val fakeBrain = FakeHomeBrain()
        val vm = diagnosticsViewModel(fakeBrain)
        advanceUntilIdle()

        val event = async { vm.events.first() }
        runCurrent()
        vm.setForceStaticPolicyV1(true)
        advanceUntilIdle()

        assertTrue(fakeBrain.config.adaptation.forceStaticPolicyV1)
        assertTrue(vm.uiState.value.forceStaticPolicyV1)
        assertEquals(
            AdminEvent.DiagnosticAnnounced(DiagnosticAnnouncementKind.ForceStaticOn),
            event.await(),
        )
    }

    @Test
    fun affectToggleKillAndEnableMirrorLegacyButtons() = runTest(testDispatcher) {
        val fakeBrain = FakeHomeBrain().apply {
            config = config.copy(
                affect = config.affect.copy(psychologyWeight = 0.3, moodAwareRankingEnabled = true),
            )
        }
        val vm = diagnosticsViewModel(fakeBrain)
        vm.refreshDiagnostics()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.affectEnabled)

        val offEvent = async { vm.events.first() }
        runCurrent()
        vm.setAffectEnabled(false)
        advanceUntilIdle()
        assertEquals(0.0, fakeBrain.config.affect.psychologyWeight)
        assertFalse(fakeBrain.config.affect.moodAwareRankingEnabled)
        assertEquals(
            AdminEvent.DiagnosticAnnounced(DiagnosticAnnouncementKind.AffectOff),
            offEvent.await(),
        )

        val onEvent = async { vm.events.first() }
        runCurrent()
        vm.setAffectEnabled(true)
        advanceUntilIdle()
        assertEquals(fakeBrain.config.affect.maxPsychologyWeight, fakeBrain.config.affect.psychologyWeight)
        assertEquals(
            AdminEvent.DiagnosticAnnounced(DiagnosticAnnouncementKind.AffectOn),
            onEvent.await(),
        )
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

    @Test
    fun fleetOverviewAndListenerDetailDevicesLoad() = runTest(testDispatcher) {
        val vm = listenersViewModel(
            FakeExecutor(),
            usersLoader = { _, _, _ -> Result.success(AdminUsersPage(users = listOf(listenerAda), totalCount = 1)) },
        )
        advanceUntilIdle()

        val fleet = vm.uiState.value.fleetOverview as AdminSectionState.Content
        assertEquals("2.0.0", fleet.data.fleet.single().appVersion)
        assertEquals(72, fleet.data.fleet.single().versionCode)

        vm.openListenerDetail(listenerAda)
        advanceUntilIdle()

        val devices = vm.uiState.value.detailDevices as AdminSectionState.Content
        assertEquals("2.0.0", devices.data.single().appVersion)
        assertEquals("android", devices.data.single().platform)

        vm.closeListenerDetail()
        assertEquals(null, vm.uiState.value.detailUser)
        assertTrue(vm.uiState.value.detailDevices is AdminSectionState.Loading)
    }

    private companion object {
        const val FLEET_JSON = """{"computed_at":"2026-12-14T10:00:00Z","fleet":[{"app_version":"2.0.0","version_code":72,"platform":"android","build_flavor":"standard","active_devices_24h":5,"online_users_5m":2,"total_registered_devices":10}]}"""
        const val LISTENER_DEVICES_JSON = """{"user_id":"u-ada","devices":[{"device_id":"d1","platform":"android","app_version":"2.0.0","version_code":72,"build_flavor":"standard","last_active_at":"2026-12-14T09:50:00Z","is_revoked":false}]}"""
    }
}
