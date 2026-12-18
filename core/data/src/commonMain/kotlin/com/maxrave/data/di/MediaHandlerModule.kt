package com.maxrave.data.di

import com.maxrave.common.Config
import com.maxrave.data.mediaservice.ArbiterPlaybackFacade
import com.maxrave.data.mediaservice.createMediaServiceHandler
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.roles.AudioEffectsController
import com.maxrave.domain.mediaservice.roles.MutablePlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackStateReader
import com.maxrave.domain.mediaservice.roles.QueueController
import com.maxrave.domain.mediaservice.roles.TransportController
import kotlinx.coroutines.CoroutineScope
import org.koin.core.qualifier.named
import org.koin.dsl.module

val mediaHandlerModule =
    module {
        single<MediaPlayerHandler> {
            createMediaServiceHandler(
                dataStoreManager = get(),
                songRepository = get(),
                streamRepository = get(),
                localPlaylistRepository = get(),
                analyticsRepository = get(),
                discordRepository = get(),
                coroutineScope = get<CoroutineScope>(named(Config.PROCESS_SCOPE)),
            )
        }

        single<PlaybackCommandArbiter> {
            PlaybackCommandArbiter()
        }

        single<PlaybackEventBus> {
            MutablePlaybackEventBus()
        }

        single<ArbiterPlaybackFacade> {
            ArbiterPlaybackFacade(
                delegate = get(),
                arbiter = get(),
                scope = get<CoroutineScope>(named(Config.PROCESS_SCOPE)),
                eventBus = get(),
            )
        }

        single<PlaybackStateReader> { get<ArbiterPlaybackFacade>() }
        single<TransportController> { get<ArbiterPlaybackFacade>() }
        single<QueueController> { get<ArbiterPlaybackFacade>() }
        single<AudioEffectsController> { get<ArbiterPlaybackFacade>() }
    }