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
 * Offline-only batch [CapsuleMetadataPort] backed by Room (`SongRepository` + `StreamRepository`)
 * with an IO-backed [AcousticFeatureCache] to avoid repeating `Dispatchers.Main` format queries.
 * Never performs network calls.
 */
class RoomCapsuleMetadataAdapter(
    private val songRepository: SongRepository,
    private val streamRepository: StreamRepository,
    private val acousticCache: AcousticFeatureCache = AcousticFeatureCache(),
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

        val cachedFeatures = acousticCache.getBatch(songsById.keys)
        val uncachedIds = songsById.keys.filter { it !in cachedFeatures }.take(MAX_COLD_FORMAT_PROBES_PER_SYNC)
        val resolvedFormats =
            if (uncachedIds.isEmpty()) {
                emptyMap()
            } else {
                val rawFormats = fetchFormats(uncachedIds)
                val toCache = LinkedHashMap<String, CachedAcousticFeature>(uncachedIds.size)
                for (id in uncachedIds) {
                    val fmt = rawFormats[id]
                    val bpm = fmt?.bpm
                    val energy = AcousticFeatureCache.computeEnergy(bpm, fmt?.loudnessDb)
                    toCache[id] = CachedAcousticFeature(bpm = bpm, energy = energy)
                }
                acousticCache.putAll(toCache)
                toCache
            }

        val out = LinkedHashMap<TrackKey, TrackSeedMeta>(songsById.size)
        for ((videoId, song) in songsById) {
            val features = cachedFeatures[videoId] ?: resolvedFormats[videoId]
            out[TrackKey(videoId)] =
                TrackSeedMeta(
                    title = song.title.trim(),
                    artistName = song.artistName?.joinToString(", ")?.ifBlank { null } ?: "Unknown Artist",
                    primaryArtistId = song.artistId?.firstOrNull(),
                    albumName = song.albumName?.takeIf { it.isNotBlank() },
                    durationSec = song.durationSeconds,
                    thumbUrl = song.thumbnails?.takeIf { it.isNotBlank() },
                    isExplicit = song.isExplicit,
                    bpm = features?.bpm,
                    energy = features?.energy,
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

    companion object {
        private const val SONG_BATCH_SIZE = 200
        private const val FORMAT_FETCH_PARALLELISM = 16
        private const val MAX_COLD_FORMAT_PROBES_PER_SYNC = 24
    }
}