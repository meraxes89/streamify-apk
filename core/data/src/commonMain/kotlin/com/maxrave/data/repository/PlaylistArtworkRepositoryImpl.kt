package com.maxrave.data.repository

import DatabaseDao
import LocalPlaylistArtworkMetaRow
import PlaylistPreviewSlotRow
import SongThumbnailRow
import com.maxrave.domain.data.model.playlist.PlaylistArtworkProjection
import com.maxrave.domain.repository.PlaylistArtworkRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface PlaylistArtworkSource {
    fun observeLocalPlaylistArtworkMeta(): Flow<List<LocalPlaylistArtworkMetaRow>>

    fun observePlaylistPreviewSlots(limitPerPlaylist: Int): Flow<List<PlaylistPreviewSlotRow>>

    suspend fun getSongThumbnailsByIds(videoIds: List<String>): List<SongThumbnailRow>

    fun observeSongThumbnailsByIds(videoIds: List<String>): Flow<List<SongThumbnailRow>>
}

private class DatabaseDaoPlaylistArtworkSource(
    private val dao: DatabaseDao,
) : PlaylistArtworkSource {
    override fun observeLocalPlaylistArtworkMeta(): Flow<List<LocalPlaylistArtworkMetaRow>> = dao.observeLocalPlaylistArtworkMeta()

    override fun observePlaylistPreviewSlots(limitPerPlaylist: Int): Flow<List<PlaylistPreviewSlotRow>> =
        dao.observePlaylistPreviewSlots(limitPerPlaylist)

    override suspend fun getSongThumbnailsByIds(videoIds: List<String>): List<SongThumbnailRow> = dao.getSongThumbnailsByIds(videoIds)

    override fun observeSongThumbnailsByIds(videoIds: List<String>): Flow<List<SongThumbnailRow>> = dao.observeSongThumbnailsByIds(videoIds)
}

