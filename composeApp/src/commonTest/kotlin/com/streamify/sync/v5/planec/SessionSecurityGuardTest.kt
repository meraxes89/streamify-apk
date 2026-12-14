package com.streamify.sync.v5.planec

import com.streamify.supabase.v5.DeviceRevokedEvent
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.v5.FakeRpcExecutor
import com.streamify.sync.v5.FakeRpcResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Revoked-device teardown suite (#622): a DEVICE_REVOKED RPC outcome must
 * (a) surface as `RpcResult.DeviceRevoked` to the caller, (b) emit a
 * `DeviceRevokedEvent` on the executor's shared flow, and (c) trigger
 * `SessionSecurityGuard`'s teardown exactly once per session — a second
 * revoke event must not double-tear-down, and `stop()`/`start()` re-arms it.
 */
class SessionSecurityGuardTest {

    @Test
    fun deviceRevokedRpcEmitsEventAndSurfacesTheResult(): Unit = runBlocking {
        val executor = FakeRpcExecutor { rpcName, _ ->
            assertEquals("record_device_session", rpcName)
            FakeRpcResponse(
                200,
                """{"status":"DEVICE_REVOKED","revoked_at":"2026-12-01T00:00:00Z"}""",
            )
        }
        val client = PlaneCPresenceClient(executor)

        val events = mutableListOf<DeviceRevokedEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            executor.deviceRevokedEvents.collect { events.add(it) }
        }

        val res = client.recordDeviceSession(
            deviceId = "dev-1",
            deviceName = "Pixel",
            platform = "android",
            appVersion = "5.0.0",
            versionCode = 500,
        )
        assertTrue(res is RpcResult.DeviceRevoked, "revocation must surface as DeviceRevoked")
        assertEquals("2026-12-01T00:00:00Z", res.revokedAt)

        delay(50) // let the shared-flow collector drain
        collector.cancel()
        assertEquals(1, events.size, "executor must emit exactly one revoke event")
        assertEquals("dev-1", events.single().deviceId)
    }

    @Test
    fun guardTearsDownExactlyOncePerSessionAndReArmsOnRestart(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val teardowns = mutableListOf<DeviceRevokedEvent>()
        try {
            val revokedExecutor = FakeRpcExecutor { _, _ ->
                FakeRpcResponse(200, """{"status":"DEVICE_REVOKED"}""")
            }
            val client = PlaneCPresenceClient(revokedExecutor)
            val guard = SessionSecurityGuard(revokedExecutor) { event -> teardowns.add(event) }
            guard.start(scope)
            delay(50) // allow collector on Dispatchers.Default to subscribe

            // Two revoked RPCs -> two flow events, but only ONE teardown this session.
            client.recordDeviceSession("d1", "n", "android", appVersion = "5", versionCode = 1)
            client.recordDeviceSession("d1", "n", "android", appVersion = "5", versionCode = 1)
            delay(200)
            assertEquals(1, teardowns.size, "session-local once guard must dedupe repeat revokes")

            // stop() + start() re-arms: the next revoke tears down again.
            guard.stop()
            delay(50)
            guard.start(scope)
            delay(50) // allow re-subscribed collector on Dispatchers.Default to subscribe
            client.recordDeviceSession("d1", "n", "android", appVersion = "5", versionCode = 1)
            delay(200)
            assertEquals(2, teardowns.size, "restart must re-arm the guard")
        } finally {
            scope.cancel()
        }
    }
}
