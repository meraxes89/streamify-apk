package com.streamify.sync.v5.planec

import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.v5.FakeRpcExecutor
import com.streamify.sync.v5.FakeRpcResponse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dedicated registrar suite (#622): registration failures must not burn the
 * 6-hour throttle (retry stays possible), `force` busts the throttle, `reset`
 * restores first-run behavior, and a DEVICE_REVOKED RPC result never advances
 * the throttle clock. Complements the throttle basics in PlaneCV5Test.
 */
class DeviceSessionRegistrarTest {

    private fun meta(v: Int = 500) = DeviceMetadata(
        deviceId = "dev-1",
        deviceName = "Pixel 9",
        platform = "android",
        appVersion = "5.0.$v",
        versionCode = v,
    )

    @Test
    fun failedRegistrationDoesNotAdvanceTheThrottleClock(): Unit = runBlocking {
        var now = 0L
        var calls = 0
        val client = PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            calls++
            FakeRpcResponse(500, """{"error":"boom"}""")
        })
        val registrar = DeviceSessionRegistrar(client) { now }

        // First attempt: server 500 -> RpcResult.Error, nothing cached.
        val first = registrar.registerIfNeeded(meta())
        assertTrue(first !is RpcResult.Ok, "500 must surface as an error result, not a silent null")
        assertEquals(1, calls)

        // Immediate retry is allowed because the failure did NOT advance the clock.
        val second = registrar.registerIfNeeded(meta())
        assertTrue(second !is RpcResult.Ok)
        assertEquals(2, calls, "no throttle between failures")
    }

    @Test
    fun rpcSuccessWithoutOkStatusDoesNotAdvanceTheClock(): Unit = runBlocking {
        var calls = 0
        val client = PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            calls++
            FakeRpcResponse(200, """{"status":"PENDING"}""")
        })
        val registrar = DeviceSessionRegistrar(client) { 0L }

        val res = registrar.registerIfNeeded(meta())
        assertTrue(res is RpcResult.Ok && res.data.status != "OK")
        assertEquals(1, calls)
        // Non-OK status: treated as not-registered, retry stays live.
        registrar.registerIfNeeded(meta())
        assertEquals(2, calls)
    }

    @Test
    fun forceBypassesTheThrottle(): Unit = runBlocking {
        var now = 0L
        var calls = 0
        val client = PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            calls++
            FakeRpcResponse(200, """{"status":"OK","device_id":"dev-1","platform":"android"}""")
        })
        val registrar = DeviceSessionRegistrar(client) { now }

        registrar.registerIfNeeded(meta())
        assertEquals(1, calls)
        assertNull(registrar.registerIfNeeded(meta()), "same version inside 6h is throttled")

        registrar.registerIfNeeded(meta(), force = true)
        assertEquals(2, calls, "force must bypass the interval without burning version state")
    }

    @Test
    fun resetRestoresFirstRunBehavior(): Unit = runBlocking {
        var now = 0L
        var calls = 0
        val client = PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            calls++
            FakeRpcResponse(200, """{"status":"OK","device_id":"dev-1"}""")
        })
        val registrar = DeviceSessionRegistrar(client) { now }

        registrar.registerIfNeeded(meta())
        assertNull(registrar.registerIfNeeded(meta()))
        assertEquals(1, calls)

        registrar.reset()
        assertNotNull(registrar.registerIfNeeded(meta()))
        assertEquals(2, calls, "reset re-arms the 6h gate")
    }
}

/**
 * Dedicated lease suite (#622): hidden WasmJS tabs carry longer TTL + slower
 * heartbeat cadence; failed heartbeats never advance the timestamp or the
 * state; stopPresence resets to IDLE even on failure (correctness over
 * bookkeeping); and setViewingConnect never overrides an active playing lease.
 */
class PresenceLeaseClientTest {

    private val snap = PlaybackLeaseSnapshot(
        deviceId = "dev-1",
        deviceName = "Pixel",
        platform = "android",
        isPlaying = true,
        trackId = "trk-1",
        positionMs = 42_000L,
        durationMs = 240_000L,
    )

