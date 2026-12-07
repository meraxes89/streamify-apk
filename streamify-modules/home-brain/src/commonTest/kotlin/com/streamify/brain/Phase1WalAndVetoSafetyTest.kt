package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.candidate.HarvestedPool
import com.streamify.brain.candidate.ResolveAndVetoKernel
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.engine.DefaultHomeBrain
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.LearnedUserPolicy
import com.streamify.brain.policy.PropensityRecord
import com.streamify.brain.policy.RewardOutcomeKind
import com.streamify.brain.policy.SessionModeDistribution
import com.streamify.brain.spi.PropensityLedgerPort
import com.streamify.brain.spi.PropensityLedgerQuery
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class InMemoryPropensityLedger : PropensityLedgerPort {
    val entries = ArrayList<PropensityRecord>()
    private val seenIds = HashSet<String>()

    override suspend fun record(entry: PropensityRecord) {
        val id = entry.token.decisionId
        if (id.isNotEmpty() && !seenIds.add(id)) return
        entries.add(entry)
    }

    override suspend fun window(query: PropensityLedgerQuery): List<PropensityRecord> =
        entries.filter { it.recordedEpochMs >= query.sinceEpochMs }.takeLast(query.limit)

    override suspend fun clear() {
        entries.clear()
        seenIds.clear()
    }
}

class Phase1WalAndVetoSafetyTest {
    @Test
    fun g1_burstOf2000EventsProducesZeroDropsAndPreservesAllSignals() =
        runTest {
            val clock = TestClock()
            val signalLog = FakeSignalLogPort()
            val propensityLedger = InMemoryPropensityLedger()
            val brain =
                DefaultHomeBrain(
                    signalLog = signalLog,
                    library = FakeLibraryPort(),
                    catalog = FakeCatalogPort(),
                    exposureStore = FakeExposureStorePort(),
                    candidateCache = FakeCandidateCachePort(),
                    tasteStore = FakeTasteStorePort(),
                    clock = clock,
                    scope = this,
                    propensityLedger = propensityLedger,
                )

            repeat(2_000) { idx ->
                brain.onEvent(
                    HomeEvent.PlayFinished(
                        trackKey = TrackKey("trk_$idx"),
                        artistIds = listOf(ArtistId("art_${idx % 20}")),
                        playedMs = 180_000L,
                        durationMs = 200_000L,
                    ),
                )
            }
            brain.awaitPendingEvents()

            assertEquals(0L, brain.droppedSignalCount.value)
            assertEquals(2_000L, signalLog.latestCursor())
            brain.close()
        }

    @Test
    fun examinedImpressionGatingFiltersRapidScrollPastBelow600Ms() =
        runTest {
            val clock = TestClock()
            val exposureStore = FakeExposureStorePort()
            val propensityLedger = InMemoryPropensityLedger()
            val brain =
                DefaultHomeBrain(
                    signalLog = FakeSignalLogPort(),
                    library = FakeLibraryPort(),
                    catalog = FakeCatalogPort(),
                    exposureStore = exposureStore,
                    candidateCache = FakeCandidateCachePort(),
                    tasteStore = FakeTasteStorePort(),
                    clock = clock,
                    scope = this,
                    propensityLedger = propensityLedger,
                )

            // Rapid scroll-past (250ms < 600ms) -> 0 examined records, 0 exposure records
            brain.onEvent(
                HomeEvent.TrackImpression(
                    trackKey = TrackKey("trk_fast"),
                    artistIds = listOf(ArtistId("art_1")),
                    shelfId = "home_quick_picks",
                    slotIndex = 0,
                    visibleFraction = 0.85f,
                    dwellMs = 250L,
                ),
            )
            // Examined impression (visibleFraction >= 0.50f && dwellMs >= 600L)
            brain.onEvent(
                HomeEvent.TrackImpression(
                    trackKey = TrackKey("trk_examined"),
                    artistIds = listOf(ArtistId("art_2")),
                    shelfId = "home_quick_picks",
                    slotIndex = 1,
                    visibleFraction = 0.75f,
                    dwellMs = 1_200L,
                ),
            )
            brain.awaitPendingEvents()

            assertEquals(1, propensityLedger.entries.size)
            assertEquals(
                "trk_examined",
                propensityLedger.entries
                    .single()
                    .token.canonicalItemId,
            )
            assertTrue(propensityLedger.entries.single().examined)
            brain.close()
        }

