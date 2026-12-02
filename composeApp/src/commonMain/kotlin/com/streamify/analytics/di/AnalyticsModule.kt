package com.streamify.analytics.di

import com.streamify.analytics.AnalyticsInvalidationBus
import com.streamify.analytics.PendingPlaybackWalStore
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.analytics.SegmentPendingPlaybackWalStore
import com.streamify.analytics.StreamifyTelemetryMultiplexer
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.dsl.module

val analyticsModule = module {
    single { AnalyticsInvalidationBus() }

    single<PendingPlaybackWalStore> {
        SegmentPendingPlaybackWalStore(
            segmentWriter = createPlatformBrainSegmentWriter(),
        )
    }

    single {
        PlaybackAnalyticsRecorder(
            analyticsRepository = get(),
            songRepository = get(),
            dataStoreManager = get(),
            invalidationBus = get(),
            walStore = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    single {
        StreamifyTelemetryMultiplexer(
            analyticsRecorder = get(),
        )
    }
}
