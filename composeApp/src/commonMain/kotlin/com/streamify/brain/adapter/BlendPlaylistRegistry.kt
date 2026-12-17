package com.streamify.brain.adapter

import com.maxrave.common.LOCAL_PLAYLIST_ID
import com.streamify.brain.api.PlaybackOriginContext
import com.streamify.brain.api.PlaybackOriginKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Lightweight in-memory registry mapping local/sync playlist IDs belonging to Plane H Blends
 * so [PlaybackBrainObserver] can tag playback sessions with [PlaybackOriginKind.BLEND]
 * without coupling `:streamify-home-brain` to Room or Supabase.
 */
class BlendPlaylistRegistry {
    private val _blendLocalIds = MutableStateFlow<Set<Long>>(emptySet())
    val blendLocalIds: StateFlow<Set<Long>> = _blendLocalIds.asStateFlow()

    private val _blendSyncUuids = MutableStateFlow<Set<String>>(emptySet())
    val blendSyncUuids: StateFlow<Set<String>> = _blendSyncUuids.asStateFlow()

    fun registerBlendPlaylist(
        localId: Long? = null,
        syncUuid: String? = null,
    ) {
        if (localId != null) {
            _blendLocalIds.update { it + localId }
        }
        if (!syncUuid.isNullOrBlank()) {
            _blendSyncUuids.update { it + syncUuid }
        }
    }

    fun replaceAll(
        localIds: Set<Long>,
        syncUuids: Set<String>,
    ) {
        _blendLocalIds.value = localIds
        _blendSyncUuids.value = syncUuids
    }

    fun isBlendPlaylist(playlistId: String?): Boolean {
        if (playlistId.isNullOrBlank()) return false
        if (playlistId in _blendSyncUuids.value) return true
        if (playlistId.startsWith(LOCAL_PLAYLIST_ID)) {
            val localId = playlistId.removePrefix(LOCAL_PLAYLIST_ID).toLongOrNull()
            if (localId != null && localId in _blendLocalIds.value) return true
        }
        return false
    }

    fun resolveOrigin(playlistId: String?): PlaybackOriginContext =
        if (isBlendPlaylist(playlistId)) {
            PlaybackOriginContext(playlistId = playlistId, kind = PlaybackOriginKind.BLEND)
        } else if (!playlistId.isNullOrBlank()) {
            PlaybackOriginContext(playlistId = playlistId, kind = PlaybackOriginKind.STANDARD_PLAYLIST)
        } else {
            PlaybackOriginContext.SOLO
        }
}