    @Test
    fun g2_ambiguousArtistNameVetoDoesNotSuppressUnrelatedChannelWithoutCorroboration() =
        runTest {
            val resolver = DefaultIdentityResolver()
            val kernel = ResolveAndVetoKernel(resolver)
            val taste =
                com.streamify.brain.api.TasteSnapshot(
                    vetoedArtists = setOf(ArtistId("UC_indie_low")),
                    vetoedArtistLabels = mapOf(ArtistId("UC_indie_low") to "Low"),
                    artistGenres = mapOf(ArtistId("UC_indie_low") to setOf(GenreId("slowcore"))),
                )
            val sameBand =
                testCandidate(
                    id = "t_indie_low",
                    artistId = "UC_indie_low",
                    origin = OriginTag.RELATED_ARTIST_TOP,
                ).copy(artistNames = listOf("Low"), genres = listOf(GenreId("slowcore")))
            val unrelatedSameName =
                testCandidate(
                    id = "t_other_low",
                    artistId = "UC_unrelated_low_999",
                    origin = OriginTag.RELATED_ARTIST_TOP,
                ).copy(artistNames = listOf("Low"), genres = listOf(GenreId("edm")))

            val filtered =
                kernel.resolveAndFilterTracks(
                    pool =
                        HarvestedPool(
                            candidates = listOf(sameBand, unrelatedSameName),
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

            assertEquals(listOf(TrackKey("t_other_low")), filtered.map { it.primary.trackKey })
        }

    @Test
    fun trackSkippedLogsNegativeRewardAndForceStaticKillSwitchOverridesResolver() =
        runTest {
            val clock = TestClock()
            val propensityLedger = InMemoryPropensityLedger()
            val brain =
                DefaultHomeBrain(
                    signalLog = FakeSignalLogPort(),
                    library = FakeLibraryPort(),
                    catalog = FakeCatalogPort(),
                    exposureStore = FakeExposureStorePort(),
                    candidateCache = FakeCandidateCachePort(),
                    tasteStore = FakeTasteStorePort(),
                    clock = clock,
                    scope = this,
                    propensityLedger = propensityLedger,
                )

            brain.onEvent(
                HomeEvent.TrackImpression(
                    trackKey = TrackKey("trk_skip_me"),
                    artistIds = listOf(ArtistId("art_1")),
                    shelfId = "home_quick_picks",
                    slotIndex = 0,
                    visibleFraction = 0.9f,
                    dwellMs = 1_200L,
                ),
            )
            brain.awaitPendingEvents()
            clock.epochMs += 5_000L
            brain.onEvent(
                HomeEvent.TrackSkipped(
                    trackKey = TrackKey("trk_skip_me"),
                    artistIds = listOf(ArtistId("art_1")),
                    playedMs = 2_000L,
                    durationMs = 200_000L,
                ),
            )
            brain.awaitPendingEvents()

            val skipRecord = propensityLedger.entries.lastOrNull()
            assertTrue(skipRecord != null && skipRecord.rewardKind == RewardOutcomeKind.CLICK_SKIP)
            assertEquals(0.0, skipRecord.observedReward)

            val resolved =
                DefaultPolicyResolver.resolve(
                    config =
                        HomeBrainConfig(
                            adaptation =
                                com.streamify.brain.config.PolicyAdaptationConfig(
                                    adaptationStrength = 0.50,
                                    forceStaticPolicyV1 = true,
                                ),
                        ),
                    learned = LearnedUserPolicy(attributedSessions = 50),
                    sessionModes = SessionModeDistribution(),
                    seed = 1L,
                )
            assertEquals("static-v1", resolved.policyHash)
            assertTrue(!resolved.isAdapted)
            brain.close()
        }

    @Test
    fun failedPropensityWriteDoesNotPoisonDedupSet() =
        runTest {
            var failFirst = true
            val flakeyLedger =
                object : PropensityLedgerPort {
                    val entries = ArrayList<PropensityRecord>()

                    override suspend fun record(entry: PropensityRecord) {
                        if (failFirst) {
                            failFirst = false
                            error("disk full")
                        }
                        entries.add(entry)
                    }

                    override suspend fun window(query: PropensityLedgerQuery): List<PropensityRecord> = entries

                    override suspend fun clear() {
                        entries.clear()
                    }
                }
            val clock = TestClock()
            val brain =
                DefaultHomeBrain(
                    signalLog = FakeSignalLogPort(),
                    library = FakeLibraryPort(),
                    catalog = FakeCatalogPort(),
                    exposureStore = FakeExposureStorePort(),
                    candidateCache = FakeCandidateCachePort(),
                    tasteStore = FakeTasteStorePort(),
                    clock = clock,
                    scope = this,
                    propensityLedger = flakeyLedger,
                )
            brain.onEvent(HomeEvent.TrackImpression(TrackKey("t1"), listOf(ArtistId("a1")), "s1", 0, 0.9f, 900L))
            brain.awaitPendingEvents()
            assertEquals(0, flakeyLedger.entries.size)

            brain.onEvent(HomeEvent.TrackImpression(TrackKey("t2"), listOf(ArtistId("a1")), "s1", 1, 0.9f, 900L))
            brain.awaitPendingEvents()
            assertEquals(1, flakeyLedger.entries.size)
            brain.close()
        }
}