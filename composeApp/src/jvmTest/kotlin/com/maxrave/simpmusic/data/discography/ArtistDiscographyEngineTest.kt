package com.maxrave.simpmusic.data.discography

import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.ArtistMotionEntity
import com.maxrave.domain.data.model.browse.album.AlbumBrowse
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.Albums
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.browse.artist.Related
import com.maxrave.domain.data.model.browse.artist.ResultAlbum
import com.maxrave.domain.data.model.browse.artist.Singles
import com.maxrave.domain.data.model.browse.artist.Songs
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistItemsBrowsePage
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.ArtistSongsPage
import com.maxrave.domain.repository.ReleaseStub
import com.maxrave.domain.utils.Resource
import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistDiscographyEngineTest {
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

    @Test
    fun paginatesMoreEndpointBeyond20ReleasesCapsConcurrencyAndReusesCache() =
        runTest {
            val page1Stubs = (2..16).map { ReleaseStub("ALB_$it", "Album $it", year = 2000 + it) }
            val page2Stubs = (17..31).map { ReleaseStub("ALB_$it", "Album $it", year = 2000 + it) }
            val artist =
                ArtistBrowse(
                    albums =
                        Albums(
                            browseId = "MPAD_ALBUMS",
                            params = "params_alb",
                            results = listOf(ResultAlbum("ALB_1", false, emptyList(), "Album 1", "2001")),
                        ),
                    channelId = "UC_FULL",
                    description = null,
                    name = "Prolific Artist",
                    radioId = null,
                    related = Related("", emptyList()),
                    shuffleId = null,
                    singles = Singles("", "", emptyList()),
                    songs = Songs(browseId = null, results = emptyList(), continuation = null),
                    subscribed = false,
                    subscribers = null,
                    thumbnails = emptyList(),
                    views = null,
                    video = emptyList(),
                    featuredOn = emptyList(),
                    videoList = null,
                )

            val artistRepo =
                object : ArtistRepository {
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

                    override fun getArtistData(channelId: String): Flow<Resource<ArtistBrowse>> = flowOf(Resource.Success(artist))

                    override suspend fun getArtistSongsContinuation(continuation: String): Resource<ArtistSongsPage> =
                        Resource.Success(ArtistSongsPage(emptyList(), null))

                    override suspend fun browseArtistItemsPage(
                        browseId: String,
                        params: String?,
                        continuation: String?,
                    ): Result<ArtistItemsBrowsePage> =
                        when (continuation) {
                            null -> Result.success(ArtistItemsBrowsePage(page1Stubs, continuation = "cont_p2"))
                            "cont_p2" -> Result.success(ArtistItemsBrowsePage(page2Stubs, continuation = null))
                            else -> Result.success(ArtistItemsBrowsePage(emptyList(), null))
                        }
                }

            val activeCalls = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val totalAlbumCalls = AtomicInteger(0)

            val albumRepo =
                Proxy.newProxyInstance(
                    AlbumRepository::class.java.classLoader,
                    arrayOf(AlbumRepository::class.java),
                ) { _, method, args ->
                    if (method.name == "getAlbumData") {
                        val browseId = args[0] as String
                        flow<Resource<AlbumBrowse>> {
                            val cur = activeCalls.incrementAndGet()
                            maxConcurrent.updateAndGet { prev -> maxOf(prev, cur) }
                            totalAlbumCalls.incrementAndGet()
                            val idx = browseId.removePrefix("ALB_").toInt()
                            try {
                                emit(
                                    Resource.Success(
                                        AlbumBrowse(
                                            artists = emptyList(),
                                            audioPlaylistId = "",
                                            description = null,
                                            duration = null,
                                            durationSeconds = 180,
                                            thumbnails = emptyList(),
                                            title = "Album $idx",
                                            trackCount = 1,
                                            tracks = listOf(testTrack("vid_$idx", "Song $idx")),
                                            type = "Album",
                                            year = (2000 + idx).toString(),
                                        ),
                                    ),
                                )
                            } finally {
                                activeCalls.decrementAndGet()
                            }
                        }
                    } else {
                        flowOf(null)
                    }
                } as AlbumRepository

            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { 1_000_000L })
            val engine =
                ArtistDiscographyEngine(
                    artistRepository = artistRepo,
                    albumRepository = albumRepo,
                    cache = cache,
                    clockMs = { 1_000_000L },
                    spacingDelayMs = { 0L },
                    backoffDelayMs = { 0L },
                )

            engine.start(backgroundScope, "UC_FULL", "Prolific Artist")
            advanceUntilIdle()

            assertEquals(31, engine.state.value.tracks.size)
            assertFalse(engine.state.value.isIndexing)
            assertTrue(maxConcurrent.get() <= ArtistDiscographyEngine.MAX_CONCURRENCY)
            assertEquals(31, totalAlbumCalls.get())

            // Reopen with a new engine sharing the same cache -> 0 new album HTTP calls
            val engine2 =
                ArtistDiscographyEngine(
                    artistRepository = artistRepo,
                    albumRepository = albumRepo,
                    cache = cache,
                    clockMs = { 1_000_100L },
                    spacingDelayMs = { 0L },
                    backoffDelayMs = { 0L },
                )
            engine2.start(backgroundScope, "UC_FULL", "Prolific Artist")
            advanceUntilIdle()

            assertEquals(31, engine2.state.value.tracks.size)
            assertEquals(31, totalAlbumCalls.get())
        }

    private fun testTrack(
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
}