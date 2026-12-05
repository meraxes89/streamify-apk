package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.type.SearchResultType
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeShelf
import com.streamify.search.CorpusSource
import com.streamify.search.LocalSearchEngine
import com.streamify.search.SearchDocument
import com.streamify.search.SearchEntityType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates one-way ingestion from Room Library/History, [HomeBrain], and remote search results
 * into [LocalSearchEngine], tracking per-source entries so un-liking or clearing history
 * never leaves stale library ghosts or wipes valid harvested metadata.
 */
class SearchCorpusHarvester(
    private val engine: LocalSearchEngine,
    private val songRepository: SongRepository? = null,
    private val artistRepository: ArtistRepository? = null,
    private val albumRepository: AlbumRepository? = null,
    private val searchRepository: SearchRepository? = null,
    private val homeBrain: HomeBrain? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private val perSourceDocs = HashMap<String, MutableMap<CorpusSource, SearchDocument>>()
    private val idsBySource = HashMap<CorpusSource, MutableSet<String>>()

    private var hydratedOnce = false

    fun hydrateIfNeeded() {
        scope.launch {
            val shouldHydrate =
                stateMutex.withLock {
                    if (hydratedOnce) {
                        false
                    } else {
                        hydratedOnce = true
                        true
                    }
                }
            if (shouldHydrate) {
                rebuildFromLocalSources()
            }
        }
    }

    suspend fun rebuildFromLocalSources() {
        val libraryDocs = ArrayList<SearchDocument>()
        songRepository?.getAllSongs(5_000)?.firstOrNull()?.forEach { song ->
            song.toSearchDocument()?.let(libraryDocs::add)
        }
        artistRepository?.getFollowedArtists()?.firstOrNull()?.forEach { artist ->
            artist.toSearchDocument()?.let(libraryDocs::add)
        }
        albumRepository?.getAllAlbums(2_000)?.firstOrNull()?.forEach { album ->
            album.toSearchDocument()?.let(libraryDocs::add)
        }
        replaceSource(CorpusSource.LIBRARY, libraryDocs)

        val historyDocs =
            searchRepository
                ?.getSearchHistory()
                ?.firstOrNull()
                ?.takeLast(500)
                ?.mapNotNull { it.toSearchDocument() }
                .orEmpty()
        replaceSource(CorpusSource.HISTORY, historyDocs)

        val tasteDocs = ArrayList<SearchDocument>()
        homeBrain?.feed?.value?.shelves?.forEach { shelf ->
            if (shelf is HomeShelf.ArtistCarouselShelf) {
                shelf.artists.forEach { ranked ->
                    val id = ranked.artist.artistId.value
                    if (id.isNotBlank()) {
                        tasteDocs.add(
                            SearchDocument(
                                canonicalId = id,
                                type = SearchEntityType.ARTIST,
                                title = ranked.artist.name,
                                subtitle = "Artist",
                                source = CorpusSource.TASTE_CORE,
                                affinityScore = ranked.score.toFloat().coerceIn(0f, 1f),
                            ),
                        )
                    }
                }
            }
        }
        if (tasteDocs.isNotEmpty()) {
            replaceSource(CorpusSource.TASTE_CORE, tasteDocs)
        }
    }

    suspend fun replaceSource(
        source: CorpusSource,
        docs: List<SearchDocument>,
    ) {
        val toUpsert = ArrayList<SearchDocument>()
        val toRemove = HashSet<String>()

        stateMutex.withLock {
            val prevIds = idsBySource.getOrPut(source) { HashSet() }
            val nextIds = HashSet<String>(docs.size)

            for (doc in docs) {
                if (doc.canonicalId.isBlank() || doc.title.isBlank()) continue
                nextIds.add(doc.canonicalId)
                val sourceMap = perSourceDocs.getOrPut(doc.canonicalId) { HashMap(2) }
                sourceMap[source] = doc.copy(source = source)
                selectBestProjection(sourceMap)?.let(toUpsert::add)
            }

            for (oldId in prevIds) {
                if (oldId !in nextIds) {
                    val sourceMap = perSourceDocs[oldId]
                    if (sourceMap != null) {
                        sourceMap.remove(source)
                        val fallback = selectBestProjection(sourceMap)
                        if (fallback != null) {
                            toUpsert.add(fallback)
                        } else {
                            perSourceDocs.remove(oldId)
                            toRemove.add(oldId)
                        }
                    }
                }
            }

            idsBySource[source] = nextIds
        }

        if (toRemove.isNotEmpty()) engine.removeIds(toRemove)
        if (toUpsert.isNotEmpty()) engine.upsertBatch(toUpsert)
    }

    fun harvestRemoteResultsAsync(items: List<SearchResultType>) {
        if (items.isEmpty()) return
        scope.launch {
            harvestRemoteResults(items)
        }
    }

    suspend fun harvestRemoteResults(items: List<SearchResultType>) {
        if (items.isEmpty()) return
        val docs = items.mapNotNull { it.toHarvestedDocument() }
        if (docs.isEmpty()) return
        val toUpsert = ArrayList<SearchDocument>(docs.size)
        stateMutex.withLock {
            val harvestedIds = idsBySource.getOrPut(CorpusSource.HARVESTED_CATALOG) { HashSet() }
            for (doc in docs) {
                harvestedIds.add(doc.canonicalId)
                val sourceMap = perSourceDocs.getOrPut(doc.canonicalId) { HashMap(2) }
                sourceMap[CorpusSource.HARVESTED_CATALOG] = doc
                selectBestProjection(sourceMap)?.let(toUpsert::add)
            }
        }
        if (toUpsert.isNotEmpty()) engine.upsertBatch(toUpsert)
    }

    private fun selectBestProjection(sourceMap: Map<CorpusSource, SearchDocument>): SearchDocument? {
        val best = sourceMap.values.maxByOrNull { it.source.trustWeight } ?: return null
        val tasteAffinity = sourceMap[CorpusSource.TASTE_CORE]?.affinityScore ?: best.affinityScore
        return best.copy(affinityScore = maxOf(best.affinityScore, tasteAffinity))
    }

    private fun SongEntity.toSearchDocument(): SearchDocument? {
        if (videoId.isBlank() || title.isBlank()) return null
        return SearchDocument(
            canonicalId = videoId,
            type = SearchEntityType.SONG,
            title = title,
            subtitle = artistName?.joinToString(", ").orEmpty(),
            source = CorpusSource.LIBRARY,
            thumbnailUrl = thumbnails,
        )
    }

    private fun ArtistEntity.toSearchDocument(): SearchDocument? {
        if (channelId.isBlank() || name.isBlank()) return null
        return SearchDocument(
            canonicalId = channelId,
            type = SearchEntityType.ARTIST,
            title = name,
            subtitle = "Artist",
            source = CorpusSource.LIBRARY,
            thumbnailUrl = thumbnails,
        )
    }

    private fun AlbumEntity.toSearchDocument(): SearchDocument? {
        if (browseId.isBlank() || title.isBlank()) return null
        return SearchDocument(
            canonicalId = browseId,
            type = SearchEntityType.ALBUM,
            title = title,
            subtitle = artistName?.joinToString(", ").orEmpty(),
            source = CorpusSource.LIBRARY,
            thumbnailUrl = thumbnails,
        )
    }

    private fun SearchHistory.toSearchDocument(): SearchDocument? {
        val q = query.trim()
        if (q.isEmpty()) return null
        return SearchDocument(
            canonicalId = "qh:${q.lowercase()}",
            type = SearchEntityType.QUERY_HISTORY,
            title = q,
            subtitle = "Recent search",
            source = CorpusSource.HISTORY,
        )
    }

    private fun SearchResultType.toHarvestedDocument(): SearchDocument? =
        when (this) {
            is SongsResult -> {
                val songTitle = title
                if (videoId.isBlank() || songTitle.isNullOrBlank()) {
                    null
                } else {
                    SearchDocument(
                        canonicalId = videoId,
                        type = SearchEntityType.SONG,
                        title = songTitle,
                        subtitle = artists?.joinToString(", ") { it.name }.orEmpty(),
                        secondaryText = album?.name.orEmpty(),
                        source = CorpusSource.HARVESTED_CATALOG,
                        thumbnailUrl = thumbnails?.lastOrNull()?.url,
                    )
                }
            }

            is ArtistsResult ->
                if (browseId.isBlank() || artist.isBlank()) {
                    null
                } else {
                    SearchDocument(
                        canonicalId = browseId,
                        type = SearchEntityType.ARTIST,
                        title = artist,
                        subtitle = "Artist",
                        source = CorpusSource.HARVESTED_CATALOG,
                        thumbnailUrl = thumbnails.lastOrNull()?.url,
                    )
                }

            is AlbumsResult ->
                if (browseId.isBlank() || title.isBlank()) {
                    null
                } else {
                    SearchDocument(
                        canonicalId = browseId,
                        type = SearchEntityType.ALBUM,
                        title = title,
                        subtitle = artists.joinToString(", ") { it.name },
                        secondaryText = year,
                        source = CorpusSource.HARVESTED_CATALOG,
                        thumbnailUrl = thumbnails.lastOrNull()?.url,
                    )
                }

            is VideosResult ->
                if (videoId.isBlank() || title.isBlank()) {
                    null
                } else {
                    SearchDocument(
                        canonicalId = videoId,
                        type = SearchEntityType.VIDEO,
                        title = title,
                        subtitle = artists?.joinToString(", ") { it.name }.orEmpty(),
                        source = CorpusSource.HARVESTED_CATALOG,
                        thumbnailUrl = thumbnails?.lastOrNull()?.url,
                    )
                }

            is PlaylistsResult ->
                if (browseId.isBlank() || title.isBlank()) {
                    null
                } else {
                    SearchDocument(
                        canonicalId = browseId,
                        type = SearchEntityType.PLAYLIST,
                        title = title,
                        subtitle = author,
                        source = CorpusSource.HARVESTED_CATALOG,
                        thumbnailUrl = thumbnails.lastOrNull()?.url,
                    )
                }

            else -> null
        }
}
