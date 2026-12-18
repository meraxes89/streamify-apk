package com.maxrave.simpmusic.ui.widget

import android.content.Context
import com.maxrave.domain.mediaservice.roles.PlaybackStateReader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Position-free render key projecting only the fields actually rendered by
 * [TurntableWidget] and [PlaylistsWidget] so playback position ticks never
 * trigger Glance IPC storms.
 */
data class WidgetPlaybackKey(
    val mediaId: String?,
    val title: String?,
    val artist: String?,
    val artworkUri: String?,
    val isPlaying: Boolean,
)

/** Track-only subset so [ListeningInsightsWidget] ignores play/pause toggles. */
data class WidgetTrackKey(
    val mediaId: String?,
    val title: String?,
    val artist: String?,
    val artworkUri: String?,
)

/**
 * Pure-Kotlin single-collector coordinator shared across all three Glance widgets.
 *
 * Guarantees at most one upstream collector regardless of how many times
 * `provideGlance()` runs, isolates widget refresh faults with per-widget
 * `runCatching`, and optionally coalesces rapid bursts via [throttleMs].
 */
class WidgetBridgeCoordinator(
    private val scope: CoroutineScope,
    private val playbackKeys: Flow<WidgetPlaybackKey>,
    private val onTurntableUpdate: suspend () -> Unit,
    private val onPlaylistsUpdate: suspend () -> Unit,
    private val onInsightsUpdate: suspend () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val throttleMs: Long = DEFAULT_THROTTLE_MS,
) {
    private val started = AtomicBoolean(false)

    fun ensureStarted(): Boolean {
        if (!started.compareAndSet(false, true)) return false
        scope.launch(ioDispatcher) {
            var lastTrackKey: WidgetTrackKey? = null
            playbackKeys
                .distinctUntilChanged()
                .conflate()
                .collect { key ->
                    val trackKey = WidgetTrackKey(key.mediaId, key.title, key.artist, key.artworkUri)
                    runCatching { onTurntableUpdate() }
                    runCatching { onPlaylistsUpdate() }
                    if (trackKey != lastTrackKey) {
                        lastTrackKey = trackKey
                        runCatching { onInsightsUpdate() }
                    }
                    if (throttleMs > 0L) {
                        delay(throttleMs)
                    }
                }
        }
        return true
    }

    companion object {
        const val DEFAULT_THROTTLE_MS = 150L
    }
}

/**
 * Process-scoped Android bridge wiring [PlaybackStateReader] state to all three
 * Glance widgets using `applicationContext` (never capturing a transient widget Context).
 */
class WidgetStateBridge(
    applicationContext: Context,
    stateReader: PlaybackStateReader,
    processScope: CoroutineScope,
) {
    private val appContext = applicationContext.applicationContext
    private val coordinator =
        WidgetBridgeCoordinator(
            scope = processScope,
            playbackKeys =
                combine(
                    stateReader.controlState,
                    stateReader.nowPlaying,
                ) { control, mediaItem ->
                    WidgetPlaybackKey(
                        mediaId = mediaItem?.mediaId,
                        title = mediaItem?.metadata?.title,
                        artist = mediaItem?.metadata?.artist,
                        artworkUri = mediaItem?.metadata?.artworkUri,
                        isPlaying = control.isPlaying,
                    )
                },
            onTurntableUpdate = { TurntableWidget().updateWidget(appContext) },
            onPlaylistsUpdate = { PlaylistsWidget().updateWidget(appContext) },
            onInsightsUpdate = { ListeningInsightsWidget().refresh(appContext) },
        )

    fun ensureStarted(): Boolean = coordinator.ensureStarted()
}
