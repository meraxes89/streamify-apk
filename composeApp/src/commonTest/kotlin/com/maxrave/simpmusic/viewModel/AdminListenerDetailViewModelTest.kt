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

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            calls += rpcName to bodyJson
            val result = listenerDevices()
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
        currentUserId: String? = "u-admin-self",
    ): AdminListenerDetailViewModel = AdminListenerDetailViewModel(
        planeF = PlaneFCompanionClient(executor),
        isAdminProvider = { isAdmin },
        profileLoader = { userId ->
            profileLoaderCalls += userId
            Result.success(profile)
        },
        roleSetter = roleSetter,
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
}
