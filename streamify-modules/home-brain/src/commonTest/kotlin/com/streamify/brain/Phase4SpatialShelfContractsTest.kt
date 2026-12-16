package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.SpeedDialKind
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.composer.ShelfComposer
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.taste.DefaultTasteCore
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Phase4SpatialShelfContractsTest {
    private val nowMs = 1_800_000_000_000L
    private val minuteMs = 60_000L
    private val hourMs = 3_600_000L
    private val dayMs = 86_400_000L

    private fun ranked(
        id: String,
        artistId: String,
        pool: SlotPool,
        score: Double = 5.0,
        origin: OriginTag = if (pool == SlotPool.FAMILIAR) OriginTag.LISTENING_HISTORY else OriginTag.RELATED_ARTIST_TOP,
        originLabel: String? = null,
        recencyEpochMs: Long? = null,
    ): RankedTrackItem = RankedTrackItem(
        candidate = testCandidate(
            id = id,
            artistId = artistId,
            artistName = "Artist $artistId",
            pool = pool,
            origin = origin,
            originLabel = originLabel,
            recencyEpochMs = recencyEpochMs,
        ),
        score = score,
        reason = Reason.CurrentVibeMatch,
        breakdown = ScoreBreakdown(
            total = score,
            components = emptyMap(),
            fatigueMultiplier = 1.0,
            dominantReason = Reason.CurrentVibeMatch,
        ),
    )

    private fun composeWith(
        tracks: List<RankedTrackItem>,
        exposures: List<ExposureRecord> = emptyList(),
        history: List<PlayRecord> = emptyList(),
        nowPlaying: TrackKey? = null,
        config: HomeBrainConfig = HomeBrainConfig(),
    ): List<HomeShelf> {
        val tasteCore = DefaultTasteCore(
            signalLog = FakeSignalLogPort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(epochMs = nowMs),
            configProvider = { config },
        )
        return ShelfComposer().compose(
            rankedTracks = tracks,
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
            identityResolver = DefaultIdentityResolver(),
            history = history,
            nowEpochMs = nowMs,
            exposures = exposures,
            nowPlayingTrackKey = nowPlaying,
        )
    }

    @Test
    fun globalTwentyMinuteVetoExcludesFromSpeedDialAndQuickPicks() {
        val tracks = listOf(
            ranked("now_playing", "a1", SlotPool.FAMILIAR, score = 9.0, recencyEpochMs = nowMs - 2 * minuteMs),
            ranked("played_10m", "a2", SlotPool.FAMILIAR, score = 8.5, recencyEpochMs = nowMs - 10 * minuteMs),
            ranked("played_40m", "a3", SlotPool.FAMILIAR, score = 7.0, recencyEpochMs = nowMs - 40 * minuteMs),
            ranked("played_60m", "a5", SlotPool.FAMILIAR, score = 6.5, recencyEpochMs = nowMs - 60 * minuteMs),
            ranked("disc_1", "a4", SlotPool.DISCOVERY, score = 6.0),
        )
        val exposures = listOf(
            ExposureRecord(TrackKey("played_10m"), listOf(ArtistId("a2")), shelfId = "quick_picks", atEpochMs = nowMs - 10 * minuteMs, kind = ExposureKind.PLAYED),
            ExposureRecord(TrackKey("played_40m"), listOf(ArtistId("a3")), shelfId = "quick_picks", atEpochMs = nowMs - 40 * minuteMs, kind = ExposureKind.PLAYED),
            ExposureRecord(TrackKey("played_60m"), listOf(ArtistId("a5")), shelfId = "quick_picks", atEpochMs = nowMs - 60 * minuteMs, kind = ExposureKind.PLAYED),
        )
        val history = listOf(
            PlayRecord(TrackKey("now_playing"), "now_playing", "Track now_playing", listOf(ArtistId("a1")), listOf("Artist a1"), playedAtEpochMs = nowMs - 2 * minuteMs),
            PlayRecord(TrackKey("played_10m"), "played_10m", "Track played_10m", listOf(ArtistId("a2")), listOf("Artist a2"), playedAtEpochMs = nowMs - 10 * minuteMs),
            PlayRecord(TrackKey("played_40m"), "played_40m", "Track played_40m", listOf(ArtistId("a3")), listOf("Artist a3"), playedAtEpochMs = nowMs - 40 * minuteMs),
            PlayRecord(TrackKey("played_60m"), "played_60m", "Track played_60m", listOf(ArtistId("a5")), listOf("Artist a5"), playedAtEpochMs = nowMs - 60 * minuteMs),
        )
        val shelves = composeWith(
            tracks = tracks,
            exposures = exposures,
            history = history,
            nowPlaying = TrackKey("now_playing"),
        )
        val speedDial = shelves.filterIsInstance<HomeShelf.SpeedDialShelf>().firstOrNull()
        val quickPicks = shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().firstOrNull()

        val sdTrackIds = speedDial?.items?.filter { it.kind == SpeedDialKind.TRACK }?.map { it.id }.orEmpty()
        assertFalse("now_playing" in sdTrackIds, "nowPlaying must be excluded from SpeedDial")
        assertFalse("played_10m" in sdTrackIds, "track played 10m ago must be excluded from SpeedDial")
        assertTrue("played_40m" in sdTrackIds, "track played 40m ago remains eligible for SpeedDial")

        val qpTrackIds = quickPicks?.items?.map { it.candidate.trackKey.value }.orEmpty()
        assertFalse("now_playing" in qpTrackIds)
        assertFalse("played_10m" in qpTrackIds)
        assertFalse("played_40m" in qpTrackIds, "40m ago track must still be excluded from QuickPicks (24h veto)")
        assertTrue("disc_1" in qpTrackIds)
    }

    @Test
    fun quickPicksEnforcesHard24hTrackAnd2hArtistVetoesAndBansActiveRotationBackfill() {
        val tracks = listOf(
            ranked("played_3h", "a_played3h", SlotPool.FAMILIAR, score = 10.0, recencyEpochMs = nowMs - 3 * hourMs),
            ranked("skipped_2h", "a_skip2h", SlotPool.DISCOVERY, score = 9.5),
            ranked("ignored_twice", "a_ign", SlotPool.DISCOVERY, score = 9.0),
            ranked("same_artist_recent", "a_recent_art", SlotPool.DISCOVERY, score = 8.5),
            ranked("active_5d", "a_active5d", SlotPool.FAMILIAR, score = 8.0, recencyEpochMs = nowMs - 5 * dayMs),
            ranked("dormant_30d", "a_dormant", SlotPool.FAMILIAR, score = 6.5, recencyEpochMs = nowMs - 30 * dayMs),
            ranked("fresh_disc", "a_fresh", SlotPool.DISCOVERY, score = 6.0),
        )
        val exposures = listOf(
            ExposureRecord(TrackKey("played_3h"), listOf(ArtistId("a_played3h")), shelfId = "quick_picks", atEpochMs = nowMs - 3 * hourMs, kind = ExposureKind.PLAYED),
            ExposureRecord(TrackKey("skipped_2h"), listOf(ArtistId("a_skip2h")), shelfId = "quick_picks", atEpochMs = nowMs - 2 * hourMs, kind = ExposureKind.SHELF_SKIPPED),
            ExposureRecord(TrackKey("ignored_twice"), listOf(ArtistId("a_ign")), shelfId = "quick_picks", atEpochMs = nowMs - 5 * hourMs, kind = ExposureKind.IMPRESSED, visibleFraction = 1f, dwellMs = 1_500L),
            ExposureRecord(TrackKey("ignored_twice"), listOf(ArtistId("a_ign")), shelfId = "quick_picks", atEpochMs = nowMs - 1 * hourMs, kind = ExposureKind.IMPRESSED, visibleFraction = 1f, dwellMs = 1_500L),
            ExposureRecord(TrackKey("other_track"), listOf(ArtistId("a_recent_art")), shelfId = "quick_picks", atEpochMs = nowMs - 45 * minuteMs, kind = ExposureKind.PLAYED),
            ExposureRecord(TrackKey("active_5d"), listOf(ArtistId("a_active5d")), shelfId = "quick_picks", atEpochMs = nowMs - 5 * dayMs, kind = ExposureKind.PLAYED),
            ExposureRecord(TrackKey("dormant_30d"), listOf(ArtistId("a_dormant")), shelfId = "quick_picks", atEpochMs = nowMs - 30 * dayMs, kind = ExposureKind.PLAYED),
        )
        val shelves = composeWith(tracks = tracks, exposures = exposures)
        val qpIds = shelves.filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey.value }
            .toSet()

        assertFalse("played_3h" in qpIds, "24h track play veto must hold")
        assertFalse("skipped_2h" in qpIds, "24h track skip veto must hold")
        assertFalse("ignored_twice" in qpIds, "2+ unclicked impressions in 24h must veto track")
        assertFalse("same_artist_recent" in qpIds, "2h artist play veto must hold")
        assertFalse("active_5d" in qpIds, "Active rotation (<21d) must be banned from QuickPicks")
        assertTrue("dormant_30d" in qpIds, "Dormant gem (>=21d) must remain eligible for QuickPicks")
        assertTrue("fresh_disc" in qpIds, "Fresh discovery must appear in QuickPicks")
    }

    @Test
    fun emitsMicroVibeAndJumpBackInShelves() {
        val tracks = listOf(
            ranked("qp_disc", "a1", SlotPool.DISCOVERY, score = 9.0, originLabel = "Seed A"),
            ranked("mv_1", "a2", SlotPool.DISCOVERY, score = 5.0, originLabel = "Seed A"),
            ranked("mv_2", "a3", SlotPool.DISCOVERY, score = 4.8, originLabel = "Seed A"),
            ranked("mv_3", "a4", SlotPool.DISCOVERY, score = 4.6, originLabel = "Seed A"),
            ranked("mv_4", "a5", SlotPool.DISCOVERY, score = 4.4, originLabel = "Seed A"),
            ranked("recent_4h", "a6", SlotPool.FAMILIAR, score = 6.0, recencyEpochMs = nowMs - 4 * hourMs),
        )
        val exposures = listOf(
            ExposureRecord(TrackKey("recent_4h"), listOf(ArtistId("a6")), shelfId = "quick_picks", atEpochMs = nowMs - 4 * hourMs, kind = ExposureKind.PLAYED),
        )
        val config = HomeBrainConfig(
            quickPicksShelf = HomeBrainConfig().quickPicksShelf.copy(targetCount = 1),
        )
        val shelves = composeWith(tracks = tracks, exposures = exposures, config = config)

        val microVibe = shelves.filterIsInstance<HomeShelf.MicroVibeShelf>().firstOrNull()
        assertTrue(microVibe != null && microVibe.items.size >= 3, "Expected MicroVibeShelf with grouped discovery tracks")
        val jumpBackIn = shelves.filterIsInstance<HomeShelf.JumpBackInShelf>().firstOrNull()
        assertTrue(
            jumpBackIn != null && jumpBackIn.items.any { it.candidate.trackKey == TrackKey("recent_4h") },
            "Expected JumpBackInShelf to surface 4h active rotation track",
        )
    }

    @Test
    fun unclickedViewportDecayRotatesUnclickedQuickPicksDown() {
        val tracks = listOf(
            ranked("impressed_1x", "a1", SlotPool.DISCOVERY, score = 10.0),
            ranked("fresh_unseen", "a2", SlotPool.DISCOVERY, score = 8.5),
        )
        val picked = ShelfComposer().composeQuickPicks(
            ranked = tracks,
            spec = HomeBrainConfig().quickPicksShelf.copy(targetCount = 2),
            identityResolver = DefaultIdentityResolver(),
            unclickedImpressionsByTrack = mapOf(TrackKey("impressed_1x") to 1),
        )
        assertTrue(picked.size == 2)
        assertTrue(
            picked.first().candidate.trackKey == TrackKey("fresh_unseen"),
            "Expected fresh_unseen (8.5) to outrank 1x unclicked impressed_1x (10.0 * 0.82 = 8.2)",
        )
    }

    @Test
    fun microVibeNonAsciiSeedsDoNotCollideAndOfflineDormantFallbackWorks() {
        val tracks = listOf(
            ranked("jp_1", "a1", SlotPool.DISCOVERY, score = 5.0, originLabel = "夜に駆ける"),
            ranked("jp_2", "a2", SlotPool.DISCOVERY, score = 4.9, originLabel = "夜に駆ける"),
            ranked("jp_3", "a3", SlotPool.DISCOVERY, score = 4.8, originLabel = "夜に駆ける"),
            ranked("jp_4", "a7", SlotPool.DISCOVERY, score = 4.75, originLabel = "夜に駆ける"),
            ranked("kr_1", "a4", SlotPool.DISCOVERY, score = 4.7, originLabel = "아무노래"),
            ranked("kr_2", "a5", SlotPool.DISCOVERY, score = 4.6, originLabel = "아무노래"),
            ranked("kr_3", "a6", SlotPool.DISCOVERY, score = 4.5, originLabel = "아무노래"),
            ranked("kr_4", "a8", SlotPool.DISCOVERY, score = 4.4, originLabel = "아무노래"),
        )
        val shelves = composeWith(
            tracks = tracks,
            config = HomeBrainConfig(quickPicksShelf = HomeBrainConfig().quickPicksShelf.copy(targetCount = 1)),
        )
        val microIds = shelves.filterIsInstance<HomeShelf.MicroVibeShelf>().map { it.id }
        assertTrue(microIds.size == 2 && microIds.distinct().size == 2, "Non-ASCII MicroVibeShelf IDs must be unique: $microIds")

        val dormantOnly = (1..5).map { i ->
            ranked("dorm_$i", "ad_$i", SlotPool.FAMILIAR, score = 5.0 - i * 0.1, recencyEpochMs = nowMs - 40 * dayMs)
        }
        val offlineQp = ShelfComposer().composeQuickPicks(
            ranked = dormantOnly,
            spec = HomeBrainConfig().quickPicksShelf.copy(targetCount = 5),
            identityResolver = DefaultIdentityResolver(),
            forbidFamiliarBackfill = true,
        )
        assertTrue(offlineQp.size == 5, "Offline Quick Picks must fall back to Dormant Gems when Discovery is empty")
    }
}
