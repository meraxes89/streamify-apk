package com.streamify.sync.playlist

import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.repository.SongRepository
import org.koin.core.scope.Scope

actual fun Scope.createPlatformPlaylistSyncStore(): PlaylistSyncStore =
    getOrNull<PlaylistCollabDao>()?.let {
        RoomPlaylistSyncStore(
            dao = it,
            songRepository = getOrNull<SongRepository>(),
        )
    } ?: InMemoryPlaylistSyncStore()