package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.ArtistMotionEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.FollowedArtistSingleAndAlbum
import com.maxrave.domain.data.entities.QueueEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.SongInfoEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.data.entities.analytics.query.TopPlayedAlbum
import com.maxrave.domain.data.entities.analytics.query.TopPlayedArtist
import com.maxrave.domain.data.entities.analytics.query.TopPlayedArtistTime
import com.maxrave.domain.data.entities.analytics.query.TopPlayedTracks
import com.maxrave.domain.data.model.analytics.AnalyticsPeriodStats
import com.maxrave.domain.data.model.browse.album.AlbumBrowse
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.comments.YouTubeComment
import com.maxrave.domain.data.model.comments.YouTubeCommentsPage
import com.maxrave.domain.data.model.download.DownloadProgress
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.ArtistSongsPage
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.YouTubeLikeStatus
import com.maxrave.simpmusic.ui.screen.library.LibraryDynamicPlaylistType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryDynamicPlaylistViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun getArtistLikedSongCancelsPreviousCollectorAndPreventsStaleOverwrite() =
        runTest(testDispatcher) {
            val songRepo = FakeSongRepository()
            val artistRepo =
                FakeArtistRepository(
                    artistsById =
                        mapOf(
                            "artist_A" to ArtistEntity(channelId = "artist_A", name = "Artist A", thumbnails = null),
                            "artist_B" to ArtistEntity(channelId = "artist_B", name = "Artist B", thumbnails = null),
                        ),
                )
            val vm =
                LibraryDynamicPlaylistViewModel(
                    songRepository = songRepo,
                    artistRepository = artistRepo,
                    analyticsRepository = FakeAnalyticsRepository(),
                    cacheRepository = FakeCacheRepository(),
                    albumRepository = FakeAlbumRepository(),
                    sortDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            vm.getArtistLikedSong(LibraryDynamicPlaylistType.ArtistLiked("artist_A"))
            advanceUntilIdle()

            val songA1 = testSong("a1", favoriteAt = LocalDateTime(2025, 1, 1, 12, 0))
            songRepo.artistLikedFlows.getValue("artist_A").emit(listOf(songA1))
            advanceUntilIdle()

            assertEquals("Artist A", vm.artistLikedName.value)
            assertEquals(listOf("a1"), vm.listArtistLikedSong.value.map { it.videoId })
            assertEquals(1, songRepo.activeArtistLikedCollectors)
            assertEquals(1, songRepo.maxConcurrentArtistLikedCollectors)

            // Switch to artist B while artist A's flow stays open: previous collector must be cancelled.
            vm.getArtistLikedSong(LibraryDynamicPlaylistType.ArtistLiked("artist_B"))
            advanceUntilIdle()

            assertEquals("Artist B", vm.artistLikedName.value)
            assertEquals(1, songRepo.activeArtistLikedCollectors)
            assertEquals(1, songRepo.maxConcurrentArtistLikedCollectors)

            val songB1 = testSong("b1", favoriteAt = LocalDateTime(2025, 1, 1, 10, 0))
            val songB2 = testSong("b2", favoriteAt = LocalDateTime(2025, 1, 2, 10, 0))
            songRepo.artistLikedFlows.getValue("artist_B").emit(listOf(songB1, songB2))
            // Late emission on artist A's flow must not overwrite artist B's list.
            songRepo.artistLikedFlows.getValue("artist_A").emit(
                listOf(testSong("a_stale", favoriteAt = LocalDateTime(2025, 1, 3, 10, 0))),
            )
            advanceUntilIdle()

            assertEquals(listOf("b2", "b1"), vm.listArtistLikedSong.value.map { it.videoId })
        }

    @Test
    fun getCachedSongCancelsStaleFlightFiltersDownloadedAndSortsDescending() =
        runTest(testDispatcher) {
            val firstGate = CompletableDeferred<List<String>>()
            val secondGate = CompletableDeferred<List<String>>()
            var callCount = 0
            val cacheRepo =
                object : FakeCacheRepository() {
                    override suspend fun getFullyCachedSongIds(): List<String> {
                        callCount++
                        return if (callCount == 1) firstGate.await() else secondGate.await()
                    }
                }
            val songRepo =
                FakeSongRepository().apply {
                    songsByIdsHandler = { ids ->
                        val all =
                            listOf(
                                testSong(
                                    "cached_old",
                                    inLibrary = LocalDateTime(2025, 1, 1, 10, 0),
                                    downloadState = DownloadState.STATE_NOT_DOWNLOADED,
                                ),
                                testSong(
                                    "cached_new",
                                    inLibrary = LocalDateTime(2025, 1, 3, 10, 0),
                                    downloadState = DownloadState.STATE_NOT_DOWNLOADED,
                                ),
                                testSong(
                                    "downloaded",
                                    inLibrary = LocalDateTime(2025, 1, 4, 10, 0),
                                    downloadState = DownloadState.STATE_DOWNLOADED,
                                ),
                                testSong(
                                    "stale_only",
                                    inLibrary = LocalDateTime(2025, 1, 5, 10, 0),
                                    downloadState = DownloadState.STATE_NOT_DOWNLOADED,
                                ),
                            )
                        flowOf(all.filter { it.videoId in ids })
                    }
                }
            val vm =
                LibraryDynamicPlaylistViewModel(
                    songRepository = songRepo,
                    artistRepository = FakeArtistRepository(),
                    analyticsRepository = FakeAnalyticsRepository(),
                    cacheRepository = cacheRepo,
                    albumRepository = FakeAlbumRepository(),
                    sortDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            vm.getCachedSong()
            testScheduler.runCurrent()
            vm.getCachedSong()
            testScheduler.runCurrent()

            secondGate.complete(listOf("cached_old", "cached_new", "downloaded"))
            firstGate.complete(listOf("stale_only"))
            advanceUntilIdle()

            assertEquals(listOf("cached_new", "cached_old"), vm.listCachedSong.value.map { it.videoId })
        }

    private fun testSong(
        videoId: String,
        favoriteAt: LocalDateTime = LocalDateTime(2025, 1, 1, 0, 0),
        inLibrary: LocalDateTime = LocalDateTime(2025, 1, 1, 0, 0),
        downloadState: Int = DownloadState.STATE_NOT_DOWNLOADED,
    ): SongEntity =
        SongEntity(
            videoId = videoId,
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            title = "Title $videoId",
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            downloadState = downloadState,
            favoriteAt = favoriteAt,
            inLibrary = inLibrary,
        )

    private class FakeSongRepository : SongRepository {
        val artistLikedFlows = mutableMapOf<String, MutableSharedFlow<List<SongEntity>>>()
        var activeArtistLikedCollectors = 0
        var maxConcurrentArtistLikedCollectors = 0
        var songsByIdsHandler: (List<String>) -> Flow<List<SongEntity>> = { flowOf(emptyList()) }

        override fun getLikedSongsByArtist(channelId: String): Flow<List<SongEntity>> {
            val shared = artistLikedFlows.getOrPut(channelId) { MutableSharedFlow(replay = 0) }
            return flow {
                shared.collect { emit(it) }
            }.onStart {
                activeArtistLikedCollectors++
                if (activeArtistLikedCollectors > maxConcurrentArtistLikedCollectors) {
                    maxConcurrentArtistLikedCollectors = activeArtistLikedCollectors
                }
            }.onCompletion {
                activeArtistLikedCollectors--
            }
        }

        override fun getSongsByListVideoId(listVideoId: List<String>): Flow<List<SongEntity>> = songsByIdsHandler(listVideoId)

        override fun getLikedSongs(): Flow<List<SongEntity>> = emptyFlow()

        override fun getMostPlayedSongs(): Flow<List<SongEntity>> = emptyFlow()

        override fun getDownloadedSongs(): Flow<List<SongEntity>?> = emptyFlow()

        override fun getAllSongs(limit: Int): Flow<List<SongEntity>> = emptyFlow()

        override suspend fun setInLibrary(videoId: String, inLibrary: LocalDateTime) {}

        override fun getDownloadingSongs(): Flow<List<SongEntity>?> = emptyFlow()

        override fun getPreparingSongs(): Flow<List<SongEntity>> = emptyFlow()

        override fun getDownloadedVideoIdListFromListVideoIdAsFlow(listVideoId: List<String>): Flow<List<String>> = emptyFlow()

        override suspend fun downloadAllLikedSongs(): Int = 0

        override suspend fun runSmartDownloads(count: Int): Int = 0

        override suspend fun clearSmartDownloads() {}

        override suspend fun clearHistoryAndOrphanedSongs(): Int = 0

        override fun getCanvasSong(max: Int): Flow<List<SongEntity>> = emptyFlow()

        override fun getSongById(id: String): Flow<SongEntity?> = emptyFlow()

        override fun getSongAsFlow(id: String): Flow<SongEntity?> = emptyFlow()

        override fun insertSong(songEntity: SongEntity): Flow<Long> = emptyFlow()

        override fun updateThumbnailsSongEntity(thumbnail: String, videoId: String): Flow<Int> = emptyFlow()

        override fun updateVideoTypeSongEntity(videoType: String, videoId: String): Flow<Int> = emptyFlow()

        override suspend fun updateListenCount(videoId: String) {}

        override suspend fun resetTotalPlayTime(videoId: String) {}

        override suspend fun updateLikeStatus(videoId: String, likeStatus: Int) {}

        override fun updateSongInLibrary(inLibrary: LocalDateTime, videoId: String): Flow<Int> = emptyFlow()

        override suspend fun updateDurationSeconds(durationSeconds: Int, videoId: String) {}

        override suspend fun updateDownloadState(videoId: String, downloadState: Int) {}

        override suspend fun insertSongInfo(songInfo: SongInfoEntity) {}

        override suspend fun getSongInfoEntity(videoId: String): Flow<SongInfoEntity?> = emptyFlow()

        override suspend fun recoverQueue(temp: List<Track>) {}

        override suspend fun removeQueue() {}

        override suspend fun getSavedQueue(): Flow<List<QueueEntity>?> = emptyFlow()

        override fun getContinueTrack(playlistId: String, continuation: String, fromPlaylist: Boolean): Flow<Pair<ArrayList<Track>?, String?>> =
            emptyFlow()

        override fun getSongInfo(videoId: String): Flow<SongInfoEntity?> = emptyFlow()

        override suspend fun getLikeStatus(videoId: String): Flow<YouTubeLikeStatus> = emptyFlow()

        override suspend fun addToYouTubeLiked(mediaId: String?): Flow<Int> = emptyFlow()

        override suspend fun addToYouTubeDisliked(mediaId: String?): Flow<Int> = emptyFlow()

        override suspend fun removeFromYouTubeLiked(mediaId: String?): Flow<Int> = emptyFlow()

        override fun downloadToFile(track: Track, path: String, videoId: String, isVideo: Boolean): Flow<DownloadProgress> = emptyFlow()

        override fun getRelatedData(videoId: String): Flow<Resource<Pair<List<Track>, String?>>> = emptyFlow()

        override fun getComments(videoId: String): Flow<Resource<YouTubeCommentsPage?>> = emptyFlow()

        override fun getCommentsPage(token: String): Flow<Resource<YouTubeCommentsPage>> = emptyFlow()

        override fun postComment(createCommentParams: String, text: String): Flow<Resource<YouTubeComment?>> = emptyFlow()

        override fun postCommentReply(createReplyParams: String, text: String): Flow<Resource<YouTubeComment?>> = emptyFlow()

        override fun performCommentAction(action: String): Flow<Resource<Unit>> = emptyFlow()

        override fun getRadioFromEndpoint(endpoint: YouTubeWatchEndpoint): Flow<Resource<Pair<List<Track>, String?>>> = emptyFlow()
    }

    private class FakeArtistRepository(
        private val artistsById: Map<String, ArtistEntity> = emptyMap(),
    ) : ArtistRepository {
        override fun getArtistById(id: String): Flow<ArtistEntity?> = flowOf(artistsById[id])

        override fun getFollowedArtists(): Flow<List<ArtistEntity>> = emptyFlow()

        override fun getAllArtists(limit: Int): Flow<List<ArtistEntity>> = emptyFlow()

        override suspend fun insertArtist(artistEntity: ArtistEntity) {}

        override suspend fun updateArtistImage(channelId: String, thumbnail: String) {}

        override suspend fun updateArtistNameLogo(channelId: String, nameLogoUrl: String?, nameLogoColor: String?) {}

        override suspend fun getArtistMotion(channelId: String): ArtistMotionEntity? = null

        override suspend fun upsertArtistMotion(motion: ArtistMotionEntity) {}

        override suspend fun updateFollowedStatus(channelId: String, followedStatus: Int): Boolean? = null

        override fun syncFollowedArtistsToYouTube(): Flow<Pair<Int, Int>> = emptyFlow()

        override suspend fun updateArtistInLibrary(inLibrary: LocalDateTime, channelId: String) {}

        override fun getArtistData(channelId: String): Flow<Resource<ArtistBrowse>> = emptyFlow()

        override suspend fun getArtistSongsContinuation(continuation: String): Resource<ArtistSongsPage> = Resource.Error("unused")
    }

    private class FakeAnalyticsRepository : AnalyticsRepository {
        override suspend fun insertPlaybackEvent(
            videoId: String,
            channelIds: List<String>,
            albumBrowseId: String?,
            durationSecond: Long,
            listenedSecond: Long,
            syncId: String?,
            recordSync: Boolean,
        ): Flow<Long> = emptyFlow()

        override suspend fun getPlaybackEventsByOffset(offset: Int, limit: Int): Flow<List<PlaybackEventEntity>> = emptyFlow()

        override suspend fun getPlaybackEventsByOffsetAndTimestamp(
            offset: Int,
            limit: Int,
            cutoffTimestamp: LocalDateTime,
        ): Flow<List<PlaybackEventEntity>> = emptyFlow()

        override suspend fun deleteOldPlaybackEvents(cutoffTimestamp: LocalDateTime) {}

        override suspend fun queryTopPlayedSongsLastXDays(x: Int): Flow<List<TopPlayedTracks>> = emptyFlow()

        override suspend fun queryTopPlayedSongsInRange(
            startTimestamp: LocalDateTime,
            endTimestamp: LocalDateTime,
        ): Flow<List<TopPlayedTracks>> = emptyFlow()

        override suspend fun queryTopArtistsLastXDays(x: Int): Flow<List<TopPlayedArtist>> = emptyFlow()

        override suspend fun queryTopArtistsInRange(
            startTimestamp: LocalDateTime,
            endTimestamp: LocalDateTime,
        ): Flow<List<TopPlayedArtist>> = emptyFlow()

        override suspend fun queryTopArtistsWithTimeInRange(
            startTimestamp: LocalDateTime,
            endTimestamp: LocalDateTime,
        ): Flow<List<TopPlayedArtistTime>> = emptyFlow()

        override suspend fun queryTopAlbumsLastXDays(x: Int): Flow<List<TopPlayedAlbum>> = emptyFlow()

        override suspend fun queryTopAlbumsInRange(
            startTimestamp: LocalDateTime,
            endTimestamp: LocalDateTime,
        ): Flow<List<TopPlayedAlbum>> = emptyFlow()

        override suspend fun getTotalPlaybackEventCount(): Flow<Long> = emptyFlow()

        override suspend fun getTotalEventArtistCount(): Flow<Long> = emptyFlow()

        override suspend fun getTotalListeningTimeInSeconds(): Flow<Long> = emptyFlow()

        override suspend fun getPlaybackEventCountInRange(startTimestamp: LocalDateTime, endTimestamp: LocalDateTime): Flow<Long> =
            emptyFlow()

        override suspend fun getPeriodStats(startTimestamp: LocalDateTime, endTimestamp: LocalDateTime): AnalyticsPeriodStats =
            AnalyticsPeriodStats()
    }

    private open class FakeCacheRepository : CacheRepository {
        override suspend fun getCacheSize(cacheName: String): Long = 0L

        override fun clearCache(cacheName: String) {}

        override suspend fun getAllCacheKeys(cacheName: String): List<String> = emptyList()

        override suspend fun getFullyCachedSongIds(): List<String> = emptyList()

        override suspend fun removeCachedSong(videoId: String) {}
    }

    private class FakeAlbumRepository : AlbumRepository {
        override fun getLikedAlbums(): Flow<List<AlbumEntity>> = emptyFlow()

        override fun getAllAlbums(limit: Int): Flow<List<AlbumEntity>> = emptyFlow()

        override fun getAlbum(id: String): Flow<AlbumEntity?> = emptyFlow()

        override fun getAlbumAsFlow(id: String): Flow<AlbumEntity?> = emptyFlow()

        override fun insertAlbum(albumEntity: AlbumEntity): Flow<Long> = emptyFlow()

        override suspend fun updateAlbumLiked(albumId: String, likeStatus: Int) {}

        override suspend fun updateAlbumInLibrary(inLibrary: LocalDateTime, albumId: String) {}

        override suspend fun updateAlbumDownloadState(albumId: String, downloadState: Int) {}

        override suspend fun insertFollowedArtistSingleAndAlbum(followedArtistSingleAndAlbum: FollowedArtistSingleAndAlbum) {}

        override suspend fun deleteFollowedArtistSingleAndAlbum(channelId: String) {}

        override suspend fun getAllFollowedArtistSingleAndAlbums(): Flow<List<FollowedArtistSingleAndAlbum>?> = emptyFlow()

        override suspend fun getFollowedArtistSingleAndAlbum(channelId: String): Flow<FollowedArtistSingleAndAlbum?> = emptyFlow()

        override fun getAlbumData(browseId: String): Flow<Resource<AlbumBrowse>> = emptyFlow()

        override fun getAlbumMore(browseId: String, params: String): Flow<Pair<String, List<AlbumsResult>>?> = emptyFlow()
    }
}
