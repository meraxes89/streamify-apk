package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.MergedCandidate
import com.streamify.brain.spi.PersistedAcousticAccumulator
import com.streamify.brain.taste.CircadianProfile
import com.streamify.brain.taste.DefaultTasteCore
import com.streamify.brain.taste.SessionContextAnalyzer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Phase2StateAndFatigueTest {
    private val config = HomeBrainConfig()

    @Test
    fun bimodalLateNightClustersDoNotCollapseIntoMidpointMean() {
        var clusters = emptyList<PersistedAcousticAccumulator>()
        // Mode A: 70 BPM ambient
        clusters = CircadianProfile.accumulateAcousticCluster(clusters, AudioFeatures(TrackKey("a1"), bpm = 70, loudnessDb = -16f))
        clusters = CircadianProfile.accumulateAcousticCluster(clusters, AudioFeatures(TrackKey("a2"), bpm = 74, loudnessDb = -15f))
        // Mode B: 145 BPM electronic
        clusters = CircadianProfile.accumulateAcousticCluster(clusters, AudioFeatures(TrackKey("e1"), bpm = 145, loudnessDb = -6f))
        clusters = CircadianProfile.accumulateAcousticCluster(clusters, AudioFeatures(TrackKey("e2"), bpm = 148, loudnessDb = -5f))

        assertEquals(2, clusters.size)
        val profiles = clusters.map { CircadianProfile.toProfile(it) }
        val key = CircadianProfile.clusterKey(DayType.WEEKEND, CircadianBucket.NIGHT)

        val taste = TasteSnapshot(
            circadianAcousticClusters = mapOf(key to profiles),
        )
        val ctx = ScoringContext(
            taste = taste,
            tasteCore = DefaultTasteCore(
                signalLog = FakeSignalLogPort(),
                tasteStore = FakeTasteStorePort(),
                clock = TestClock(),
            ),
            config = config,
            exposures = emptyList(),
            nowEpochMs = 10_000_000L,
            localHourOfDay = 23,
            regionCode = "US",
            isYouTubeLoggedIn = false,
            dailySeed = 1L,
            dayOfWeek = 6,
        )

        val ambient = MergedCandidate(
            primary = CandidateItem(
                trackKey = TrackKey("amb"),
                videoId = "amb",
                title = "Ambient",
                audioFeatures = AudioFeatures(TrackKey("amb"), bpm = 72, loudnessDb = -15f),
                sourcePool = SlotPool.DISCOVERY,
                originTag = OriginTag.GENRE_MIX,
            ),
            originTags = setOf(OriginTag.GENRE_MIX),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
        val midpoint = ambient.copy(
            primary = ambient.primary.copy(
                trackKey = TrackKey("mid"),
                videoId = "mid",
                title = "Midpoint",
                audioFeatures = AudioFeatures(TrackKey("mid"), bpm = 109, loudnessDb = -10f),
            ),
        )

        val scored = ScoringKernel().score(ctx, listOf(ambient, midpoint))
        val ambFit = scored.first { it.candidate.trackKey == TrackKey("amb") }.breakdown.components["acousticFit"] ?: 0.0
        val midFit = scored.first { it.candidate.trackKey == TrackKey("mid") }.breakdown.components["acousticFit"] ?: 0.0
        assertTrue(ambFit > midFit, "72 BPM should score higher than 109 BPM midpoint ($ambFit vs $midFit)")
    }

    @Test
    fun sessionContextDetectsSkipStreakObsessionProtectionAndUtilityQuarantine() {
        val now = 10_000_000L
        val signals = buildList {
            // 2 deliberate plays of obsessed track within 72h
            add(
                Signal.Played(
                    id = "obs1",
                    atEpochMs = now - 3_600_000L,
                    localHourOfDay = 20,
                    trackKey = TrackKey("t_obsessed"),
                    artistIds = listOf(ArtistId("a_obs")),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                    initiationSource = InitiationSource.USER_TAP_SHELF,
                ),
            )
            add(
                Signal.Played(
                    id = "obs2",
                    atEpochMs = now - 600_000L,
                    localHourOfDay = 20,
                    trackKey = TrackKey("t_obsessed"),
                    artistIds = listOf(ArtistId("a_obs")),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                    initiationSource = InitiationSource.REPEAT,
                ),
            )
            // 6 autoplay loops of study lo-fi artist in the same session -> quarantined
            repeat(6) { idx ->
                add(
                    Signal.Played(
                        id = "lofi_$idx",
                        atEpochMs = now - (500_000L - idx * 30_000L),
                        localHourOfDay = 20,
                        trackKey = TrackKey("lofi_$idx"),
                        artistIds = listOf(ArtistId("a_lofi")),
                        playedMs = 120_000L,
                        durationMs = 120_000L,
                        initiationSource = InitiationSource.AUTOPLAY,
                    ),
                )
            }
            // 3 consecutive fast skips -> skip-streak temperature = 1.0
            repeat(3) { idx ->
                add(
                    Signal.Skipped(
                        id = "sk_$idx",
                        atEpochMs = now - (90_000L - idx * 20_000L),
                        localHourOfDay = 20,
                        trackKey = TrackKey("sk_$idx"),
                        playedMs = 4_000L,
                        durationMs = 200_000L,
                    ),
                )
            }
        }

        val session = SessionContextAnalyzer.analyze(signals, emptyMap(), now, config)
        assertTrue(TrackKey("t_obsessed") in session.obsessionProtectedTracks)
        assertTrue(ArtistId("a_lofi") in session.utilityQuarantinedArtists)
        assertEquals(3, session.skipStreakCount)
        assertEquals(1.0, session.skipStreakTemperature, 1e-6)
    }

    @Test
    fun fatigueEngineProtectsObsessionsAndRevivesRestedFavorites() {
        val now = 200L * 86_400_000L
        val policy = FatiguePolicy()
        val engine = FatigueEngine()

        // Track played 6 times in last 24h -> normally heavily suppressed, but protected if obsessed
        val recentExposures = List(6) { idx ->
            ExposureRecord(
                trackKey = TrackKey("t_obs"),
                artistIds = listOf(ArtistId("a1")),
                shelfId = "quick_picks",
                atEpochMs = now - (idx + 1) * 3_600_000L,
                kind = ExposureKind.PLAYED,
            )
        }
        val normalMult = engine.multiplier(TrackKey("t_obs"), listOf(ArtistId("a1")), recentExposures, now, policy)
        val protectedMult = engine.multiplier(
            trackKey = TrackKey("t_obs"),
            artistIds = listOf(ArtistId("a1")),
            exposures = recentExposures,
            nowEpochMs = now,
            policy = policy,
            obsessionProtectedTracks = setOf(TrackKey("t_obs")),
        )
        assertTrue(normalMult < 0.25)
        assertEquals(1.0, protectedMult, 1e-6)

        // Rested favorite: high lifetime affinity, last played 90 days ago -> positive revival bonus
        val restedExposure = listOf(
            ExposureRecord(
                trackKey = TrackKey("t_old"),
                artistIds = listOf(ArtistId("a2")),
                shelfId = "quick_picks",
                atEpochMs = now - 90L * 86_400_000L,
                kind = ExposureKind.PLAYED,
            ),
        )
        val bonus = engine.restedRevivalBonus(
            trackKey = TrackKey("t_old"),
            lifetimeAffinity = 4.0,
            exposures = restedExposure,
            nowEpochMs = now,
            policy = policy,
        )
        assertTrue(bonus > 0.4, "Expected rested favorite revival bonus > 0.4, got $bonus")
    }

    @Test
    fun familiarSkipStreakPivotsToDiscoveryAndRemoteTrackRadioGetsAcousticPrior() {
        val now = 20_000_000L
        val familiar = setOf(TrackKey("fav_1"), TrackKey("fav_2"), TrackKey("fav_3"))
        val skips = listOf("fav_1", "fav_2", "fav_3").mapIndexed { idx, id ->
            Signal.Skipped(
                id = "f_sk_$idx",
                atEpochMs = now - (60_000L - idx * 10_000L),
                localHourOfDay = 19,
                trackKey = TrackKey(id),
                playedMs = 3_000L,
                durationMs = 200_000L,
            )
        }
        val session = SessionContextAnalyzer.analyze(
            tailSignals = skips,
            trackFeatures = emptyMap(),
            nowEpochMs = now,
            config = config,
            familiarTracks = familiar,
        )
        assertEquals(3, session.familiarSkipStreakCount)
        assertEquals(1.0, session.familiarSkipTemperature, 1e-6)
        assertEquals(0.0, session.discoverySkipTemperature, 1e-6)

        val remoteRadio = MergedCandidate(
            primary = CandidateItem(
                trackKey = TrackKey("rad_1"),
                videoId = "rad_1",
                title = "Radio Discovery",
                audioFeatures = null,
                sourcePool = SlotPool.DISCOVERY,
                originTag = OriginTag.RELATED_ARTIST_TOP,
            ),
            originTags = setOf(OriginTag.RELATED_ARTIST_TOP),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
        val ctx = ScoringContext(
            taste = TasteSnapshot(),
            tasteCore = DefaultTasteCore(
                signalLog = FakeSignalLogPort(),
                tasteStore = FakeTasteStorePort(),
                clock = TestClock(),
            ),
            config = config,
            exposures = emptyList(),
            nowEpochMs = now,
            localHourOfDay = 19,
            regionCode = "US",
            isYouTubeLoggedIn = false,
            dailySeed = 1L,
            sessionContext = session.copy(
                activeAcousticCentroid = com.streamify.brain.api.AcousticProfile(
                    preferredBpmCenter = 120.0,
                    sampleCount = 2,
                ),
            ),
        )
        val scored = ScoringKernel().score(ctx, listOf(remoteRadio)).single()
        assertEquals(0.0, scored.breakdown.components["acousticFit"] ?: 0.0, 1e-6)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun inMemoryInflectionRescoresFeedWithoutFullRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = BrainTestHarness(
            scope = backgroundScope,
            computeDispatcher = dispatcher,
        )
        harness.clock.epochMs = 10_000_000L
        harness.library.favoritesList = listOf(
            CandidateItem(
                trackKey = TrackKey("t1"),
                videoId = "t1",
                title = "Song 1",
                artistIds = listOf(ArtistId("a1")),
                sourcePool = SlotPool.FAMILIAR,
                originTag = OriginTag.FAVORITES,
            ),
        )
        harness.brain.refresh(forceRemote = false)
        advanceUntilIdle()
        val revBefore = harness.brain.feed.value.revision

        harness.clock.epochMs += 5_000L
        harness.brain.onEvent(HomeEvent.OutputRouteChanged(com.streamify.brain.api.OutputRoute.CAR_BT))
        harness.brain.awaitPendingEvents()
        advanceUntilIdle()

        val revAfter = harness.brain.feed.value.revision
        assertTrue(
            revAfter > revBefore,
            "Expected revision > $revBefore after OutputRouteChanged inflection, got $revAfter (phase=${harness.brain.feed.value.phase})",
        )
    }
}
