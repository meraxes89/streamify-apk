package com.streamify.continuity

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.NowPlayingTrackState
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.bridge.MediaPlayerHandlerConnectPort
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.router.PlaybackGateway
import com.streamify.continuity.router.PlaybackSurfaceRouter
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackGatewayAndWatchdogTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun track(id: String): Track = Track(
        album = null,
        artists = null,
        duration = null,
        durationSeconds = 180,
        isAvailable = true,
        isExplicit = false,
        likeStatus = null,
        thumbnails = null,
        title = "Title $id",
        videoId = id,
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = null,
    )

    private fun windowItem(id: String, idx: Int = 0): ConnectQueueWindowItem {
        var key = com.streamify.continuity.queue.FractionalQueueEngine.keyBetween(null, null)
        repeat(idx) {
            key = com.streamify.continuity.queue.FractionalQueueEngine.keyBetween(key, null)
        }
        return ConnectQueueWindowItem(
            queueItemId = id,
            sortKey = key,
            trackId = id,
            title = "Title $id",
            durationMs = 180_000L,
        )
    }

    private class RecordingTransport : ConnectTransportPort {
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()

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

    private fun fakeRealtimeClient(dispatcher: kotlinx.coroutines.CoroutineDispatcher): SupabaseRealtimeClient {
        val noOpSocket = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                override suspend fun sendText(text: String) = Unit
                override suspend fun receiveTextOrNull(): String? = null
                override suspend fun close(reason: String) = Unit
            }
        }
        return SupabaseRealtimeClient(
            socketFactory = noOpSocket,
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
    }

    private class LocalHandlerRecorder {
        val controlState = MutableStateFlow(
            ControlState(
                isPlaying = false,
                isShuffle = false,
                repeatState = RepeatState.None,
                isLiked = false,
                isNextAvailable = false,
                isPreviousAvailable = false,
                isCrossfading = false,
                volume = 1f,
            ),
        )
        val nowPlayingState = MutableStateFlow(NowPlayingTrackState.initial())
        val simpleMediaState = MutableStateFlow<SimpleMediaState>(SimpleMediaState.Initial)
        val calls = mutableListOf<String>()
        var lastQueueData: QueueData.Data? = null
        var lastPlayIndex: Int? = null
        val playNextIds = mutableListOf<String>()
        val loadMoreIds = mutableListOf<String>()

        @Suppress("UNCHECKED_CAST")
        val player: MediaPlayerInterface = Proxy.newProxyInstance(
            MediaPlayerInterface::class.java.classLoader,
            arrayOf(MediaPlayerInterface::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> PlayerConstants.STATE_READY
                "getBufferedPosition" -> 0L
                else -> null
            }
        } as MediaPlayerInterface

        @Suppress("UNCHECKED_CAST")
        val handler: MediaPlayerHandler = Proxy.newProxyInstance(
            MediaPlayerHandler::class.java.classLoader,
            arrayOf(MediaPlayerHandler::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlayer" -> player
                "getControlState" -> controlState
                "getNowPlayingState" -> nowPlayingState
                "getSimpleMediaState" -> simpleMediaState
                "getPlayerDuration" -> 180_000L
                "getProgress" -> 0L
                "reset" -> {
                    calls.add("reset")
                    null
                }
                "setQueueData" -> {
                    calls.add("setQueueData")
                    lastQueueData = args?.getOrNull(0) as? QueueData.Data
                    null
                }
                "loadMediaItem" -> {
                    calls.add("loadMediaItem")
                    null
                }
                "playNext" -> {
                    calls.add("playNext")
                    (args?.getOrNull(0) as? Track)?.let { playNextIds.add(it.videoId) }
                    null
                }
                "loadMoreCatalog" -> {
                    calls.add("loadMoreCatalog")
                    @Suppress("UNCHECKED_CAST")
                    (args?.getOrNull(0) as? List<Track>)?.forEach { loadMoreIds.add(it.videoId) }
                    null
                }
                "playMediaItemInMediaSource" -> {
                    calls.add("playMediaItemInMediaSource")
                    lastPlayIndex = args?.getOrNull(0) as? Int
                    null
                }
                "clearMediaItems" -> {
                    calls.add("clearMediaItems")
                    null
                }
                "addMediaItemList" -> {
                    calls.add("addMediaItemList")
                    null
                }
                "shufflePlaylist" -> {
                    calls.add("shufflePlaylist")
                    null
                }
                else -> null
            }
        } as MediaPlayerHandler
    }

    private fun decodeCommands(transport: RecordingTransport): List<ConnectCommand> =
        transport.broadcasts
            .filter { it.first == "connect_cmd" }
            .map { json.decodeFromString<ConnectCommand>(it.second.toString()) }

    @Test
    fun asymmetric_window_slices_10_behind_and_39_ahead_and_clamps_bounds() {
        val tracks = (0 until 120).map { windowItem("t$it", it) }

        val middle = PlaybackSurfaceRouter.sliceAsymmetricWindow(tracks, "t30")
        assertEquals(50, middle.size)
        assertEquals("t20", middle.first().trackId)
        assertEquals("t69", middle.last().trackId)

        val nearStart = PlaybackSurfaceRouter.sliceAsymmetricWindow(tracks, "t3")
        assertEquals(50, nearStart.size)
        assertEquals("t0", nearStart.first().trackId)
        assertEquals("t49", nearStart.last().trackId)

        val nearEnd = PlaybackSurfaceRouter.sliceAsymmetricWindow(tracks, "t115")
        assertEquals(50, nearEnd.size)
        assertEquals("t70", nearEnd.first().trackId)
        assertEquals("t119", nearEnd.last().trackId)
    }

    @Test
    fun gateway_routes_queue_and_track_commands_remotely_when_controller_without_local_audio() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        coordinator.hydrateFromRemoteSnapshot(
            activeDeviceId = "phone-1",
            handoffEpoch = 5L,
            trackId = "t0",
            trackTitle = "Track t0",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 1_000L,
            durationMs = 180_000L,
            isPlaying = true,
            capturedServerMs = 10_000L,
        )
        assertEquals(ConnectRole.CONTROLLER, coordinator.state.value.role)

        val recorder = LocalHandlerRecorder()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        runCurrent()

        val gateway = PlaybackGateway(recorder.handler, router)

        val bigPlaylist = (0 until 100).map { track("t$it") }
        gateway.setQueueData(
            QueueData.Data(
                listTracks = ArrayList(bigPlaylist),
                firstPlayedTrack = bigPlaylist[30],
                playlistId = "pl-123",
                playlistType = PlaylistType.PLAYLIST,
            ),
        )
        gateway.loadMediaItem(bigPlaylist[30], "PLAYLIST_CLICK", index = 30)
        gateway.playNext(track("next-1"))
        gateway.addToQueue(listOf(track("end-1")))
        gateway.playMediaItemInMediaSource(1)

        // Local player must never be touched while CONTROLLER.
        assertTrue(recorder.calls.isEmpty(), "Expected no local handler calls, got ${recorder.calls}")

        val cmds = decodeCommands(transport)
        assertEquals(4, cmds.size)

        assertEquals(ConnectCommandType.SET_QUEUE, cmds[0].type)
        assertEquals("t30", cmds[0].trackId)
        assertEquals("PLAYLIST", cmds[0].sourceContext)
        assertEquals("pl-123", cmds[0].sourceId)
        assertEquals(50, cmds[0].items.size)
        assertEquals("t20", cmds[0].items.first().trackId)

        assertEquals(ConnectCommandType.QUEUE_INSERT, cmds[1].type)
        assertEquals(PlaybackSurfaceRouter.QUEUE_INSERT_NEXT_MARKER, cmds[1].sortKey)
        assertEquals(listOf("next-1"), cmds[1].items.map { it.trackId })

        assertEquals(ConnectCommandType.QUEUE_INSERT, cmds[2].type)
        assertEquals(null, cmds[2].sortKey)
        assertEquals(listOf("end-1"), cmds[2].items.map { it.trackId })

        assertEquals(ConnectCommandType.PLAY_TRACK, cmds[3].type)
        assertEquals("t21", cmds[3].trackId)

        router.close()
    }

    @Test
    fun gateway_delegates_to_local_handler_when_dormant_or_idle() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        assertEquals(ConnectRole.IDLE, coordinator.state.value.role)

        val recorder = LocalHandlerRecorder()
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = object : ConnectPlayerPort {
                override suspend fun play() = Unit
                override suspend fun pause() = Unit
                override suspend fun seekTo(positionMs: Long) = Unit
                override suspend fun skipNext() = Unit
                override suspend fun skipPrev() = Unit
                override suspend fun setVolumePercent(volumePct: Int) = Unit
                override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
            },
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        runCurrent()

        val gateway = PlaybackGateway(recorder.handler, router)
        val t = track("local-1")
        gateway.setQueueData(QueueData.Data(listTracks = arrayListOf(t), firstPlayedTrack = t))
        gateway.loadMediaItem(t, "SONG_CLICK")

        assertEquals(listOf("reset", "setQueueData", "loadMediaItem"), recorder.calls)
        assertTrue(decodeCommands(transport).isEmpty())

        router.close()
    }

    @Test
    fun controller_watchdog_pauses_local_and_forwards_play_when_remote_is_paused() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )

        val recorder = LocalHandlerRecorder()
        var pauseCalls = 0
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() {
                pauseCalls++
                recorder.controlState.value = recorder.controlState.value.copy(isPlaying = false)
            }
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
            hardwareDebounceMs = 0L,
        )
        try {
            bridge.start("tab-1")
            coordinator.hydrateFromRemoteSnapshot(
                activeDeviceId = "phone-1",
                handoffEpoch = 5L,
                trackId = "t0",
                trackTitle = "Track t0",
                artistName = "Artist",
                artworkUrl = null,
                positionMs = 1_000L,
                durationMs = 180_000L,
                isPlaying = false,
                capturedServerMs = 10_000L,
            )
            runCurrent()

            // Simulate spurious local Bluetooth MEDIA_PLAY while role == CONTROLLER.
            recorder.controlState.value = recorder.controlState.value.copy(isPlaying = true)
            runCurrent()
            testScheduler.advanceTimeBy(100L)
            runCurrent()

            assertEquals(1, pauseCalls)
            val cmds = decodeCommands(transport)
            assertEquals(listOf(ConnectCommandType.PLAY), cmds.map { it.type })
        } finally {
            bridge.stop()
            rt.stop()
        }
    }

    @Test
    fun speaker_port_honors_set_queue_track_id_and_queue_insert_next_marker() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val recorder = LocalHandlerRecorder()
        val port = MediaPlayerHandlerConnectPort(recorder.handler, portScope = kotlinx.coroutines.CoroutineScope(dispatcher))

        port.applyQueueCommand(
            ConnectCommand(
                cmdId = "c1",
                controllerDeviceId = "tab-1",
                targetDeviceId = "phone-1",
                expectedEpoch = 1L,
                cmdSeq = 1L,
                type = ConnectCommandType.SET_QUEUE,
                trackId = "t2",
                sourceId = "pl-1",
                items = listOf(windowItem("t0", 0), windowItem("t1", 1), windowItem("t2", 2)),
            ),
        )
        assertEquals(2, recorder.lastPlayIndex)
        assertEquals("pl-1", recorder.lastQueueData?.playlistId)

        port.applyQueueCommand(
            ConnectCommand(
                cmdId = "c2",
                controllerDeviceId = "tab-1",
                targetDeviceId = "phone-1",
                expectedEpoch = 1L,
                cmdSeq = 2L,
                type = ConnectCommandType.QUEUE_INSERT,
                sortKey = PlaybackSurfaceRouter.QUEUE_INSERT_NEXT_MARKER,
                items = listOf(windowItem("n1"), windowItem("n2")),
            ),
        )
        assertEquals(listOf("n2", "n1"), recorder.playNextIds)

        port.applyQueueCommand(
            ConnectCommand(
                cmdId = "c3",
                controllerDeviceId = "tab-1",
                targetDeviceId = "phone-1",
                expectedEpoch = 1L,
                cmdSeq = 3L,
                type = ConnectCommandType.QUEUE_INSERT,
                items = listOf(windowItem("e1")),
            ),
        )
        assertEquals(listOf("e1"), recorder.loadMoreIds)
    }

    @Test
    fun gatewaySetQueuePreservesOrderForElevenPlusTracksAndDuplicateVideoIds() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        coordinator.hydrateFromRemoteSnapshot(
            activeDeviceId = "phone-1",
            handoffEpoch = 5L,
            trackId = "v_0",
            trackTitle = "Track v_0",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 0L,
            durationMs = 180_000L,
            isPlaying = true,
            capturedServerMs = 10_000L,
        )

        val recorder = LocalHandlerRecorder()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        val gateway = PlaybackGateway(recorder.handler, router)
        try {
            runCurrent()
            // 15 tracks including duplicate "v_1" at index 1 and index 12
            val tracks = ArrayList((0 until 15).map { i -> track(if (i == 12) "v_1" else "v_$i") })
            gateway.setQueueData(
                QueueData.Data(
                    listTracks = tracks,
                    firstPlayedTrack = tracks.first(),
                    playlistId = "PL_DUP",
                    playlistName = "Dup",
                    playlistType = PlaylistType.PLAYLIST,
                    continuation = null,
                ),
            )
            gateway.loadMediaItem(tracks.first(), "PLAYLIST_CLICK", index = 0)
            runCurrent()

            val setQueueCmd = decodeCommands(transport).first { it.type == ConnectCommandType.SET_QUEUE }
            val engine = com.streamify.continuity.queue.FractionalQueueEngine()
            engine.replaceAll(setQueueCmd.items)
            val ordered = engine.orderedItems()
            assertEquals(15, ordered.size)
            assertEquals(tracks.map { it.videoId }, ordered.map { it.trackId })
            assertEquals(15, ordered.map { it.queueItemId }.toSet().size)
        } finally {
            router.close()
            bridge.stop()
            rt.stop()
        }
    }

    @Test
    fun gatewayFallsBackLocallyWhenRoleFlipsAfterSetQueueData() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        coordinator.hydrateFromRemoteSnapshot(
            activeDeviceId = "phone-1",
            handoffEpoch = 5L,
            trackId = "v_0",
            trackTitle = "Track v_0",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 0L,
            durationMs = 180_000L,
            isPlaying = true,
            capturedServerMs = 10_000L,
        )

        val recorder = LocalHandlerRecorder()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        val gateway = PlaybackGateway(recorder.handler, router)
        try {
            val tracks = ArrayList(listOf(track("a"), track("b")))
            gateway.setQueueData(
                QueueData.Data(
                    listTracks = tracks,
                    firstPlayedTrack = tracks.first(),
                    playlistId = "PL_FLIP",
                    playlistName = "Flip",
                    playlistType = PlaylistType.PLAYLIST,
                    continuation = null,
                ),
            )
            // Role flips away from CONTROLLER before loadMediaItem fires
            bridge.stop()
            gateway.loadMediaItem(tracks.first(), "PLAYLIST_CLICK", index = 0)
            assertTrue("loadMediaItem" in recorder.calls)
            assertEquals("PL_FLIP", recorder.lastQueueData?.playlistId)
        } finally {
            router.close()
            bridge.stop()
            rt.stop()
        }
    }

    @Test
    fun gatewayRoutesQueueMoveAndDeleteWhenControllerAndResetsOnStop() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        coordinator.hydrateFromRemoteSnapshot(
            activeDeviceId = "phone-1",
            handoffEpoch = 5L,
            trackId = "t0",
            trackTitle = "Track t0",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 0L,
            durationMs = 180_000L,
            isPlaying = true,
            capturedServerMs = 10_000L,
        )

        val recorder = LocalHandlerRecorder()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = fakeRealtimeClient(dispatcher)
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("android", "Tablet", "15", "arm64", "prod"),
            mediaPlayerHandler = recorder.handler,
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        val gateway = PlaybackGateway(recorder.handler, router)
        try {
            runCurrent()
            val tracks = ArrayList(listOf(track("t0"), track("t1"), track("t2")))
            gateway.setQueueData(
                QueueData.Data(
                    listTracks = tracks,
                    firstPlayedTrack = tracks.first(),
                    playlistId = "PL_Q",
                    playlistName = "Q",
                    playlistType = PlaylistType.PLAYLIST,
                    continuation = null,
                ),
            )
            gateway.loadMediaItem(tracks.first(), "PLAYLIST_CLICK", index = 0)
            runCurrent()

            gateway.moveItemUp(2)
            gateway.removeMediaItem(1)
            val cmds = decodeCommands(transport)
            assertTrue(cmds.any { it.type == ConnectCommandType.QUEUE_MOVE && it.trackId == "t2" })
            assertTrue(cmds.any { it.type == ConnectCommandType.QUEUE_DELETE && it.trackId == "t1" })

            bridge.stop()
            assertEquals(ConnectRole.IDLE, bridge.coordinator.state.value.role)
            runCurrent()
            assertEquals(false, router.state.value.isRemoteControlling)
        } finally {
            router.close()
            bridge.stop()
            rt.stop()
        }
    }

    @Test
    fun gateway_tracks_staged_queue_epoch_and_clears_after_load() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = RecordingTransport()
        val coordinator = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coordinator.initialize("tab-1")
        coordinator.hydrateFromRemoteSnapshot(
            activeDeviceId = "phone-1",
            handoffEpoch = 5L,
            trackId = "t0",
            trackTitle = "Track t0",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 1_000L,
            durationMs = 180_000L,
            isPlaying = true,
            capturedServerMs = 10_000L,
        )
        val recorder = LocalHandlerRecorder()
        val port = object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        val rt = SupabaseRealtimeClient(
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
        val bridge = ConnectPlaybackBridge(
            coordinator = coordinator,
            realtimeClient = rt,
            playerPort = port,
            deviceInfo = PlatformDeviceInfo("desktop", "Desktop", "macOS", "arm64", "prod"),
            dispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val router = PlaybackSurfaceRouter(
            bridge = bridge,
            realtimeClient = rt,
            nowLocalMs = { 10_000L },
            dispatcher = dispatcher,
        )
        val gateway = PlaybackGateway(recorder.handler, router)
        try {
            val tracks = ArrayList(listOf(track("t0"), track("t1")))
            gateway.setQueueData(
                QueueData.Data(
                    listTracks = tracks,
                    firstPlayedTrack = tracks.first(),
                    playlistId = "PL_EPOCH",
                    playlistName = "Epoch",
                    playlistType = PlaylistType.PLAYLIST,
                    continuation = null,
                ),
            )
            assertEquals(5L, gateway.state.value.pendingQueue?.handoffEpoch)
            assertEquals("phone-1", gateway.state.value.pendingQueue?.activeDeviceId)

            // Flip remote handoff epoch to 6 before loadMediaItem; staged queue at epoch 5 must not be sent as SET_QUEUE.
            coordinator.hydrateFromRemoteSnapshot(
                activeDeviceId = "phone-2",
                handoffEpoch = 6L,
                trackId = "t9",
                trackTitle = "Track t9",
                artistName = "Artist",
                artworkUrl = null,
                positionMs = 0L,
                durationMs = 180_000L,
                isPlaying = true,
                capturedServerMs = 10_500L,
            )
            gateway.loadMediaItem(track("t1"), "PLAYLIST_CLICK", index = 1)
            runCurrent()

            assertEquals(null, gateway.state.value.pendingQueue)
            val cmds = decodeCommands(transport)
            assertTrue(cmds.none { it.type == ConnectCommandType.SET_QUEUE })
            assertTrue(cmds.any { it.type == ConnectCommandType.PLAY_TRACK && it.trackId == "t1" })
            assertTrue(recorder.calls.isEmpty())
        } finally {
            router.close()
            bridge.stop()
            rt.stop()
        }
    }
}
