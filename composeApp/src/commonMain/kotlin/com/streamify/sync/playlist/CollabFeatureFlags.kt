package com.streamify.sync.playlist

import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.getPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Remote kill switch (`collab_playlists_enabled`) and platform capability gate.
 * Wasm hides collaborative affordances safely until local OPFS/SQLite persistence exists.
 */
object CollabFeatureFlags {
    private val _remoteEnabled = MutableStateFlow(true)
    val remoteEnabled: StateFlow<Boolean> = _remoteEnabled.asStateFlow()

    fun isCollabAvailable(): Boolean = _remoteEnabled.value && getPlatform() != Platform.WasmJs

    fun setRemoteEnabled(enabled: Boolean) {
        _remoteEnabled.value = enabled
    }
}
