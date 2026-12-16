package com.streamify.sync.playlist

import org.koin.core.scope.Scope

actual fun Scope.createPlatformPlaylistSyncStore(): PlaylistSyncStore = InMemoryPlaylistSyncStore()
