package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.composer.ShelfComposer
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.taste.DefaultTasteCore
import com.streamify.brain.taste.SessionContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class Phase3ShelfRankingAndFramingTest {
    private val config = HomeBrainConfig()

    private fun sampleRankedTrack(
        id: String,
        origin: OriginTag,
        reason: Reason,
        score: Double = 2.0,
    ): RankedTrackItem = RankedTrackItem(
        candidate = CandidateItem(
            trackKey = TrackKey(id),
            videoId = id,
            title = "Track $id",
            artistIds = listOf(ArtistId("art_$id")),
            sourcePool = SlotPool.FAMILIAR,
            originTag = origin,
        ),
        score = score,
        breakdown = ScoreBreakdown(
            total = score,
            components = emptyMap(),
            fatigueMultiplier = 1.0,
            dominantReason = reason,
        ),
        reason = reason,
        originTags = setOf(origin),
    )

    @Test
    fun quickPicksSurfacesPsychologicalSubtitleReasonFromSessionAndItems() {
        val composer = ShelfComposer()
        val tasteCore = DefaultTasteCore(
            signalLog = FakeSignalLogPort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(),
        )
        val shelves = composer.compose(
            rankedTracks = listOf(
                sampleRankedTrack("t1", OriginTag.LISTENING_HISTORY, Reason.BecauseYouLooped, 3.5),
                sampleRankedTrack("t2", OriginTag.FAVORITES, Reason.FromYourFavorites, 2.5),
            ),
            artists = emptyList(),
            mixes = emptyList(),
            chart = null,
            playlists = emptyList(),
            ytmSections = emptyList(),
            taste = TasteSnapshot(),
            tasteCore = tasteCore,
            localHourOfDay = 20,
            regionCode = "US",
            isYouTubeLoggedIn = false,
            config = config,
            sessionContext = SessionContext(
                activeAnchorTracks = listOf(TrackKey("t1")),
                obsessionProtectedTracks = setOf(TrackKey("t1")),
            ),
        )

        val qp = assertIs<HomeShelf.QuickPicksShelf>(shelves.first())
        assertEquals(Reason.BecauseYouLooped, qp.subtitleReason)
    }

    @Test
    fun dynamicShelfRankerDemotesSkippedShelvesAndPromotesContextMatches() {
        val composer = ShelfComposer()
        val tasteCore = DefaultTasteCore(
            signalLog = FakeSignalLogPort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(),
        )

        val tracks = listOf(
            sampleRankedTrack("qp1", OriginTag.LISTENING_HISTORY, Reason.RecentlyPlayed, 3.0),
            sampleRankedTrack("nr1", OriginTag.NEW_RELEASE, Reason.RecommendedForYou, 2.0),
            sampleRankedTrack("pl1", OriginTag.PERSONAL_PLAYLIST, Reason.FromYourPlaylist("Drive"), 2.0),
        )
        val artists = listOf(
            ArtistNode(artistId = ArtistId("a1"), name = "Artist 1", originTag = OriginTag.RELATED_ARTIST_TOP),
        )
        val mixes = listOf(
            GenreMixItem(mixId = "m1", title = "Chill Mix"),
        )
        val playlists = listOf(
            PlaylistSummary(playlistId = PlaylistId("p1"), title = "Drive"),
        )

        // When user is in CAR_BT on a weekend with high skip streak + negative shelf affinity on New Releases,
        // MixGridShelf & PlaylistShelf should rise above NewReleasesShelf.
        val shelves = composer.compose(
            rankedTracks = tracks,
            artists = artists,
            mixes = mixes,
            chart = null,
            playlists = playlists,
            ytmSections = emptyList(),
            taste = TasteSnapshot(),
            tasteCore = tasteCore,
            localHourOfDay = 18,
            regionCode = "US",
            isYouTubeLoggedIn = false,
            config = config,
            sessionContext = SessionContext(skipStreakCount = 3, skipStreakTemperature = 1.0),
            outputRoute = OutputRoute.CAR_BT,
            dayType = DayType.WEEKEND,
            shelfAffinityScores = mapOf(
                config.newReleasesShelf.id to -3.0,
                config.mixGridShelf.id to 2.0,
            ),
        )

        val ids = shelves.map { it.id }
        assertEquals(config.quickPicksShelf.id, ids.first())
        assertTrue(
            ids.indexOf(config.mixGridShelf.id) < ids.indexOf(config.newReleasesShelf.id),
            "Expected mix grid to outrank demoted new releases in $ids",
        )
    }

    @Test
    fun shelfSkippedEventLogsExposureRecordWithoutPollutingSignalLog() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        harness.clock.epochMs = 6_000_000L
        harness.brain.onEvent(HomeEvent.ShelfSkipped("new_releases_for_you"))
        harness.brain.refresh(forceRemote = false)

        val exposures = harness.exposureStore.readRecent(0L)
        assertTrue(
            exposures.any {
                it.kind == com.streamify.brain.spi.ExposureKind.SHELF_SKIPPED &&
                    it.shelfId == "new_releases_for_you"
            },
        )
        assertTrue(harness.signalLog.readAfter(0L, 20).isEmpty())
    }

    @Test
    fun reasonTraceBlocksLateNightOutsideNightAndOfflineDemotesRemoteOnlyTracks() {
        val now = 20_000_000L
        val tasteCore = DefaultTasteCore(
            signalLog = FakeSignalLogPort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(),
        )
        val localTrack = com.streamify.brain.spi.MergedCandidate(
            primary = CandidateItem(
                trackKey = TrackKey("loc_1"),
                videoId = "loc_1",
                title = "Local Track",
                audioFeatures = com.streamify.brain.api.AudioFeatures(TrackKey("loc_1"), bpm = 75, loudnessDb = -14f),
                sourcePool = SlotPool.FAMILIAR,
                originTag = OriginTag.FAVORITES,
            ),
            originTags = setOf(OriginTag.FAVORITES),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
        val remoteTrack = localTrack.copy(
            primary = localTrack.primary.copy(
                trackKey = TrackKey("rem_1"),
                videoId = "rem_1",
                title = "Remote Cached",
                sourcePool = SlotPool.DISCOVERY,
                originTag = OriginTag.NEW_RELEASE,
            ),
            originTags = setOf(OriginTag.NEW_RELEASE),
        )

        val ctx = com.streamify.brain.ranking.ScoringContext(
            taste = TasteSnapshot(
                globalAcousticProfile = com.streamify.brain.api.AcousticProfile(
                    preferredBpmCenter = 75.0,
                    preferredLoudnessDb = -14.0,
                    sampleCount = 3,
                ),
            ),
            tasteCore = tasteCore,
            config = config,
            exposures = emptyList(),
            nowEpochMs = now,
            localHourOfDay = 11, // 11 AM -> LateNightCluster must be blocked
            regionCode = "US",
            isYouTubeLoggedIn = false,
            dailySeed = 1L,
            isOffline = true,
        )
        val scored = com.streamify.brain.ranking.ScoringKernel().score(ctx, listOf(remoteTrack, localTrack))
        assertEquals(TrackKey("loc_1"), scored.first().candidate.trackKey)
        assertTrue(scored.none { it.reason == Reason.LateNightCluster })
    }

    @Test
    fun negativeClockSkewDoesNotExplodeFatigueOrRestedBonus() {
        val now = 10_000_000L
        val futureExposure = listOf(
            com.streamify.brain.spi.ExposureRecord(
                trackKey = TrackKey("t_future"),
                artistIds = listOf(ArtistId("a1")),
                shelfId = "quick_picks",
                atEpochMs = now + 500_000L, // Clock stepped backward
                kind = com.streamify.brain.spi.ExposureKind.PLAYED,
            ),
        )
        val engine = com.streamify.brain.fatigue.FatigueEngine()
        val mult = engine.multiplier(
            trackKey = TrackKey("t_future"),
            artistIds = listOf(ArtistId("a1")),
            exposures = futureExposure,
            nowEpochMs = now,
            policy = config.fatigue,
        )
        assertTrue(mult in 0.0..1.0)
    }
}
