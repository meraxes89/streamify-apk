package com.streamify.continuity.di

import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.streamify.continuity.ConnectSessionCoordinator
import com.streamify.continuity.ConnectTransportPort
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.bridge.ConnectPlayerPort
import com.streamify.continuity.bridge.MediaPlayerHandlerConnectPort
import com.streamify.continuity.bridge.SupabaseConnectTransport
import com.streamify.continuity.router.PlaybackGateway
import com.streamify.continuity.router.PlaybackSurfaceRouter
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.resolvePlatformDeviceInfo
import org.koin.dsl.module
import kotlin.time.Clock

val continuityModule = module {
    single<ConnectTransportPort> {
        SupabaseConnectTransport(
            realtimeClient = get(),
            presenceClient = get(),
            deviceInfo = resolvePlatformDeviceInfo(),
        )
    }

    single {
        val rt = get<SupabaseRealtimeClient>()
        ConnectSessionCoordinator(
            transport = get(),
            nowServerMs = { rt.clockFilter.currentServerTimeMs(Clock.System.now().toEpochMilliseconds()) },
        )
    }

    single<ConnectPlayerPort?> {
        getOrNull<MediaPlayerHandler>()?.let {
            MediaPlayerHandlerConnectPort(
                handler = it,
                commandArbiter = getOrNull(),
            )
        }
    }

    single {
        val port = getOrNull<ConnectPlayerPort>() ?: object : ConnectPlayerPort {
            override suspend fun play() = Unit
            override suspend fun pause() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun skipNext() = Unit
            override suspend fun skipPrev() = Unit
            override suspend fun setVolumePercent(volumePct: Int) = Unit
            override suspend fun loadTrackAndPlay(trackId: String, positionMs: Long, mutedPreBuffer: Boolean) = Unit
        }
        ConnectPlaybackBridge(
            coordinator = get(),
            realtimeClient = get(),
            playerPort = port,
            deviceInfo = resolvePlatformDeviceInfo(),
            originGate = getOrNull(),
            listenTogetherRepository = getOrNull(),
            mediaPlayerHandler = getOrNull(),
            rpcExecutor = getOrNull(),
            presenceClient = getOrNull(),
            commandArbiter = getOrNull(),
        )
    }

    single {
        PlaybackSurfaceRouter(
            bridge = get(),
            realtimeClient = get(),
        )
    }

    single<PlaybackGateway?> {
        getOrNull<MediaPlayerHandler>()?.let { handler ->
            PlaybackGateway(
                localHandler = handler,
                surfaceRouter = get(),
            )
        }
    }
}
