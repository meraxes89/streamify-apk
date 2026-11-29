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
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.LibraryPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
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
                playCount = (song.totalPlayTime / 60L).toInt().coerceAtLeast(1),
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
            PlaylistSummary(
                playlistId = PlaylistId(pl.id.toString()),
                title = pl.title,
                thumbnailUrl = pl.thumbnail,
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

    override suspend fun audioFeatures(trackIds: List<TrackKey>): Map<TrackKey, AudioFeatures> {
        if (trackIds.isEmpty()) return emptyMap()
        val capped = trackIds.distinct().take(120)
        val result = LinkedHashMap<TrackKey, AudioFeatures>(capped.size)
        for (key in capped) {
            val fmt = runCatching { streamRepository.getNewFormat(key.value).firstOrNull() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: continue
            if (fmt.bpm != null || fmt.loudnessDb != null || !fmt.musicKey.isNullOrBlank()) {
                result[key] = AudioFeatures(
                    trackKey = key,
                    bpm = fmt.bpm,
                    musicKey = fmt.musicKey,
                    keyScale = fmt.keyScale,
                    loudnessDb = fmt.loudnessDb,
                )
            }
        }
        return result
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
