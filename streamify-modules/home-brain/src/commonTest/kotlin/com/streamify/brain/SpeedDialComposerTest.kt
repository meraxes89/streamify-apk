package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.SpeedDialKind
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.composer.ShelfComposer
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.SpeedDialPlacement
import com.streamify.brain.config.SpeedDialSpec
import com.streamify.brain.taste.DefaultTasteCore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeedDialComposerTest {
    private val composer = ShelfComposer()
    private val config = HomeBrainConfig()
    private val now = 1_764_400_000_000L

    private fun rankedTrack(
        id: String,
        score: Double = 2.0,
    ): RankedTrackItem =
        RankedTrackItem(
            candidate =
                CandidateItem(
                    trackKey = TrackKey(id),
                    videoId = id,
                    title = "Track $id",
                    artistIds = listOf(ArtistId("art_$id")),
                    artistNames = listOf("Artist $id"),
                    thumbnailUrl = "https://img/$id.jpg",
                    sourcePool = SlotPool.FAMILIAR,
                    originTag = OriginTag.LISTENING_HISTORY,
                ),
            score = score,
            breakdown =
                ScoreBreakdown(
                    total = score,
                    components = emptyMap(),
                    fatigueMultiplier = 1.0,
                    dominantReason = Reason.RecentlyPlayed,
                ),
            reason = Reason.RecentlyPlayed,
        )

    private fun playRecord(
        videoId: String,
        albumId: String? = null,
        albumName: String? = null,
        playedAt: Long = now - 1_000L,
        thumbnail: String? = "https://img/$videoId.jpg",
        artistIds: List<ArtistId> = listOf(ArtistId("art_$videoId")),
        artistNames: List<String> = listOf("Artist $videoId"),
    ): PlayRecord =
        PlayRecord(
            trackKey = TrackKey(videoId),
            videoId = videoId,
            title = "Track $videoId",
            artistIds = artistIds,
            artistNames = artistNames,
            albumId = albumId,
            albumName = albumName,
            thumbnailUrl = thumbnail,
            playedAtEpochMs = playedAt,
        )

    private fun playlist(
        id: String,
        thumbnail: String? = "https://img/pl_$id.jpg",
    ): PlaylistSummary =
        PlaylistSummary(
            playlistId = PlaylistId(id),
            title = "Playlist $id",
            thumbnailUrl = thumbnail,
            trackCount = 10,
            trackKeys = listOf(TrackKey("${id}_t1")),
        )

    private fun tasteCore(): DefaultTasteCore =
        DefaultTasteCore(
            signalLog = FakeSignalLogPort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(),
        )

    @Test
    fun lessThanThreeCandidatesOmitsSpeedDial() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = listOf(
                    playRecord("t1", artistIds = emptyList(), artistNames = emptyList()),
                    playRecord("t2", artistIds = emptyList(), artistNames = emptyList()),
                ),
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertTrue(items.isEmpty())
    }

    @Test
    fun kindShareCapNeverHidesShelfBelowMinimum() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = listOf(playRecord("t1")),
                playlists = emptyList(),
                artists =
                    listOf(
                        ArtistNode(artistId = ArtistId("uc1"), name = "A1", thumbnailUrl = "https://img/a1.jpg"),
                        ArtistNode(artistId = ArtistId("uc2"), name = "A2", thumbnailUrl = "https://img/a2.jpg"),
                    ),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertEquals(3, items.size)
    }

    @Test
    fun mixedCandidatesAppearAfterQuickPicksWithCapsAndDedupe() {
        val history = (1..10).map { playRecord("t$it", albumId = "MPREb_$it", albumName = "Album $it") }
        val playlists = (1..4).map { playlist("p$it") }
        val shelves =
            composer.compose(
                rankedTracks = listOf(rankedTrack("qp1")),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = playlists,
                ytmSections = emptyList(),
                taste = TasteSnapshot(),
                tasteCore = tasteCore(),
                localHourOfDay = 12,
                regionCode = "US",
                isYouTubeLoggedIn = false,
                config = config,
                history = history,
                nowEpochMs = now,
            )

        assertIs<HomeShelf.QuickPicksShelf>(shelves[0])
        val speedDial = assertIs<HomeShelf.SpeedDialShelf>(shelves[1])
        assertEquals("home_speed_dial", speedDial.id)
        assertTrue(speedDial.items.size >= 3)
        assertEquals(speedDial.items.size, speedDial.items.distinctBy { it.kind to it.id }.size)
        assertEquals(
            speedDial.items.size,
            speedDial.items
                .mapNotNull { it.thumbnailUrl }
                .distinct()
                .size + speedDial.items.count { it.thumbnailUrl == null },
        )
        val albumCount = speedDial.items.count { it.kind == SpeedDialKind.ALBUM }
        val albumShare = albumCount.toDouble() / speedDial.items.size
        assertTrue(
            albumShare <= config.speedDialShelf.maxKindShare.toDouble() + 1e-6,
            "album share $albumShare exceeds cap ${config.speedDialShelf.maxKindShare}",
        )
    }

    @Test
    fun nonEnglishYtmShelfWithHalfIdOverlapIsSuppressed() {
        val ytm =
            YtmPassthroughSection(
                title = "Marcación rápida",
                items =
                    listOf(
                        YtmPassthroughItem(itemType = YtmPassthroughItem.Kind.PLAYLIST, id = "p1", title = "Mine"),
                        YtmPassthroughItem(itemType = YtmPassthroughItem.Kind.PLAYLIST, id = "other", title = "Other"),
                    ),
            )
        val shelves =
            composer.compose(
                rankedTracks = listOf(rankedTrack("qp1")),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = listOf(playlist("p1"), playlist("p2"), playlist("p3")),
                ytmSections = listOf(ytm),
                taste = TasteSnapshot(),
                tasteCore = tasteCore(),
                localHourOfDay = 12,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                config = config,
                nowEpochMs = now,
            )

        val speedDial = shelves.filterIsInstance<HomeShelf.SpeedDialShelf>().first()
        assertTrue(speedDial.suppressedYtmDuplicate)
        assertTrue(shelves.none { it is HomeShelf.YtmPassthroughShelf })
    }

    @Test
    fun englishAliasTitleIsSuppressedEvenWithoutOverlap() {
        val ytm =
            YtmPassthroughSection(
                title = "Speed Dial",
                items =
                    listOf(
                        YtmPassthroughItem(itemType = YtmPassthroughItem.Kind.PLAYLIST, id = "unrelated", title = "Other"),
                    ),
            )
        val shelves =
            composer.compose(
                rankedTracks = listOf(rankedTrack("qp1")),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = listOf(playlist("p1"), playlist("p2"), playlist("p3")),
                ytmSections = listOf(ytm),
                taste = TasteSnapshot(),
                tasteCore = tasteCore(),
                localHourOfDay = 12,
                regionCode = "US",
                isYouTubeLoggedIn = true,
                config = config,
                nowEpochMs = now,
            )

        assertTrue(shelves.filterIsInstance<HomeShelf.SpeedDialShelf>().first().suppressedYtmDuplicate)
        assertTrue(shelves.none { it is HomeShelf.YtmPassthroughShelf })
    }

    @Test
    fun historyWithoutValidAlbumBrowseIdFallsBackToTrack() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history =
                    listOf(
                        playRecord("t1", albumId = "local-9", albumName = "Local Album"),
                        playRecord("t2", albumId = "local-10", albumName = "Local Album 2"),
                        playRecord("t3", albumId = null),
                    ),
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )

        val track = items.first { it.kind == SpeedDialKind.TRACK }
        assertEquals("t1", track.id)
        assertEquals(TrackKey("t1"), track.seedTrack?.candidate?.trackKey)
    }

    @Test
    fun albumPromotedOnlyForValidBrowseId() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history =
                    listOf(
                        playRecord("t1", albumId = "MPREb_abc", albumName = "Real Album"),
                        playRecord("t2", albumId = "MPREb_def", albumName = "Real Album 2"),
                        playRecord("t3", albumId = "MPREb_ghi", albumName = "Real Album 3"),
                    ),
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )

        val album = items.first { it.kind == SpeedDialKind.ALBUM }
        assertEquals("MPREb_abc", album.id)
        assertEquals("Real Album", album.title)
        assertTrue(items.none { it.kind == SpeedDialKind.TRACK })
    }

    @Test
    fun itemCapHoldsForLargeHistory() {
        // No artists, so this is the single-kind path where the cap is relaxed up to maxItems.
        val history =
            (1..30).map {
                playRecord("t$it", albumId = "MPREb_$it", albumName = "Album $it", artistIds = emptyList(), artistNames = emptyList())
            }
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = history,
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertEquals(27, items.size)
    }

    @Test
    fun placementBeforeQuickPicksIsConfigOnly() {
        val shelves =
            composer.compose(
                rankedTracks = listOf(rankedTrack("qp1")),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = listOf(playlist("p1"), playlist("p2"), playlist("p3")),
                ytmSections = emptyList(),
                taste = TasteSnapshot(),
                tasteCore = tasteCore(),
                localHourOfDay = 12,
                regionCode = "US",
                isYouTubeLoggedIn = false,
                config = config.copy(speedDialShelf = SpeedDialSpec(placement = SpeedDialPlacement.BEFORE_QUICK_PICKS)),
                nowEpochMs = now,
            )

        assertIs<HomeShelf.SpeedDialShelf>(shelves[0])
        assertIs<HomeShelf.QuickPicksShelf>(shelves[1])
    }

    @Test
    fun disabledSpecProducesNoShelf() {
        val shelves =
            composer.compose(
                rankedTracks = listOf(rankedTrack("qp1")),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = listOf(playlist("p1")),
                ytmSections = emptyList(),
                taste = TasteSnapshot(),
                tasteCore = tasteCore(),
                localHourOfDay = 12,
                regionCode = "US",
                isYouTubeLoggedIn = false,
                config = config.copy(speedDialShelf = SpeedDialSpec(enabled = false)),
                nowEpochMs = now,
            )

        assertTrue(shelves.none { it is HomeShelf.SpeedDialShelf })
    }

    @Test
    fun artistTilesComeFromFollowedArtists() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = listOf(playRecord("t1")),
                playlists = emptyList(),
                artists =
                    listOf(
                        ArtistNode(artistId = ArtistId("uc1"), name = "Followed", thumbnailUrl = "https://img/a1.jpg"),
                        ArtistNode(artistId = ArtistId("uc2"), name = "Followed 2", thumbnailUrl = "https://img/a2.jpg"),
                    ),
                taste = TasteSnapshot(artistScores = mapOf(ArtistId("uc1") to 4.0)),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        val artist = items.first { it.kind == SpeedDialKind.ARTIST }
        assertEquals("uc1", artist.id)
        assertEquals("Followed", artist.title)
    }

    @Test
    fun missingTitleOrIdIsDropped() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = listOf(playRecord("t1")),
                playlists = listOf(playlist("").copy(title = "")),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertTrue(items.all { it.id.isNotBlank() && it.title.isNotBlank() })
    }

    @Test
    fun duplicateThumbnailsKeepOnlyTheTopItem() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = emptyList(),
                playlists =
                    listOf(
                        playlist("p1", thumbnail = "https://img/same.jpg"),
                        playlist("p2", thumbnail = "https://img/same.jpg"),
                        playlist("p3", thumbnail = "https://img/p3.jpg"),
                        playlist("p4", thumbnail = "https://img/p4.jpg"),
                    ),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertEquals(3, items.size)
        assertNull(items.firstOrNull { it.id == "p2" })
    }

    @Test
    fun rankedTracksSeedSpeedDialAndArtistShareIsCapped() {
        val tracks = (1..10).map { rankedTrack("rt$it", score = 2.0) }
        val artists = (1..10).map {
            ArtistNode(
                artistId = ArtistId("art$it"),
                name = "Artist $it",
                thumbnailUrl = "https://img/art_$it.jpg",
            )
        }
        val items =
            composer.composeSpeedDial(
                rankedTracks = tracks,
                history = emptyList(),
                playlists = (1..4).map { playlist("p$it") },
                artists = artists,
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        val trackCount = items.count { it.kind == SpeedDialKind.TRACK }
        val artistCount = items.count { it.kind == SpeedDialKind.ARTIST }
        assertTrue(trackCount > artistCount, "Expected more tracks ($trackCount) than artists ($artistCount)")
        val artistCap = kotlin.math.max(1, (items.size * SpeedDialSpec().maxArtistShare.toDouble()).toInt())
        assertTrue(artistCount <= artistCap, "Artist count $artistCount exceeded cap $artistCap")
    }

    @Test
    fun historyArtistsHydrateThumbnailsFromKnownArtistPool() {
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history =
                    listOf(
                        playRecord(
                            videoId = "t1",
                            artistIds = listOf(ArtistId("hist_art_1")),
                            artistNames = listOf("History Artist"),
                        ),
                        playRecord(
                            videoId = "t2",
                            artistIds = emptyList(),
                            artistNames = emptyList(),
                        ),
                        playRecord(
                            videoId = "t3",
                            artistIds = emptyList(),
                            artistNames = emptyList(),
                        ),
                    ),
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
                knownArtistThumbnails = mapOf(ArtistId("hist_art_1") to "https://img/hist_art_1.jpg"),
            )
        val artist = items.firstOrNull { it.kind == SpeedDialKind.ARTIST && it.id == "hist_art_1" }
        assertEquals("https://img/hist_art_1.jpg", artist?.thumbnailUrl)
    }

    @Test
    fun rotationSeedRotatesSpeedDialOrderingAcrossRefreshes() {
        val history =
            (1..9).map { idx ->
                playRecord(
                    videoId = "sd_t$idx",
                    albumId = "MPRE_alb_$idx",
                    albumName = "Album $idx",
                    playedAt = now - 60_000L,
                )
            }
        val spec = SpeedDialSpec(maxItems = 6, maxKindShare = 1.0f)
        val baseline =
            composer
                .composeSpeedDial(
                    rankedTracks = emptyList(),
                    history = history,
                    playlists = emptyList(),
                    artists = emptyList(),
                    taste = TasteSnapshot(),
                    spec = spec,
                    nowEpochMs = now,
                    rotationSeed = 0L,
                ).map { it.slotKey }

        val rotated1 =
            composer
                .composeSpeedDial(
                    rankedTracks = emptyList(),
                    history = history,
                    playlists = emptyList(),
                    artists = emptyList(),
                    taste = TasteSnapshot(),
                    spec = spec,
                    nowEpochMs = now,
                    rotationSeed = 1L,
                ).map { it.slotKey }

        val rotated2 =
            composer
                .composeSpeedDial(
                    rankedTracks = emptyList(),
                    history = history,
                    playlists = emptyList(),
                    artists = emptyList(),
                    taste = TasteSnapshot(),
                    spec = spec,
                    nowEpochMs = now,
                    rotationSeed = 2L,
                ).map { it.slotKey }

        assertEquals(6, baseline.size)
        assertTrue(rotated1 != baseline || rotated2 != baseline, "Rotation seeds should vary Speed Dial selection/order")
        assertTrue(rotated1 != rotated2, "Distinct rotation seeds should yield distinct Speed Dial orders")
    }

    @Test
    fun twoKindTrackAndArtistLibraryPopulatesFullShelfWithoutCollapsingToThree() {
        val tracks = (1..15).map { idx ->
            rankedTrack("rt_$idx", score = 4.0 - idx * 0.1)
        }
        val artists = (1..5).map { idx ->
            ArtistNode(
                artistId = ArtistId("art_$idx"),
                name = "Artist $idx",
                thumbnailUrl = "https://img/art_$idx.jpg",
            )
        }
        val items =
            composer.composeSpeedDial(
                rankedTracks = tracks,
                history = emptyList(),
                playlists = emptyList(),
                artists = artists,
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        assertTrue(items.size >= 15, "Expected 2-kind TRACK+ARTIST library to populate >= 15 tiles, got ${items.size}")
        val artistCount = items.count { it.kind == SpeedDialKind.ARTIST }
        val artistCap = kotlin.math.max(1, (items.size * SpeedDialSpec().maxArtistShare.toDouble()).toInt())
        assertTrue(artistCount <= artistCap, "Artist count $artistCount exceeded cap $artistCap")
    }

    @Test
    fun rotationSeedReordersItemsDespiteStrongTasteScoreSpread() {
        val tracks = (1..12).map { idx ->
            rankedTrack("spread_$idx", score = 6.0 - idx * 0.2)
        }
        val tasteScores = tracks.associate { it.candidate.trackKey to it.score }
        val seed0 =
            composer.composeSpeedDial(
                rankedTracks = tracks,
                history = tracks.mapIndexed { idx, t ->
                    playRecord("spread_${idx + 1}", artistIds = emptyList(), artistNames = emptyList(), playedAt = now - idx * 3_600_000L)
                },
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(trackScores = tasteScores),
                spec = SpeedDialSpec(maxItems = 9, maxKindShare = 1.0f),
                nowEpochMs = now,
                rotationSeed = 0L,
            ).map { it.slotKey }
        val seed1 =
            composer.composeSpeedDial(
                rankedTracks = tracks,
                history = tracks.mapIndexed { idx, t ->
                    playRecord("spread_${idx + 1}", artistIds = emptyList(), artistNames = emptyList(), playedAt = now - idx * 3_600_000L)
                },
                playlists = emptyList(),
                artists = emptyList(),
                taste = TasteSnapshot(trackScores = tasteScores),
                spec = SpeedDialSpec(maxItems = 9, maxKindShare = 1.0f),
                nowEpochMs = now,
                rotationSeed = 1L,
            ).map { it.slotKey }

        assertTrue(seed0.take(3) != seed1.take(3), "Expected top Speed Dial slots to rotate on refresh (seed0=${seed0.take(3)}, seed1=${seed1.take(3)})")
    }

    @Test
    fun playlistWithoutCoverFallsBackToPreviewTrackThumbnail() {
        val pl =
            PlaylistSummary(
                playlistId = PlaylistId("local_pl_1"),
                title = "My Local Mix",
                thumbnailUrl = null,
                trackCount = 1,
                trackKeys = listOf(TrackKey("t1")),
                previewTracks = listOf(rankedTrack("t1").candidate),
            )
        val items =
            composer.composeSpeedDial(
                rankedTracks = emptyList(),
                history = listOf(playRecord("t2"), playRecord("t3")),
                playlists = listOf(pl),
                artists = emptyList(),
                taste = TasteSnapshot(),
                spec = SpeedDialSpec(),
                nowEpochMs = now,
            )
        val playlistTile = items.firstOrNull { it.kind == SpeedDialKind.PLAYLIST && it.id == "local_pl_1" }
        assertEquals("https://img/t1.jpg", playlistTile?.thumbnailUrl)
    }
}