package com.streamify.brain.adapter

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.TempoBand
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.LibraryPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.concurrent.Volatile
import kotlin.time.ExperimentalTime

/**
 * Read-only [LibraryPort] backed by Room repositories (`core/domain`).
 * Executes strictly against local SQLite/Room caches — zero network calls.
 */
@OptIn(ExperimentalTime::class)
class RoomLibraryAdapter(
    private val songRepository: SongRepository,
    private val analyticsRepository: AnalyticsRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val artistRepository: ArtistRepository,
    private val streamRepository: StreamRepository,
) : LibraryPort {
    private val tz = TimeZone.currentSystemDefault()

    // Copy-on-write audio-feature cache (videoId -> features, or MISSING_SENTINEL for a known
    // miss) so repeat refreshes skip Room entirely for already-resolved keys. Plain @Volatile var
    // swap — no synchronized/java.* — keeping wasmJs compilation valid.
    @Volatile
    private var featureCache: Map<TrackKey, AudioFeatures?> = emptyMap()

    companion object {
        private val MISSING_SENTINEL: AudioFeatures =
            AudioFeatures(trackKey = TrackKey(""), bpm = -1)

        private const val FEATURE_CACHE_MAX_ENTRIES = 512
        private const val FEATURE_FETCH_PARALLELISM = 16
        private const val ACOUSTIC_HEURISTIC_CONFIDENCE = 0.3f
    }

    /**
     * Arousal only, from tempo and loudness. Valence is intentionally left null: guessing
     * pleasantness from BPM/loudness is how a brain starts labelling calm music as sad.
     */
    private fun acousticEnergy(bpm: Int?, loudnessDb: Float?): Float? {
        val tempo = bpm?.takeIf { it in 40..220 }?.let { ((it - 60) / 120.0).coerceIn(0.0, 1.0) }
        val loud = loudnessDb?.let { ((it + 20.0) / 20.0).coerceIn(0.0, 1.0) }
        return when {
            tempo != null && loud != null -> (tempo * 0.6 + loud * 0.4).toFloat()
            tempo != null -> tempo.toFloat()
            loud != null -> loud.toFloat()
            else -> null
        }
    }

    override suspend fun favorites(): List<CandidateItem> = safeList {
        songRepository.getLikedSongs().firstOrNull().orEmpty().mapNotNull { song ->
            song.toCandidateOrNull(
                origin = OriginTag.FAVORITES,
                recencyMs = (song.favoriteAt ?: song.inLibrary).toEpochMs(),
            )
        }
    }

    override suspend fun history(limit: Int): List<PlayRecord> = safeList {
        songRepository.getAllSongs(limit).firstOrNull().orEmpty().mapNotNull { song ->
            if (song.videoId.isBlank()) return@mapNotNull null
            PlayRecord(
                trackKey = TrackKey(song.videoId),
                videoId = song.videoId,
                title = song.title,
                artistIds = song.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                artistNames = song.artistName.orEmpty().filter { it.isNotBlank() },
                albumId = song.albumId,
                albumName = song.albumName,
                thumbnailUrl = song.thumbnails,
                durationSeconds = song.durationSeconds,
                playedAtEpochMs = song.inLibrary.toEpochMs(),
                // SongEntity.totalPlayTime is incremented by 1 per play in DatabaseDao, not seconds.
                playCount = song.totalPlayTime.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt(),
                videoType = song.videoType.takeIf { it.isNotBlank() },
            )
        }
    }

    override suspend fun analyticsTopTracks(limit: Int): List<CandidateItem> = safeList {
        val topRows = analyticsRepository.queryTopPlayedSongsLastXDays(30)
            .firstOrNull()
            .orEmpty()
            .take(limit)
        if (topRows.isEmpty()) return@safeList emptyList()

        val ids = topRows.map { it.videoId }.filter { it.isNotBlank() }
        val songsById = if (ids.isNotEmpty()) {
            songRepository.getSongsByListVideoId(ids).firstOrNull().orEmpty().associateBy { it.videoId }
        } else {
            emptyMap()
        }

        topRows.mapNotNull { top ->
            val song = songsById[top.videoId] ?: return@mapNotNull null
            song.toCandidateOrNull(
                origin = OriginTag.ANALYTICS_TOP,
                analyticsPlayCount = top.playCount,
                recencyMs = song.inLibrary.toEpochMs(),
            )
        }
    }

    override suspend fun playlists(): List<PlaylistSummary> = safeList {
        val entities = localPlaylistRepository.getAllLocalPlaylists().firstOrNull().orEmpty()
        if (entities.isEmpty()) return@safeList emptyList()

        val previewIds = entities
            .flatMap { it.tracks.orEmpty().take(8) }
            .filter { it.isNotBlank() }
            .distinct()

        val songsById = if (previewIds.isNotEmpty()) {
            songRepository.getSongsByListVideoId(previewIds).firstOrNull().orEmpty().associateBy { it.videoId }
        } else {
            emptyMap()
        }

        entities.map { pl ->
            val trackIds = pl.tracks.orEmpty().filter { it.isNotBlank() }
            val previews = trackIds.take(8).mapNotNull { id ->
                songsById[id]?.toCandidateOrNull(
                    origin = OriginTag.PERSONAL_PLAYLIST,
                    originLabel = pl.title,
                    recencyMs = pl.inLibrary.toEpochMs(),
                )
            }
            val resolvedThumbnail =
                pl.thumbnail?.takeIf { it.isNotBlank() }
                    ?: previews.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
            PlaylistSummary(
                playlistId = PlaylistId(pl.id.toString()),
                title = pl.title,
                thumbnailUrl = resolvedThumbnail,
                trackCount = trackIds.size,
                trackKeys = trackIds.map { TrackKey(it) },
                previewTracks = previews,
                updatedAtEpochMs = pl.inLibrary.toEpochMs(),
            )
        }
    }

    override suspend fun followedArtists(): List<ArtistNode> = safeList {
        artistRepository.getFollowedArtists().firstOrNull().orEmpty().mapNotNull { artist ->
            if (artist.channelId.isBlank()) return@mapNotNull null
            ArtistNode(
                artistId = ArtistId(artist.channelId),
                name = artist.name,
                thumbnailUrl = artist.thumbnails,
                originTag = OriginTag.FAVORITES,
                popularityHint = 0.5,
            )
        }
    }

    override suspend fun knownArtists(limit: Int): List<ArtistNode> = safeList {
        artistRepository.getAllArtists(limit).firstOrNull().orEmpty().mapNotNull { artist ->
            if (artist.channelId.isBlank()) return@mapNotNull null
            ArtistNode(
                artistId = ArtistId(artist.channelId),
                name = artist.name,
                thumbnailUrl = artist.thumbnails,
                originTag = OriginTag.LISTENING_HISTORY,
                popularityHint = 0.3,
            )
        }
    }

    override suspend fun audioFeatures(trackIds: List<TrackKey>): Map<TrackKey, AudioFeatures> {
        if (trackIds.isEmpty()) return emptyMap()
        val capped = trackIds.distinct().take(120)

        // Serve from the in-memory LRU first; only keys that missed go to Room. The cache spans
        // refreshes, so Phase 0 and Phase 1 of one session (and later sessions) stop re-querying
        // the same `new_format` rows entirely.
        val result = LinkedHashMap<TrackKey, AudioFeatures>(capped.size)
        val misses = ArrayList<TrackKey>(capped.size)
        val snapshot = featureCache
        for (key in capped) {
            val cached = snapshot[key]
            if (cached != null) {
                if (cached !== MISSING_SENTINEL) result[key] = cached
            } else {
                misses.add(key)
            }
        }

        if (misses.isNotEmpty()) {
            val fetched = fetchAudioFeatures(misses)
            result.putAll(fetched)
            // Bound the cache: once full, rebuild around the current working set instead of
            // growing unboundedly (simple clock-style reset; misses are cheap to re-fetch).
            val next = if (snapshot.size + misses.size > FEATURE_CACHE_MAX_ENTRIES) {
                HashMap(FEATURE_CACHE_MAX_ENTRIES)
            } else {
                HashMap(snapshot)
            }
            for (key in misses) {
                next[key] = fetched[key] ?: MISSING_SENTINEL
            }
            featureCache = next
        }
        return result
    }

    /**
     * Bounded-parallel Room reads replacing the old sequential per-key loop: up to
     * [FEATURE_FETCH_PARALLELISM] `getNewFormat` queries in flight at once, so a 120-key Phase 0
     * budget no longer serializes 120 round-trips behind one 1000ms deadline.
     */
    private suspend fun fetchAudioFeatures(keys: List<TrackKey>): Map<TrackKey, AudioFeatures> =
        coroutineScope {
            val out = HashMap<TrackKey, AudioFeatures>(keys.size)
            keys.chunked(FEATURE_FETCH_PARALLELISM).forEach { chunk ->
                chunk.map { key ->
                    async {
                        val fmt = runCatching { streamRepository.getNewFormat(key.value).firstOrNull() }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                        if (fmt != null && (fmt.bpm != null || fmt.loudnessDb != null || !fmt.musicKey.isNullOrBlank())) {
                            val energy = acousticEnergy(fmt.bpm, fmt.loudnessDb)
                            AudioFeatures(
                                trackKey = key,
                                bpm = fmt.bpm,
                                musicKey = fmt.musicKey,
                                keyScale = fmt.keyScale,
                                loudnessDb = fmt.loudnessDb,
                                energy = energy,
                                // Valence cannot be inferred honestly from BPM/loudness alone.
                                valence = null,
                                tempoBand = TempoBand.fromBpm(fmt.bpm),
                                affectiveConfidence = if (energy != null) ACOUSTIC_HEURISTIC_CONFIDENCE else 0f,
                            )
                        } else {
                            null
                        }
                    }
                }.forEach { deferred ->
                    runCatching { deferred.await() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                        ?.let { out[it.trackKey] = it }
                }
            }
            out
        }

    private fun SongEntity.toCandidateOrNull(
        origin: OriginTag,
        originLabel: String? = null,
        analyticsPlayCount: Int = 0,
        recencyMs: Long? = null,
    ): CandidateItem? {
        if (videoId.isBlank()) return null
        return CandidateItem(
            trackKey = TrackKey(videoId),
            videoId = videoId,
            title = title,
            artistIds = artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
            artistNames = artistName.orEmpty().filter { it.isNotBlank() },
            albumId = albumId,
            albumName = albumName,
            thumbnailUrl = thumbnails,
            durationSeconds = durationSeconds,
            videoType = videoType.takeIf { it.isNotBlank() },
            isExplicit = isExplicit,
            sourcePool = SlotPool.FAMILIAR,
            originTag = origin,
            originLabel = originLabel,
            analyticsPlayCount = analyticsPlayCount,
            recencyEpochMs = recencyMs,
        )
    }

    private fun LocalDateTime.toEpochMs(): Long =
        runCatching { this.toInstant(tz).toEpochMilliseconds() }.getOrDefault(0L)

    private inline fun <T> safeList(block: () -> List<T>): List<T> =
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
}
