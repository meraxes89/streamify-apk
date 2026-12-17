package com.streamify.brain.adapter

import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.spi.CapsuleMetadataPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull

/**
 * Offline-only batch [CapsuleMetadataPort] backed by Room (`SongRepository` + `StreamRepository`).
 * Never performs network calls.
 */
class RoomCapsuleMetadataAdapter(
    private val songRepository: SongRepository,
    private val streamRepository: StreamRepository,
) : CapsuleMetadataPort {
    override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> {
        if (keys.isEmpty()) return emptyMap()
        val ids = keys.map { it.value }.distinct()
        val songsById = HashMap<String, com.maxrave.domain.data.entities.SongEntity>(ids.size)
        for (chunk in ids.chunked(SONG_BATCH_SIZE)) {
            val batch =
                runCatching { songRepository.getSongsByListVideoId(chunk).firstOrNull().orEmpty() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                    .orEmpty()
            for (song in batch) {
                songsById[song.videoId] = song
            }
        }
        if (songsById.isEmpty()) return emptyMap()

        val formatsById = fetchFormats(songsById.keys.toList())
        val out = LinkedHashMap<TrackKey, TrackSeedMeta>(songsById.size)
        for ((videoId, song) in songsById) {
            val fmt = formatsById[videoId]
            val bpm = fmt?.bpm
            val energy = acousticEnergy(bpm, fmt?.loudnessDb)
            out[TrackKey(videoId)] =
                TrackSeedMeta(
                    title = song.title.trim(),
                    artistName = song.artistName?.joinToString(", ")?.ifBlank { null } ?: "Unknown Artist",
                    primaryArtistId = song.artistId?.firstOrNull(),
                    albumName = song.albumName?.takeIf { it.isNotBlank() },
                    durationSec = song.durationSeconds,
                    thumbUrl = song.thumbnails?.takeIf { it.isNotBlank() },
                    isExplicit = song.isExplicit,
                    bpm = bpm,
                    energy = energy,
                )
        }
        return out
    }

    private suspend fun fetchFormats(ids: List<String>): Map<String, com.maxrave.domain.data.entities.NewFormatEntity> =
        coroutineScope {
            val out = HashMap<String, com.maxrave.domain.data.entities.NewFormatEntity>(ids.size)
            for (chunk in ids.chunked(FORMAT_FETCH_PARALLELISM)) {
                chunk
                    .map { id ->
                        async {
                            id to
                                runCatching { streamRepository.getNewFormat(id).firstOrNull() }
                                    .onFailure { if (it is CancellationException) throw it }
                                    .getOrNull()
                        }
                    }.forEach { deferred ->
                        val (id, fmt) =
                            runCatching { deferred.await() }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull() ?: return@forEach
                        if (fmt != null) out[id] = fmt
                    }
            }
            out
        }

    private fun acousticEnergy(
        bpm: Int?,
        loudnessDb: Float?,
    ): Float? {
        val tempo = bpm?.takeIf { it in 40..220 }?.let { ((it - 60) / 120.0).coerceIn(0.0, 1.0) }
        val loud = loudnessDb?.let { ((it + 20.0) / 20.0).coerceIn(0.0, 1.0) }
        return when {
            tempo != null && loud != null -> (tempo * 0.6 + loud * 0.4).toFloat()
            tempo != null -> tempo.toFloat()
            loud != null -> loud.toFloat()
            else -> null
        }
    }

    companion object {
        private const val SONG_BATCH_SIZE = 200
        private const val FORMAT_FETCH_PARALLELISM = 16
    }
}