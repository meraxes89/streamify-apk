package com.streamify.brain.api

import com.streamify.brain.config.HomeBrainConfig
import kotlinx.coroutines.flow.StateFlow

interface HomeBrain {
    val feed: StateFlow<HomeFeedSnapshot>

    val tasteCore: TasteCore

    fun currentConfig(): HomeBrainConfig

    fun onEvent(event: HomeEvent)

    suspend fun refresh(forceRemote: Boolean = false)

    suspend fun applyStagedRefresh()

    suspend fun saveCalibration(
        artists: List<AnchorArtist>,
        genres: List<GenreId>,
    )

    fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig)

    fun close() {}
}
