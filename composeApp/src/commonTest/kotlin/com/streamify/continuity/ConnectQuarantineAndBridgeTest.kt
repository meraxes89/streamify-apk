package com.streamify.continuity

import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.ConnectVisibility
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.streamify.continuity.HardwarePlaybackSnapshot
import com.streamify.continuity.bridge.BufferingEdgeDebouncer
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.bridge.HandoffTarget
import com.streamify.continuity.bridge.PlayOutcome
import com.streamify.continuity.bridge.PreBufferHandle
import com.streamify.continuity.bridge.RemoteMutationGate
import com.streamify.continuity.bridge.isPreBufferReady
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectEventNames
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectRepeatMode
import com.streamify.continuity.protocol.ConnectStateSync
import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.v5.PlaneCPresenceClient
import com.streamify.sync.v5.FakeRpcExecutor
import com.streamify.sync.v5.FakeRpcResponse
import kotlinx.coroutines.channels.Channel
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectQuarantineAndBridgeTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun vaultPrivateQuarantineDetachesConnectAndRestoresOnCatalog() = runTest(timeout = 10.seconds) {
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 1_000L },
            dispatcher = dispatcher,
        )
        val playerCalls = mutableListOf<String>()
        val playerPort = object : ConnectPlayerPort {
            override suspend fun play() { playerCalls.add("play") }
            override suspend fun pause() { playerCalls.add("pause") }
            override suspend fun seekTo(positionMs: Long) { playerCalls.add("seek:$positionMs") }
            override suspend fun skipNext() { playerCalls.add("next") }
            override suspend fun skipPrev() { playerCalls.add("prev") }
            override suspend fun setVolumePercent(volumePct: Int) { playerCalls.add("vol:$volumePct") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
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

    @Test
    fun bridgeAppliesShuffleRepeatAndLocalSeekOnActiveSpeaker() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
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
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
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
            nowServerMs = { 2_000L },
            dispatcher = dispatcher,
        )
        val playerCalls = mutableListOf<String>()
        val playerPort = object : ConnectPlayerPort {
            override suspend fun play() { playerCalls.add("play") }
            override suspend fun pause() { playerCalls.add("pause") }
            override suspend fun seekTo(positionMs: Long) { playerCalls.add("seek:$positionMs") }
            override suspend fun skipNext() { playerCalls.add("next") }
            override suspend fun skipPrev() { playerCalls.add("prev") }
            override suspend fun setVolumePercent(volumePct: Int) { playerCalls.add("vol:$volumePct") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
                playerCalls.add("load:$trackId")
            }
            override suspend fun setShuffle(enabled: Boolean) { playerCalls.add("shuffle:$enabled") }
            override suspend fun setRepeat(mode: ConnectRepeatMode) { playerCalls.add("repeat:$mode") }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = playerPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-a")
        coord.becomeActiveSpeaker(
            epoch = 1L,
            track = ConnectQueueWindowItem(queueItemId = "q1", sortKey = "V", trackId = "t1", title = "Song 1"),
            isPlaying = true,
            positionMs = 1_000L,
        )
        runCurrent()

        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-shuf",
                        controllerDeviceId = "dev-b",
                        targetDeviceId = "dev-a",
                        expectedEpoch = 1L,
                        cmdSeq = 1L,
                        type = ConnectCommandType.SET_SHUFFLE,
                        shuffleEnabled = true,
                    ),
                ),
            ).jsonObject,
        )
        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-rep",
                        controllerDeviceId = "dev-b",
                        targetDeviceId = "dev-a",
                        expectedEpoch = 1L,
                        cmdSeq = 2L,
                        type = ConnectCommandType.SET_REPEAT,
                        repeatMode = ConnectRepeatMode.ALL,
                    ),
                ),
            ).jsonObject,
        )
        runCurrent()

        assertEquals(listOf("shuffle:true", "repeat:ALL"), playerCalls)
        assertEquals(true, coord.state.value.shuffleEnabled)
        assertEquals(ConnectRepeatMode.ALL, coord.state.value.repeatMode)

        broadcasts.clear()
        bridge.onLocalSeek(42_000L)
        assertEquals(42_000L, coord.state.value.anchorPosMs)
        assertEquals(1, broadcasts.count { it.first == ConnectEventNames.STATE_SYNC })

        bridge.stop()
    }

    @Test
    fun bridgeHydratesControllerFromLivePresenceOnConnectAndTracksDormantOfflineHandoff() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val incoming = Channel<String>(Channel.UNLIMITED)
        val rtClient = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = incoming.receiveCatching().getOrNull()
                    override suspend fun close(reason: String) { incoming.close() }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        var returnLiveOwner = true
        val presenceClient = PlaneCPresenceClient(
            FakeRpcExecutor { rpcName, _ ->
                assertEquals("get_live_presence", rpcName)
                if (returnLiveOwner) {
                    FakeRpcResponse(
                        200,
                        """
                        {
                          "status": "OK",
                          "server_time_ms": "90000",
                          "live_devices": [{
                            "device_id": "dev-1",
                            "device_name": "Pixel 9",
                            "platform": "android",
                            "is_playing": true,
                            "track_id": "vid-live",
                            "anchor_position_ms": 12000,
                            "effective_position_ms": 14500,
                            "duration_ms": 200000,
                            "track_title": "Live Song",
                            "artist_name": "Artist A"
                          }],
                          "handoff": {
                            "device_id": "dev-1",
                            "device_name": "Pixel 9",
                            "platform": "android",
                            "track_id": "vid-live",
                            "position_ms": 12000,
                            "duration_ms": 200000,
                            "handoff_epoch": "7"
                          }
                        }
                        """.trimIndent(),
                    )
                } else {
                    FakeRpcResponse(
                        200,
                        """
                        {
                          "status": "OK",
                          "server_time_ms": "90000",
                          "live_devices": [],
                          "handoff": {
                            "device_id": "dev-dead",
                            "device_name": "Old Phone",
                            "platform": "android",
                            "track_id": "vid-old",
                            "position_ms": 5000,
                            "handoff_epoch": "3"
                          }
                        }
                        """.trimIndent(),
                    )
                }
            },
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 90_000L },
            dispatcher = dispatcher,
        )
        val noopPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            presenceClient = presenceClient,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        // Case 1: Live owner in get_live_presence -> hydrates CONTROLLER
        try {
            bridge.start("dev-2")
            rtClient.start("uid-1", "dev-2", "jwt-1")
            runCurrent()

            assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
            assertEquals("dev-1", coord.state.value.activeDeviceId)
            assertEquals(7L, coord.state.value.handoffEpoch)
            assertEquals(14_500L, coord.state.value.anchorPosMs)
            assertEquals("Live Song", coord.state.value.windowTracks.firstOrNull()?.title)
            assertEquals(null, bridge.dormantHandoff.value)
        } finally {
            rtClient.stop()
            bridge.stop()
        }

        // Case 2: Offline owner -> hydrates as DORMANT and records dormantHandoff
        returnLiveOwner = false
        val coord2 = ConnectSessionCoordinator(transport = transport, nowServerMs = { 90_000L }, dispatcher = dispatcher)
        val incoming2 = Channel<String>(Channel.UNLIMITED)
        val rtClient2 = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = incoming2.receiveCatching().getOrNull()
                    override suspend fun close(reason: String) { incoming2.close() }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val bridge2 = ConnectPlaybackBridge(
            coordinator = coord2,
            realtimeClient = rtClient2,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            presenceClient = presenceClient,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        try {
            bridge2.start("dev-2")
            rtClient2.start("uid-1", "dev-2", "jwt-1")
            runCurrent()

            assertEquals(ConnectRole.DORMANT, coord2.state.value.role)
            assertEquals("vid-old", bridge2.dormantHandoff.value?.trackId)
        } finally {
            rtClient2.stop()
            bridge2.stop()
        }
    }

    @Test
    fun checkpointWorkerDebouncesRapidTrackSkipsAndFlushesImmediatelyOnPause() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val checkpointPayloads = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)
        val rtClient = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = incoming.receiveCatching().getOrNull()
                    override suspend fun close(reason: String) { incoming.close() }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val presenceClient = PlaneCPresenceClient(
            FakeRpcExecutor { rpcName, body ->
                if (rpcName == "checkpoint_active_playback") {
                    checkpointPayloads.add(body)
                    FakeRpcResponse(200, """{"status":"OK","handoff_epoch":"2"}""")
                } else {
                    FakeRpcResponse(200, """{"status":"OK","live_devices":[]}""")
                }
            },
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        val noopPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            presenceClient = presenceClient,
            nowLocalMs = { nowMs },
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-1")
        coord.becomeActiveSpeaker(
            epoch = 2L,
            track = ConnectQueueWindowItem("q1", "V", "t1", title = "Track 1", durationMs = 120_000L),
            isPlaying = true,
            positionMs = 0L,
        )
        advanceTimeBy(100L)
        coord.publishLocalPlayerState(
            isPlaying = true,
            isBuffering = false,
            positionMs = 0L,
            durationMs = 130_000L,
            volumePct = 100,
            currentQueueItemId = "q2",
            currentTrack = ConnectQueueWindowItem("q2", "h", "t2", title = "Track 2", durationMs = 130_000L),
        )
        advanceTimeBy(100L)
        coord.publishLocalPlayerState(
            isPlaying = true,
            isBuffering = false,
            positionMs = 0L,
            durationMs = 140_000L,
            volumePct = 100,
            currentQueueItemId = "q3",
            currentTrack = ConnectQueueWindowItem("q3", "t", "t3", title = "Track 3", durationMs = 140_000L),
        )
        runCurrent()
        // Before 500ms debounce settles, zero checkpoint RPCs fired
        assertEquals(0, checkpointPayloads.size)

        advanceTimeBy(500L)
        runCurrent()
        // Only the final settled track (Track 3) was checkpointed
        assertEquals(1, checkpointPayloads.size)
        assertEquals(true, checkpointPayloads.single().contains("\"p_track_id\":\"t3\""))

        // Pause flushes immediately without waiting 500ms
        nowMs += 3_000L
        coord.publishLocalPlayerState(
            isPlaying = false,
            isBuffering = false,
            positionMs = 15_000L,
            durationMs = 140_000L,
            volumePct = 100,
            currentQueueItemId = "q3",
        )
        runCurrent()
        assertEquals(2, checkpointPayloads.size)

        bridge.stop()
    }

    @Test
    fun checkpointWorkerRetriesTransientFailureThenSucceeds() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val checkpointPayloads = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)
        val rtClient = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = incoming.receiveCatching().getOrNull()
                    override suspend fun close(reason: String) { incoming.close() }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val presenceClient = PlaneCPresenceClient(
            FakeRpcExecutor { rpcName, body ->
                if (rpcName == "checkpoint_active_playback") {
                    checkpointPayloads.add(body)
                    if (checkpointPayloads.size < 3) {
                        FakeRpcResponse(503, """{"message":"backend down"}""")
                    } else {
                        FakeRpcResponse(200, """{"status":"OK","handoff_epoch":"2"}""")
                    }
                } else {
                    FakeRpcResponse(200, """{"status":"OK","live_devices":[]}""")
                }
            },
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        val noopPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            presenceClient = presenceClient,
            nowLocalMs = { nowMs },
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-1")
        coord.becomeActiveSpeaker(
            epoch = 2L,
            track = ConnectQueueWindowItem("q1", "V", "t1", title = "Track 1", durationMs = 120_000L),
            isPlaying = true,
            positionMs = 0L,
        )
        // Debounce fires attempt 1 (503), backoff retries attempt 2 (503), then OK.
        advanceTimeBy(500L)
        runCurrent()
        advanceTimeBy(600L)
        runCurrent()
        advanceTimeBy(1_100L)
        runCurrent()
        assertEquals(3, checkpointPayloads.size)

        // The worker is still alive: a pause flush checkpoints again immediately.
        nowMs += 3_000L
        coord.publishLocalPlayerState(
            isPlaying = false,
            isBuffering = false,
            positionMs = 15_000L,
            durationMs = 120_000L,
            volumePct = 100,
            currentQueueItemId = "q1",
        )
        runCurrent()
        assertEquals(4, checkpointPayloads.size)

        bridge.stop()
    }

    @Test
    fun checkpointWorkerSurvivesThrowingExecutorAndKeepsFlushing() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        var failTransport = true
        val checkpointCalls = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)
        val rtClient = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? = incoming.receiveCatching().getOrNull()
                    override suspend fun close(reason: String) { incoming.close() }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val presenceClient = PlaneCPresenceClient(
            FakeRpcExecutor { rpcName, body ->
                if (rpcName == "checkpoint_active_playback") {
                    checkpointCalls.add(body)
                    if (failTransport) throw IllegalStateException("Request timeout has expired")
                    FakeRpcResponse(200, """{"status":"OK","handoff_epoch":"2"}""")
                } else {
                    FakeRpcResponse(200, """{"status":"OK","live_devices":[]}""")
                }
            },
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        val noopPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = noopPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            presenceClient = presenceClient,
            nowLocalMs = { nowMs },
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-1")
        coord.becomeActiveSpeaker(
            epoch = 2L,
            track = ConnectQueueWindowItem("q1", "V", "t1", title = "Track 1", durationMs = 120_000L),
            isPlaying = true,
            positionMs = 0L,
        )
        // Three throwing attempts burn the bounded retry budget and drop the checkpoint.
        advanceTimeBy(500L)
        runCurrent()
        advanceTimeBy(600L)
        runCurrent()
        advanceTimeBy(1_100L)
        runCurrent()
        assertEquals(3, checkpointCalls.size)

        // Nothing threw out of the worker: once transport recovers, a pause flush lands.
        failTransport = false
        nowMs += 3_000L
        coord.publishLocalPlayerState(
            isPlaying = false,
            isBuffering = false,
            positionMs = 15_000L,
            durationMs = 120_000L,
            volumePct = 100,
            currentQueueItemId = "q1",
        )
        runCurrent()
        assertEquals(4, checkpointCalls.size)

        bridge.stop()
    }

    @Test
    fun bridgeLoadsPlayTrackWithSummaryAndAppliesQueueCommand() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        val portEvents = mutableListOf<String>()
        val playerPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
                portEvents.add("stub:$trackId")
            }
            override suspend fun loadTrackWithSummary(
                summary: ConnectQueueWindowItem,
                positionMs: Long,
                mutedPreBuffer: Boolean,
            ) {
                portEvents.add("summary:${summary.trackId}:${summary.title}")
            }
            override suspend fun applyQueueCommand(cmd: ConnectCommand) {
                portEvents.add("queue:${cmd.type}:${cmd.items.size}")
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = playerPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        bridge.start("dev-spk")
        coord.becomeActiveSpeaker(
            epoch = 1L,
            track = ConnectQueueWindowItem("q1", "V", "t1", title = "One", durationMs = 100_000L),
            isPlaying = true,
            positionMs = 0L,
        )
        runCurrent()

        val summary = ConnectQueueWindowItem("q2", "h", "t2", title = "Full Title", artist = "Artist", durationMs = 210_000L)
        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-play",
                        controllerDeviceId = "dev-ctrl",
                        targetDeviceId = "dev-spk",
                        expectedEpoch = 1L,
                        cmdSeq = 1L,
                        type = ConnectCommandType.PLAY_TRACK,
                        trackId = "t2",
                        trackSummary = summary,
                    ),
                ),
            ).jsonObject,
        )
        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-q",
                        controllerDeviceId = "dev-ctrl",
                        targetDeviceId = "dev-spk",
                        expectedEpoch = 1L,
                        cmdSeq = 2L,
                        type = ConnectCommandType.QUEUE_INSERT,
                        items = listOf(ConnectQueueWindowItem("q3", "t", "t3", title = "Three")),
                    ),
                ),
            ).jsonObject,
        )
        runCurrent()

        assertEquals(listOf("summary:t2:Full Title", "queue:QUEUE_INSERT:1"), portEvents)
        bridge.stop()
    }

    @Test
    fun twoPhasePreBufferCommitsUnmuteAndClearsLocalSessionOnYield() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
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
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() { events.add("play") }
            override suspend fun pause() { events.add("pause") }
            override suspend fun seekTo(positionMs: Long) { events.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) { events.add("vol:$volumePct") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
            override suspend fun startPreBuffer(
                trackId: String,
                summary: ConnectQueueWindowItem?,
                positionMs: Long,
            ): PreBufferHandle {
                events.add("prebuffer:$trackId:$positionMs")
                return object : PreBufferHandle {
                    override suspend fun awaitReady(timeoutMs: Long): Boolean {
                        events.add("awaitReady")
                        return true
                    }
                    override suspend fun commitUnmuteAndPlay(adjustedPosMs: Long, targetVolumePct: Int) {
                        events.add("commit:$adjustedPosMs:$targetVolumePct")
                    }
                    override suspend fun abort() {
                        events.add("abort")
                    }
                }
            }
            override suspend fun clearLocalSession() {
                events.add("clearLocalSession")
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            nowLocalMs = { 20_000L },
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        try {
            bridge.start("dev-b")
            runCurrent()

            // Hydrate as CONTROLLER from dev-a at epoch 3
            coord.onBroadcastReceived(
                ConnectEventNames.STATE_SYNC,
                json.parseToJsonElement(
                    json.encodeToString(
                        ConnectStateSync(
                            activeDeviceId = "dev-a",
                            handoffEpoch = 3L,
                            stateSeq = 1L,
                            isPlaying = true,
                            volumePct = 75,
                            anchorPosMs = 10_000L,
                            anchorServerMs = 20_000L,
                            windowTracks = listOf(ConnectQueueWindowItem("q1", "V", "vid-1", title = "Song")),
                            currentQueueItemId = "q1",
                        ),
                    ),
                ).jsonObject,
            )

            // Request handoff to self -> prebuffer + awaitReady + commitUnmuteAndPlay
            coord.requestHandoffToSelf()
            runCurrent()
            assertEquals(
                listOf("prebuffer:vid-1:10000", "awaitReady", "commit:10000:75"),
                events,
            )
            assertEquals(ConnectRole.ACTIVE_SPEAKER, coord.state.value.role)

            // Another device claims epoch 5 -> YieldAndPauseLocalAudio invokes clearLocalSession()
            coord.onAuthoritativeHandoffRow(ownerDeviceId = "dev-c", remoteEpoch = 5L)
            runCurrent()
            assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
            assertEquals("clearLocalSession", events.last())
        } finally {
            bridge.stop()
        }
    }

    @Test
    fun bridgeHandlesQueueMoveWithResolvedPredecessorAndUsesSharedClockOrigin() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        val movedCalls = mutableListOf<Pair<String, String?>>()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
            override suspend fun moveQueueItemAfter(trackId: String, afterTrackId: String?) {
                movedCalls.add(trackId to afterTrackId)
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        // Default monotonic clock shares NtpClockFilter's origin (no multi-second startup skew)
        val t0 = rtClient.clockFilter.nowMonotonicMs()
        rtClient.clockFilter.recordRpcSample(t0, serverTimeMs = 50_000L, t1MonotonicMs = t0)
        val estimated = rtClient.clockFilter.currentServerTimeMs(0L)
        assertEquals(true, estimated in 50_000L..50_500L)

        bridge.start("dev-spk")
        coord.becomeActiveSpeaker(
            epoch = 1L,
            track = ConnectQueueWindowItem("q1", "A", "t1", title = "One"),
            isPlaying = true,
            positionMs = 0L,
        )
        coord.syncLocalQueue(
            listOf(
                ConnectQueueWindowItem("q1", "A", "t1", title = "One"),
                ConnectQueueWindowItem("q2", "M", "t2", title = "Two"),
                ConnectQueueWindowItem("q3", "Z", "t3", title = "Three"),
            ),
        )
        runCurrent()

        // Move q3 before q2 (sortKey "G" between "A" and "M") -> afterTrackId should be "t1"
        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-move",
                        controllerDeviceId = "dev-ctrl",
                        targetDeviceId = "dev-spk",
                        expectedEpoch = 1L,
                        cmdSeq = 1L,
                        type = ConnectCommandType.QUEUE_MOVE,
                        queueItemId = "q3",
                        sortKey = "G",
                    ),
                ),
            ).jsonObject,
        )
        runCurrent()
        assertEquals<List<Pair<String, String?>>>(listOf("t3" to "t1"), movedCalls)
        bridge.stop()
    }

    @Test
    fun c6RemoteMutationGateDrainsResyncOnceEvenOnException() = runTest {
        var resyncCalls = 0
        val gate = RemoteMutationGate { resyncCalls++ }

        // Nested guarded mutations where the inner block throws must still drain resync once
        var caught = false
        try {
            gate.runGuarded {
                gate.markResyncPending()
                assertEquals(0, resyncCalls)
                gate.runGuarded {
                    gate.markResyncPending()
                    throw IllegalStateException("boom")
                }
            }
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue(caught)
        assertEquals(1, resyncCalls)
        assertFalse(gate.isActive)

        // Calling markResyncPending while idle invokes callback immediately
        gate.markResyncPending()
        assertEquals(2, resyncCalls)

        // Underflow throws IllegalStateException
        var underflowed = false
        try {
            gate.decrementAndMaybeDrain()
        } catch (_: IllegalStateException) {
            underflowed = true
        }
        assertTrue(underflowed)
    }

    @Test
    fun c3BufferingEdgeDebouncerDelaysEnterAndEmitsExitImmediately() = runTest {
        val edges = mutableListOf<Boolean>()
        val debouncer = BufferingEdgeDebouncer(scope = this, enterDebounceMs = 200L) { edges.add(it) }

        // Brief 100 ms stall does not emit buffering=true
        debouncer.onBufferingSample(true)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(emptyList(), edges)
        debouncer.onBufferingSample(false)
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(emptyList(), edges)

        // Sustained stall emits true at 200 ms, then false immediately (0 ms) on exit
        debouncer.onBufferingSample(true)
        advanceTimeBy(199L)
        runCurrent()
        assertEquals(emptyList(), edges)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(true), edges)

        debouncer.onBufferingSample(false)
        runCurrent()
        assertEquals(listOf(true, false), edges)
    }

    @Test
    fun c4IsPreBufferReadyRequiresStateReadyAndBufferLead() {
        val target = HandoffTarget(
            handoffEpoch = 9L,
            queueItemId = "q-99",
            trackId = "vid-99",
            initialTargetPosMs = 60_000L,
        )

        // Matching media/queueItemId while buffering and unbuffered must NOT be ready
        val buffering = HardwarePlaybackSnapshot(
            queueItemId = "q-99",
            trackId = "vid-99",
            queueVersion = 1L,
            positionMs = 60_000L,
            bufferedPositionMs = 0L,
            durationMs = 180_000L,
            isPlaying = false,
            isBuffering = true,
        )
        assertFalse(isPreBufferReady(buffering, target, targetPosMs = 60_000L, isStateReady = false))

        // Ready + seek tolerance + buffer lead (>= 1_500 ms ahead) -> ready
        val ready = buffering.copy(
            positionMs = 60_200L,
            bufferedPositionMs = 62_000L,
            isBuffering = false,
        )
        assertTrue(isPreBufferReady(ready, target, targetPosMs = 60_000L, isStateReady = true))

        // Different queueItemId occurrence of same trackId -> NOT ready
        val wrongOccurrence = ready.copy(queueItemId = "q-100")
        assertFalse(isPreBufferReady(wrongOccurrence, target, targetPosMs = 60_000L, isStateReady = true))
    }

    @Test
    fun c5UnmuteAndPlayJoinsMatchingPreBufferInsteadOfCancelling() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        val prepareGate = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val claimGate = kotlinx.coroutines.CompletableDeferred<HandoffClaimOutcome>()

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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
            ): HandoffClaimOutcome = claimGate.await()
        }
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
            override suspend fun startPreBuffer(
                trackId: String,
                summary: ConnectQueueWindowItem?,
                positionMs: Long,
            ): PreBufferHandle {
                events.add("start:$trackId")
                return object : PreBufferHandle {
                    override suspend fun awaitReady(timeoutMs: Long): Boolean {
                        events.add("await:begin")
                        val ok = prepareGate.await()
                        events.add("await:done:$ok")
                        return ok
                    }
                    override suspend fun commitUnmuteAndPlay(adjustedPosMs: Long, targetVolumePct: Int) {
                        events.add("commit:$targetVolumePct")
                    }
                    override suspend fun abort() {
                        events.add("abort")
                    }
                }
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-b")
        runCurrent()

        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 8L,
                        stateSeq = 1L,
                        isPlaying = true,
                        volumePct = 80,
                        anchorPosMs = 60_000L,
                        anchorServerMs = 20_000L,
                        windowTracks = listOf(ConnectQueueWindowItem("q-9", "V", "vid-9", title = "Song 9")),
                        currentQueueItemId = "q-9",
                    ),
                ),
            ).jsonObject,
        )

        // Start handoff: StartMutedPreBuffer runs in parallel with claimEpoch
        coord.requestHandoffToSelf()
        runCurrent()
        assertEquals(listOf("start:vid-9", "await:begin"), events)

        // claimEpoch wins while awaitReady is still suspended -> UnmuteAndPlay joins (does NOT cancel/abort)
        claimGate.complete(HandoffClaimOutcome.Won(9L))
        runCurrent()
        assertFalse(events.contains("abort"))
        assertFalse(events.contains("commit:80"))

        // Once pre-buffer completes, joined cutover finishes cleanly
        prepareGate.complete(true)
        runCurrent()
        assertEquals(listOf("start:vid-9", "await:begin", "await:done:true", "commit:80"), events)
        bridge.stop()
    }

    @Test
    fun h2HandoffMuteWatchdogReleasesGateAfter5Seconds() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() { events.add("pause") }
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) { events.add("vol:$volumePct") }
            override suspend fun muteForHandoff(handoffEpoch: Long) { events.add("mute:$handoffEpoch") }
            override suspend fun releaseHandoffMute(expectedEpoch: Long?) { events.add("unmute:$expectedEpoch") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-a")
        coord.becomeActiveSpeaker(
            epoch = 3L,
            track = ConnectQueueWindowItem("q1", "V", "t1", title = "One"),
            isPlaying = true,
            positionMs = 10_000L,
        )
        runCurrent()

        // Remote device sends HANDOFF_INTENT for epoch 3, then drops offline (no claim arrives)
        coord.onBroadcastReceived(
            ConnectEventNames.HANDOFF_INTENT,
            json.parseToJsonElement(
                """{"v":1,"iid":"i-1","prov":"dev-b","ep":3,"ts":1000}""",
            ).jsonObject,
        )
        runCurrent()
        assertEquals(listOf("mute:3", "pause"), events)

        // Rollback at 1_500 ms unconditionally releases handoffGate without ever touching setVolumePercent
        advanceTimeBy(1_600L)
        runCurrent()
        assertTrue(events.contains("unmute:null"))
        assertFalse(events.any { it.startsWith("vol:") })
        bridge.stop()
    }

    @Test
    fun h8TransferNeverOverwritesReceivingDeviceLocalVolume() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() { events.add("play") }
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) { events.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) { events.add("setVol:$volumePct") }
            override suspend fun muteForHandoff(handoffEpoch: Long) { events.add("mute:$handoffEpoch") }
            override suspend fun releaseHandoffMute(expectedEpoch: Long?) { events.add("unmute:$expectedEpoch") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-b")
        runCurrent()

        // Device A is muted (volumePct = 0) and playing mid-song
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 4L,
                        stateSeq = 1L,
                        isPlaying = true,
                        volumePct = 0,
                        anchorPosMs = 30_000L,
                        anchorServerMs = 20_000L,
                        windowTracks = listOf(ConnectQueueWindowItem("q-1", "V", "vid-1", title = "Song")),
                        currentQueueItemId = "q-1",
                    ),
                ),
            ).jsonObject,
        )
        coord.requestHandoffToSelf()
        runCurrent()

        // Device B MUST NOT invoke setVolumePercent(0); it only releases handoffGate
        assertFalse(events.any { it.startsWith("setVol:") })
        assertTrue(events.contains("unmute:5"))
        bridge.stop()
    }

    @Test
    fun h4AtomicLoadTrackAtPositionForHandoffDelegatesExactStartPosition() = runTest {
        val calls = mutableListOf<String>()
        val port = object : ConnectPlayerPort {
            override suspend fun play() { calls.add("play") }
            override suspend fun pause() { calls.add("pause") }
            override suspend fun seekTo(positionMs: Long) { calls.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) { calls.add("vol:$volumePct") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) {
                calls.add("load:$trackId:$positionMs:muted=$mutedPreBuffer")
            }
        }
        val summary = ConnectQueueWindowItem("q-42", "V", "vid-42", title = "Answer", durationMs = 200_000L)
        val ok = port.loadTrackAtPositionForHandoff(
            trackId = "vid-42",
            summary = summary,
            startPositionMs = 92_000L,
            playWhenReady = true,
        )
        assertTrue(ok)
        assertEquals(listOf("load:vid-42:92000:muted=false"), calls)
    }

    @Test
    fun h5ColdControllerInlineLoadsHandoffPayloadWhenPreBufferMissing() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() { events.add("play") }
            override suspend fun pause() { events.add("pause") }
            override suspend fun playIdempotent(): PlayOutcome {
                events.add("playIdempotent")
                return PlayOutcome.Started
            }
            override suspend fun seekTo(positionMs: Long) { events.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun muteForHandoff(handoffEpoch: Long) { events.add("mute:$handoffEpoch") }
            override suspend fun releaseHandoffMute(expectedEpoch: Long?) { events.add("unmute:$expectedEpoch") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
            override suspend fun loadTrackAtPositionForHandoff(
                trackId: String,
                summary: ConnectQueueWindowItem?,
                startPositionMs: Long,
                playWhenReady: Boolean,
            ): Boolean {
                events.add("coldLoad:$trackId:$startPositionMs:pwr=$playWhenReady")
                return true
            }
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-b")
        runCurrent()

        // Cold hydrate with 1-track DB snapshot, request handoff without warm pre-buffer handle
        coord.hydrateFromRemoteSnapshot(
            activeDeviceId = "dev-a",
            handoffEpoch = 4L,
            trackId = "t42",
            trackTitle = "Answer",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 61_000L,
            durationMs = 200_000L,
            isPlaying = true,
            capturedServerMs = 20_000L,
        )
        coord.requestHandoffToSelf()
        runCurrent()

        assertTrue(events.contains("unmute:5"))
        assertTrue(events.any { it == "playIdempotent" || it == "play" })
        bridge.stop()
    }

    @Test
    fun h6PausedHandoffUnmutesAndParksWithoutPlay() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() { events.add("play") }
            override suspend fun pause() { events.add("pause") }
            override suspend fun playIdempotent(): PlayOutcome {
                events.add("playIdempotent")
                return PlayOutcome.Started
            }
            override suspend fun pauseIdempotent() { events.add("pauseIdempotent") }
            override suspend fun seekTo(positionMs: Long) { events.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun muteForHandoff(handoffEpoch: Long) { events.add("mute:$handoffEpoch") }
            override suspend fun releaseHandoffMute(expectedEpoch: Long?) { events.add("unmute:$expectedEpoch") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-b")
        runCurrent()

        // Device A is paused at 45_000 ms
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 4L,
                        stateSeq = 1L,
                        isPlaying = false,
                        anchorPosMs = 45_000L,
                        anchorServerMs = 20_000L,
                        windowTracks = listOf(ConnectQueueWindowItem("q-1", "V", "vid-1", title = "Paused Song")),
                        currentQueueItemId = "q-1",
                    ),
                ),
            ).jsonObject,
        )
        coord.requestHandoffToSelf()
        runCurrent()

        assertTrue(events.contains("unmute:5"))
        assertTrue(events.contains("pauseIdempotent"))
        assertFalse(events.contains("playIdempotent"))
        bridge.stop()
    }

    @Test
    fun h7AudioFocusDenialRetriesOnceThenFallsBackToPausedUnmuted() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var playAttempts = 0
        val events = mutableListOf<String>()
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
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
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
        val coord = ConnectSessionCoordinator(transport, { 20_000L }, dispatcher = dispatcher)
        val port = object : ConnectPlayerPort {
            override suspend fun play() { events.add("play") }
            override suspend fun pause() { events.add("pause") }
            override suspend fun playIdempotent(): PlayOutcome {
                playAttempts++
                events.add("playAttempt:$playAttempts")
                return PlayOutcome.DeniedAudioFocus
            }
            override suspend fun pauseIdempotent() { events.add("pauseIdempotent") }
            override suspend fun seekTo(positionMs: Long) { events.add("seek:$positionMs") }
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun muteForHandoff(handoffEpoch: Long) { events.add("mute:$handoffEpoch") }
            override suspend fun releaseHandoffMute(expectedEpoch: Long?) { events.add("unmute:$expectedEpoch") }
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        bridge.start("dev-b")
        runCurrent()

        // Use cold state without pre-buffer handle so UnmuteAndPlay calls playWithFocusRetry()
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 4L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 10_000L,
                        anchorServerMs = 20_000L,
                    ),
                ),
            ).jsonObject,
        )
        coord.requestHandoffToSelf()
        advanceTimeBy(300L)
        runCurrent()

        assertEquals(2, playAttempts)
        assertTrue(events.contains("unmute:5"))
        assertTrue(events.contains("pauseIdempotent"))
        assertFalse(coord.state.value.isPlaying)
        bridge.stop()
    }

    @Test
    fun remoteMutationGateResetNeverUnderflowsInFlightUnwind() = runTest {
        var resyncCalls = 0
        val gate = RemoteMutationGate { resyncCalls++ }

        val capturedGen = gate.begin()
        gate.markResyncPending()
        // Simulate bridge.stop() while a guarded mutation is still unwinding
        gate.reset()
        gate.end(capturedGen)

        assertEquals(0, resyncCalls)
        assertFalse(gate.isActive)

        // Fresh generation after restart still drains normally
        gate.runGuarded {
            gate.markResyncPending()
        }
        assertEquals(1, resyncCalls)
    }

    @Test
    fun leaseVisibilityMatrixDrivesConnectQuarantineForEveryLease() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val arbiter = PlaybackCommandArbiter()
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
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 1_000L },
            dispatcher = dispatcher,
        )
        val playerPort = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = rtClient,
            playerPort = playerPort,
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            commandArbiter = arbiter,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        try {
            bridge.start("dev-a")
            runCurrent()

            for (lease in PlaybackLease.entries) {
                // Release any prior lease first.
                val current = arbiter.activeLease.value
                if (current != PlaybackLease.NONE) {
                    val releaseSource = when (current) {
                        PlaybackLease.VAULT_QUARANTINE -> CommandSource.VAULT
                        PlaybackLease.WRAPPED_SOUNDTRACK -> CommandSource.WRAPPED
                        PlaybackLease.LISTEN_TOGETHER_GUEST -> CommandSource.LISTEN_TOGETHER
                        PlaybackLease.CONNECT_REMOTE_CONTROLLER -> CommandSource.CONNECT
                        PlaybackLease.NONE -> CommandSource.SYSTEM_INTERNAL
                    }
                    arbiter.dispatch(CommandEnvelope(releaseSource, PlaybackCommand.ReleaseLease(current)))
                    runCurrent()
                }

                if (lease != PlaybackLease.NONE) {
                    val source = when (lease) {
                        PlaybackLease.VAULT_QUARANTINE -> CommandSource.VAULT
                        PlaybackLease.WRAPPED_SOUNDTRACK -> CommandSource.WRAPPED
                        PlaybackLease.LISTEN_TOGETHER_GUEST -> CommandSource.LISTEN_TOGETHER
                        PlaybackLease.CONNECT_REMOTE_CONTROLLER -> CommandSource.CONNECT
                        PlaybackLease.NONE -> CommandSource.SYSTEM_INTERNAL
                    }
                    arbiter.dispatch(CommandEnvelope(source, PlaybackCommand.AcquireLease(lease)))
                    runCurrent()
                }

                val expectedQuarantined = lease.connectVisibility == ConnectVisibility.QUARANTINED_LOCAL
                val expectedReason = if (expectedQuarantined) lease.name else null
                assertEquals(
                    expectedReason,
                    coord.state.value.quarantineReason,
                    "Unexpected Connect quarantine state for PlaybackLease.$lease",
                )
            }
        } finally {
            bridge.stop()
            rtClient.stop()
        }
    }
}
