package com.streamify.continuity

import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectEventNames
import com.streamify.continuity.protocol.ConnectStateSync
import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectQuarantineAndBridgeTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun vaultPrivateQuarantineDetachesConnectAndRestoresOnCatalog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val originGate = PlaybackOriginGate()
        val dummySocketFactory = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                override suspend fun sendText(text: String) = Unit
                override suspend fun receiveTextOrNull(): String? = null
                override suspend fun close(reason: String) = Unit
            }
        }
        val rtClient = SupabaseRealtimeClient(
            socketFactory = dummySocketFactory,
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 1_000L },
            dispatcher = dispatcher,
        )
        val playerCalls = mutableListOf<String>()
        val playerPort = object : ConnectPlayerPort {
            override fun play() { playerCalls.add("play") }
            override fun pause() { playerCalls.add("pause") }
            override fun seekTo(positionMs: Long) { playerCalls.add("seek:$positionMs") }
            override fun skipNext() { playerCalls.add("next") }
            override fun skipPrev() { playerCalls.add("prev") }
            override fun setVolumePercent(volumePct: Int) { playerCalls.add("vol:$volumePct") }
            override fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
                playerCalls.add("load:$trackId")
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = playerPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            originGate = originGate,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-a")
        runCurrent()

        originGate.enterVaultPrivate("vault-file-1")
        runCurrent()
        assertEquals(ConnectRole.QUARANTINED, coord.state.value.role)
        assertEquals("VAULT_PRIVATE", coord.state.value.quarantineReason)

        // Inbound remote STATE_SYNC is ignored while quarantined
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-b",
                        handoffEpoch = 99L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 5_000L,
                        anchorServerMs = 1_000L,
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(ConnectRole.QUARANTINED, coord.state.value.role)

        originGate.enterCatalog()
        runCurrent()
        assertEquals(ConnectRole.IDLE, coord.state.value.role)

        bridge.stop()
    }
}
