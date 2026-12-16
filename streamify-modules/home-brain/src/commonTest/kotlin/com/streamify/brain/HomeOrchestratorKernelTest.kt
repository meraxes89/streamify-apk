package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.Pillar2Config
import com.streamify.brain.config.Pillar4Config
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeOrchestratorKernelTest {
    @Test
    fun allSevenPoolsContributeToQuickPicksAndSemanticShelves() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            config = HomeBrainConfig(
                pillar2 = Pillar2Config(enableAntiFilterBubble = false),
                pillar4 = Pillar4Config(enableAdaptiveDensity = false),
                spatialShelves = com.streamify.brain.config.SpatialShelfPolicy(enabled = false),
            ),
        )
        val brain = harness.brain

        brain.saveCalibration(
            artists = listOf(testAnchor("anchor_art", name = "Anchor Star", genres = listOf("synth"))),
            genres = listOf(GenreId("synth")),
        )

        harness.library.historyList = listOf(
            PlayRecord(
                trackKey = TrackKey("hist_1"),
                videoId = "hist_1",
                title = "History Song",
                artistIds = listOf(ArtistId("hist_art")),
                artistNames = listOf("History Artist"),
                playedAtEpochMs = harness.clock.nowEpochMs() - 10 * 3_600_000L,
                genres = listOf(GenreId("rock")),
            ),
        )
        harness.library.analyticsList = listOf(
            testCandidate("top_1", artistId = "top_art", origin = OriginTag.ANALYTICS_TOP, playCount = 35, genres = listOf("electronic")),
        )
        harness.library.favoritesList = listOf(
            testCandidate("fav_1", artistId = "fav_art", origin = OriginTag.FAVORITES, genres = listOf("ambient")),
        )
        harness.library.playlistsList = listOf(
            PlaylistSummary(
                playlistId = PlaylistId("pl_1"),
                title = "Late Drive",
                trackCount = 12,
                previewTracks = listOf(
                    testCandidate("pl_track_1", artistId = "pl_art", origin = OriginTag.PERSONAL_PLAYLIST, originLabel = "Late Drive", genres = listOf("chill")),
                ),
            ),
        )

        harness.catalog.artistTopTracksProvider = { aid, _, _, origin ->
            if (aid == ArtistId("anchor_art")) {
                ProviderOutcome.Ok(
                    listOf(
                        testCandidate("anc_t1", artistId = "anchor_art", artistName = "Anchor Star", pool = SlotPool.FAMILIAR, origin = origin, genres = listOf("synth")),
                    ),
                )
            } else {
                ProviderOutcome.Ok(
                    listOf(
                        testCandidate("rel_t1", artistId = aid.value, pool = SlotPool.DISCOVERY, origin = OriginTag.RELATED_ARTIST_TOP, genres = listOf("dream")),
                    ),
                )
            }
        }
        harness.catalog.relatedArtistsProvider = { _, _, _ ->
            ProviderOutcome.Ok(
                listOf(ArtistNode(artistId = ArtistId("rel_art_1"), name = "Related Gem", genres = listOf(GenreId("dream")))),
            )
        }
        harness.catalog.trackRadioProvider = { _, _ ->
            ProviderOutcome.Ok(
                listOf(testCandidate("radio_t1", artistId = "radio_art", pool = SlotPool.DISCOVERY, origin = OriginTag.RELATED_ARTIST_TOP, genres = listOf("jazz"))),
            )
        }
        harness.catalog.genreMixesProvider = { _, _, _ ->
            ProviderOutcome.Ok(
                listOf(GenreMixItem(id = "mix_synth", title = "Synth Drive", genreIds = listOf(GenreId("synth")))),
            )
        }
        harness.catalog.regionalChartsProvider = { region, _ ->
            ProviderOutcome.Ok(
                ChartSummary(
                    regionCode = region,
                    tracks = listOf(
                        testCandidate("chart_1", artistId = "chart_art", pool = SlotPool.FRESHNESS, origin = OriginTag.REGIONAL_CHART, originLabel = region, genres = listOf("pop")),
                    ),
                ),
            )
        }

        brain.refresh()
        val snap = brain.feed.value
        assertEquals(FeedPhase.HYDRATED, snap.phase)
        assertFalse(snap.needsCalibration)

        val quick = snap.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first()
        val originsPresent = quick.items.flatMap { it.originTags }.toSet()

        assertTrue(OriginTag.LISTENING_HISTORY in originsPresent)
        assertTrue(OriginTag.ANALYTICS_TOP in originsPresent)
        assertTrue(OriginTag.ANCHOR_ARTIST_TOP in originsPresent)
        assertTrue(OriginTag.FAVORITES in originsPresent)
        assertTrue(OriginTag.RELATED_ARTIST_TOP in originsPresent)
        assertTrue(OriginTag.PERSONAL_PLAYLIST in originsPresent)
        assertTrue(OriginTag.REGIONAL_CHART in originsPresent)

        assertTrue(snap.shelves.any { it is HomeShelf.ArtistCarouselShelf })
        assertTrue(snap.shelves.any { it is HomeShelf.MixGridShelf })
        assertTrue(snap.shelves.any { it is HomeShelf.ChartShelf })
        assertTrue(snap.shelves.any { it is HomeShelf.PlaylistShelf })
    }

    @Test
    fun identityResolverDeduplicatesNormalizedTracksAndRetainsOriginUnion() {
        val resolver = DefaultIdentityResolver()
        val ugc = testCandidate(
            id = "ugc_vid_1",
            title = "Midnight City (Official Video)",
            artistId = "m83",
            artistName = "M83",
            pool = SlotPool.FRESHNESS,
            origin = OriginTag.REGIONAL_CHART,
            originLabel = "US",
            videoType = "MUSIC_VIDEO_TYPE_UGC",
        )
        val atv = testCandidate(
            id = "atv_vid_2",
            title = "Midnight City",
            artistId = "m83",
            artistName = "M83",
            pool = SlotPool.FAMILIAR,
            origin = OriginTag.FAVORITES,
            videoType = DefaultIdentityResolver.MUSIC_VIDEO_TYPE_ATV,
        )

        val merged = resolver.deduplicateTracks(listOf(ugc, atv))
        assertEquals(1, merged.size)
        assertEquals("atv_vid_2", merged.first().primary.videoId)
        assertEquals(SlotPool.FAMILIAR, merged.first().primary.sourcePool)
        assertEquals(setOf(OriginTag.REGIONAL_CHART, OriginTag.FAVORITES), merged.first().originTags)
    }

    @Test
    fun offlineStarvedDiscoveryBackfillsFromFamiliarPool() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        // Populate 12 familiar tracks only, with no remote catalog and empty cache
        harness.library.favoritesList = (1..12).map { idx ->
            testCandidate("fam_$idx", artistId = "art_$idx", origin = OriginTag.FAVORITES, genres = listOf("g_$idx"))
        }

        brain.refresh()
        val quick = brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first()
        assertEquals(12, quick.items.size, "Backfill cascade should fill all 12 available slots without starvation")
    }

    @Test
    fun viewportLockFreezesVisibleSlotsAndStagesHydratedRefresh() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        harness.library.favoritesList = listOf(
            testCandidate("local_1", artistId = "a_loc_1", origin = OriginTag.FAVORITES),
            testCandidate("local_2", artistId = "a_loc_2", origin = OriginTag.FAVORITES),
        )

        // First populate LOCAL_READY / initial feed and lock the visible Quick Picks slots
        brain.refresh()
        val initialIds = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }

        brain.onEvent(HomeEvent.ViewportLocked("quick_picks", initialIds))

        // Now remote hydration introduces very high-scoring YTM logged-in tracks + artist carousel
        harness.catalog.loggedIn = true
        harness.catalog.ytmShelvesProvider = { _ ->
            ProviderOutcome.Ok(
                listOf(
                    YtmPassthroughSection(
                        title = "Picked for you",
                        items = listOf(
                            YtmPassthroughItem(
                                itemType = YtmPassthroughItem.Kind.TRACK,
                                id = "ytm_hot_1",
                                title = "Hot YTM Track",
                                artistIds = listOf(ArtistId("ytm_art")),
                                artistNames = listOf("YTM Star"),
                            ),
                            YtmPassthroughItem(
                                itemType = YtmPassthroughItem.Kind.ALBUM,
                                id = "ytm_hot_album",
                                title = "Hot YTM Album",
                                artistIds = listOf(ArtistId("ytm_art")),
                                artistNames = listOf("YTM Star"),
                            ),
                        ),
                    ),
                ),
            )
        }
        harness.catalog.regionalChartsProvider = { region, _ ->
            ProviderOutcome.Ok(
                ChartSummary(
                    regionCode = region,
                    tracks = listOf(testCandidate("chart_hot", artistId = "c_art", pool = SlotPool.FRESHNESS, origin = OriginTag.REGIONAL_CHART)),
                    artists = listOf(ArtistNode(artistId = ArtistId("c_art"), name = "Chart Artist")),
                ),
            )
        }

        brain.refresh()
        val lockedFeed = brain.feed.value
        val lockedPrefix = lockedFeed.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .take(initialIds.size)
            .map { it.candidate.trackKey }

        assertEquals(initialIds, lockedPrefix, "Locked Quick Picks slots must stay frozen in place")
        assertTrue(lockedFeed.hasStagedRefresh, "Hydrated Quick Picks changes should stage as pending")
        assertTrue(
            lockedFeed.shelves.any { it is HomeShelf.YtmPassthroughShelf },
            "Below-the-fold YTM shelves should hydrate immediately even when Quick Picks is locked",
        )

        // Applying staged refresh promotes the new Quick Picks and clears the indicator
        brain.applyStagedRefresh()
        val applied = brain.feed.value
        assertFalse(applied.hasStagedRefresh)
        val promotedIds = applied.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertTrue(TrackKey("ytm_hot_1") in promotedIds)
    }

    @Test
    fun loggedInYtmDominatesWhileRespectingVetoesAndPartialProviderFailures() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        harness.catalog.loggedIn = true
        harness.catalog.ytmShelvesProvider = { _ ->
            ProviderOutcome.Ok(
                listOf(
                    YtmPassthroughSection(
                        title = "Listen again",
                        items = listOf(
                            YtmPassthroughItem(
                                itemType = YtmPassthroughItem.Kind.TRACK,
                                id = "ytm_keep",
                                title = "Keep Track",
                                artistIds = listOf(ArtistId("good_art")),
                                artistNames = listOf("Good Artist"),
                            ),
                            YtmPassthroughItem(
                                itemType = YtmPassthroughItem.Kind.TRACK,
                                id = "ytm_vetoed",
                                title = "Blocked Track",
                                artistIds = listOf(ArtistId("bad_art")),
                                artistNames = listOf("Bad Artist"),
                            ),
                            YtmPassthroughItem(
                                itemType = YtmPassthroughItem.Kind.ALBUM,
                                id = "ytm_keep_album",
                                title = "Keep Album",
                                artistIds = listOf(ArtistId("good_art")),
                                artistNames = listOf("Good Artist"),
                            ),
                        ),
                    ),
                ),
            )
        }
        harness.catalog.regionalChartsProvider = { _, _ ->
            ProviderOutcome.TimedOut("catalog.regionalCharts")
        }
        harness.library.favoritesList = listOf(
            testCandidate("local_fav", artistId = "fav_art", origin = OriginTag.FAVORITES),
        )

        brain.onEvent(HomeEvent.ArtistVetoed(ArtistId("bad_art"), "Bad Artist"))
        brain.refresh()

        val feed = brain.feed.value
        assertTrue("catalog.regionalCharts" in feed.degradedProviders)

        val quickItems = feed.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
        val quickIds = quickItems.map { it.candidate.trackKey }
        assertTrue(TrackKey("ytm_keep") in quickIds)
        val ytmScore = quickItems.first { it.candidate.trackKey == TrackKey("ytm_keep") }.score
        val favScore = quickItems.first { it.candidate.trackKey == TrackKey("local_fav") }.score
        assertTrue(ytmScore > favScore, "Logged-in YTM track ($ytmScore) should outscore local favorite ($favScore)")
        assertFalse(TrackKey("ytm_vetoed") in quickIds)

        val ytmShelf = feed.shelves.filterIsInstance<HomeShelf.YtmPassthroughShelf>().first()
        assertEquals(listOf("ytm_keep_album"), ytmShelf.items.map { it.id })
    }

    @Test
    fun offlineRefreshPreservesCachedCandidatesAndScrolledLockFreezesHorizon() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        val warmPool = com.streamify.brain.spi.CachedCandidatePool(
            cachedAtEpochMs = harness.clock.nowEpochMs() - 60_000L,
            regionCode = "US",
            candidates = listOf(
                testCandidate("cached_1", artistId = "c_art_1", pool = SlotPool.DISCOVERY, origin = OriginTag.RELATED_ARTIST_TOP),
                testCandidate("cached_2", artistId = "c_art_2", pool = SlotPool.DISCOVERY, origin = OriginTag.RELATED_ARTIST_TOP),
            ),
            artists = listOf(ArtistNode(artistId = ArtistId("c_art_1"), name = "Cached Artist")),
            mixes = listOf(GenreMixItem("mix_cached", "Cached Mix", genreIds = listOf(GenreId("synth")))),
        )
        harness.candidateCache.write(warmPool)
        val originalCachedAt = warmPool.cachedAtEpochMs

        // Simulate complete offline failure across all remote providers
        harness.catalog.artistTopTracksProvider = { _, _, _, _ -> ProviderOutcome.Failed("top", "offline") }
        harness.catalog.relatedArtistsProvider = { _, _, _ -> ProviderOutcome.Failed("rel", "offline") }
        harness.catalog.trackRadioProvider = { _, _ -> ProviderOutcome.Failed("radio", "offline") }
        harness.catalog.genreMixesProvider = { _, _, _ -> ProviderOutcome.Failed("mix", "offline") }
        harness.catalog.regionalChartsProvider = { _, _ -> ProviderOutcome.Failed("chart", "offline") }

        harness.clock.advanceHours(1)
        brain.refresh()

        val preservedCache = harness.candidateCache.read(maxAgeMs = 12 * 3_600_000L, nowEpochMs = harness.clock.nowEpochMs())
        assertEquals(originalCachedAt, preservedCache?.cachedAtEpochMs, "Offline failure must not reset cache timestamp")
        assertEquals(2, preservedCache?.candidates?.size ?: 0, "Offline failure must not wipe cached remote candidates")

        // Scrolled-right viewport lock freezes horizon 0..lastVisible without shifting scrolled items left
        harness.library.favoritesList = (1..4).map { idx ->
            testCandidate("fav_$idx", artistId = "f_art_$idx", origin = OriginTag.FAVORITES)
        }
        brain.refresh(forceRemote = true)
        val beforeScrollIds = brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items.map { it.candidate.trackKey }
        val visibleTail = beforeScrollIds.takeLast(2) // indices 4..5
        brain.onEvent(HomeEvent.ViewportLocked("quick_picks", visibleTail))

        harness.catalog.loggedIn = true
        harness.catalog.ytmShelvesProvider = { _ ->
            ProviderOutcome.Ok(
                listOf(
                    YtmPassthroughSection(
                        title = "Fresh YTM",
                        items = listOf(
                            YtmPassthroughItem(YtmPassthroughItem.Kind.TRACK, "ytm_top", "Top YTM"),
                        ),
                    ),
                ),
            )
        }
        brain.refresh(forceRemote = false)
        val afterLocked = brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items.map { it.candidate.trackKey }
        assertEquals(beforeScrollIds, afterLocked.take(beforeScrollIds.size), "All items through scrolled visible horizon must stay at exact indices")
        assertTrue(brain.feed.value.hasStagedRefresh)

        // Explicit forceRemote refresh bypasses viewport lock and promotes immediately
        brain.refresh(forceRemote = true)
        assertFalse(brain.feed.value.hasStagedRefresh)
        val afterForceIds = brain.feed.value.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items.map { it.candidate.trackKey }
        assertTrue(TrackKey("ytm_top") in afterForceIds)
    }

    @Test
    fun filtersDuplicateYtmQuickPicksAndAppliesMoodBoostToArtistGenreTracks() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        brain.saveCalibration(
            artists = listOf(
                testAnchor("chill_art", name = "Chill Art", genres = listOf("ambient")),
                testAnchor("hype_art", name = "Hype Art", genres = listOf("electronic")),
            ),
            genres = listOf(GenreId("ambient"), GenreId("electronic")),
        )

        // Room/catalog favorites carry empty track genres; ResolveAndVeto inherits from anchor artistGenres
        harness.library.favoritesList = listOf(
            testCandidate("chill_track", artistId = "chill_art", origin = OriginTag.FAVORITES, genres = emptyList()),
            testCandidate("hype_track", artistId = "hype_art", origin = OriginTag.FAVORITES, genres = emptyList()),
        )

        harness.catalog.loggedIn = true
        harness.catalog.ytmShelvesProvider = { _ ->
            ProviderOutcome.Ok(
                listOf(
                    YtmPassthroughSection(
                        title = "Quick picks",
                        items = listOf(
                            YtmPassthroughItem(YtmPassthroughItem.Kind.TRACK, "ytm_q1", "YTM Quick 1"),
                        ),
                    ),
                    YtmPassthroughSection(
                        title = "Listen again",
                        items = listOf(
                            YtmPassthroughItem(YtmPassthroughItem.Kind.TRACK, "ytm_q1", "YTM Quick 1"),
                            YtmPassthroughItem(YtmPassthroughItem.Kind.ALBUM, "ytm_other", "YTM Other Album"),
                        ),
                    ),
                ),
            )
        }

        brain.onEvent(HomeEvent.MoodFilterChanged(moodParams = null, moodLabel = "focus"))
        brain.refresh(forceRemote = true)

        val feed = brain.feed.value
        val ytmShelves = feed.shelves.filterIsInstance<HomeShelf.YtmPassthroughShelf>()
        assertFalse(ytmShelves.any { it.title.equals("Quick picks", ignoreCase = true) })
        val listenAgain = ytmShelves.first { it.title == "Listen again" }
        assertEquals(listOf("ytm_other"), listenAgain.items.map { it.id })

        val quick = feed.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items
        val chillItem = quick.first { it.candidate.trackKey == TrackKey("chill_track") }
        assertTrue(GenreId("ambient") in chillItem.candidate.genres)
        assertTrue((chillItem.breakdown.components["moodFit"] ?: 0.0) > 0.0)
    }
}
