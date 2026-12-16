package com.streamify.sync.playlist

import com.maxrave.data.db.PlaylistCollabDao
import org.koin.core.scope.Scope

actual fun Scope.createPlatformPlaylistSyncStore(): PlaylistSyncStore =
    getOrNull<PlaylistCollabDao>()?.let { RoomPlaylistSyncStore(it) } ?: InMemoryPlaylistSyncStore()
