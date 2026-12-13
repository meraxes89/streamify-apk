package com.maxrave.simpmusic.data.scraper

import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.PlaylistEntity
import com.maxrave.domain.data.entities.QueueEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.SongInfoEntity
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SetVideoIdEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.playlist.Author
import com.maxrave.domain.data.model.browse.playlist.PlaylistBrowse
import com.maxrave.domain.data.model.comments.YouTubeComment
import com.maxrave.domain.data.model.comments.YouTubeCommentsPage
import com.maxrave.domain.data.model.download.DownloadProgress
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.model.searchResult.SearchSuggestions
import com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint
import com.maxrave.domain.data.type.PlaylistType
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.LocalResource
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.type.ChartItem
import com.maxrave.domain.utils.YouTubeLikeStatus
import com.maxrave.domain.data.model.browse.playlist.PlaylistState
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.data.entities.YourYouTubePlaylistList
import com.maxrave.simpmusic.data.scraper.spotify.SpotifyPlaylistFetch
import com.maxrave.simpmusic.data.scraper.spotify.SpotifyPlaylistGateway
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import androidx.paging.PagingData
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Error-resilience contracts for the full import pipeline (#625, S17) —
 * the flow-level counterpart of [PlaylistImportManagerTest]'s pure matcher
 * cases: YouTube URL validation and load failures, partial resolution when
 * searches miss or throw, duplicate-query coalescing, and scraper failures
 * surfacing as ERROR progress — all against in-memory fakes, zero network.
 */
class PlaylistImportResilienceTest {
    // ── Fakes ────────────────────────────────────────────────────────────────

    private class FakePlaylistRepository(
        val fullPlaylistHandler: (String) -> Flow<Resource<PlaylistBrowse>>,
    ) : PlaylistRepository {
        var fullPlaylistCalls = 0

        override fun getAllPlaylists(limit: Int): Flow<List<PlaylistEntity>> = emptyFlow()

        override fun getPlaylist(id: String): Flow<PlaylistEntity?> = emptyFlow()

        override fun getLikedPlaylists(): Flow<List<PlaylistEntity>> = emptyFlow()

        override suspend fun insertPlaylist(playlistEntity: PlaylistEntity) {}

        override suspend fun insertAndReplacePlaylist(playlistEntity: PlaylistEntity) {}

        override suspend fun insertRadioPlaylist(playlistEntity: PlaylistEntity) {}

        override suspend fun updatePlaylistLiked(
            playlistId: String,
            likeStatus: Int,
        ) {}

        override suspend fun updatePlaylistInLibrary(
            inLibrary: LocalDateTime,
            playlistId: String,
        ) {}

        override suspend fun updatePlaylistDownloadState(
            playlistId: String,
            downloadState: Int,
        ) {}

        override fun getAllDownloadedPlaylist(): Flow<List<PlaylistType>> = emptyFlow()

        override fun getAllDownloadingPlaylist(): Flow<List<PlaylistType>> = emptyFlow()

        override fun getRadio(
            radioId: String,
            defaultDescription: String,
            radioString: String,
            viewString: String,
            originalTrack: SongEntity?,
            artist: com.maxrave.domain.data.entities.ArtistEntity?,
        ): Flow<Resource<Pair<PlaylistBrowse, String?>>> = emptyFlow()

        override fun getRDATRadioData(
            radioId: String,
            viewString: String,
        ): Flow<Resource<Pair<PlaylistBrowse, String?>>> = emptyFlow()

        override fun getFullPlaylistData(
            playlistId: String,
            viewString: String,
        ): Flow<Resource<PlaylistBrowse>> {
            fullPlaylistCalls++
            return fullPlaylistHandler(playlistId)
        }

        override fun getPlaylistData(
            playlistId: String,
            viewString: String,
        ): Flow<Resource<Pair<PlaylistBrowse, String?>>> = emptyFlow()

        override fun getLibraryPlaylist(): Flow<List<PlaylistsResult>?> = emptyFlow()

        override fun getMixedForYou(): Flow<List<PlaylistsResult>?> = emptyFlow()

        override fun updateYourYouTubePlaylistTitle(
            playlistId: String,
            newTitle: String,
        ): Flow<Resource<String>> = emptyFlow()

        override suspend fun insertYourYouTubePlaylist(yourYouTubePlaylist: YourYouTubePlaylistList) {}

        override fun getYourYouTubePlaylistList(emailPageId: String): Flow<YourYouTubePlaylistList?> = emptyFlow()

        override suspend fun deleteAllYourYouTubePlaylist() {}

        override fun getChartPlaylist(): Flow<Resource<List<ChartItem>>> = emptyFlow()
    }

    private class FakeLocalPlaylistRepository : LocalPlaylistRepository {
        val playlists = mutableListOf<LocalPlaylistEntity>()
        val pairs = mutableListOf<PairSongLocalPlaylist>()
        var nextId = 1L

        override fun getLocalPlaylist(id: Long): Flow<LocalResource<LocalPlaylistEntity?>> = emptyFlow()

        override fun getAllLocalPlaylists(): Flow<List<LocalPlaylistEntity>> = flowOf(playlists.toList())

        override suspend fun updateLocalPlaylistTracks(
            tracks: List<String>,
            id: Long,
        ) {}

        override suspend fun updateLocalPlaylistDownloadState(
            downloadState: Int,
            id: Long,
        ) {}

        override suspend fun updateLocalPlaylistYouTubePlaylistSyncState(
            id: Long,
            syncState: Int,
        ) {}

        override suspend fun insertPairSongLocalPlaylist(pairSongLocalPlaylist: PairSongLocalPlaylist) {
            pairs += pairSongLocalPlaylist
        }

        override fun getPlaylistPairSongByListPosition(
            playlistId: Long,
            listPosition: List<Int>,
        ): Flow<List<PairSongLocalPlaylist>?> = emptyFlow()

        override fun getPlaylistPairSongByOffset(
            playlistId: Long,
            offset: Int,
            filterState: FilterState,
        ): Flow<List<PairSongLocalPlaylist>?> = emptyFlow()

        override fun getPlaylistPairSongByTime(
            playlistId: Long,
            filterState: FilterState,
            localDateTime: LocalDateTime,
        ): Flow<List<PairSongLocalPlaylist>?> = emptyFlow()

        override fun getPlaylistPairOfSong(
            playlistId: Long,
            videoId: String,
        ): Flow<PairSongLocalPlaylist?> = emptyFlow()

        override fun changePositionOfSongInPlaylist(
            playlistId: Long,
            videoId: String,
            newPosition: Int,
        ): Flow<String> = emptyFlow()

        override fun moveItemInSyncedPlaylist(
            playlistId: Long,
            fromIndex: Int,
            toIndex: Int,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun moveItemInLocalPlaylist(
            playlistId: Long,
            fromIndex: Int,
            toIndex: Int,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun downloadStateFlow(id: Long): Flow<Int> = emptyFlow()

        override fun getAllDownloadingLocalPlaylists(): Flow<List<LocalPlaylistEntity>> = emptyFlow()

        override fun listTrackFlow(id: Long): Flow<List<String>> = emptyFlow()

        override fun searchTracks(
            id: Long,
            query: String,
            limit: Int,
        ): Flow<List<Pair<SongEntity, PairSongLocalPlaylist>>> = emptyFlow()

        override fun getTracksPaging(
            id: Long,
            filter: FilterState,
        ): Flow<PagingData<Pair<SongEntity, PairSongLocalPlaylist>>> = emptyFlow()

        override suspend fun getFullPlaylistTracks(id: Long): List<SongEntity> = emptyList()

        override suspend fun getListTrackVideoId(id: Long): List<String> = emptyList()

        override fun insertLocalPlaylist(
            localPlaylist: LocalPlaylistEntity,
            successMessage: String,
        ): Flow<LocalResource<String>> =
            flow {
                val id = nextId++
                playlists += localPlaylist.copy(id = id)
                emit(LocalResource.Success(successMessage))
            }

        override fun deleteLocalPlaylist(
            id: Long,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateTitleLocalPlaylist(
            id: Long,
            newTitle: String,
            updatedMessage: String,
            updatedYtMessage: String,
            errorMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateThumbnailLocalPlaylist(
            id: Long,
            newThumbnail: String,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateDownloadState(
            id: Long,
            downloadState: Int,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun syncYouTubePlaylistToLocalPlaylist(
            playlist: PlaylistState,
            tracks: List<Track>,
            successMessage: String,
            errorMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun syncLocalPlaylistToYouTubePlaylist(
            playlistId: Long,
            successMessage: String,
            errorMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun unsyncLocalPlaylist(
            id: Long,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateSyncState(
            id: Long,
            syncState: Int,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateYouTubePlaylistId(
            id: Long,
            youtubePlaylistId: String,
            successMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun updateListTrackSynced(id: Long): Flow<Boolean> = emptyFlow()

        override fun addTrackToLocalPlaylist(
            id: Long,
            song: SongEntity,
            successMessage: String,
            updatedYtMessage: String,
            errorMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun removeTrackFromLocalPlaylist(
            id: Long,
            song: SongEntity,
            successMessage: String,
            updatedYtMessage: String,
            errorMessage: String,
        ): Flow<LocalResource<String>> = emptyFlow()

        override fun getSuggestionsTrackForPlaylist(id: Long): Flow<LocalResource<Pair<String?, List<Track>>>> = emptyFlow()

        override fun reloadSuggestionPlaylist(reloadParams: String): Flow<LocalResource<Pair<String?, List<Track>>>> = emptyFlow()

        override fun getYouTubeSetVideoId(youtubePlaylistId: String): Flow<List<SetVideoIdEntity>> = emptyFlow()

        override fun addYouTubePlaylistItem(
            youtubePlaylistId: String,
            videoId: String,
        ): Flow<LocalResource<String>> = emptyFlow()
    }

    private class FakeSearchRepository(
        val songSearchHandler: (String) -> Flow<Resource<ArrayList<SongsResult>>>,
    ) : SearchRepository {
        val searches = mutableListOf<String>()

        override fun getSearchHistory(): Flow<List<SearchHistory>> = emptyFlow()

        override fun insertSearchHistory(searchHistory: SearchHistory): Flow<Long> = emptyFlow()

        override suspend fun deleteSearchHistory() {}

        override fun getSearchDataSong(query: String): Flow<Resource<ArrayList<SongsResult>>> {
            searches += query
            return songSearchHandler(query)
        }

        override fun getSearchDataVideo(query: String): Flow<Resource<ArrayList<VideosResult>>> = emptyFlow()

        override fun getSearchDataPodcast(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = emptyFlow()

        override fun getSearchDataFeaturedPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = emptyFlow()

        override fun getSearchDataArtist(query: String): Flow<Resource<ArrayList<ArtistsResult>>> = emptyFlow()

        override fun getSearchDataAlbum(query: String): Flow<Resource<ArrayList<AlbumsResult>>> = emptyFlow()

        override fun getSearchDataPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = emptyFlow()

        override fun getSuggestQuery(query: String): Flow<Resource<SearchSuggestions>> = emptyFlow()
    }

    private class RecordingSongRepository : SongRepository {
        var insertCalls = 0
        val insertedVideoIds = mutableListOf<String>()

        override fun getAllSongs(limit: Int): Flow<List<SongEntity>> = emptyFlow()

        override suspend fun setInLibrary(
            videoId: String,
            inLibrary: LocalDateTime,
        ) {}

        override fun getSongsByListVideoId(listVideoId: List<String>): Flow<List<SongEntity>> = emptyFlow()

        override fun getDownloadedSongs(): Flow<List<SongEntity>?> = emptyFlow()

        override fun getDownloadingSongs(): Flow<List<SongEntity>?> = emptyFlow()

        override fun getPreparingSongs(): Flow<List<SongEntity>> = emptyFlow()

        override fun getDownloadedVideoIdListFromListVideoIdAsFlow(listVideoId: List<String>): Flow<List<String>> = emptyFlow()

        override fun getLikedSongs(): Flow<List<SongEntity>> = emptyFlow()

        override fun getLikedSongsByArtist(channelId: String): Flow<List<SongEntity>> = emptyFlow()

        override suspend fun downloadAllLikedSongs(): Int = 0

        override suspend fun runSmartDownloads(count: Int): Int = 0

        override suspend fun clearSmartDownloads() {}

        override suspend fun clearHistoryAndOrphanedSongs(): Int = 0

        override fun getCanvasSong(max: Int): Flow<List<SongEntity>> = emptyFlow()

        override fun getSongById(id: String): Flow<SongEntity?> = emptyFlow()

        override fun getSongAsFlow(id: String): Flow<SongEntity?> = emptyFlow()

        override fun insertSong(songEntity: SongEntity): Flow<Long> =
            flow {
                insertCalls++
                insertedVideoIds += songEntity.videoId
                emit(insertCalls.toLong())
            }

        override fun updateThumbnailsSongEntity(
            thumbnail: String,
            videoId: String,
        ): Flow<Int> = emptyFlow()

        override fun updateVideoTypeSongEntity(
            videoType: String,
            videoId: String,
        ): Flow<Int> = emptyFlow()

        override suspend fun updateListenCount(videoId: String) {}

        override suspend fun resetTotalPlayTime(videoId: String) {}

        override suspend fun updateLikeStatus(
            videoId: String,
            likeStatus: Int,
        ) {}

        override fun updateSongInLibrary(
            inLibrary: LocalDateTime,
            videoId: String,
        ): Flow<Int> = emptyFlow()

        override suspend fun updateDurationSeconds(
            durationSeconds: Int,
            videoId: String,
        ) {}

        override fun getMostPlayedSongs(): Flow<List<SongEntity>> = emptyFlow()

        override suspend fun updateDownloadState(
            videoId: String,
            downloadState: Int,
        ) {}

        override suspend fun insertSongInfo(songInfo: SongInfoEntity) {}

        override suspend fun getSongInfoEntity(videoId: String): Flow<SongInfoEntity?> = emptyFlow()

        override suspend fun recoverQueue(temp: List<Track>) {}

        override suspend fun removeQueue() {}

        override suspend fun getSavedQueue(): Flow<List<QueueEntity>?> = emptyFlow()

        override fun getContinueTrack(
            playlistId: String,
            continuation: String,
            fromPlaylist: Boolean,
        ): Flow<Pair<ArrayList<Track>?, String?>> = emptyFlow()

        override fun getSongInfo(videoId: String): Flow<SongInfoEntity?> = emptyFlow()

        override suspend fun getLikeStatus(videoId: String): Flow<YouTubeLikeStatus> = emptyFlow()

        override suspend fun addToYouTubeLiked(mediaId: String?): Flow<Int> = emptyFlow()

        override suspend fun addToYouTubeDisliked(mediaId: String?): Flow<Int> = emptyFlow()

        override suspend fun removeFromYouTubeLiked(mediaId: String?): Flow<Int> = emptyFlow()

        override fun downloadToFile(
            track: Track,
            path: String,
            videoId: String,
            isVideo: Boolean,
        ): Flow<DownloadProgress> = emptyFlow()

        override fun getRelatedData(videoId: String): Flow<Resource<Pair<List<Track>, String?>>> = emptyFlow()

        override fun getComments(videoId: String): Flow<Resource<YouTubeCommentsPage?>> = emptyFlow()

        override fun getCommentsPage(token: String): Flow<Resource<YouTubeCommentsPage>> = emptyFlow()

        override fun postComment(
            createCommentParams: String,
            text: String,
        ): Flow<Resource<YouTubeComment?>> = emptyFlow()

        override fun postCommentReply(
            createReplyParams: String,
            text: String,
        ): Flow<Resource<YouTubeComment?>> = emptyFlow()

        override fun performCommentAction(action: String): Flow<Resource<Unit>> = emptyFlow()

        override fun getRadioFromEndpoint(endpoint: YouTubeWatchEndpoint): Flow<Resource<Pair<List<Track>, String?>>> = emptyFlow()
    }

    private class FakeSpotifyGateway(
        private val fetch: SpotifyPlaylistFetch? = null,
        private val error: Exception? = null,
    ) : SpotifyPlaylistGateway {
        override suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylistFetch {
            error?.let { throw it }
            return fetch ?: SpotifyPlaylistFetch(null, emptyList(), null, isPartial = true)
        }
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private fun track(
        videoId: String,
        title: String,
    ): Track =
        Track(
            album = null,
            artists = emptyList(),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = false,
            likeStatus = null,
            // toSongEntity() runs thumbnails?.last() — an empty list would throw.
            thumbnails = null,
            title = title,
            videoId = videoId,
            videoType = null,
            category = null,
            feedbackTokens = null,
            resultType = null,
        )

    private fun playlist(vararg tracks: Track): PlaylistBrowse =
        PlaylistBrowse(
            author = Author("UC_author", "Author"),
            description = null,
            duration = "6:00",
            durationSeconds = 360,
            id = "PL_list",
            privacy = "public",
            thumbnails = emptyList(),
            title = "Imported YT Playlist",
            trackCount = tracks.size,
            tracks = tracks.toList(),
            year = "2026",
        )

    private fun songResult(
        videoId: String,
        durationSeconds: Int,
    ): SongsResult =
        SongsResult(
            album = null,
            artists = listOf(Artist(id = "a1", name = "Artist")),
            category = "Song",
            duration = "3:00",
            durationSeconds = durationSeconds,
            feedbackTokens = null,
            isExplicit = false,
            resultType = "Song",
            // toTrack().toSongEntity() runs thumbnails?.last() — keep it null, not empty.
            thumbnails = null,
            title = "Title",
            videoId = videoId,
            videoType = null,
            year = "",
        )

    // ── YouTube import path ──────────────────────────────────────────────────

    @Test
    fun youtubeImportCompletesSavesSongsAndPlaylistPairs() =
        runTest {
            val playlistRepository =
                FakePlaylistRepository { flowOf(Resource.Success(playlist(track("vid_a", "Song A"), track("vid_b", "Song B")))) }
            val local = FakeLocalPlaylistRepository()
            val songs = RecordingSongRepository()
            val manager =
                PlaylistImportManager(
                    playlistRepository = playlistRepository,
                    searchRepository = FakeSearchRepository { flowOf(Resource.Success(arrayListOf())) },
                    songRepository = songs,
                    localPlaylistRepository = local,
                )

            val progress = manager.importPlaylistFromUrl("https://www.youtube.com/playlist?list=PL_list&t=1").toList()

            assertEquals(1, playlistRepository.fullPlaylistCalls)
            val saving = progress.first { it.stage == ImportStage.SAVING }
            assertEquals(2, saving.totalTracks)
            assertEquals(2, saving.resolvedTracks)
            val completed = progress.last()
            assertEquals(ImportStage.COMPLETED, completed.stage)
            assertEquals(2, completed.totalTracks)
            assertEquals(2, completed.resolvedTracks)
            assertNotNull(completed.playlistId)
            assertEquals(2, songs.insertCalls)
            // The created playlist carries both resolved ids and both pair rows.
            val created = local.playlists.single()
            assertEquals(listOf("vid_a", "vid_b"), created.tracks)
            assertEquals(2, local.pairs.size)
            assertTrue(local.pairs.all { it.playlistId == completed.playlistId })
        }

    @Test
    fun youtubeUrlWithoutAListIdIsRejectedBeforeAnyRepositoryCall() =
        runTest {
            val playlistRepository = FakePlaylistRepository { flowOf(Resource.Success(playlist())) }
            val local = FakeLocalPlaylistRepository()
            val manager =
                PlaylistImportManager(
                    playlistRepository = playlistRepository,
                    searchRepository = FakeSearchRepository { flowOf(Resource.Success(arrayListOf())) },
                    songRepository = RecordingSongRepository(),
                    localPlaylistRepository = local,
                )

            val progress = manager.importPlaylistFromUrl("https://www.youtube.com/watch?v=vid_x").toList()

            val error = progress.last()
            assertEquals(ImportStage.ERROR, error.stage)
            assertEquals("Invalid YouTube playlist URL", error.errorMessage)
            assertEquals(0, playlistRepository.fullPlaylistCalls)
            assertTrue(local.playlists.isEmpty())
        }

    @Test
    fun youtubePlaylistLoadFailureSurfacesTheRepositoryMessage() =
        runTest {
            val playlistRepository = FakePlaylistRepository { flowOf(Resource.Error("Playlist not found")) }
            val manager =
                PlaylistImportManager(
                    playlistRepository = playlistRepository,
                    searchRepository = FakeSearchRepository { flowOf(Resource.Success(arrayListOf())) },
                    songRepository = RecordingSongRepository(),
                    localPlaylistRepository = FakeLocalPlaylistRepository(),
                )

            val progress = manager.importPlaylistFromUrl("https://youtube.com/playlist?list=PL_missing").toList()

            val error = progress.last()
            assertEquals(ImportStage.ERROR, error.stage)
            assertEquals("Playlist not found", error.errorMessage)
        }

    // ── External (Spotify) import path ───────────────────────────────────────

    private fun spotifyScraper(fetch: SpotifyPlaylistFetch? = null): ExternalPlaylistScraper =
        ExternalPlaylistScraper(spotifyPlaylistGateway = FakeSpotifyGateway(fetch))

    @Test
    fun externalImportSurvivesSearchMissesAndFailuresToCompletePartially() =
        runTest {
            val scraper =
                spotifyScraper(
                    SpotifyPlaylistFetch(
                        name = "Mixed Bag",
                        tracks =
                            listOf(
                                ScrapedTrack(title = "Hits Different", artist = "Taylor Swift", durationSec = 160),
                                ScrapedTrack(title = "No Result Song", artist = "Unknown Artist", durationSec = 200),
                                ScrapedTrack(title = "Exploding Song", artist = "Broken Artist", durationSec = 220),
                            ),
                        totalCount = 3,
                        isPartial = false,
                    ),
                )
            val search =
                FakeSearchRepository { query ->
                    when {
                        // A failed search arrives as an Error resource in production; a
                        // synchronously throwing handler would kill the batch's child
                        // coroutine (and with it the whole import) instead of resolving
                        // to an unresolved track.
                        query.contains("Exploding") -> flowOf(Resource.Error("search backend exploded"))

                        query.contains("No Result") -> flowOf(Resource.Success(arrayListOf()))

                        else ->
                            flowOf(
                                Resource.Success(
                                    arrayListOf(
                                        // First candidate is a live cut of the wrong length;
                                        // the matcher must land on the studio cut.
                                        songResult("vid_live", 260),
                                        songResult("vid_studio", 162),
                                    ),
                                ),
                            )
                    }
                }
            val songs = RecordingSongRepository()
            val local = FakeLocalPlaylistRepository()
            val manager =
                PlaylistImportManager(
                    externalScraper = scraper,
                    playlistRepository = FakePlaylistRepository { flowOf(Resource.Success(playlist())) },
                    searchRepository = search,
                    songRepository = songs,
                    localPlaylistRepository = local,
                )

            val progress = manager.importPlaylistFromUrl("https://open.spotify.com/playlist/mixed").toList()

            val saving = progress.first { it.stage == ImportStage.SAVING }
            assertEquals(3, saving.totalTracks)
            assertEquals(1, saving.resolvedTracks)

            val completed = progress.last()
            assertEquals(ImportStage.COMPLETED, completed.stage)
            assertEquals(3, completed.totalTracks)
            assertEquals(1, completed.resolvedTracks)

            // Only the duration-matched studio cut made it in.
            val created = local.playlists.single()
            assertEquals(listOf("vid_studio"), created.tracks)
            assertEquals(1, songs.insertCalls)
        }

    @Test
    fun duplicateScrapedTracksAreResolvedWithASingleSearch() =
        runTest {
            val scraper =
                spotifyScraper(
                    SpotifyPlaylistFetch(
                        name = "Repeat",
                        tracks =
                            listOf(
                                ScrapedTrack(title = "Same Song", artist = "Same Artist", durationSec = 180),
                                ScrapedTrack(title = "Same Song", artist = "Same Artist", durationSec = 180),
                                ScrapedTrack(title = "Other Song", artist = "Other Artist", durationSec = 200),
                            ),
                        totalCount = 3,
                        isPartial = false,
                    ),
                )
            val search =
                FakeSearchRepository { query ->
                    flowOf(
                        Resource.Success(
                            arrayListOf(songResult("vid_" + query.replace(" ", "_"), 180)),
                        ),
                    )
                }
            val local = FakeLocalPlaylistRepository()
            val manager =
                PlaylistImportManager(
                    externalScraper = scraper,
                    playlistRepository = FakePlaylistRepository { flowOf(Resource.Success(playlist())) },
                    searchRepository = search,
                    songRepository = RecordingSongRepository(),
                    localPlaylistRepository = local,
                )

            val progress = manager.importPlaylistFromUrl("https://open.spotify.com/playlist/repeat").toList()

            val completed = progress.last()
            assertEquals(ImportStage.COMPLETED, completed.stage)
            assertEquals(3, completed.totalTracks)
            // All three rows resolved — the identical pair through one shared lookup.
            assertEquals(3, completed.resolvedTracks)
            assertEquals(2, search.searches.size)
            assertNotEquals(
                search.searches.first(),
                search.searches.last(),
            )
        }

    @Test
    fun emptyAndFailedGatewayScrapesFallThroughDeadEmbedTiersToErrorProgress() =
        runTest {
            // Both cases stay offline: an empty gateway fetch and a throwing gateway
            // both fall through to the embed tiers, which the mock client serves with
            // nothing — the scraper's terminal error is exactly what surfaces.
            fun deadEmbedScraper(gateway: SpotifyPlaylistGateway): ExternalPlaylistScraper =
                ExternalPlaylistScraper(
                    client =
                        io.ktor.client.HttpClient(
                            io.ktor.client.engine.mock.MockEngine {
                                io.ktor.client.engine.mock.respond("<html>no embed tracks here</html>")
                            },
                        ),
                    spotifyPlaylistGateway = gateway,
                )

            val emptyManager =
                PlaylistImportManager(
                    externalScraper = deadEmbedScraper(FakeSpotifyGateway(SpotifyPlaylistFetch("Nothing", emptyList(), 0, isPartial = false))),
                    playlistRepository = FakePlaylistRepository { flowOf(Resource.Success(playlist())) },
                    searchRepository = FakeSearchRepository { flowOf(Resource.Success(arrayListOf())) },
                    songRepository = RecordingSongRepository(),
                    localPlaylistRepository = FakeLocalPlaylistRepository(),
                )
            val empty = emptyManager.importPlaylistFromUrl("https://open.spotify.com/playlist/nothing").toList().last()
            assertEquals(ImportStage.ERROR, empty.stage)
            assertEquals("Failed to extract tracks from Spotify link. Ensure the playlist is public.", empty.errorMessage)

            val brokenManager =
                PlaylistImportManager(
                    externalScraper = deadEmbedScraper(FakeSpotifyGateway(error = RuntimeException("pathfinder down"))),
                    playlistRepository = FakePlaylistRepository { flowOf(Resource.Success(playlist())) },
                    searchRepository = FakeSearchRepository { flowOf(Resource.Success(arrayListOf())) },
                    songRepository = RecordingSongRepository(),
                    localPlaylistRepository = FakeLocalPlaylistRepository(),
                )
            val broken = brokenManager.importPlaylistFromUrl("https://open.spotify.com/playlist/broken").toList().last()
            assertEquals(ImportStage.ERROR, broken.stage)
            assertEquals("Failed to extract tracks from Spotify link. Ensure the playlist is public.", broken.errorMessage)
        }
}
