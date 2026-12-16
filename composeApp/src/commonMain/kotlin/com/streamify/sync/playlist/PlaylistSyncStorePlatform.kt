package com.streamify.sync.playlist

import org.koin.core.scope.Scope

expect fun Scope.createPlatformPlaylistSyncStore(): PlaylistSyncStore
