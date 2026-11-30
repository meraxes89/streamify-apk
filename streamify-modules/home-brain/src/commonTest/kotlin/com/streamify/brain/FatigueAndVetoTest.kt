package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.HarvestedPool
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FatigueAndVetoTest {
    private val engine = FatigueEngine()
    private val policy = FatiguePolicy()

    @Test
    fun echoAndArtistCooldownSuppressRecentPlays() {
        val now = 1_764_400_000_000L
        val exposures = listOf(
            ExposureRecord(
                trackKey = TrackKey("t1"),
                artistIds = listOf(ArtistId("a1")),
                shelfId = "playback",
                atEpochMs = now - 30L * 60_000L, // 30 minutes ago
                kind = ExposureKind.PLAYED,
            ),
        )

        val sameTrackMult = engine.multiplier(TrackKey("t1"), listOf(ArtistId("a1")), exposures, now, policy)
        val sameArtistDiffTrackMult = engine.multiplier(TrackKey("t2"), listOf(ArtistId("a1")), exposures, now, policy)
        val afterCooldownMult = engine.multiplier(
            TrackKey("t1"),
            listOf(ArtistId("a1")),
            exposures,
            now + 7L * 3_600_000L, // 7 hours later
            policy,
        )

        assertTrue(sameTrackMult < 0.25, "Expected heavy 6h echo penalty, got $sameTrackMult")
        assertTrue(sameArtistDiffTrackMult < 0.75, "Expected 90m artist cooldown penalty, got $sameArtistDiffTrackMult")
        assertEquals(1.0, afterCooldownMult, 1e-6)
    }

    @Test
    fun overplaySaturationDecaysSteeplyPastThreshold() {
        val now = 1_764_400_000_000L
        val plays = (1..6).map { idx ->
            ExposureRecord(
                trackKey = TrackKey("binge_track"),
                artistIds = listOf(ArtistId("a1")),
                shelfId = "playback",
                atEpochMs = now - (idx * 8L + 7L) * 3_600_000L, // outside 6h echo, inside 72h overplay window
                kind = ExposureKind.PLAYED,
            )
        }

        val mult3 = engine.multiplier(TrackKey("binge_track"), listOf(ArtistId("a1")), plays.take(3), now, policy)
        val mult4 = engine.multiplier(TrackKey("binge_track"), listOf(ArtistId("a1")), plays.take(4), now, policy)
        val mult6 = engine.multiplier(TrackKey("binge_track"), listOf(ArtistId("a1")), plays, now, policy)

        assertEquals(1.0, mult3, 1e-6)
        assertTrue(mult4 < mult3, "4th play should trigger overplay decay ($mult4 < $mult3)")
        assertTrue(mult6 < mult4 * 0.5, "6th play should decay steeply ($mult6 < ${mult4 * 0.5})")
    }

    @Test
    fun fourIgnoredImpressionsMuteTrackFor72Hours() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        harness.library.favoritesList = listOf(
            testCandidate("ignored_track", artistId = "a_ign", origin = OriginTag.FAVORITES),
            testCandidate("kept_track", artistId = "a_kept", origin = OriginTag.FAVORITES),
        )

        // Impress `ignored_track` across 4 separate refreshes without playing it
        repeat(4) { step ->
            harness.clock.advanceHours(4)
            brain.refresh()
            brain.onEvent(
                HomeEvent.TrackImpression(
                    trackKey = TrackKey("ignored_track"),
                    artistIds = listOf(ArtistId("a_ign")),
                    shelfId = "quick_picks",
                    slotIndex = 0,
                    visibleFraction = 1.0f,
                ),
            )
        }

        brain.refresh()
        val quickDuringMute = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }

        assertFalse(TrackKey("ignored_track") in quickDuringMute, "4x ignored track should be muted for 72h")
        assertTrue(TrackKey("kept_track") in quickDuringMute)

        // Advance past 72h mute window -> track is eligible again
        harness.clock.advanceHours(75)
        brain.refresh()
        val quickAfterMute = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }

        assertTrue(TrackKey("ignored_track") in quickAfterMute, "Track should unmute after 72h")
    }

    @Test
    fun trackAndArtistVetoesRemoveImmediatelyAndPersistAcrossRefreshesAndDropLiveTracks() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        harness.library.favoritesList = listOf(
            testCandidate("t_veto", artistId = "a_good", origin = OriginTag.FAVORITES),
            testCandidate("t_artist_veto_1", artistId = "a_bad", origin = OriginTag.FAVORITES),
            testCandidate("t_artist_veto_2", artistId = "a_bad", origin = OriginTag.FAVORITES),
            testCandidate("t_live", artistId = "a_live", origin = OriginTag.FAVORITES, isLive = true),
            testCandidate("t_ok", artistId = "a_ok", origin = OriginTag.FAVORITES),
        )

        brain.refresh()
        val initialIds = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertFalse(TrackKey("t_live") in initialIds, "Live broadcasts must be filtered from Quick Picks")
        assertTrue(TrackKey("t_veto") in initialIds)

        // Veto one track and one artist
        brain.onEvent(HomeEvent.TrackVetoed(TrackKey("t_veto"), listOf(ArtistId("a_good"))))
        brain.onEvent(HomeEvent.ArtistVetoed(ArtistId("a_bad"), "Bad Artist"))

        // Immediate synchronous removal from live snapshot
        val afterImmediateVeto = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertFalse(TrackKey("t_veto") in afterImmediateVeto)
        assertFalse(TrackKey("t_artist_veto_1") in afterImmediateVeto)
        assertFalse(TrackKey("t_artist_veto_2") in afterImmediateVeto)
        assertTrue(TrackKey("t_ok") in afterImmediateVeto)

        // Remains excluded after subsequent refresh
        brain.refresh()
        val afterRefresh = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertEquals(listOf(TrackKey("t_ok")), afterRefresh)
    }

    @Test
    fun impressionsPersistToExposureStoreWithoutPollutingSignalLog() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        harness.library.favoritesList = listOf(
            testCandidate("imp_1", artistId = "a_1", origin = OriginTag.FAVORITES),
        )
        harness.brain.refresh()

        harness.brain.onEvent(
            HomeEvent.TrackImpression(
                trackKey = TrackKey("imp_1"),
                artistIds = listOf(ArtistId("a_1")),
                shelfId = "quick_picks",
                slotIndex = 0,
                visibleFraction = 0.9f,
            ),
        )
        harness.brain.refresh()

        val logEntries = harness.signalLog.readAfter(0L, limit = 100)
        assertTrue(logEntries.none { it.signal is com.streamify.brain.api.Signal.Impressed })
        val exposures = harness.exposureStore.readRecent(0L)
        assertTrue(exposures.any { it.trackKey == TrackKey("imp_1") && it.kind == ExposureKind.IMPRESSED })
    }

    @Test
    fun unvetoTrackAndArtistRestoreHiddenItemsWithLabelsAndClearDismissals() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        harness.library.favoritesList = listOf(
            testCandidate("t_v", artistId = "a_keep", origin = OriginTag.FAVORITES),
            testCandidate("t_art", artistId = "a_hide", origin = OriginTag.FAVORITES),
            testCandidate("t_ok", artistId = "a_ok", origin = OriginTag.FAVORITES),
        )
        brain.refresh()

        brain.onEvent(HomeEvent.TrackVetoed(TrackKey("t_v"), listOf(ArtistId("a_keep")), trackTitle = "Hidden Song"))
        brain.onEvent(HomeEvent.ArtistVetoed(ArtistId("a_hide"), artistName = "Hidden Artist"))
        brain.refresh()

        val snapWithVeto = brain.tasteCore.snapshot.value
        assertEquals("Hidden Song", snapWithVeto.vetoedTrackLabels[TrackKey("t_v")])
        assertEquals("Hidden Artist", snapWithVeto.vetoedArtistLabels[ArtistId("a_hide")])
        assertTrue(TrackKey("t_v") in snapWithVeto.vetoedTracks)
        assertTrue(ArtistId("a_hide") in snapWithVeto.vetoedArtists)

        // Un-veto both and verify dismissals + labels clear and candidates return.
        brain.onEvent(HomeEvent.UnvetoTrack(TrackKey("t_v")))
        brain.onEvent(HomeEvent.UnvetoArtist(ArtistId("a_hide"), artistName = "Hidden Artist"))
        brain.refresh()

        val snapRestored = brain.tasteCore.snapshot.value
        assertFalse(TrackKey("t_v") in snapRestored.vetoedTracks)
        assertFalse(ArtistId("a_hide") in snapRestored.vetoedArtists)
        assertFalse(TrackKey("t_v") in snapRestored.vetoedTrackLabels)
        assertFalse(ArtistId("a_hide") in snapRestored.vetoedArtistLabels)

        val quickIds = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertTrue(TrackKey("t_v") in quickIds)
        assertTrue(TrackKey("t_art") in quickIds)
    }

    @Test
    fun playlistAddedEventBoostsTrackAndGenresInTasteCore() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        brain.onEvent(
            HomeEvent.PlaylistAdded(
                trackKey = TrackKey("pl_trk"),
                artistIds = listOf(ArtistId("pl_art")),
                genres = listOf(com.streamify.brain.api.GenreId("synthwave")),
                playlistId = com.streamify.brain.api.PlaylistId("42"),
            ),
        )
        brain.refresh()

        val snap = brain.tasteCore.snapshot.value
        assertTrue((snap.trackScores[TrackKey("pl_trk")] ?: 0.0) > 0.0)
        assertTrue((snap.artistScores[ArtistId("pl_art")] ?: 0.0) > 0.0)
        assertTrue((snap.genreScores[com.streamify.brain.api.GenreId("synthwave")] ?: 0.0) > 0.0)
    }

    @Test
    fun vetoPersistsTasteSignalEvenWhenExposureFlushThrows() = runTest {
        val failingExposures = object : com.streamify.brain.spi.ExposureStorePort {
            override suspend fun readRecent(sinceEpochMs: Long): List<com.streamify.brain.spi.ExposureRecord> =
                emptyList()

            override suspend fun append(record: com.streamify.brain.spi.ExposureRecord) {
                throw IllegalStateException("inline exposure flush failed")
            }

            override suspend fun pruneBefore(cutoffEpochMs: Long) {}
        }
        val brain = com.streamify.brain.engine.DefaultHomeBrain(
            signalLog = FakeSignalLogPort(),
            library = FakeLibraryPort(),
            catalog = FakeCatalogPort(),
            exposureStore = failingExposures,
            candidateCache = FakeCandidateCachePort(),
            tasteStore = FakeTasteStorePort(),
            clock = TestClock(),
            identityResolver = com.streamify.brain.candidate.DefaultIdentityResolver(),
            initialConfig = HomeBrainConfig(),
            scope = backgroundScope,
        )

        brain.onEvent(
            HomeEvent.TrackVetoed(
                trackKey = TrackKey("veto_fail_trk"),
                artistIds = listOf(ArtistId("veto_fail_art")),
            ),
        )
        brain.onEvent(
            HomeEvent.ArtistVetoed(
                artistId = ArtistId("veto_fail_art2"),
                artistName = "Artist Two",
            ),
        )
        brain.refresh()

        val snap = brain.tasteCore.snapshot.value
        assertTrue(TrackKey("veto_fail_trk") in snap.vetoedTracks)
        assertTrue(ArtistId("veto_fail_art2") in snap.vetoedArtists)
    }

    @Test
    fun vetoedArtistSuppressesTopicAndNameAliasesEvenWithNoDismissExposures() = runTest {
        val resolver = com.streamify.brain.candidate.DefaultIdentityResolver()
        val kernel = com.streamify.brain.candidate.ResolveAndVetoKernel(resolver)
        val taste = com.streamify.brain.api.TasteSnapshot(
            vetoedArtists = setOf(ArtistId("UC_official_aurora")),
            vetoedArtistLabels = mapOf(ArtistId("UC_official_aurora") to "Aurora"),
        )
        val topicAliasCandidate = testCandidate(
            id = "t_topic",
            artistId = "UC_topic_aurora",
            origin = OriginTag.RELATED_ARTIST_TOP,
        ).copy(artistNames = listOf("Aurora - Topic"))
        val otherCandidate = testCandidate(
            id = "t_other",
            artistId = "UC_other",
            origin = OriginTag.RELATED_ARTIST_TOP,
        ).copy(artistNames = listOf("Someone Else"))

        val filtered = kernel.resolveAndFilterTracks(
            pool = HarvestedPool(
                candidates = listOf(topicAliasCandidate, otherCandidate),
                artists = emptyList(),
                mixes = emptyList(),
                chart = null,
                playlists = emptyList(),
                ytmSections = emptyList(),
                followedArtists = emptyList(),
                historyRecords = emptyList(),
                favoriteTracks = emptyList(),
                audioFeatures = emptyMap(),
                discoveredRelatedEdges = emptyMap(),
                degradedProviders = emptyList(),
            ),
            taste = taste,
            recentExposures = emptyList(),
            nowEpochMs = 10_000L,
            fatiguePolicy = HomeBrainConfig().fatigue,
        )

        assertEquals(listOf(TrackKey("t_other")), filtered.map { it.primary.trackKey })
    }

    @Test
    fun artistCooldownUsesNewestMatchAcrossDirectIdAndCanonicalAlias() = runTest {
        val resolver = com.streamify.brain.candidate.DefaultIdentityResolver()
        val fatigue = com.streamify.brain.fatigue.FatigueEngine()
        val policy = HomeBrainConfig().fatigue
        val now = 10_000_000_000L
        val twoHoursAgo = now - 2L * 60L * 60L * 1000L
        val fiveMinutesAgo = now - 5L * 60L * 1000L

        val exposures = listOf(
            com.streamify.brain.spi.ExposureRecord(
                trackKey = TrackKey("t_old_play"),
                artistIds = listOf(ArtistId("UC_official_aurora")),
                shelfId = "playback",
                atEpochMs = twoHoursAgo,
                kind = com.streamify.brain.spi.ExposureKind.PLAYED,
            ),
            com.streamify.brain.spi.ExposureRecord(
                trackKey = TrackKey("t_recent_alias"),
                artistIds = listOf(ArtistId("nm:aurora")),
                shelfId = "playback",
                atEpochMs = fiveMinutesAgo,
                kind = com.streamify.brain.spi.ExposureKind.PLAYED,
            ),
        )

        val factor = fatigue.multiplier(
            trackKey = TrackKey("t_candidate"),
            artistIds = listOf(ArtistId("UC_official_aurora")),
            exposures = exposures,
            nowEpochMs = now,
            policy = policy,
            artistKeysResolver = {
                resolver.canonicalArtistKeys(listOf(ArtistId("UC_official_aurora")), listOf("Aurora"))
            },
        )

        assertTrue(
            factor < 1.0,
            "Recent alias play 5m ago must trigger artist cooldown even when an older direct-ID play exists, was $factor",
        )
    }

    @Test
    fun inFlightArtistVetoSuppressesDirectAndTopicAliasDuringHydration() = runTest {
        val remoteGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val harness = BrainTestHarness(scope = backgroundScope)
        val official = testCandidate(
            id = "aurora_official",
            artistId = "UC_aurora",
            origin = OriginTag.FAVORITES,
        ).copy(artistNames = listOf("Aurora"))
        val topic = testCandidate(
            id = "aurora_topic",
            artistId = "UC_aurora_topic",
            origin = OriginTag.NEW_RELEASE,
        ).copy(artistNames = listOf("Aurora - Topic"))
        val kept = testCandidate(
            id = "other_trk",
            artistId = "UC_other",
            origin = OriginTag.NEW_RELEASE,
        ).copy(artistNames = listOf("Other Artist"))

        harness.library.favoritesList = listOf(official)
        harness.catalog.newReleasesProvider = { _, _, _ ->
            remoteGate.await()
            com.streamify.brain.api.ProviderOutcome.Ok(listOf(topic, kept))
        }

        val refreshJob = launch {
            harness.brain.refresh(forceRemote = true)
        }
        testScheduler.advanceUntilIdle()

        // Veto the artist while Phase 1 remote harvest is suspended.
        harness.brain.onEvent(
            HomeEvent.ArtistVetoed(
                artistId = ArtistId("UC_aurora"),
                artistName = "Aurora",
            ),
        )
        remoteGate.complete(Unit)
        refreshJob.join()

        val allTrackIds = harness.brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .flatMap { it.items }
            .map { it.candidate.trackKey }
            .toSet()

        assertFalse(TrackKey("aurora_official") in allTrackIds)
        assertFalse(TrackKey("aurora_topic") in allTrackIds)
        assertTrue(TrackKey("other_trk") in allTrackIds)
    }

    @Test
    fun snapshotRevisionsStrictlyIncreaseAcrossRefreshesAndVetoes() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val t1 = testCandidate("rev_t1", artistId = "rev_a1", origin = OriginTag.FAVORITES)
        val t2 = testCandidate("rev_t2", artistId = "rev_a2", origin = OriginTag.FAVORITES)
        val t3 = testCandidate("rev_t3", artistId = "rev_a3", origin = OriginTag.FAVORITES)
        harness.library.favoritesList = listOf(t1, t2, t3)

        harness.brain.refresh()
        val rev1 = harness.brain.feed.value.revision

        harness.brain.onEvent(
            HomeEvent.TrackVetoed(
                trackKey = TrackKey("rev_t1"),
                artistIds = listOf(ArtistId("rev_a1")),
            ),
        )
        val rev2 = harness.brain.feed.value.revision
        assertTrue(rev2 > rev1, "Track veto must advance revision ($rev2 > $rev1)")

        harness.brain.refresh(forceRemote = true)
        val rev3 = harness.brain.feed.value.revision
        assertTrue(rev3 > rev2, "Refresh after veto must advance revision without colliding ($rev3 > $rev2)")

        harness.brain.onEvent(
            HomeEvent.ArtistVetoed(
                artistId = ArtistId("rev_a2"),
                artistName = "Artist Two",
            ),
        )
        val rev4 = harness.brain.feed.value.revision
        assertTrue(rev4 > rev3, "Artist veto must advance revision ($rev4 > $rev3)")

        harness.brain.refresh(forceRemote = true)
        val rev5 = harness.brain.feed.value.revision
        assertTrue(rev5 > rev4, "Refresh after artist veto must advance revision ($rev5 > $rev4)")
    }

    @Test
    fun filterYtmSectionsDeduplicatesPerSectionNotGlobally() = runTest {
        val kernel = com.streamify.brain.candidate.ResolveAndVetoKernel(
            com.streamify.brain.candidate.DefaultIdentityResolver(),
        )
        val sharedTrack = com.streamify.brain.api.YtmPassthroughItem(
            id = "ytm_shared",
            title = "Shared Track",
            itemType = com.streamify.brain.api.YtmPassthroughItem.Kind.TRACK,
            artistIds = listOf(ArtistId("a_1")),
            artistNames = listOf("Artist One"),
        )
        val sections = listOf(
            com.streamify.brain.api.YtmPassthroughSection(
                title = "Section 1",
                items = listOf(sharedTrack, sharedTrack),
            ),
            com.streamify.brain.api.YtmPassthroughSection(
                title = "Section 2",
                items = listOf(sharedTrack),
            ),
        )

        val filtered = kernel.filterYtmSections(
            sections = sections,
            taste = com.streamify.brain.api.TasteSnapshot(),
            recentExposures = emptyList(),
            nowEpochMs = 10_000L,
            fatiguePolicy = HomeBrainConfig().fatigue,
        )

        assertEquals(2, filtered.size, "Second section must not be dropped when it overlaps with first section")
        assertEquals(1, filtered[0].items.size, "Duplicates within the same section must still be removed")
        assertEquals(1, filtered[1].items.size)
    }
}
