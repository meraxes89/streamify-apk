package com.streamify.brain.api

import kotlinx.coroutines.flow.StateFlow

interface TasteCore {
    val snapshot: StateFlow<TasteSnapshot>

    fun scoreArtist(id: ArtistId): Double

    fun scoreGenre(id: GenreId): Double

    fun relatedArtists(limit: Int = 20): List<ArtistId>

    fun circadianBoost(
        artistIds: List<ArtistId>,
        genres: List<GenreId>,
        hourOfDay: Int,
    ): Double

    suspend fun ingest(signal: Signal)

    suspend fun syncFromLog()

    suspend fun rebuild()
}
