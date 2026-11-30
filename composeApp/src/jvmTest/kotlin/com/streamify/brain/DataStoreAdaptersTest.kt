package com.streamify.brain

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.brain.adapter.DataStoreBrainConfigSource
import com.streamify.brain.adapter.DataStoreCandidateCacheAdapter
import com.streamify.brain.adapter.DataStoreExposureAdapter
import com.streamify.brain.adapter.DataStoreSignalLogAdapter
import com.streamify.brain.adapter.DataStoreTasteStoreAdapter
import com.streamify.brain.adapter.HomeBrainPreferenceKeys
import com.streamify.brain.adapter.RoomBrainBootstrapMiner
import com.streamify.brain.adapter.RoomLibraryAdapter
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.CachedCandidatePool
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.spi.StoredTasteModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataStoreAdaptersTest {
    private fun fakeDataStore(): DataStoreManager {
        val backing = HashMap<String, MutableStateFlow<String?>>()
        return Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    val key = args[0] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }
                }
                "putString" -> {
                    val key = args[0] as String
                    val value = args[1] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }.value = value
                    Unit
                }
                else -> null
            }
        } as DataStoreManager
    }

    private fun fakeAnalytics(events: List<PlaybackEventEntity>): AnalyticsRepository =
        Proxy.newProxyInstance(
            AnalyticsRepository::class.java.classLoader,
            arrayOf(AnalyticsRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackEventsByOffset",
                "getPlaybackEventsByOffsetAndTimestamp",
                -> {
                    val offset = (args?.getOrNull(0) as? Int)?.coerceAtLeast(0) ?: 0
                    val limit = (args?.getOrNull(1) as? Int)?.coerceAtLeast(0) ?: events.size
                    flowOf(events.drop(offset).take(limit))
                }
                else -> flowOf(emptyList<Any>())
            }
        } as AnalyticsRepository

    private fun fakeSongRepo(liked: List<SongEntity>, byIds: List<SongEntity>): SongRepository =
        Proxy.newProxyInstance(
            SongRepository::class.java.classLoader,
            arrayOf(SongRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getLikedSongs" -> flowOf(liked)
                "getSongsByListVideoId" -> flowOf(byIds)
                else -> flowOf(emptyList<Any>())
            }
        } as SongRepository

    private fun fakePlaylistRepo(playlists: List<LocalPlaylistEntity>): LocalPlaylistRepository =
        Proxy.newProxyInstance(
            LocalPlaylistRepository::class.java.classLoader,
            arrayOf(LocalPlaylistRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAllLocalPlaylists" -> flowOf(playlists)
                else -> flowOf(emptyList<Any>())
            }
        } as LocalPlaylistRepository

    @Test
    fun signalLogAdapterBootstrapsFromRoomOnceAndAppendsMonotonicCursors() = runBlocking {
        val ds = fakeDataStore()
        val ts = LocalDateTime(2026, 11, 28, 18, 30)
        val song = SongEntity(
            videoId = "v_hist",
            artistId = listOf("a_hist"),
            artistName = listOf("Hist Artist"),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "LIKE",
            title = "Hist Song",
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            liked = true,
            favoriteAt = ts,
            inLibrary = ts,
        )
        val adapter = DataStoreSignalLogAdapter(
            dataStoreManager = ds,
            analyticsRepository = fakeAnalytics(
                listOf(
                    PlaybackEventEntity(
                        eventId = 1L,
                        timestamp = ts,
                        videoId = "v_hist",
                        durationSecond = 180L,
                        listenedSecond = 160L,
                    ),
                ),
            ),
            songRepository = fakeSongRepo(liked = listOf(song), byIds = listOf(song)),
            localPlaylistRepository = fakePlaylistRepo(
                listOf(LocalPlaylistEntity(id = 7L, title = "Roadtrip", tracks = listOf("v_hist"), inLibrary = ts)),
            ),
        )

        val bootstrapped = adapter.readAfter(0L)
        assertEquals(3, bootstrapped.size)
        assertTrue(bootstrapped.any { it.signal is Signal.Played })
        assertTrue(bootstrapped.any { it.signal is Signal.Liked })
        assertTrue(bootstrapped.any { it.signal is Signal.PlaylistAdded })
        // Day-1 bootstrap must NOT synthesize Anchor calibration so existing users still see Taste Calibration once.
        assertFalse(bootstrapped.any { it.signal is Signal.Anchor })

        val nextCursor = adapter.append(
            Signal.Played(
                id = "live_1",
                atEpochMs = 1_764_400_000_000L,
                localHourOfDay = 10,
                trackKey = TrackKey("v_live"),
                artistIds = listOf(ArtistId("a_live")),
                playedMs = 120_000L,
                durationMs = 150_000L,
            ),
        )
        assertEquals(4L, nextCursor)
        assertEquals(4L, adapter.latestCursor())
    }

    @Test
    fun exposureCacheTasteAndConfigAdaptersRoundTripAndEnforceTtl() = runBlocking {
        val ds = fakeDataStore()

        val exposureAdapter = DataStoreExposureAdapter(ds)
        exposureAdapter.append(
            ExposureRecord(TrackKey("t_old"), emptyList(), "quick_picks", 0, 1_000L, ExposureKind.IMPRESSED),
        )
        exposureAdapter.append(
            ExposureRecord(TrackKey("t_new"), emptyList(), "quick_picks", 1, 5_000L, ExposureKind.PLAYED),
        )
        exposureAdapter.pruneBefore(3_000L)
        val recent = exposureAdapter.readRecent(0L)
        assertEquals(listOf(TrackKey("t_new")), recent.map { it.trackKey })

        val candidateCache = DataStoreCandidateCacheAdapter(ds)
        candidateCache.write(
            CachedCandidatePool(
                cachedAtEpochMs = 10_000L,
                regionCode = "US",
                candidates = listOf(
                    CandidateItem(
                        trackKey = TrackKey("c1"),
                        videoId = "c1",
                        title = "Cached",
                        sourcePool = SlotPool.DISCOVERY,
                        originTag = OriginTag.RELATED_ARTIST_TOP,
                    ),
                ),
            ),
        )
        assertNotNull(candidateCache.read(maxAgeMs = 5_000L, nowEpochMs = 12_000L))
        assertNull(candidateCache.read(maxAgeMs = 5_000L, nowEpochMs = 20_000L))

        val tasteStore = DataStoreTasteStoreAdapter(ds)
        val stored = StoredTasteModel(version = 1, cursor = 12L, state = PersistedTasteState(cursor = 12L))
        tasteStore.write(stored)
        assertEquals(12L, tasteStore.read()?.cursor)

        val configSource = DataStoreBrainConfigSource(ds)
        assertFalse(configSource.hasCompletedCalibration.first())
        configSource.setCalibrationCompleted(true)
        assertTrue(configSource.hasCompletedCalibration.first())

        val customCfg = HomeBrainConfig(minCalibrationArtists = 7)
        configSource.saveConfig(customCfg)
        assertEquals(7, configSource.loadConfig().minCalibrationArtists)

        ds.putString(HomeBrainPreferenceKeys.CONFIG_JSON, """{"schemaVersion":999,"minCalibrationArtists":12}""")
        assertEquals(HomeBrainConfig.CURRENT_SCHEMA_VERSION, configSource.loadConfig().schemaVersion)
        assertEquals(5, configSource.loadConfig().minCalibrationArtists)
    }

    @Test
    fun signalLogTrimmingPreservesLatestAnchorAndVetoesAcrossHighVolumeHistory() = runBlocking {
        val ds = fakeDataStore()
        // Mark bootstrapped so empty room mocks stay fast
        ds.putString(HomeBrainPreferenceKeys.BOOTSTRAPPED_FLAG, com.maxrave.domain.manager.DataStoreManager.Values.TRUE)
        val adapter = DataStoreSignalLogAdapter(
            dataStoreManager = ds,
            analyticsRepository = fakeAnalytics(emptyList()),
            songRepository = fakeSongRepo(emptyList(), emptyList()),
            localPlaylistRepository = fakePlaylistRepo(emptyList()),
        )

        adapter.append(
            Signal.Anchor(
                id = "anc_pin",
                atEpochMs = 1_000L,
                localHourOfDay = 9,
                artists = listOf(com.streamify.brain.api.AnchorArtist(ArtistId("UC_pin"), "Pinned Star")),
                genres = listOf(com.streamify.brain.api.GenreId("synthwave")),
            ),
        )
        adapter.append(
            Signal.Vetoed(
                id = "veto_pin",
                atEpochMs = 1_100L,
                localHourOfDay = 9,
                subject = com.streamify.brain.api.SubjectRef.Track(TrackKey("blocked_forever")),
            ),
        )

        repeat(2_050) { idx ->
            adapter.append(
                Signal.Played(
                    id = "p_$idx",
                    atEpochMs = 2_000L + idx * 1_000L,
                    localHourOfDay = 12,
                    trackKey = TrackKey("t_$idx"),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                ),
            )
        }

        val retained = adapter.readAfter(0L, limit = 5_000)
        assertEquals(2_000, retained.size)
        assertTrue(retained.any { it.signal is Signal.Anchor })
        assertTrue(
            retained.any {
                val s = it.signal
                s is Signal.Vetoed && s.subject == com.streamify.brain.api.SubjectRef.Track(TrackKey("blocked_forever"))
            },
        )
    }

    @Test
    fun roomLibraryAndBootstrapTreatTotalPlayTimeAsPlayCountNotSeconds() = runBlocking {
        val heavySong = SongEntity(
            videoId = "heavy_v1",
            title = "Heavy Favourite",
            artistId = listOf("a_heavy"),
            artistName = listOf("Heavy Artist"),
            duration = "3:30",
            durationSeconds = 210,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            totalPlayTime = 50L,
        )
        val oneOffSong = SongEntity(
            videoId = "oneoff_v2",
            title = "One Off",
            artistId = listOf("a_one"),
            artistName = listOf("One Artist"),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            totalPlayTime = 1L,
        )
        val songRepo = java.lang.reflect.Proxy.newProxyInstance(
            com.maxrave.domain.repository.SongRepository::class.java.classLoader,
            arrayOf(com.maxrave.domain.repository.SongRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAllSongs" -> kotlinx.coroutines.flow.flowOf(listOf(heavySong, oneOffSong))
                "getAllDownloadedSongs",
                "getFavoriteSongs",
                "getAllPlayedSongs",
                "getAllFollowedArtists",
                "getSongsByListVideoId",
                -> kotlinx.coroutines.flow.flowOf(emptyList<Any>())
                else -> kotlinx.coroutines.flow.flowOf(emptyList<Any>())
            }
        } as com.maxrave.domain.repository.SongRepository
        val analyticsRepo = java.lang.reflect.Proxy.newProxyInstance(
            com.maxrave.domain.repository.AnalyticsRepository::class.java.classLoader,
            arrayOf(com.maxrave.domain.repository.AnalyticsRepository::class.java),
        ) { _, _, _ -> kotlinx.coroutines.flow.flowOf(emptyList<Any>()) } as com.maxrave.domain.repository.AnalyticsRepository
        val playlistRepo = java.lang.reflect.Proxy.newProxyInstance(
            com.maxrave.domain.repository.LocalPlaylistRepository::class.java.classLoader,
            arrayOf(com.maxrave.domain.repository.LocalPlaylistRepository::class.java),
        ) { _, _, _ -> kotlinx.coroutines.flow.flowOf(emptyList<Any>()) } as com.maxrave.domain.repository.LocalPlaylistRepository
        val artistRepo = java.lang.reflect.Proxy.newProxyInstance(
            com.maxrave.domain.repository.ArtistRepository::class.java.classLoader,
            arrayOf(com.maxrave.domain.repository.ArtistRepository::class.java),
        ) { _, _, _ -> kotlinx.coroutines.flow.flowOf(emptyList<Any>()) } as com.maxrave.domain.repository.ArtistRepository
        val streamRepo = java.lang.reflect.Proxy.newProxyInstance(
            com.maxrave.domain.repository.StreamRepository::class.java.classLoader,
            arrayOf(com.maxrave.domain.repository.StreamRepository::class.java),
        ) { _, _, _ -> null } as com.maxrave.domain.repository.StreamRepository

        val libraryAdapter = RoomLibraryAdapter(
            songRepository = songRepo,
            analyticsRepository = analyticsRepo,
            localPlaylistRepository = playlistRepo,
            artistRepository = artistRepo,
            streamRepository = streamRepo,
        )
        val history = libraryAdapter.history(10).associateBy { it.videoId }
        assertEquals(50, history["heavy_v1"]?.playCount)
        assertEquals(1, history["oneoff_v2"]?.playCount)

        val mined = RoomBrainBootstrapMiner.mineFromRepositories(
            analyticsRepository = analyticsRepo,
            songRepository = songRepo,
            localPlaylistRepository = playlistRepo,
            legacyPlayedSongs = listOf(heavySong, oneOffSong),
        )
        val heavyPlays = mined.filterIsInstance<Signal.Played>().filter { it.trackKey == TrackKey("heavy_v1") }
        val oneOffPlays = mined.filterIsInstance<Signal.Played>().filter { it.trackKey == TrackKey("oneoff_v2") }
        assertTrue(heavyPlays.size > oneOffPlays.size, "50-play legacy song must emit more bootstrap plays than 1-play song")
        assertEquals(210_000L, heavyPlays.first().playedMs)
    }
}