/**
 * Zero-thrash read-side artwork projection for local playlists.
 *
 * Separates cold membership queries (`local_playlist`, `pair_song_local_playlist`) from the hot
 * `song` table:
 * - Already-hydrated thumbnail URLs are cached in a bounded KMP-safe map ([MAX_CACHE_ENTRIES]).
 * - Only IDs whose `thumbnails` column is still null/blank are watched on `song`.
 * - Once every pending ID hydrates, [transformWhile] cancels the upstream `song` Flow so playback
 *   updates (`totalPlayTime`, `lastPlayed`, download state) trigger zero queries and zero emissions.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
internal class PlaylistArtworkRepositoryImpl internal constructor(
    private val source: PlaylistArtworkSource,
    private val previewLimitPerPlaylist: Int = DEFAULT_PREVIEW_LIMIT_PER_PLAYLIST,
    private val hydrationDebounceMs: Long = DEFAULT_HYDRATION_DEBOUNCE_MS,
) : PlaylistArtworkRepository {
    constructor(dao: DatabaseDao) : this(source = DatabaseDaoPlaylistArtworkSource(dao))

    private val cacheMutex = Mutex()
    private val hydratedUrlCache = LinkedHashMap<String, String>()

    override fun observeAllPlaylistArt(): Flow<Map<Long, PlaylistArtworkProjection>> =
        combine(
            source.observeLocalPlaylistArtworkMeta().distinctUntilChanged(),
            source.observePlaylistPreviewSlots(previewLimitPerPlaylist).distinctUntilChanged(),
        ) { metaRows, slotRows ->
            val slotsByPlaylist = groupSlots(slotRows)
            metaRows to slotsByPlaylist
        }.flatMapLatest { (metaRows, slotsByPlaylist) ->
            flow {
                val previewIds = LinkedHashSet<String>()
                for (meta in metaRows) {
                    val orderedIds = slotsByPlaylist[meta.id].orEmpty().ifEmpty { meta.tracks.orEmpty() }
                    for (id in orderedIds) {
                        if (id.isNotBlank()) previewIds.add(id)
                    }
                }

                val uncachedIds =
                    cacheMutex.withLock {
                        previewIds.filter { it !in hydratedUrlCache }
                    }

                val pendingIds = LinkedHashSet<String>()
                if (uncachedIds.isNotEmpty()) {
                    val seenRows = HashSet<String>(uncachedIds.size)
                    for (chunk in uncachedIds.chunked(SQL_BIND_CHUNK_SIZE)) {
                        val rows = source.getSongThumbnailsByIds(chunk)
                        for (row in rows) {
                            seenRows.add(row.videoId)
                            val url = normalizeNonBlank(row.thumbnails)
                            if (url != null) {
                                putCached(row.videoId, url)
                            } else {
                                pendingIds.add(row.videoId)
                            }
                        }
                    }
                    for (id in uncachedIds) {
                        if (id !in seenRows) {
                            pendingIds.add(id)
                        }
                    }
                }

                emit(buildProjectionMap(metaRows, slotsByPlaylist, snapshotCache()))

                if (pendingIds.isEmpty()) return@flow

                val remaining = pendingIds.toMutableSet()
                observeChunkedSongThumbnails(pendingIds.toList())
                    .conflate()
                    .let { upstream ->
                        if (hydrationDebounceMs > 0L) upstream.debounce(hydrationDebounceMs) else upstream
                    }.distinctUntilChanged()
                    .transformWhile { rows ->
                        var changed = false
                        for (row in rows) {
                            val url = normalizeNonBlank(row.thumbnails) ?: continue
                            if (putCached(row.videoId, url)) {
                                changed = true
                            }
                            remaining.remove(row.videoId)
                        }
                        if (changed) {
                            emit(buildProjectionMap(metaRows, slotsByPlaylist, snapshotCache()))
                        }
                        remaining.isNotEmpty()
                    }.collect { emit(it) }
            }
        }.distinctUntilChanged()

    private fun observeChunkedSongThumbnails(ids: List<String>): Flow<List<SongThumbnailRow>> {
        val chunks = ids.chunked(SQL_BIND_CHUNK_SIZE)
        if (chunks.isEmpty()) return flowOf(emptyList())
        if (chunks.size == 1) return source.observeSongThumbnailsByIds(chunks[0])
        return combine(chunks.map { chunk -> source.observeSongThumbnailsByIds(chunk) }) { arrays ->
            buildList {
                for (list in arrays) addAll(list)
            }
        }
    }

    private fun groupSlots(rows: List<PlaylistPreviewSlotRow>): Map<Long, List<String>> {
        val grouped = LinkedHashMap<Long, MutableList<String>>()
        for (row in rows) {
            if (row.songId.isBlank()) continue
            grouped.getOrPut(row.playlistId) { ArrayList(previewLimitPerPlaylist) }.add(row.songId)
        }
        return grouped
    }

    private fun buildProjectionMap(
        metaRows: List<LocalPlaylistArtworkMetaRow>,
        slotsByPlaylist: Map<Long, List<String>>,
        cache: Map<String, String>,
    ): Map<Long, PlaylistArtworkProjection> {
        val result = LinkedHashMap<Long, PlaylistArtworkProjection>(metaRows.size)
        for (meta in metaRows) {
            val orderedIds = slotsByPlaylist[meta.id].orEmpty().ifEmpty { meta.tracks.orEmpty() }
            val resolved = ArrayList<String>(MAX_RESOLVED_THUMBNAILS)
            val seen = HashSet<String>(8)
            for (songId in orderedIds) {
                if (songId.isBlank()) continue
                val url = cache[songId] ?: youtubeThumbnailUrlOrNull(songId) ?: continue
                if (seen.add(url)) {
                    resolved.add(url)
                    if (resolved.size == MAX_RESOLVED_THUMBNAILS) break
                }
            }
            result[meta.id] =
                PlaylistArtworkProjection(
                    customThumbnail = normalizeNonBlank(meta.thumbnail),
                    resolvedThumbnails = resolved,
                )
        }
        return result
    }

    private suspend fun putCached(
        videoId: String,
        url: String,
    ): Boolean =
        cacheMutex.withLock {
            val previous = hydratedUrlCache.remove(videoId)
            hydratedUrlCache[videoId] = url
            while (hydratedUrlCache.size > MAX_CACHE_ENTRIES) {
                val oldestKey = hydratedUrlCache.keys.firstOrNull() ?: break
                hydratedUrlCache.remove(oldestKey)
            }
            previous != url
        }

    private suspend fun snapshotCache(): Map<String, String> =
        cacheMutex.withLock {
            HashMap(hydratedUrlCache)
        }

    internal companion object {
        const val DEFAULT_PREVIEW_LIMIT_PER_PLAYLIST = 12
        const val DEFAULT_HYDRATION_DEBOUNCE_MS = 200L
        const val MAX_RESOLVED_THUMBNAILS = 4
        const val MAX_CACHE_ENTRIES = 2_000
        const val SQL_BIND_CHUNK_SIZE = 500

        private val YT_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        fun normalizeNonBlank(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

        fun youtubeThumbnailUrlOrNull(videoId: String): String? =
            if (YT_VIDEO_ID_REGEX.matches(videoId)) {
                "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
            } else {
                null
            }
    }
}