package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.Pillar2Config
import com.streamify.brain.config.Pillar4Config
import com.streamify.brain.taste.WeightChannel
import com.streamify.brain.taste.WeightEvaluator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * S16 hardening pass: canonical artist identity, widened logged-out funnel, and rebalanced
 * FAMILIAR score stacking, verified through a 14-day multi-refresh replay.
 */
class HomeBrainRefinementsTest {
    // ---------------------------------------------------------------------------------------------
    // Canonical artist identity
    // ---------------------------------------------------------------------------------------------

    @Test
    fun normalizeArtistStripsTopicSuffixesFeaturedCollaboratorsAndCasing() {
        val resolver = DefaultIdentityResolver()
        assertEquals("aurora", resolver.normalizeArtist("AURORA - Topic"))
        assertEquals("aurora", resolver.normalizeArtist("  Aurora "))
        assertEquals("hans zimmer", resolver.normalizeArtist("Hans Zimmer feat. Aurora"))
        assertEquals("hans zimmer", resolver.normalizeArtist("Hans Zimmer, Aurora"))
        assertEquals("daft punk", resolver.normalizeArtist("Daft Punk ft. Pharrell Williams"))
        // Casing / whitespace variations of the same human artist unify.
        assertEquals(resolver.normalizeArtist("M83"), resolver.normalizeArtist("m83"))
    }

    @Test
    fun canonicalArtistKeysBridgeNamesAndIds() {
        val resolver = DefaultIdentityResolver()
        val keys = resolver.canonicalArtistKeys(
            artistIds = listOf(ArtistId("UC_official_x")),
            artistNames = listOf("Aurora - Topic"),
        )
        // Name-derived key uses the nm: prefix; ids are lowercased verbatim.
        assertTrue("nm:aurora" in keys, "expected nm:aurora in $keys")
        assertTrue("uc_official_x" in keys, "expected uc_official_x in $keys")
    }

    @Test
    fun mismatchedArtistIdsAndNamesDoNotCrossContaminateIdentityIndex() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        brain.saveCalibration(
            artists = listOf(testAnchor("UC_anchor_a", name = "Artist Alpha")),
            genres = listOf(GenreId("indie")),
        )

        // Simulate a collaborator whose ID was null, leaving artistIds=[UC_beta] and artistNames=["Artist Alpha", "Artist Beta"].
        // DefaultHomeBrain must NOT pair UC_beta -> "Artist Alpha".
        harness.library.favoritesList = listOf(
            com.streamify.brain.api.CandidateItem(
                trackKey = TrackKey("collab_track"),
                videoId = "collab_track",
                title = "Collab",
                artistIds = listOf(ArtistId("UC_beta")),
                artistNames = listOf("Artist Alpha", "Artist Beta"),
                sourcePool = SlotPool.FAMILIAR,
                originTag = OriginTag.FAVORITES,
            ),
            com.streamify.brain.api.CandidateItem(
                trackKey = TrackKey("solo_beta_no_anchor"),
                videoId = "solo_beta_no_anchor",
                title = "Solo Beta",
                artistIds = listOf(ArtistId("UC_beta")),
                artistNames = listOf("Artist Beta"),
                sourcePool = SlotPool.DISCOVERY,
                originTag = OriginTag.RELATED_ARTIST_TOP,
            ),
        )

