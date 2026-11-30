package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SubjectRef
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.taste.DefaultTasteCore
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TasteCoreGraphTest {
    @Test
    fun degreeNormalizationPreventsUmbrellaGenreCollapse() = runTest {
        val clock = TestClock()
        val log = FakeSignalLogPort()
        val store = FakeTasteStorePort()
        val core = DefaultTasteCore(log, store, clock)

        // Seed 25 low-weight pop tracks to establish high degree on "pop"
        for (idx in 1..25) {
            core.ingest(
                Signal.Played(
                    id = "pop_deg_$idx",
                    atEpochMs = clock.nowEpochMs(),
                    localHourOfDay = 10,
                    trackKey = TrackKey("pop_t_$idx"),
                    artistIds = listOf(ArtistId("pop_artist_$idx")),
                    genres = listOf(GenreId("pop")),
                    playedMs = 30_000L,
                    durationMs = 200_000L, // partial / tiny base
                ),
            )
        }
        // Register two math-rock artists: seed & peer
        core.ingest(
            Signal.Played(
                id = "mr_seed",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 10,
                trackKey = TrackKey("mr_t_seed"),
                artistIds = listOf(ArtistId("mr_seed_artist")),
                genres = listOf(GenreId("math-rock")),
                playedMs = 200_000L,
                durationMs = 200_000L,
            ),
        )
        core.ingest(
            Signal.Played(
                id = "mr_peer",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 10,
                trackKey = TrackKey("mr_t_peer"),
                artistIds = listOf(ArtistId("mr_peer_artist")),
                genres = listOf(GenreId("math-rock")),
                playedMs = 20_000L,
                durationMs = 200_000L,
            ),
        )
        // Also heavily play a track that belongs to BOTH "pop" and "math-rock"
        core.ingest(
            Signal.Liked(
                id = "like_dual",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 10,
                trackKey = TrackKey("dual_track"),
                artistIds = listOf(ArtistId("dual_artist")),
                genres = listOf(GenreId("pop"), GenreId("math-rock")),
                isLiked = true,
            ),
        )

        val nichePeerScore = core.scoreArtist(ArtistId("mr_peer_artist"))
        val umbrellaPeerScore = core.scoreArtist(ArtistId("pop_artist_1"))
        assertTrue(
            nichePeerScore > umbrellaPeerScore,
            "Expected niche math-rock peer ($nichePeerScore) to outscore high-degree umbrella pop peer ($umbrellaPeerScore)",
        )
    }

    @Test
    fun circadianBoostIsBoundedAndTimeSensitive() = runTest {
        val clock = TestClock(hourOfDay = 23)
        val config = HomeBrainConfig()
        val core = DefaultTasteCore(FakeSignalLogPort(), FakeTasteStorePort(), clock) { config }

        repeat(20) { idx ->
            core.ingest(
                Signal.Played(
                    id = "night_$idx",
                    atEpochMs = clock.nowEpochMs() + idx * 1_000L,
                    localHourOfDay = 23,
                    trackKey = TrackKey("night_track_$idx"),
                    artistIds = listOf(ArtistId("lofi_artist")),
                    genres = listOf(GenreId("lofi")),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                ),
            )
        }

        val nightBoost = core.circadianBoost(listOf(ArtistId("lofi_artist")), listOf(GenreId("lofi")), 23)
        val afternoonBoost = core.circadianBoost(listOf(ArtistId("lofi_artist")), listOf(GenreId("lofi")), 14)

        assertTrue(nightBoost > 0.0, "Expected positive night circadian boost")
        assertTrue(
            nightBoost <= config.decay.circadianBoostMax + 1e-9,
            "Circadian boost ($nightBoost) must not exceed max (${config.decay.circadianBoostMax})",
        )
        assertTrue(nightBoost > afternoonBoost, "Night boost ($nightBoost) should exceed afternoon boost ($afternoonBoost)")
        assertEquals(0.0, afternoonBoost, 1e-9)
    }

    @Test
    fun volumeShrunkAnchorsSurvive60DayIdleGapAndYieldWithPlayVolume() = runTest {
        val clock = TestClock()
        val core = DefaultTasteCore(FakeSignalLogPort(), FakeTasteStorePort(), clock)

        core.ingest(
            Signal.Anchor(
                id = "anchor_1",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 10,
                artists = listOf(testAnchor("anchor_a", genres = listOf("synthwave"))),
                genres = listOf(GenreId("synthwave")),
            ),
        )
        val initialAnchorScore = core.scoreArtist(ArtistId("anchor_a"))
        val initialShrinkage = core.snapshot.value.anchorShrinkageFactor
        assertEquals(1.0, initialShrinkage, 1e-9)
        assertTrue(initialAnchorScore > 0.0)

        // Idle for 60 days with zero plays — anchors must NOT decay on wall clock!
        clock.advanceDays(60)
        core.syncFromLog()

        assertEquals(1.0, core.snapshot.value.anchorShrinkageFactor, 1e-9)
        assertEquals(initialAnchorScore, core.scoreArtist(ArtistId("anchor_a")), 1e-6)

        // Now accumulate 45 full plays (~45 effective play mass = anchorPriorMass) for another artist
        repeat(45) { idx ->
            clock.advanceMinutes(5)
            core.ingest(
                Signal.Played(
                    id = "play_$idx",
                    atEpochMs = clock.nowEpochMs(),
                    localHourOfDay = 12,
                    trackKey = TrackKey("jazz_track_$idx"),
                    artistIds = listOf(ArtistId("jazz_artist")),
                    genres = listOf(GenreId("jazz")),
                    playedMs = 200_000L,
                    durationMs = 200_000L,
                ),
            )
        }

        val midShrinkage = core.snapshot.value.anchorShrinkageFactor
        assertTrue(midShrinkage in 0.45..0.55, "Expected ~0.50 shrinkage at 45 plays, got $midShrinkage")
        assertTrue(
            core.scoreArtist(ArtistId("jazz_artist")) > core.scoreArtist(ArtistId("anchor_a")),
            "Played artist should surpass shrunk anchor artist after 45 full plays",
        )
    }

    @Test
    fun incrementalCursorFoldMatchesFullReplayAndLearnsAcoustics() = runTest {
        val clock = TestClock(hourOfDay = 20)
        val log = FakeSignalLogPort()
        val store = FakeTasteStorePort()
        val core = DefaultTasteCore(log, store, clock)

        core.ingest(
            Signal.Anchor(
                id = "anc",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 20,
                artists = listOf(testAnchor("a1", genres = listOf("electronic"))),
                genres = listOf(GenreId("electronic")),
            ),
        )
        clock.advanceHours(4)
        core.ingest(
            Signal.Played(
                id = "p1",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 0,
                trackKey = TrackKey("t1"),
                artistIds = listOf(ArtistId("a1")),
                genres = listOf(GenreId("electronic")),
                playedMs = 180_000L,
                durationMs = 200_000L,
            ),
        )
        clock.advanceDays(3)
        core.ingest(
            Signal.Skipped(
                id = "s1",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 15,
                trackKey = TrackKey("t2"),
                artistIds = listOf(ArtistId("a2")),
                genres = listOf(GenreId("metal")),
                playedMs = 8_000L,
                durationMs = 240_000L,
            ),
        )
        clock.advanceDays(2)
        core.ingest(
            Signal.Liked(
                id = "l1",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 19,
                trackKey = TrackKey("t3"),
                artistIds = listOf(ArtistId("a3")),
                genres = listOf(GenreId("ambient")),
                isLiked = true,
            ),
        )
        core.ingest(
            Signal.Vetoed(
                id = "v1",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 19,
                subject = SubjectRef.Track(TrackKey("t_bad")),
            ),
        )

        val incrementalSnap = core.snapshot.value
        core.rebuild()
        val rebuiltSnap = core.snapshot.value

        assertEquals(incrementalSnap.cursor, rebuiltSnap.cursor)
        assertEquals(incrementalSnap.totalEffectivePlayMass, rebuiltSnap.totalEffectivePlayMass, 1e-9)
        assertEquals(incrementalSnap.vetoedTracks, rebuiltSnap.vetoedTracks)
        for ((k, v) in incrementalSnap.artistScores) {
            assertTrue(abs(v - (rebuiltSnap.artistScores[k] ?: 0.0)) < 1e-9, "Mismatch for artist $k")
        }
        for ((k, v) in incrementalSnap.trackScores) {
            assertTrue(abs(v - (rebuiltSnap.trackScores[k] ?: 0.0)) < 1e-9, "Mismatch for track $k")
        }

        // Verify acoustic profile learning in EVENING (clock wrapped to 0 during advanceHours(4))
        clock.hourOfDay = 20
        core.enrichAcousticsAndGraph(
            features = mapOf(
                TrackKey("t1") to AudioFeatures(TrackKey("t1"), bpm = 124, musicKey = "A", keyScale = "minor", loudnessDb = -7.0f),
                TrackKey("t3") to AudioFeatures(TrackKey("t3"), bpm = 100, musicKey = "C", keyScale = "major", loudnessDb = -9.0f),
            ),
            relatedByArtist = emptyMap(),
        )
        val profile = core.snapshot.value.globalAcousticProfile
        assertEquals(2, profile.sampleCount)
        assertEquals(112.0, profile.preferredBpmCenter!!, 1e-6)
        assertEquals(-8.0, profile.preferredLoudnessDb!!, 1e-6)
        assertTrue(CircadianBucket.EVENING in core.snapshot.value.circadianAcousticProfiles)

        // Repeatedly calling enrichAcousticsAndGraph (as Phase 0/Phase 1 refreshes do) must not double-count
        clock.hourOfDay = 8
        core.enrichAcousticsAndGraph(
            features = mapOf(
                TrackKey("t1") to AudioFeatures(TrackKey("t1"), bpm = 124, musicKey = "A", keyScale = "minor", loudnessDb = -7.0f),
                TrackKey("t3") to AudioFeatures(TrackKey("t3"), bpm = 100, musicKey = "C", keyScale = "major", loudnessDb = -9.0f),
            ),
            relatedByArtist = emptyMap(),
        )
        val afterRepeat = core.snapshot.value
        assertEquals(2, afterRepeat.globalAcousticProfile.sampleCount)
        assertEquals(112.0, afterRepeat.globalAcousticProfile.preferredBpmCenter!!, 1e-6)
        assertFalse(CircadianBucket.MORNING in afterRepeat.circadianAcousticProfiles)
    }

    @Test
    fun genreInheritanceAndMetadataPruningRespectMaxNodesRetained() = runTest {
        val clock = TestClock(hourOfDay = 15)
        val config = HomeBrainConfig(
            graph = HomeBrainConfig().graph.copy(maxNodesRetained = 100),
        )
        val store = FakeTasteStorePort()
        val core = DefaultTasteCore(FakeSignalLogPort(), store, clock) { config }

        core.ingest(
            Signal.Anchor(
                id = "anc_genre",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 15,
                artists = listOf(testAnchor("a_synth", genres = listOf("synthwave"))),
                genres = listOf(GenreId("synthwave")),
            ),
        )

        // Play tracks by `a_synth` with empty genres -> should inherit "synthwave" into circadian & graph
        repeat(150) { idx ->
            clock.advanceMinutes(1)
            val aid = if (idx < 10) "a_synth" else "a_other_$idx"
            core.ingest(
                Signal.Played(
                    id = "p_$idx",
                    atEpochMs = clock.nowEpochMs(),
                    localHourOfDay = 15,
                    trackKey = TrackKey("tk_$idx"),
                    artistIds = listOf(ArtistId(aid)),
                    genres = emptyList(),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                ),
            )
        }

        val snap = core.snapshot.value
        assertTrue(GenreId("synthwave") in snap.artistGenres[ArtistId("a_synth")].orEmpty())
        assertTrue((snap.circadianGenreScores[CircadianBucket.AFTERNOON]?.get(GenreId("synthwave")) ?: 0.0) > 0.0)
        val persisted = store.read()!!
        assertTrue(persisted.state.trackArtists.size <= 100)
        assertTrue(persisted.state.recentTrackPlayTimes.size <= 100)
    }

    @Test
    fun unreadableTasteStoreFallsBackToFoldingFromSignalLog() = runTest {
        val clock = TestClock(hourOfDay = 12)
        val signalLog = FakeSignalLogPort()
        signalLog.append(
            Signal.Played(
                id = "p_fallback",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 12,
                trackKey = TrackKey("tk_fallback"),
                artistIds = listOf(ArtistId("a_fallback")),
                genres = listOf(GenreId("indie")),
                playedMs = 180_000L,
                durationMs = 180_000L,
            ),
        )
        val failingStore = object : com.streamify.brain.spi.TasteStorePort {
            override suspend fun read(): com.streamify.brain.spi.StoredTasteModel? {
                throw IllegalStateException("EIO reading snapshot.json")
            }

            override suspend fun write(model: com.streamify.brain.spi.StoredTasteModel) {
                throw IllegalStateException("EIO writing snapshot.json")
            }

            override suspend fun clear() {}
        }

        val core = DefaultTasteCore(signalLog, failingStore, clock) { HomeBrainConfig() }
        core.syncFromLog()

        val snap = core.snapshot.value
        assertEquals(1L, snap.cursor)
        assertTrue((snap.artistScores[ArtistId("a_fallback")] ?: 0.0) > 0.0)
        assertTrue((snap.trackScores[TrackKey("tk_fallback")] ?: 0.0) > 0.0)
    }

    @Test
    fun unknownDurationSkipIsScoredAsEarlySkipInsteadOfFullPlay() = runTest {
        val evaluated = com.streamify.brain.taste.WeightEvaluator.evaluate(
            signal = Signal.Skipped(
                id = "skip_live",
                atEpochMs = 10_000L,
                localHourOfDay = 12,
                trackKey = TrackKey("live_trk"),
                artistIds = listOf(ArtistId("live_art")),
                playedMs = 5_000L,
                durationMs = 0L,
            ),
            weights = HomeBrainConfig().weights,
            lastTrackPlayEpochMs = null,
        )
        assertEquals(com.streamify.brain.taste.WeightChannel.SKIP_PENALTY, evaluated.channel)
        assertTrue(evaluated.delta < 0.0)
        assertEquals(0.0, evaluated.effectivePlayMassDelta)
    }

    @Test
    fun searchIntentBoostsArtistAndGenreAffinityWithoutOverpoweringLikes() = runTest {
        val clock = TestClock()
        val core = DefaultTasteCore(FakeSignalLogPort(), FakeTasteStorePort(), clock)

        core.ingest(
            Signal.SearchIntent(
                id = "search_trk",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 14,
                trackKey = TrackKey("searched_track"),
                artistIds = listOf(ArtistId("searched_artist")),
                genres = listOf(GenreId("shoegaze")),
            ),
        )
        core.ingest(
            Signal.SearchIntent(
                id = "search_art_only",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 14,
                trackKey = null,
                artistIds = listOf(ArtistId("tapped_artist")),
            ),
        )
        core.ingest(
            Signal.Liked(
                id = "liked_trk",
                atEpochMs = clock.nowEpochMs(),
                localHourOfDay = 14,
                trackKey = TrackKey("liked_track"),
                artistIds = listOf(ArtistId("liked_artist")),
                genres = listOf(GenreId("jazz")),
                isLiked = true,
            ),
        )

        val searchedArtistScore = core.scoreArtist(ArtistId("searched_artist"))
        val tappedArtistScore = core.scoreArtist(ArtistId("tapped_artist"))
        val likedArtistScore = core.scoreArtist(ArtistId("liked_artist"))
        assertTrue(searchedArtistScore > 0.0, "Search track intent should boost artist affinity")
        assertTrue(tappedArtistScore > 0.0, "Search artist-only tap should boost artist affinity")
        assertTrue(core.scoreGenre(GenreId("shoegaze")) > 0.0, "Search genre should boost genre affinity")
        assertTrue(
            likedArtistScore > searchedArtistScore,
            "Explicit like ($likedArtistScore) should outweigh lightweight search intent ($searchedArtistScore)",
        )
    }
}
