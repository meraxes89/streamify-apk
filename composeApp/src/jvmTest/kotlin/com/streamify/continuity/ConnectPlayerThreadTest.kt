package com.streamify.continuity

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.NowPlayingTrackState
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.bridge.MediaPlayerHandlerConnectPort
import com.streamify.supabase.PlatformDeviceInfo
import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Regression pin for the 2026-12-16 crash (Vivo, Android 16):
 * `IllegalStateException: Player is accessed on the wrong thread` from
 * `ExoPlayer.getDuration()` on a `DefaultDispatcher-worker` thread.
 *
 * The S29 bridge scope runs on Dispatchers.Default, but its player-observer
 * jobs read [MediaPlayerHandler.getPlayerDuration] / `player.volume` and its
 * effects seek/volume the player — all confined to the player application
 * thread (Main). Those jobs must run on `mainDispatcher`, and
 * [MediaPlayerHandlerConnectPort] must dispatch seek/volume/load to its own
 * Main scope like its play/pause/skip already did.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectPlayerThreadTest {
    private val durationReadThreads = CopyOnWriteArrayList<String>()
    private val seekThreads = CopyOnWriteArrayList<String>()
    private val volumeThreads = CopyOnWriteArrayList<String>()

    private val controlState = MutableStateFlow(
        ControlState(
            isPlaying = false,
            isShuffle = false,
            repeatState = RepeatState.None,
            isLiked = false,
            isNextAvailable = false,
            isPreviousAvailable = false,
            isCrossfading = false,
            volume = 0.8f,
        ),
    )
    private val nowPlayingState = MutableStateFlow(NowPlayingTrackState.initial())
    private val simpleMediaState = MutableStateFlow<SimpleMediaState>(SimpleMediaState.Initial)

    @Suppress("UNCHECKED_CAST")
    private fun playerProxy(): MediaPlayerInterface = Proxy.newProxyInstance(
        MediaPlayerInterface::class.java.classLoader,
        arrayOf(MediaPlayerInterface::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getVolume" -> 0.8f
            "getPlaybackState" -> PlayerConstants.STATE_READY
            "getBufferedPosition" -> 0L
            "setVolume" -> {
                volumeThreads.add(Thread.currentThread().name)
                null
            }
            "seekTo" -> {
                seekThreads.add(Thread.currentThread().name)
                null
            }
            else -> null
        }
    } as MediaPlayerInterface

    @Suppress("UNCHECKED_CAST")
    private fun handlerProxy(): MediaPlayerHandler = Proxy.newProxyInstance(
        MediaPlayerHandler::class.java.classLoader,
        arrayOf(MediaPlayerHandler::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getPlayer" -> playerProxy()
            "getControlState" -> controlState
            "getNowPlayingState" -> nowPlayingState
            "getSimpleMediaState" -> simpleMediaState
            "getPlayerDuration" -> {
                durationReadThreads.add(Thread.currentThread().name)
                180_000L
            }
            "getProgress" -> 5_000L
            else -> null
        }
    } as MediaPlayerHandler

    private fun fakeTransport() = object : ConnectTransportPort {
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

    private fun fakeRealtime(dispatcher: kotlinx.coroutines.CoroutineDispatcher) = SupabaseRealtimeClient(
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

    // Pumps the test scheduler (mainDispatcher work) while real Default threads
    // progress the bridge scope, until [condition] holds or the deadline passes.
    private fun kotlinx.coroutines.test.TestScope.pumpUntil(label: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            if (condition()) return
            Thread.sleep(5L)
        }
        fail("Timed out waiting for: $label")
    }

    private fun noopPort() = object : ConnectPlayerPort {
        override suspend fun play() = Unit

        override suspend fun pause() = Unit

        override suspend fun seekTo(positionMs: Long) = Unit

        override suspend fun skipNext() = Unit

        override suspend fun skipPrev() = Unit

        override suspend fun setVolumePercent(volumePct: Int) = Unit

        override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
    }

    @Test
    fun bridgeReadsPlayerDurationOnMainDispatcherNotDefault() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val coord = ConnectSessionCoordinator(
            transport = fakeTransport(),
            nowServerMs = { 1_000L },
            dispatcher = mainDispatcher,
        )
        val bridge = ConnectPlaybackBridge(
            coordinator = coord,
            realtimeClient = fakeRealtime(mainDispatcher),
            playerPort = noopPort(),
            deviceInfo = PlatformDeviceInfo("android", "Pixel", "15", "arm64", "prod"),
            mediaPlayerHandler = handlerProxy(),
            hardwareDebounceMs = 0L,
            // Production scope is Dispatchers.Default; main is the test dispatcher.
            dispatcher = Dispatchers.Default,
            mainDispatcher = mainDispatcher,
        )
        bridge.start("dev-a")
        runCurrent()

        // Track change promotes this device to ACTIVE_SPEAKER (job 4b on main).
        nowPlayingState.value = NowPlayingTrackState(
            mediaItem = GenericMediaItem.EMPTY,
            track = null,
            songEntity = SongEntity(
                videoId = "vid-1",
                duration = "3:00",
                durationSeconds = 180,
                isAvailable = true,
                isExplicit = false,
                likeStatus = "",
                title = "Song One",
                videoType = "song",
                category = null,
                resultType = null,
                artistName = listOf("Artist One"),
            ),
        )
        pumpUntil("ACTIVE_SPEAKER promotion") { coord.state.value.role == ConnectRole.ACTIVE_SPEAKER }

        // Play toggle: job 4a now reads position/duration/volume as ACTIVE_SPEAKER.
        controlState.value = controlState.value.copy(isPlaying = true)
        pumpUntil("duration read") { durationReadThreads.isNotEmpty() }
        runCurrent()

        assertTrue(
            durationReadThreads.none { it.startsWith("DefaultDispatcher") },
            "getPlayerDuration() must not run on Dispatchers.Default, ran on: $durationReadThreads",
        )
        assertEquals(180_000L, coord.state.value.durationMs)
        bridge.stop()
    }

    @Test
    fun connectPortSeekAndVolumeRunOnPortScopeNotCallerThread() {
        val callerThread = Thread.currentThread().name
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val port = MediaPlayerHandlerConnectPort(
                handlerProxy(),
                CoroutineScope(SupervisorJob() + mainDispatcher),
            )

            // Effects arrive off-main in production (bridge Default scope).
            val job = launch(Dispatchers.Default) {
                port.seekTo(1_234L)
                port.setVolumePercent(50)
            }
            pumpUntil("port seek and volume") { job.isCompleted }

            // Dispatchers rename the executing thread ("Test worker @coroutine#…"), so
            // compare thread families: port-scope execution must not be on Default.
            assertEquals(1, seekThreads.size)
            assertEquals(1, volumeThreads.size)
            assertTrue(seekThreads.single().startsWith(callerThread), "seek ran on ${seekThreads.single()}")
            assertTrue(volumeThreads.single().startsWith(callerThread), "volume ran on ${volumeThreads.single()}")
        }
    }
}
