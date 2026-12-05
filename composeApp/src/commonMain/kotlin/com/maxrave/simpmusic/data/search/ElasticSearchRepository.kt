package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.model.searchResult.SearchSuggestions
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.type.SearchResultType
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow

/**
 * `composeApp`-owned decorator over upstream [SearchRepository] that eliminates the 21-request
 * `searchAll()` fan-out (via [UnfilteredYtMusicSearchSource]), adds LRU-TTL caching + SWR
 * ([SearchQueryCache]), and coalesces duplicate in-flight requests—leaving `core/` untouched.
 */
class ElasticSearchRepository(
    private val delegate: SearchRepository,
    private val unfilteredSource: UnfilteredYtMusicSearchSource? = null,
    private val cache: SearchQueryCache = SearchQueryCache(),
) : SearchRepository {
    override fun getSearchHistory(): Flow<List<SearchHistory>> = delegate.getSearchHistory()

    override fun insertSearchHistory(searchHistory: SearchHistory): Flow<Long> =
        delegate.insertSearchHistory(searchHistory)

    override suspend fun deleteSearchHistory() = delegate.deleteSearchHistory()

    fun searchAllUnfiltered(query: String): Flow<Resource<UnfilteredSearchBundle>> =
        flow {
            val norm = cache.normalizeQuery(query)
            if (norm.isEmpty()) {
                emit(Resource.Success(emptyBundle()))
                return@flow
            }

            val key = "ALL:$norm"
            when (val lookup = cache.getQuery<UnfilteredSearchBundle>(key)) {
                is CacheLookup.Fresh -> {
                    emit(Resource.Success(lookup.value))
                    return@flow
                }

                is CacheLookup.Stale -> {
                    emit(Resource.Success(lookup.value))
                }

                is CacheLookup.Miss -> Unit
            }

            val result =
                cache.coalesce(key) {
                    val primary = unfilteredSource?.searchUnfiltered(query)?.getOrNull()
                    if (primary != null && !primary.isEmpty) {
                        Resource.Success(primary)
                    } else {
                        // Safe 2-call fallback if unfiltered returns empty or is unavailable (e.g. Wasm)
                        fallbackSongsAndArtists(query)
                    }
                }

            if (result is Resource.Success && result.data != null) {
                cache.putQuery(key, result.data!!)
            }
            emit(result)
        }

    override fun getSearchDataSong(query: String): Flow<Resource<ArrayList<SongsResult>>> =
        cachedSearch("SONG", query) { delegate.getSearchDataSong(query) }

    override fun getSearchDataVideo(query: String): Flow<Resource<ArrayList<VideosResult>>> =
        cachedSearch("VIDEO", query) { delegate.getSearchDataVideo(query) }

    override fun getSearchDataPodcast(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> =
        cachedSearch("PODCAST", query) { delegate.getSearchDataPodcast(query) }

    override fun getSearchDataFeaturedPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> =
        cachedSearch("FEATURED_PLAYLIST", query) { delegate.getSearchDataFeaturedPlaylist(query) }

    override fun getSearchDataArtist(query: String): Flow<Resource<ArrayList<ArtistsResult>>> =
        cachedSearch("ARTIST", query) { delegate.getSearchDataArtist(query) }

    override fun getSearchDataAlbum(query: String): Flow<Resource<ArrayList<AlbumsResult>>> =
        cachedSearch("ALBUM", query) { delegate.getSearchDataAlbum(query) }

    override fun getSearchDataPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> =
        cachedSearch("PLAYLIST", query) { delegate.getSearchDataPlaylist(query) }

    override fun getSuggestQuery(query: String): Flow<Resource<SearchSuggestions>> =
        flow {
            val norm = cache.normalizeQuery(query)
            if (norm.isEmpty()) {
                emit(Resource.Success(SearchSuggestions(emptyList(), emptyList())))
                return@flow
            }
            when (val lookup = cache.getSuggestions(query)) {
                is CacheLookup.Fresh -> {
                    emit(Resource.Success(lookup.value))
                    return@flow
                }

                else -> Unit
            }
            val result =
                cache.coalesce("SUGGEST:$norm") {
                    delegate.getSuggestQuery(query).firstOrNull()
                        ?: Resource.Error("Suggestion request failed")
                }
            if (result is Resource.Success && result.data != null) {
                cache.putSuggestions(query, result.data!!)
            }
            emit(result)
        }

    private fun <T : Any> cachedSearch(
        prefix: String,
        query: String,
        remoteCall: () -> Flow<Resource<T>>,
    ): Flow<Resource<T>> =
        flow {
            val norm = cache.normalizeQuery(query)
            val key = "$prefix:$norm"
            when (val lookup = cache.getQuery<T>(key)) {
                is CacheLookup.Fresh -> {
                    emit(Resource.Success(lookup.value))
                    return@flow
                }

                is CacheLookup.Stale -> {
                    emit(Resource.Success(lookup.value))
                }

                is CacheLookup.Miss -> Unit
            }

            val result =
                cache.coalesce(key) {
                    remoteCall().firstOrNull() ?: Resource.Error("Search failed")
                }
            if (result is Resource.Success && result.data != null) {
                cache.putQuery(key, result.data!!)
            }
            emit(result)
        }

    private suspend fun fallbackSongsAndArtists(query: String): Resource<UnfilteredSearchBundle> {
        val songsRes = delegate.getSearchDataSong(query).firstOrNull()
        val artistsRes = delegate.getSearchDataArtist(query).firstOrNull()
        val songs = (songsRes as? Resource.Success)?.data ?: arrayListOf()
        val artists = (artistsRes as? Resource.Success)?.data ?: arrayListOf()

        if (songs.isEmpty() && artists.isEmpty()) {
            val errMsg = (songsRes as? Resource.Error)?.message ?: (artistsRes as? Resource.Error)?.message
            if (errMsg != null) return Resource.Error(errMsg)
        }

        val combined = ArrayList<SearchResultType>(artists.size + songs.size)
        combined.addAll(artists.take(3))
        combined.addAll(songs)
        return Resource.Success(
            UnfilteredSearchBundle(
                allItems = combined,
                songs = songs,
                artists = artists,
                albums = arrayListOf(),
                videos = arrayListOf(),
                playlists = arrayListOf(),
                podcasts = arrayListOf(),
            ),
        )
    }

    private fun emptyBundle(): UnfilteredSearchBundle =
        UnfilteredSearchBundle(
            allItems = emptyList(),
            songs = arrayListOf(),
            artists = arrayListOf(),
            albums = arrayListOf(),
            videos = arrayListOf(),
            playlists = arrayListOf(),
            podcasts = arrayListOf(),
        )
}
