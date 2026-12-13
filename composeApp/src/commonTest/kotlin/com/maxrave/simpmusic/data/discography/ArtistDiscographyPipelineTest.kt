package com.maxrave.simpmusic.data.discography

import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.ArtistMotionEntity
import com.maxrave.domain.data.model.browse.album.AlbumBrowse
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.Albums
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.browse.artist.Related
import com.maxrave.domain.data.model.browse.artist.ResultAlbum
import com.maxrave.domain.data.model.browse.artist.ResultSingle
import com.maxrave.domain.data.model.browse.artist.Singles
import com.maxrave.domain.data.model.browse.artist.Songs
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.utils.Resource
import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Error-resilience and caching contracts for [ArtistDiscographyEngine]
 * (#625, S13) — the complement to the pagination/concurrency suite in
 * `src/jvmTest`: artist-load failure surfacing, 429 retry with backoff (and
 * the no-retry rule for other errors), the ≤3-release incremental delta path,
 * and release classification + the year-range label. All fixture-driven
 * through fake repositories and an in-memory segment writer; zero HTTP.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistDiscographyPipelineTest {
    private class InMemoryWriter : BrainSegmentWriter {
        private val snapshots = HashMap<String, String>()

        override suspend fun appendLine(
            segment: String,
            line: String,
        ): Long = 0L

        override suspend fun writeSnapshot(
            segment: String,
            json: String,
        ) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = emptyList()

        override suspend fun clearSegment(segment: String) {
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) = Unit
    }

    /** Artist repository double whose browse result can be swapped mid-test. */
    private class MutableArtistRepository(
        var browseProvider: () -> ArtistBrowse?,
    ) : ArtistRepository {
        override fun getAllArtists(limit: Int): Flow<List<ArtistEntity>> = flowOf(emptyList())

        override fun getArtistById(id: String): Flow<ArtistEntity?> = flowOf(null)

        override suspend fun insertArtist(artistEntity: ArtistEntity) = Unit

        override suspend fun updateArtistImage(
            channelId: String,
            thumbnail: String,
        ) = Unit

        override suspend fun updateArtistNameLogo(
            channelId: String,
            nameLogoUrl: String?,
            nameLogoColor: String?,
        ) = Unit

        override suspend fun getArtistMotion(channelId: String): ArtistMotionEntity? = null

        override suspend fun upsertArtistMotion(entity: ArtistMotionEntity) = Unit

        override suspend fun updateFollowedStatus(
            channelId: String,
            followedStatus: Int,
        ): Boolean? = true

        override fun syncFollowedArtistsToYouTube(): Flow<Pair<Int, Int>> = flowOf(0 to 0)

        override fun getFollowedArtists(): Flow<List<ArtistEntity>> = flowOf(emptyList())

        override suspend fun updateArtistInLibrary(
            inLibrary: LocalDateTime,
            channelId: String,
        ) = Unit

        override fun getArtistData(channelId: String): Flow<Resource<ArtistBrowse>> =
            flow {
                val browse = runCatching { browseProvider() }.getOrNull()
                if (browse != null) {
                    emit(Resource.Success(browse))
                } else {
                    emit(Resource.Error("Artist fetch failed"))
                }
            }

        override suspend fun getArtistSongsContinuation(continuation: String): Resource<com.maxrave.domain.repository.ArtistSongsPage> =
            Resource.Success(com.maxrave.domain.repository.ArtistSongsPage(emptyList(), null))

        override suspend fun browseArtistItemsPage(
            browseId: String,
            params: String?,
            continuation: String?,
        ): Result<com.maxrave.domain.repository.ArtistItemsBrowsePage> =
            Result.success(com.maxrave.domain.repository.ArtistItemsBrowsePage(emptyList(), null))
    }

    /** Album repository double with scripted per-browseId responses and call counts. */
    private class ScriptedAlbumRepository : AlbumRepository {
        private val scripts = HashMap<String, MutableList<Resource<AlbumBrowse>>>()
        private val callCounts = HashMap<String, Int>()

        fun script(
            browseId: String,
            vararg responses: Resource<AlbumBrowse>,
        ) {
            scripts[browseId] = responses.toMutableList()
        }

        fun callsFor(browseId: String): Int = callCounts[browseId] ?: 0

        val totalCalls: Int get() = callCounts.values.sum()

        override fun getAllAlbums(limit: Int): Flow<List<com.maxrave.domain.data.entities.AlbumEntity>> = flowOf(emptyList())

        override fun getAlbum(id: String): Flow<com.maxrave.domain.data.entities.AlbumEntity?> = flowOf(null)

        override fun getAlbumAsFlow(id: String): Flow<com.maxrave.domain.data.entities.AlbumEntity?> = flowOf(null)

        override fun getLikedAlbums(): Flow<List<com.maxrave.domain.data.entities.AlbumEntity>> = flowOf(emptyList())

        override fun insertAlbum(albumEntity: com.maxrave.domain.data.entities.AlbumEntity): Flow<Long> = flowOf(1L)

        override suspend fun updateAlbumLiked(
            albumId: String,
            likeStatus: Int,
        ) = Unit

        override suspend fun updateAlbumInLibrary(
            inLibrary: LocalDateTime,
            albumId: String,
        ) = Unit

        override suspend fun updateAlbumDownloadState(
            albumId: String,
            downloadState: Int,
        ) = Unit

        override suspend fun insertFollowedArtistSingleAndAlbum(followed: com.maxrave.domain.data.entities.FollowedArtistSingleAndAlbum) = Unit

        override suspend fun deleteFollowedArtistSingleAndAlbum(channelId: String) = Unit

        override suspend fun getAllFollowedArtistSingleAndAlbums(): Flow<List<com.maxrave.domain.data.entities.FollowedArtistSingleAndAlbum>?> = flowOf(emptyList())

        override suspend fun getFollowedArtistSingleAndAlbum(channelId: String): Flow<com.maxrave.domain.data.entities.FollowedArtistSingleAndAlbum?> = flowOf(null)

        override fun getAlbumData(browseId: String): Flow<Resource<AlbumBrowse>> =
            flow {
                callCounts[browseId] = (callCounts[browseId] ?: 0) + 1
                val script = scripts[browseId] ?: error("no script for album $browseId")
                // Consume the queue; the final response repeats for any retry past it.
                val response = if (script.size > 1) script.removeAt(0) else script.first()
                emit(response)
            }

        override fun getAlbumMore(
            browseId: String,
            params: String,
        ): Flow<Pair<String, List<com.maxrave.domain.data.model.searchResult.albums.AlbumsResult>>?> = flowOf(null)
    }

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
            thumbnails = emptyList(),
            title = title,
            videoId = videoId,
            videoType = null,
            category = null,
            feedbackTokens = null,
            resultType = null,
        )

    private fun album(
        year: String,
        vararg trackTitles: String,
    ): Resource<AlbumBrowse> =
        Resource.Success(
            AlbumBrowse(
                artists = emptyList(),
                audioPlaylistId = "",
                description = null,
                duration = null,
                durationSeconds = 180,
                thumbnails = emptyList(),
                title = "Album",
                trackCount = trackTitles.size,
                tracks = trackTitles.mapIndexed { index, title -> track("vid_${year}_$index", title) },
                type = "Album",
                year = year,
            ),
        )

    private fun browse(
        albums: List<ResultAlbum> = emptyList(),
        singles: List<ResultSingle> = emptyList(),
    ): ArtistBrowse =
        ArtistBrowse(
            albums =
                if (albums.isEmpty()) {
                    null
                } else {
                    Albums(browseId = "", params = "", results = albums)
                },
            channelId = "UC_TEST",
            description = null,
            name = "Test Artist",
            radioId = null,
            related = Related("", emptyList()),
            shuffleId = null,
            singles =
                if (singles.isEmpty()) {
                    Singles("", "", emptyList())
                } else {
                    Singles(browseId = "", params = "", results = singles)
                },
            songs = Songs(browseId = null, results = emptyList(), continuation = null),
            subscribed = false,
            subscribers = null,
            thumbnails = emptyList(),
            views = null,
            video = emptyList(),
            featuredOn = emptyList(),
            videoList = null,
        )

    private fun engine(
        artistRepository: ArtistRepository,
        albumRepository: ScriptedAlbumRepository,
        cache: ArtistDiscographyCache,
    ): ArtistDiscographyEngine =
        ArtistDiscographyEngine(
            artistRepository = artistRepository,
            albumRepository = albumRepository,
            cache = cache,
            clockMs = { 1_000_000L },
            spacingDelayMs = { 0L },
            backoffDelayMs = { 0L },
        )

    @Test
    fun artistLoadFailureSurfacesErrorAndBlankIdsNeverStart() =
        runTest {
            val artistRepository = MutableArtistRepository { null }
            val albums = ScriptedAlbumRepository()
            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { 1_000_000L })
            val discographyEngine = engine(artistRepository, albums, cache)

            discographyEngine.start(this, "UC_FAIL", "Failing Artist")
            advanceUntilIdle()

            val state = discographyEngine.state.value
            assertEquals("Failing Artist", state.artistName)
            assertFalse(state.isLoading)
            assertTrue(state.tracks.isEmpty())
            assertEquals("Artist fetch failed", state.error)

            // A blank channel id never even starts the pipeline.
            val idle = engine(artistRepository, albums, cache)
            idle.start(this, "  ", "Nothing")
            advanceUntilIdle()
            assertTrue(idle.state.value.tracks.isEmpty())
            assertEquals(0, albums.totalCalls)
        }

    @Test
    fun rateLimitedAlbumFetchRetriesWithBackoffAndSucceeds() =
        runTest {
            val artistRepository = MutableArtistRepository { browse(albums = listOf(ResultAlbum("ALB_1", false, emptyList(), "Album One", "2001"))) }
            val albums =
                ScriptedAlbumRepository().apply {
                    script(
                        "ALB_1",
                        Resource.Error<AlbumBrowse>("HTTP 429 too many requests"),
                        Resource.Error<AlbumBrowse>("HTTP 429 too many requests"),
                        album("2001", "Song One"),
                    )
                }
            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { 1_000_000L })
            val discographyEngine = engine(artistRepository, albums, cache)

            discographyEngine.start(this, "UC_RETRY")
            advanceUntilIdle()

            // Two 429s consumed the queue head, third call succeeded — exactly 3 calls.
            assertEquals(3, albums.callsFor("ALB_1"))
            val state = discographyEngine.state.value
            assertFalse(state.isIndexing)
            assertFalse(state.isLoading)
            assertNull(state.error)
            assertEquals(1, state.tracks.size)
            assertEquals("Song One", state.tracks.first().track.title)
            assertEquals("2001", state.yearRangeLabel)
        }

    @Test
    fun nonRateLimitErrorsAreFetchedOnceAndNeverRetried() =
        runTest {
            val artistRepository = MutableArtistRepository { browse(albums = listOf(ResultAlbum("ALB_1", false, emptyList(), "Album One", "2001"))) }
            val albums =
                ScriptedAlbumRepository().apply {
                    script("ALB_1", Resource.Error<AlbumBrowse>("HTTP 500 server error"))
                }
            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { 1_000_000L })
            val discographyEngine = engine(artistRepository, albums, cache)

            discographyEngine.start(this, "UC_500")
            advanceUntilIdle()

            assertEquals(1, albums.callsFor("ALB_1"))
            val state = discographyEngine.state.value
            assertFalse(state.isIndexing)
            assertTrue(state.tracks.isEmpty())
        }

    @Test
    fun incrementalDeltaFetchesOnlyNewHeadReleases() =
        runTest {
            var currentBrowse = browse(albums = listOf(ResultAlbum("ALB_1", false, emptyList(), "Album One", "2001")))
            val artistRepository = MutableArtistRepository { currentBrowse }
            val albums =
                ScriptedAlbumRepository().apply {
                    script("ALB_1", album("2001", "Song One"))
                    script("ALB_2", album("2005", "Song Two"))
                }
            val writer = InMemoryWriter()
            val cache = ArtistDiscographyCache(writer, clockMs = { 1_000_000L })

            // First pass indexes the one known release completely.
            val first = engine(artistRepository, albums, cache)
            first.start(this, "UC_DELTA")
            advanceUntilIdle()
            assertEquals(1, albums.callsFor("ALB_1"))
            assertEquals(1, first.state.value.tracks.size)

            // A new release appears at the head of the artist overview.
            currentBrowse =
                browse(
                    albums =
                        listOf(
                            ResultAlbum("ALB_2", false, emptyList(), "Album Two", "2005"),
                            ResultAlbum("ALB_1", false, emptyList(), "Album One", "2001"),
                        ),
                )

            val second = engine(artistRepository, albums, cache)
            second.start(this, "UC_DELTA")
            advanceUntilIdle()

            // The delta path fetched only the new release; the cached one was not refetched.
            assertEquals(1, albums.callsFor("ALB_1"))
            assertEquals(1, albums.callsFor("ALB_2"))
            assertEquals(2, second.state.value.tracks.size)
            assertEquals("2001–2005", second.state.value.yearRangeLabel)
        }

    @Test
    fun releasesClassifyIntoStudioCompilationSingleAndEpKinds() =
        runTest {
            val artistRepository =
                MutableArtistRepository {
                    browse(
                        albums =
                            listOf(
                                ResultAlbum("ALB_STUDIO", false, emptyList(), "Studio Album", "2005"),
                                ResultAlbum("ALB_GREATEST", false, emptyList(), "Greatest Hits", "2001"),
                            ),
                        singles =
                            listOf(
                                ResultSingle("SGL_TWO", emptyList(), "Two Track Single", "2003"),
                                ResultSingle("SGL_FIVE", emptyList(), "Five Track Single", "2007"),
                            ),
                    )
                }
            val albums =
                ScriptedAlbumRepository().apply {
                    script("ALB_STUDIO", album("2005", "Studio A", "Studio B", "Studio C", "Studio D"))
                    script("ALB_GREATEST", album("2001", "Hit A", "Hit B", "Hit C", "Hit D"))
                    script("SGL_TWO", album("2003", "Single A", "Single B"))
                    script("SGL_FIVE", album("2007", "Ep A", "Ep B", "Ep C", "Ep D", "Ep E"))
                }
            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { 1_000_000L })
            val discographyEngine = engine(artistRepository, albums, cache)

            discographyEngine.start(this, "UC_KINDS")
            advanceUntilIdle()

            val state = discographyEngine.state.value
            assertFalse(state.isIndexing)
            assertEquals(0, state.remainingPausedCount)

            val kinds = state.tracks.groupBy { it.sourceKind }
            assertEquals(4, kinds[TrackSourceKind.STUDIO_ALBUM]?.size)
            assertEquals(4, kinds[TrackSourceKind.COMPILATION]?.size)
            assertEquals(2, kinds[TrackSourceKind.SINGLE]?.size)
            assertEquals(5, kinds[TrackSourceKind.EP]?.size)

            // Every fetched track carries its release's resolved year.
            assertTrue(state.tracks.all { it.releaseYear != null })

            // Year range spans 2001..2007 across the four releases.
            assertEquals("2001–2007", state.yearRangeLabel)
        }
}
