package com.maxrave.domain.repository

import com.maxrave.domain.data.model.playlist.PlaylistArtworkProjection
import kotlinx.coroutines.flow.Flow

interface PlaylistArtworkRepository {
    fun observeAllPlaylistArt(): Flow<Map<Long, PlaylistArtworkProjection>>
}