        brain.refresh()
        val quick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
        val soloBeta = quick.first { it.candidate.trackKey == TrackKey("solo_beta_no_anchor") }
        assertEquals(
            0.0,
            soloBeta.breakdown.components["anchorMatch"] ?: 0.0,
            "Mismatched index pairing must not attribute Artist Alpha's anchor boost to UC_beta",
        )
    }

    @Test
    fun mergeKeepsArtistIdsAndNamesFromSameSideWhenWinnerDesyncs() {
        // Winner carries one combined name and no ids; loser carries the coherent
        // names+ids pair. Merging per-list would pair the combined name with the
        // loser's ids, rendering channel IDs as artist names downstream.
        val combinedOnly = com.streamify.brain.api.CandidateItem(
            trackKey = TrackKey("collab_merge"),
            videoId = "collab_merge",
            title = "Collab",
            artistIds = emptyList(),
            artistNames = listOf("Artist One, Artist Two"),
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            sourcePool = SlotPool.DISCOVERY,
            originTag = OriginTag.FAVORITES,
        )
        val coherentPair = combinedOnly.copy(
            artistIds = listOf(ArtistId("UC_one"), ArtistId("UC_two")),
            artistNames = listOf("Artist One", "Artist Two"),
            originTag = OriginTag.CACHED_REMOTE,
        )

        val merged = DefaultIdentityResolver().deduplicateTracks(listOf(combinedOnly, coherentPair)).single()

        assertEquals(listOf("Artist One", "Artist Two"), merged.primary.artistNames)
        assertEquals(listOf(ArtistId("UC_one"), ArtistId("UC_two")), merged.primary.artistIds)
    }

    @Test
    fun hideArtistSuppressesTopicAndOfficialVariantsAcrossIdsAndBareNames() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain

        // Same human artist under three identities: official channel, auto-generated Topic
        // channel, and a playlist/radio item with no id and only a name.
        harness.library.favoritesList = listOf(
            testCandidate("fav_official", artistId = "UC_artist_official", artistName = "Aurora", origin = OriginTag.FAVORITES),
            testCandidate("fav_topic", artistId = "UC_artist_topic", artistName = "Aurora - Topic", origin = OriginTag.FAVORITES),
            testCandidate("fav_nameonly", artistId = "", artistName = "Aurora", origin = OriginTag.FAVORITES),
            testCandidate("fav_other", artistId = "UC_other", artistName = "Someone Else", origin = OriginTag.FAVORITES),
        )

        brain.refresh()
        val before = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertTrue(TrackKey("fav_official") in before)
        assertTrue(TrackKey("fav_topic") in before)

        // Hide the artist via its official channel id, supplying the human-readable name.
        brain.onEvent(HomeEvent.ArtistVetoed(ArtistId("UC_artist_official"), "Aurora"))

        // The synchronous strip removes official, Topic, and bare-name items immediately...
        val immediate = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertFalse(TrackKey("fav_official") in immediate, "official-channel item must vanish synchronously")
        assertFalse(TrackKey("fav_topic") in immediate, "Topic-channel item must vanish synchronously")
        assertFalse(TrackKey("fav_nameonly") in immediate, "bare-name item must vanish synchronously")

        // ...and once the veto event drains into taste + exposures, the canonical bridge
        // suppresses the Topic-channel and bare-name variants of the same human artist too.
        brain.refresh()
        val after = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertFalse(TrackKey("fav_official") in after, "official-channel item must be suppressed")
        assertFalse(TrackKey("fav_topic") in after, "Topic-channel item of same artist must be suppressed")
        assertFalse(TrackKey("fav_nameonly") in after, "bare-name item of same artist must be suppressed")
        assertTrue(TrackKey("fav_other") in after, "unrelated artist must stay")

        // The suppression persists across further refreshes (veto folded into taste).
        brain.refresh()
        val afterRefresh = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .map { it.candidate.trackKey }
        assertFalse(TrackKey("fav_topic") in afterRefresh)
        assertTrue(TrackKey("fav_other") in afterRefresh)
    }

    @Test
    fun maxPerArtistCountsTopicAndOfficialVariantsOfSameArtistAsOne() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            config = HomeBrainConfig(
                pillar2 = Pillar2Config(enableAntiFilterBubble = false),
                pillar4 = Pillar4Config(enableAdaptiveDensity = false),
            ),
        )
        val brain = harness.brain

        // 6 tracks by one human artist under two channel ids, plus 30 single tracks from 30
        // distinct artists — enough distinct artists that the 24-slot shelf never needs the
        // relax-artist-cap fallback, so maxPerArtist=1 is enforced strictly.
        val cavileTracks = listOf(
            testCandidate("cav_1", artistId = "UC_alpha", artistName = "Cavile", origin = OriginTag.FAVORITES, playCount = 30),
            testCandidate("cav_2", artistId = "UC_alpha", artistName = "Cavile", origin = OriginTag.FAVORITES, playCount = 25),
            testCandidate("cav_3", artistId = "UC_alpha", artistName = "Cavile", origin = OriginTag.FAVORITES, playCount = 20),
            testCandidate("cav_4", artistId = "UC_alpha_topic", artistName = "Cavile - Topic", origin = OriginTag.FAVORITES, playCount = 18),
            testCandidate("cav_5", artistId = "UC_alpha_topic", artistName = "Cavile - Topic", origin = OriginTag.FAVORITES, playCount = 12),
            testCandidate("cav_6", artistId = "UC_alpha_topic", artistName = "Cavile - Topic", origin = OriginTag.FAVORITES, playCount = 9),
        )
        val others = (1..30).map { idx ->
            testCandidate("other_$idx", artistId = "UC_other_$idx", artistName = "Other $idx", origin = OriginTag.FAVORITES, playCount = 5)
        }
        harness.library.favoritesList = cavileTracks + others

        brain.refresh()
        val quick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items

        assertEquals(24, quick.size, "shelf must fill all 24 slots from the 36-candidate pool")
        // Canonical artist keys: every Cavile item maps to "nm:cavile", so maxPerArtist=1
        // admits exactly one even though two channel ids are in play.
        val cavileCount = quick.count {
            DefaultIdentityResolver().normalizeArtist(it.candidate.artistNames.firstOrNull().orEmpty()) == "cavile"
        }
        assertEquals(1, cavileCount, "Same human artist must hold exactly one Quick Picks slot across id variants")
    }

    // ---------------------------------------------------------------------------------------------
    // Widened logged-out funnel + FAMILIAR rebalance
    // ---------------------------------------------------------------------------------------------

    @Test
    fun loggedOutFunnelSurfacesNewReleasesAndMoodTracks() = runTest {
        val harness = BrainTestHarness(scope = backgroundScope)
        val brain = harness.brain
        harness.catalog.loggedIn = false

        brain.saveCalibration(
            artists = listOf(testAnchor("anchor_star", name = "Anchor Star", genres = listOf("synth"))),
            genres = listOf(GenreId("synth")),
        )

        harness.library.favoritesList = (1..4).map { idx ->
            testCandidate("fav_$idx", artistId = "art_$idx", origin = OriginTag.FAVORITES)
        }

        // New releases: 6 fresh tracks from the anchor artist under a Topic id.
        harness.catalog.newReleasesProvider = { _, _, _ ->
            ProviderOutcome.Ok(
                (1..6).map { k ->
                    testCandidate(
                        id = "newrel_$k",
                        artistId = "UC_anchor_topic",
                        artistName = "Anchor Star - Topic",
                        title = "Fresh Cut $k",
                        pool = SlotPool.FRESHNESS,
                        origin = OriginTag.NEW_RELEASE,
                    )
                },
            )
        }

        // Mood browse tracks behind the top genre mix.
        harness.catalog.genreMixesProvider = { _, _, _ ->
            ProviderOutcome.Ok(listOf(GenreMixItem("mix_synth", "Synth Station", browseParams = "ggtm_syn", genreIds = listOf(GenreId("synth")))))
        }
        harness.catalog.mixTracksProvider = { _, _ ->
            ProviderOutcome.Ok(
                (1..4).map { k ->
                    testCandidate(
                        id = "mixtrack_$k",
                        artistId = "mix_art_$k",
                        artistName = "Mix Artist $k",
                        pool = SlotPool.DISCOVERY,
                        origin = OriginTag.GENRE_MIX,
                        originLabel = "Synth Station",
                    )
                },
            )
        }

        brain.refresh()
        val feed = brain.feed.value

        val newReleases = feed.shelves.filterIsInstance<HomeShelf.NewReleasesShelf>().firstOrNull()
        assertTrue(newReleases != null, "New releases shelf must appear when the provider surfaces matches")
        assertTrue(newReleases.items.isNotEmpty())
        assertTrue(newReleases.items.all { OriginTag.NEW_RELEASE in it.originTags })
        // maxPerArtist over canonical keys: one slot per human artist.
        assertEquals(1, newReleases.items.size, "All 6 new releases are the same human artist; maxPerArtist=1 keeps one")

        val quick = feed.shelves.filterIsInstance<HomeShelf.QuickPicksShelf>().first().items
        val origins = quick.flatMap { it.originTags }.toSet()
        assertTrue(
            OriginTag.NEW_RELEASE in origins || OriginTag.GENRE_MIX in origins,
            "Widened funnel origins must reach Quick Picks (got $origins)",
        )
    }

    @Test
    fun familiarStackSaturatesWhileFreshUnplayedTrackFromSameArtistCompetes() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            config = HomeBrainConfig(
                spatialShelves = com.streamify.brain.config.SpatialShelfPolicy(enabled = false),
            ),
        )
        val brain = harness.brain

        // Seed artist affinity first: five full plays of the stacked artist's back catalog on
        // prior days, so taste carries a real artist weight (and the fresh-artist boost has
        // something to boost). Plays are >24h old so no echo/artist-cooldown fatigue applies.
        repeat(5) { idx ->
            brain.onEvent(
                HomeEvent.PlayFinished(
                    trackKey = TrackKey("seed_t$idx"),
                    artistIds = listOf(ArtistId("art_stacked")),
                    genres = listOf(GenreId("rock")),
                    playedMs = 200_000L,
                    durationMs = 210_000L,
                ),
            )
            harness.clock.advanceDays(1)
        }
        harness.clock.advanceDays(1)

        // An old favorite: analytics + favorite + playlist origin evidence all stacked.
        harness.library.favoritesList = listOf(
            testCandidate("old_fav", artistId = "art_stacked", artistName = "Stacked Artist", origin = OriginTag.FAVORITES, playCount = 40),
        )
        harness.library.analyticsList = listOf(
            testCandidate("old_fav", artistId = "art_stacked", artistName = "Stacked Artist", origin = OriginTag.ANALYTICS_TOP, playCount = 40),
        )
        harness.library.playlistsList = listOf(
            PlaylistSummary(
                playlistId = PlaylistId("pl"),
                title = "Heavy Rotation",
                previewTracks = listOf(
                    testCandidate("old_fav", artistId = "art_stacked", artistName = "Stacked Artist", origin = OriginTag.PERSONAL_PLAYLIST, originLabel = "Heavy Rotation", playCount = 40),
                ),
            ),
        )
        // A fresh unplayed track from the same high-affinity artist (new release, no play evidence).
        harness.catalog.newReleasesProvider = { _, _, _ ->
            ProviderOutcome.Ok(
                listOf(
                    testCandidate(
                        id = "fresh_cut",
                        artistId = "art_stacked",
                        artistName = "Stacked Artist",
                        title = "Brand New Single",
                        pool = SlotPool.FRESHNESS,
                        origin = OriginTag.NEW_RELEASE,
                    ),
                ),
            )
        }

        brain.refresh()

        val quick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
        val oldFav = quick.firstOrNull { it.candidate.trackKey == TrackKey("old_fav") }
        val freshCut = quick.firstOrNull { it.candidate.trackKey == TrackKey("fresh_cut") }

        assertTrue(oldFav != null, "old favorite must still be present")
        assertTrue(freshCut != null, "fresh unplayed track from the same favorite artist must rotate in")

        // Deterministic saturation math: unsaturated stack = 0.83 + 0.90 + 0.75 = 2.48 > cap 1.6,
        // so the stack must compress and record a negative saturation delta.
        val stackedRaw = oldFav.breakdown.components["analyticsTop"]!! +
            oldFav.breakdown.components["favoriteBoost"]!! +
            oldFav.breakdown.components["playlistBoost"]!!
        assertTrue(stackedRaw > 1.6, "precondition: stacked familiar bonuses exceed the cap (got $stackedRaw)")
        val saturationDelta = oldFav.breakdown.components["familiarSaturation"] ?: 0.0
        assertTrue(saturationDelta < 0.0, "stacked familiar bonuses must be saturated (delta $saturationDelta)")
        val stackedAfter = stackedRaw + saturationDelta
        assertTrue(stackedAfter < stackedRaw, "post-saturation stack ($stackedAfter) must be below the raw stack ($stackedRaw)")
        assertTrue(
            stackedAfter < HomeBrainConfig().ranking.familiarStackCap,
            "post-saturation stack ($stackedAfter) must stay below familiarStackCap (${HomeBrainConfig().ranking.familiarStackCap})",
        )

        // The fresh unplayed track from the same favorite artist gets its fair boost.
        assertTrue(freshCut.breakdown.components["freshArtistDiscovery"]!! > 0.0, "fresh-artist discovery boost must fire")
        assertTrue(freshCut.score > 0.0)
    }

    // ---------------------------------------------------------------------------------------------
    // 14-day multi-refresh replay
    // ---------------------------------------------------------------------------------------------

    @Test
    fun fourteenDayMultiRefreshReplayKeepsTurnoverAndDiversity() = runTest {
        val resolver = DefaultIdentityResolver()
        val harness = BrainTestHarness(
            scope = backgroundScope,
            // 9-slot Quick Picks: the pool always carries more distinct canonical artists than
            // slots, so maxPerArtist=1 is enforced strictly every day (no relax fallback).
            config = HomeBrainConfig(
                quickPicksShelf = HomeBrainConfig().quickPicksShelf.copy(targetCount = 9),
                pillar2 = Pillar2Config(enableAntiFilterBubble = false),
                pillar4 = Pillar4Config(enableAdaptiveDensity = false),
            ),
        )
        val brain = harness.brain
        harness.catalog.loggedIn = false

        brain.saveCalibration(
            artists = (1..3).map { testAnchor("anchor_$it", name = "Anchor $it", genres = listOf("g${it % 3}")) },
            genres = listOf(GenreId("g0"), GenreId("g1"), GenreId("g2")),
        )

        // Library: 12 favorites from 6 artists (official + Topic ids of the same humans).
        harness.library.favoritesList = (1..12).map { idx ->
            val artistIdx = (idx - 1) % 6 + 1
            val useTopic = idx > 6
            testCandidate(
                id = "fav_$idx",
                artistId = if (useTopic) "UC_art_${artistIdx}_topic" else "UC_art_$artistIdx",
                artistName = if (useTopic) "Artist $artistIdx - Topic" else "Artist $artistIdx",
                origin = OriginTag.FAVORITES,
                genres = listOf("g${artistIdx % 3}"),
                playCount = 30 - idx,
            )
        }

        // Rotating new releases: each day the provider serves a different fresh batch.
        harness.catalog.newReleasesProvider = { _, _, _ ->
            val day = (harness.clock.nowEpochMs() / 86_400_000L).toInt()
            ProviderOutcome.Ok(
                (1..3).map { k ->
                    testCandidate(
                        id = "newrel_d${day}_$k",
                        artistId = "UC_art_${k}_topic",
                        artistName = "Artist $k - Topic",
                        title = "Day $day Fresh $k",
                        pool = SlotPool.FRESHNESS,
                        origin = OriginTag.NEW_RELEASE,
                    )
                },
            )
        }
        harness.catalog.genreMixesProvider = { _, _, _ ->
            ProviderOutcome.Ok(
                (0..2).map { g -> GenreMixItem("mix_$g", "Mix $g", browseParams = "p_$g", genreIds = listOf(GenreId("g$g"))) },
            )
        }
        harness.catalog.mixTracksProvider = { _, _ ->
            val day = (harness.clock.nowEpochMs() / 86_400_000L).toInt()
            ProviderOutcome.Ok(
                (1..3).map { k ->
                    testCandidate(
                        id = "mix_d${day}_$k",
                        artistId = "mix_art_${k}_d${day % 5}",
                        artistName = "Mix Artist $k",
                        pool = SlotPool.DISCOVERY,
                        origin = OriginTag.GENRE_MIX,
                    )
                },
            )
        }

        val quickPicksPerDay = ArrayList<List<TrackKey>>(14)
        val quickOriginsPerDay = ArrayList<Set<OriginTag>>(14)
        val quickArtistKeysPerDay = ArrayList<Map<String, Int>>(14)
        val newReleasesPerDay = ArrayList<List<TrackKey>>(14)

        repeat(14) { day ->
            // Sweep all four circadian buckets (morning=8, afternoon=14, evening=20, night=1).
            repeat(2) { session ->
                harness.clock.hourOfDay = when {
                    session == 0 && day % 2 == 0 -> 8
                    session == 0 -> 14
                    day % 2 == 0 -> 20
                    else -> 1
                }
                brain.refresh()
                val quick = brain.feed.value.shelves
                    .filterIsInstance<HomeShelf.QuickPicksShelf>()
                    .firstOrNull()
                    ?.items
                    .orEmpty()
                if (session == 0) {
                    quickPicksPerDay.add(quick.map { it.candidate.trackKey })
                    quickOriginsPerDay.add(quick.flatMap { it.originTags }.toSet())
                    val dayHistogram = HashMap<String, Int>()
                    quick.forEach { ranked ->
                        resolver.canonicalArtistKeys(ranked.candidate.artistIds, ranked.candidate.artistNames)
                            .filter { it.startsWith("nm:") }
                            .forEach { dayHistogram.merge(it, 1, Int::plus) }
                    }
                    quickArtistKeysPerDay.add(dayHistogram)
                    quick.take(2).forEach { ranked ->
                        brain.onEvent(
                            HomeEvent.TrackImpression(
                                trackKey = ranked.candidate.trackKey,
                                artistIds = ranked.candidate.artistIds,
                                shelfId = "quick_picks",
                                slotIndex = 0,
                                visibleFraction = 1.0f,
                            ),
                        )
                    }
                    newReleasesPerDay.add(
                        brain.feed.value.shelves
                            .filterIsInstance<HomeShelf.NewReleasesShelf>()
                            .firstOrNull()
                            ?.items
                            .orEmpty()
                            .map { it.candidate.trackKey },
                    )
                }
                // Play one track fully (the funnel should then rotate it out over days).
                val played = quick.firstOrNull()
                if (played != null) {
                    brain.onEvent(
                        HomeEvent.PlayFinished(
                            trackKey = played.candidate.trackKey,
                            artistIds = played.candidate.artistIds,
                            genres = played.candidate.genres,
                            playedMs = 200_000L,
                            durationMs = 210_000L,
                        ),
                    )
                }
            }
            harness.clock.advanceDays(1)
        }

        // 1) Shelf turnover: Quick Picks must not be frozen across 14 days.
        val day1 = quickPicksPerDay.first()
        val day14 = quickPicksPerDay.last()
        val overlap = day1.map { it.value }.toSet().intersect(day14.map { it.value }.toSet())
        assertTrue(
            overlap.size < day1.size,
            "Quick Picks must turn over across 14 days (overlap ${overlap.size} of day1 ${day1.size})",
        )

        // 2) Artist uniqueness under Topic vs Official ids: with more distinct canonical artists
        //    than slots, no human artist ever takes two Quick Picks slots.
        quickArtistKeysPerDay.forEachIndexed { idx, dayKeys ->
            val overQuota = dayKeys.filterValues { it > 1 }
            assertTrue(
                overQuota.isEmpty(),
                "Day ${idx + 1}: same human artist took multiple Quick Picks slots: $overQuota",
            )
        }

        // 3) Pool diversity: Quick Picks keeps drawing from multiple origin pools (favorites,
        //    new releases, genre mixes) and the New Releases shelf stays populated.
        val allOrigins = quickOriginsPerDay.flatten().toSet()
        assertTrue(OriginTag.FAVORITES in allOrigins, "favorites must keep feeding Quick Picks")
        assertTrue(
            OriginTag.NEW_RELEASE in allOrigins || OriginTag.GENRE_MIX in allOrigins,
            "widened funnel origins must keep feeding Quick Picks across the replay",
        )
        val distinctNewRelDays = newReleasesPerDay.count { it.isNotEmpty() }
        assertTrue(distinctNewRelDays >= 10, "New releases shelf populated on $distinctNewRelDays/14 days")

        // 4) Determinism guard: back-to-back refresh on the same day without events stays nearly identical.
        brain.refresh()
        val stableQuick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .firstOrNull()
            ?.items
            ?.map { it.candidate.trackKey }
            .orEmpty()
        brain.refresh()
        val stableQuick2 = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .firstOrNull()
            ?.items
            ?.map { it.candidate.trackKey }
            .orEmpty()
        assertTrue(
            stableQuick.map { it.value }.toSet().intersect(stableQuick2.map { it.value }.toSet()).size >=
                minOf(stableQuick.size, stableQuick2.size) - 2,
            "Back-to-back refresh without events must stay nearly identical",
        )
    }

    @Test
    fun neutralCenteredAcousticFitDoesNotPenalizeUntaggedDiscoveryTracks() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            config = HomeBrainConfig(
                spatialShelves = com.streamify.brain.config.SpatialShelfPolicy(enabled = false),
            ),
        )
        val brain = harness.brain

        val playedMatch = testCandidate("ac_match", artistId = "a_1", origin = OriginTag.FAVORITES)
        val unplayedUntagged = testCandidate("ac_untagged", artistId = "a_2", origin = OriginTag.NEW_RELEASE)
        val playedMismatch = testCandidate("ac_mismatch", artistId = "a_3", origin = OriginTag.FAVORITES)

        harness.library.favoritesList = listOf(playedMatch, playedMismatch)
        harness.library.featuresMap = mapOf(
            TrackKey("ac_match") to com.streamify.brain.api.AudioFeatures(
                trackKey = TrackKey("ac_match"),
                bpm = 120,
                loudnessDb = -6.0f,
            ),
            TrackKey("ac_mismatch") to com.streamify.brain.api.AudioFeatures(
                trackKey = TrackKey("ac_mismatch"),
                bpm = 65,
                loudnessDb = -18.0f,
            ),
        )
        harness.catalog.newReleasesProvider = { _, _, _ -> ProviderOutcome.Ok(listOf(unplayedUntagged)) }

        // Train circadian acoustic preference around 120 BPM / -6 dB via two full plays.
        repeat(2) { idx ->
            brain.onEvent(
                HomeEvent.PlayFinished(
                    trackKey = TrackKey("ac_match"),
                    artistIds = listOf(ArtistId("a_1")),
                    playedMs = 200_000L,
                    durationMs = 210_000L,
                ),
            )
            if (idx == 0) brain.refresh()
        }
        brain.refresh()

        val quick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .associateBy { it.candidate.trackKey }

        val matchScore = quick[TrackKey("ac_match")]?.breakdown?.components?.get("acousticFit") ?: 0.0
        val untaggedScore = quick[TrackKey("ac_untagged")]?.breakdown?.components?.get("acousticFit") ?: 0.0
        val mismatchScore = quick[TrackKey("ac_mismatch")]?.breakdown?.components?.get("acousticFit") ?: 0.0

        assertTrue(matchScore > 0.0, "Matching BPM/loudness must score positively, was $matchScore")
        assertEquals(0.0, untaggedScore, "Untagged discovery track must stay neutral (0.0)")
        assertTrue(mismatchScore < 0.0, "Mismatched BPM/loudness must score negatively, was $mismatchScore")
    }

    @Test
    fun dwellWeightedImpressionAndPlaylistRemovalEvaluateCorrectly() {
        val weights = HomeBrainConfig().weights
        val longDwell = Signal.Impressed(
            id = "imp-1",
            atEpochMs = 1_000L,
            localHourOfDay = 12,
            trackKey = TrackKey("t_imp"),
            shelfId = "quick_picks",
            slotIndex = 0,
            visibleFraction = 0.8f,
            dwellMs = 3_000L,
        )
        val shortDwell = longDwell.copy(id = "imp-2", dwellMs = 500L)

        val longEval = WeightEvaluator.evaluate(longDwell, weights, null)
        val shortEval = WeightEvaluator.evaluate(shortDwell, weights, null)
        assertEquals(WeightChannel.PLAY_POSITIVE, longEval.channel)
        assertTrue(longEval.delta > 0.0)
        assertEquals(WeightChannel.NONE, shortEval.channel)
        assertEquals(0.0, shortEval.delta)

        val added = Signal.PlaylistAdded(
            id = "pl-1",
            atEpochMs = 1_000L,
            localHourOfDay = 12,
            trackKey = TrackKey("t_pl"),
            playlistId = PlaylistId("pl_1"),
        )
        val removed = Signal.PlaylistRemoved(
            id = "pl-2",
            atEpochMs = 2_000L,
            localHourOfDay = 12,
            trackKey = TrackKey("t_pl"),
            playlistId = PlaylistId("pl_1"),
        )
        val addEval = WeightEvaluator.evaluate(added, weights, null)
        val remEval = WeightEvaluator.evaluate(removed, weights, null)
        assertEquals(WeightChannel.FAVORITE, remEval.channel)
        assertEquals(0.0, addEval.delta + remEval.delta, 1e-6)
    }

    @Test
    fun albumAffinityGenreVetoAndStudioVersionFitAffectFeedScoring() = runTest {
        val harness = BrainTestHarness(
            scope = backgroundScope,
            config = HomeBrainConfig(
                spatialShelves = com.streamify.brain.config.SpatialShelfPolicy(enabled = false),
            ),
        )
        val brain = harness.brain

        val studioTrack = testCandidate(
            id = "t_studio",
            artistId = "a_1",
            genres = listOf("indie"),
        ).copy(albumId = "alb_fav")
        val liveTrack = testCandidate(
            id = "t_live",
            artistId = "a_3",
            genres = listOf("indie"),
        ).copy(albumId = "alb_other")
        val dislikedGenreTrack = testCandidate(
            id = "t_genre_veto",
            artistId = "a_2",
            genres = listOf("metal"),
        )

        harness.library.favoritesList = listOf(studioTrack, liveTrack, dislikedGenreTrack)
        harness.library.featuresMap = mapOf(
            TrackKey("t_live") to com.streamify.brain.api.AudioFeatures(
                trackKey = TrackKey("t_live"),
                isLive = true,
            ),
        )

        brain.onEvent(
            HomeEvent.PlayFinished(
                trackKey = TrackKey("t_studio"),
                artistIds = listOf(ArtistId("a_1")),
                genres = listOf(GenreId("indie")),
                albumId = "alb_fav",
                playedMs = 200_000L,
                durationMs = 210_000L,
                shelfId = "quick_picks",
                slotIndex = 0,
            ),
        )
        brain.onEvent(HomeEvent.GenreVetoed(GenreId("metal")))
        brain.refresh()

        val persisted = harness.tasteStore.read()
        assertTrue((persisted?.state?.albumWeights?.get("alb_fav") ?: 0.0) > 0.0, "Album weight should accumulate on play")
        assertTrue((persisted?.state?.genreWeights?.get(GenreId("metal")) ?: 0.0) < 0.0, "Genre veto should apply negative weight")

        val quick = brain.feed.value.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .first()
            .items
            .associateBy { it.candidate.trackKey }

        val studioAlbumBonus = quick[TrackKey("t_studio")]?.breakdown?.components?.get("albumAffinity") ?: 0.0
        assertTrue(studioAlbumBonus > 0.0, "Album affinity bonus should be positive, was $studioAlbumBonus")

        val kernel = com.streamify.brain.ranking.ScoringKernel()
        val liveMerged = com.streamify.brain.spi.MergedCandidate(
            primary = liveTrack.copy(
                audioFeatures = com.streamify.brain.api.AudioFeatures(
                    trackKey = TrackKey("t_live"),
                    isLive = true,
                ),
            ),
            originTags = setOf(OriginTag.FAVORITES),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
        val studioMerged = com.streamify.brain.spi.MergedCandidate(
            primary = studioTrack,
            originTags = setOf(OriginTag.FAVORITES),
            originLabels = emptyMap(),
            bestAnalyticsPlayCount = 0,
            bestYtmRank = null,
            latestRecencyEpochMs = null,
        )
        val ctx = com.streamify.brain.ranking.ScoringContext(
            taste = com.streamify.brain.api.TasteSnapshot(),
            tasteCore = com.streamify.brain.taste.DefaultTasteCore(
                signalLog = harness.signalLog,
                tasteStore = harness.tasteStore,
                clock = harness.clock,
            ),
            config = HomeBrainConfig(),
            exposures = emptyList(),
            nowEpochMs = 1_000L,
            localHourOfDay = 12,
            regionCode = "US",
            isYouTubeLoggedIn = false,
            dailySeed = 42L,
        )
        val scored = kernel.score(ctx, listOf(studioMerged, liveMerged)).associateBy { it.candidate.trackKey }
        val livePenalty = scored[TrackKey("t_live")]?.breakdown?.components?.get("studioVersionFit") ?: 0.0
        assertTrue(livePenalty < 0.0, "Live version should get negative studioVersionFit, was $livePenalty")
    }
}
