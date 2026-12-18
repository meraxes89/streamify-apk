package com.maxrave.media3.session

import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Immutable snapshot of crossfade/video playback settings mirrored in memory. */
data class CrossfadePreferencesSnapshot(
    val crossfadeEnabled: Boolean = false,
    val crossfadeDurationMs: Int = 0,
    val djCrossfadeEnabled: Boolean = false,
    val watchVideoEnabled: Boolean = false,
    val skipCrossfadeInAlbum: Boolean = false,
)

/**
 * Non-blocking, process-scoped in-memory mirror of hot playback preferences.
 *
 * Defaults safely (`killServiceOnExit = true`) until the asynchronous collection completes
 * so lifecycle teardown paths (`onTaskRemoved` / `onDestroy`) never block the Main Looper
 * on DataStore I/O.
 */
class PlaybackPreferencesCache(
    killServiceOnExitFlow: Flow<String>,
    crossfadeEnabledFlow: Flow<String>,
    crossfadeDurationMsFlow: Flow<Int>,
    crossfadeDjModeFlow: Flow<String>,
    watchVideoInsteadOfPlayingAudioFlow: Flow<String>,
    crossfadeSkipAlbumFlow: Flow<String>,
    scope: CoroutineScope,
    collectionDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialKillServiceOnExit: Boolean = true,
    initialCrossfade: CrossfadePreferencesSnapshot = CrossfadePreferencesSnapshot(),
    normalizeVolumeFlow: Flow<String> = emptyFlow(),
    endlessQueueFlow: Flow<String> = emptyFlow(),
    initialNormalizeVolume: Boolean = false,
    initialEndlessQueue: Boolean = false,
) {
    @Volatile
    private var _killServiceOnExitVolatile: Boolean = initialKillServiceOnExit

    private val _killServiceOnExitState = MutableStateFlow(initialKillServiceOnExit)
    val killServiceOnExitState: StateFlow<Boolean> = _killServiceOnExitState.asStateFlow()

    val killServiceOnExit: Boolean
        get() = _killServiceOnExitVolatile

    @Volatile
    private var _normalizeVolumeVolatile: Boolean = initialNormalizeVolume

    private val _normalizeVolumeState = MutableStateFlow(initialNormalizeVolume)
    val normalizeVolumeState: StateFlow<Boolean> = _normalizeVolumeState.asStateFlow()

    val normalizeVolume: Boolean
        get() = _normalizeVolumeVolatile

    @Volatile
    private var _endlessQueueVolatile: Boolean = initialEndlessQueue

    private val _endlessQueueState = MutableStateFlow(initialEndlessQueue)
    val endlessQueueState: StateFlow<Boolean> = _endlessQueueState.asStateFlow()

    val endlessQueue: Boolean
        get() = _endlessQueueVolatile

    @Volatile
    private var _crossfadeVolatile: CrossfadePreferencesSnapshot = initialCrossfade

    private val _crossfadeState = MutableStateFlow(initialCrossfade)
    val crossfadeState: StateFlow<CrossfadePreferencesSnapshot> = _crossfadeState.asStateFlow()

    val crossfade: CrossfadePreferencesSnapshot
        get() = _crossfadeVolatile

    init {
        scope.launch {
            killServiceOnExitFlow
                .distinctUntilChanged()
                .flowOn(collectionDispatcher)
                .collect { raw ->
                    val enabled = raw == DataStoreManager.TRUE
                    _killServiceOnExitVolatile = enabled
                    _killServiceOnExitState.value = enabled
                }
        }
        scope.launch {
            combine(
                crossfadeEnabledFlow,
                crossfadeDurationMsFlow,
                crossfadeDjModeFlow,
                watchVideoInsteadOfPlayingAudioFlow,
                crossfadeSkipAlbumFlow,
            ) { enabled, duration, djMode, watchVideo, skipAlbum ->
                CrossfadePreferencesSnapshot(
                    crossfadeEnabled = enabled == DataStoreManager.TRUE,
                    crossfadeDurationMs = duration,
                    djCrossfadeEnabled = djMode == DataStoreManager.TRUE,
                    watchVideoEnabled = watchVideo == DataStoreManager.TRUE,
                    skipCrossfadeInAlbum = skipAlbum == DataStoreManager.TRUE,
                )
            }.distinctUntilChanged()
                .flowOn(collectionDispatcher)
                .collect { snapshot ->
                    _crossfadeVolatile = snapshot
                    _crossfadeState.value = snapshot
                }
        }
        scope.launch {
            normalizeVolumeFlow
                .distinctUntilChanged()
                .flowOn(collectionDispatcher)
                .collect { raw ->
                    val enabled = raw == DataStoreManager.TRUE
                    _normalizeVolumeVolatile = enabled
                    _normalizeVolumeState.value = enabled
                }
        }
        scope.launch {
            endlessQueueFlow
                .distinctUntilChanged()
                .flowOn(collectionDispatcher)
                .collect { raw ->
                    val enabled = raw == DataStoreManager.TRUE
                    _endlessQueueVolatile = enabled
                    _endlessQueueState.value = enabled
                }
        }
    }

    companion object {
        fun fromDataStore(
            dataStoreManager: DataStoreManager,
            scope: CoroutineScope,
            collectionDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): PlaybackPreferencesCache =
            PlaybackPreferencesCache(
                killServiceOnExitFlow = dataStoreManager.killServiceOnExit,
                crossfadeEnabledFlow = dataStoreManager.crossfadeEnabled,
                crossfadeDurationMsFlow = dataStoreManager.crossfadeDuration,
                crossfadeDjModeFlow = dataStoreManager.crossfadeDjMode,
                watchVideoInsteadOfPlayingAudioFlow = dataStoreManager.watchVideoInsteadOfPlayingAudio,
                crossfadeSkipAlbumFlow = dataStoreManager.crossfadeSkipAlbum,
                scope = scope,
                collectionDispatcher = collectionDispatcher,
                normalizeVolumeFlow = dataStoreManager.normalizeVolume,
                endlessQueueFlow = dataStoreManager.endlessQueue,
            )
    }
}
