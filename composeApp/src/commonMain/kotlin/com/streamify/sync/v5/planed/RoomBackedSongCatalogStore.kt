package com.streamify.sync.v5.planed

import com.maxrave.common.Config
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.repository.SongRepository
import com.maxrave.simpmusic.utils.normalizeArtworkUrl
import com.streamify.supabase.MetadataSanitizer
import com.streamify.supabase.v5.CatalogTrackDto
import com.streamify.supabase.v5.SupabaseRpcExecutor
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Room-backed [SongCatalogStore] that treats [SongRepository] as the canonical client read model
 * and keeps an [InMemorySongCatalogStore] L1 cache.
 *
 * Updates to existing Room rows are strictly non-destructive (`updateThumbnailsSongEntity`,
 * `updateDurationSeconds`), never `INSERT OR REPLACE`, so local state (`liked`, `inLibrary`,
 * `downloadState`, playlist joins) is never wiped.
 */
class RoomBackedSongCatalogStore(
    private val songRepository: SongRepository?,
    private val l1Cache: SongCatalogStore = InMemorySongCatalogStore(),
) : SongCatalogStore {

    override suspend fun getById(id: String): LocalSongCatalogRecord? {
        l1Cache.getById(id)?.let { return it }
        val rawId = stripSourcePrefix(id)
        if (rawId != id) {
            l1Cache.getById(rawId)?.let { return it }
        } else {
            l1Cache.getById("yt:$rawId")?.let { return it }
        }
        val roomSong = songRepository?.getSongById(rawId)?.firstOrNull() ?: return null
        if (CatalogHydrationCoordinator.isPlaceholder(roomSong.title)) return null
        return LocalSongCatalogRecord(
            id = roomSong.videoId,
            title = roomSong.title,
            artistName = roomSong.artistName?.joinToString(", ") ?: "",
            albumName = roomSong.albumName,
            durationSec = roomSong.durationSeconds,
            thumbUrl = roomSong.thumbnails,
            catalogAuthority = 10,
            catalogVersion = 1,
            enrichmentStatus = "enriched",
        ).also { l1Cache.upsertMonotonic(it) }
    }

    override suspend fun upsertMonotonic(record: LocalSongCatalogRecord) {
        val normalizedThumb = normalizeArtworkUrl(record.thumbUrl)
        val cleanRecord = record.copy(thumbUrl = normalizedThumb)
        l1Cache.upsertMonotonic(cleanRecord)
        val rawId = stripSourcePrefix(cleanRecord.id)
        if (rawId != cleanRecord.id) {
            l1Cache.upsertMonotonic(cleanRecord.copy(id = rawId))
        }

        val repo = songRepository ?: return
        if (CatalogHydrationCoordinator.isPlaceholder(cleanRecord.title)) return

        val existing = repo.getSongById(rawId).firstOrNull()
        if (existing == null) {
            val artists = cleanRecord.artistName
                .takeUnless { CatalogHydrationCoordinator.isPlaceholder(it) }
                ?.let { listOf(it) }
                ?: listOf("Unknown Artist")
            repo.insertSong(
                SongEntity(
                    videoId = rawId,
                    title = cleanRecord.title,
                    artistName = artists,
                    albumName = cleanRecord.albumName ?: "Streamify",
                    duration = "",
                    durationSeconds = cleanRecord.durationSec,
                    thumbnails = normalizedThumb,
                    isAvailable = true,
                    isExplicit = false,
                    likeStatus = "INDIFFERENT",
                    liked = false,
                    inLibrary = Config.REMOVED_SONG_DATE_TIME,
                    videoType = "MUSIC_VIDEO_TYPE_ATV",
                    category = null,
                    resultType = null,
                )
            ).lastOrNull()
        } else {
            val needsTitleRepair = MetadataSanitizer.isPlaceholderTitle(existing.title)
            val needsArtistRepair = MetadataSanitizer.isPlaceholderArtist(existing.artistName?.firstOrNull()) &&
                !MetadataSanitizer.isPlaceholderArtist(cleanRecord.artistName)
            val needsAlbumRepair = existing.albumName.isNullOrBlank() && !cleanRecord.albumName.isNullOrBlank()
            if (needsTitleRepair || needsArtistRepair || needsAlbumRepair) {
                val artists = MetadataSanitizer.cleanArtistOrNull(cleanRecord.artistName)
                    ?.let { listOf(it) }
                    ?: existing.artistName
                    ?: listOf("Unknown Artist")
                repo.insertSong(
                    SongEntity(
                        videoId = rawId,
                        title = cleanRecord.title,
                        artistName = artists,
                        albumName = cleanRecord.albumName ?: existing.albumName ?: "Streamify",
                        duration = "",
                        durationSeconds = cleanRecord.durationSec,
                        thumbnails = normalizedThumb,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = existing.likeStatus,
                        liked = existing.liked,
                        inLibrary = existing.inLibrary,
                        videoType = existing.videoType,
                        category = existing.category,
                        resultType = existing.resultType,
                    ),
                ).lastOrNull()
            }
            if (existing.thumbnails.isNullOrBlank() && !normalizedThumb.isNullOrBlank()) {
                repo.updateThumbnailsSongEntity(normalizedThumb, rawId).firstOrNull()
            }
            if (existing.durationSeconds <= 0 && cleanRecord.durationSec > 0) {
                repo.updateDurationSeconds(cleanRecord.durationSec, rawId)
            }
        }
    }

    override suspend fun upsertBatchMonotonic(records: List<LocalSongCatalogRecord>) {
        if (records.isEmpty()) return
        val cleanRecords =
            records.mapNotNull { record ->
                if (CatalogHydrationCoordinator.isPlaceholder(record.title)) return@mapNotNull null
                val normalizedThumb = normalizeArtworkUrl(record.thumbUrl)
                val cleanRecord = record.copy(thumbUrl = normalizedThumb)
                l1Cache.upsertMonotonic(cleanRecord)
                val rawId = stripSourcePrefix(cleanRecord.id)
                if (rawId != cleanRecord.id) {
                    l1Cache.upsertMonotonic(cleanRecord.copy(id = rawId))
                }
                rawId to cleanRecord
            }
        if (cleanRecords.isEmpty()) return
        val repo = songRepository ?: return
        for (chunk in cleanRecords.chunked(200)) {
            val rawIds = chunk.map { it.first }.distinct()
            val existingById =
                repo.getSongsByListVideoId(rawIds).firstOrNull().orEmpty().associateBy { it.videoId }
            val entities =
                chunk.map { (rawId, cleanRecord) ->
                    val existing = existingById[rawId]
                    val artists =
                        MetadataSanitizer.cleanArtistOrNull(cleanRecord.artistName)
                            ?.let { listOf(it) }
                            ?: existing?.artistName
                            ?: listOf("Unknown Artist")
                    SongEntity(
                        videoId = rawId,
                        title = cleanRecord.title,
                        artistName = artists,
                        albumName = cleanRecord.albumName ?: existing?.albumName ?: "Streamify",
                        duration = "",
                        durationSeconds = cleanRecord.durationSec,
                        thumbnails = cleanRecord.thumbUrl ?: existing?.thumbnails,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = existing?.likeStatus ?: "INDIFFERENT",
                        liked = existing?.liked ?: false,
                        inLibrary = existing?.inLibrary ?: Config.REMOVED_SONG_DATE_TIME,
                        videoType = existing?.videoType ?: "MUSIC_VIDEO_TYPE_ATV",
                        category = existing?.category,
                        resultType = existing?.resultType,
                    )
                }
            repo.insertSongsCoalescing(entities)
        }
    }

    override suspend fun findIncompleteTracks(limit: Int): List<LocalSongCatalogRecord> =
        l1Cache.findIncompleteTracks(limit)

    companion object {
        fun stripSourcePrefix(id: String): String =
            if (id.startsWith("yt:")) id.removePrefix("yt:") else id

        fun parseCatalogSidecar(
            catalogJson: JsonObject,
            json: Json = SupabaseRpcExecutor.DefaultJson,
        ): Map<String, CatalogTrackDto> {
            val tracksObj = (catalogJson["tracks"] as? JsonObject) ?: return emptyMap()
            val out = linkedMapOf<String, CatalogTrackDto>()
            for ((key, value) in tracksObj) {
                runCatching {
                    json.decodeFromJsonElement<CatalogTrackDto>(value.jsonObject)
                }.getOrNull()?.let { dto ->
                    if (!CatalogHydrationCoordinator.isPlaceholder(dto.title)) {
                        out[dto.id] = dto
                    }
                }
            }
            return out
        }
    }
}
