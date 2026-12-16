package com.streamify.continuity

import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectEventNames
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.continuity.protocol.ConnectStateSync
import com.streamify.continuity.router.PlaybackSurfaceRouter
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSurfaceRouterTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun controllerProjectsRemoteTrackTicksPlayheadAndInterceptsPlayTrack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()

        val rtClient = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = null
                    override suspend fun close(reason: String) = Unit
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { nowMs },
            dispatcher = dispatcher,
        )
        val noopPort = object : ConnectPlayerPort {
            override fun play() = Unit
            override fun pause() = Unit
            override fun seekTo(positionMs: Long) = Unit
            override fun skipNext() = Unit
            override fun skipPrev() = Unit
            override fun setVolumePercent(volumePct: Int) = Unit
            override fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rtClient,
            nowLocalMs = { nowMs },
            dispatcher = dispatcher,
        )

        bridge.start("dev-ctrl")
        runCurrent()
        assertFalse(router.state.value.isRemoteControlling)
        assertNull(router.state.value.activeTargetBanner)
        assertFalse(router.onPlayPause())
        assertFalse(router.onPlayTrackRequested("vid-local"))

        // Remote ACTIVE_SPEAKER broadcasts STATE_SYNC
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 2L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 5_000L,
                        anchorServerMs = 10_000L,
                        durationMs = 180_000L,
                        currentQueueItemId = "q1",
                        windowTracks = listOf(
                            ConnectQueueWindowItem(
                                queueItemId = "q1",
                                sortKey = "V",
                                trackId = "vid-remote",
                                title = "Remote Hit",
                                artist = "Remote Artist",
                                durationMs = 180_000L,
                            ),
                        ),
                    ),
                ),
            ).jsonObject,
        )
        runCurrent()

        assertTrue(router.state.value.isRemoteControlling)
        assertEquals("Remote Hit", router.state.value.remoteTrack?.title)
        assertEquals("Playing on Remote device", router.state.value.activeTargetBanner)
        assertEquals(5_000L, router.state.value.playheadMs)

        // 250ms ticker advances playheadMs smoothly while playing
        nowMs += 500L
        advanceTimeBy(PlaybackSurfaceRouter.TICKER_INTERVAL_MS)
        runCurrent()
        assertEquals(5_500L, router.state.value.playheadMs)

        // Tapping a song routes PLAY_TRACK remotely instead of playing locally
        broadcasts.clear()
        assertTrue(router.onPlayTrackRequested("vid-new"))
        assertTrue(router.onCycleRepeat())
        assertTrue(router.onToggleShuffle())
        runCurrent()

        val cmdTypes = broadcasts
            .filter { it.first == ConnectEventNames.CMD }
            .map { json.decodeFromJsonElement<ConnectCommand>(it.second).type }
        assertEquals(
            listOf(ConnectCommandType.PLAY_TRACK, ConnectCommandType.SET_REPEAT, ConnectCommandType.SET_SHUFFLE),
            cmdTypes,
        )
        assertEquals(ConnectRepeatMode.ALL, coord.state.value.repeatMode)
        assertEquals(true, coord.state.value.shuffleEnabled)

        bridge.stop()
    }
}