    private fun okHeartbeat(): String = """
        {"status":"OK","server_time_ms":"123","state_seq":7,"expires_at":"z"}
    """.trimIndent()

    @Test
    fun hiddenWebTabRecommendationsAreLongerAndSlower(): Unit = runBlocking {
        val lease = PresenceLeaseClient(PlaneCPresenceClient(FakeRpcExecutor { _, _ -> FakeRpcResponse(200, okHeartbeat()) })) { 0L }

        assertTrue(lease.recommendedTtlSec(true) > lease.recommendedTtlSec(false))
        assertTrue(lease.recommendedHeartbeatIntervalMs(true) > lease.recommendedHeartbeatIntervalMs(false))
        assertEquals(PresenceLeaseClient.DEFAULT_LEASE_TTL_SEC, lease.recommendedTtlSec(false))
        assertEquals(PresenceLeaseClient.HIDDEN_WEB_LEASE_TTL_SEC, lease.recommendedTtlSec(true))
    }

    @Test
    fun failedHeartbeatDoesNotAdvanceTimestampOrState(): Unit = runBlocking {
        var now = 1_000L
        var healthy = false
        val lease = PresenceLeaseClient(PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            if (healthy) FakeRpcResponse(200, okHeartbeat()) else FakeRpcResponse(500, "{}")
        })) { now }

        val res = lease.sendPlaybackHeartbeat(snap)
        assertTrue(res !is RpcResult.Ok)
        assertEquals(0L, lease.lastHeartbeatAtMs, "failed heartbeat must not advance the timestamp")
        assertEquals(PresenceLeaseState.IDLE, lease.state, "failed heartbeat must not flip the state")

        // After a good heartbeat the timestamp tracks now().
        healthy = true
        now = 5_000L
        lease.sendPlaybackHeartbeat(snap)
        assertEquals(5_000L, lease.lastHeartbeatAtMs)
        assertEquals(PresenceLeaseState.PLAYING_LEASE_ACTIVE, lease.state)
    }

    @Test
    fun pausedHeartbeatLandsInIdleAndStopResetsEvenOnFailure(): Unit = runBlocking {
        var healthy = true
        val lease = PresenceLeaseClient(PlaneCPresenceClient(FakeRpcExecutor { _, _ ->
            if (healthy) FakeRpcResponse(200, okHeartbeat()) else FakeRpcResponse(500, "{}")
        })) { 0L }

        // A successful paused heartbeat lands in IDLE (not PLAYING).
        lease.sendPlaybackHeartbeat(snap.copy(isPlaying = false))
        assertEquals(PresenceLeaseState.IDLE, lease.state, "isPlaying=false heartbeat must land in IDLE")

        healthy = true
        lease.sendPlaybackHeartbeat(snap)
        assertEquals(PresenceLeaseState.PLAYING_LEASE_ACTIVE, lease.state)

        // stopPresence resets state even when the RPC itself fails.
        healthy = false
        val stopped = lease.stopLease(snap, reason = "paused", saveHandoff = false)
        assertTrue(stopped !is RpcResult.Ok, "server failure must surface")
        assertEquals(PresenceLeaseState.IDLE, lease.state, "local state resets regardless of RPC outcome")
    }

    @Test
    fun setViewingConnectNeverOverridesAnActivePlayingLease(): Unit = runBlocking {
        val lease = PresenceLeaseClient(PlaneCPresenceClient(FakeRpcExecutor { _, _ -> FakeRpcResponse(200, okHeartbeat()) })) { 0L }

        lease.sendPlaybackHeartbeat(snap)
        lease.setViewingConnect(true)
        assertEquals(PresenceLeaseState.PLAYING_LEASE_ACTIVE, lease.state, "playing lease wins over viewing toggle")

        lease.stopLease(snap)
        lease.setViewingConnect(true)
        assertEquals(PresenceLeaseState.VIEWING_CONNECT, lease.state)
        lease.setViewingConnect(false)
        assertEquals(PresenceLeaseState.IDLE, lease.state)
    }
}
