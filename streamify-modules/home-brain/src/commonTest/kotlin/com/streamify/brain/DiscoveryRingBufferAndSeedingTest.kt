package com.streamify.brain

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.CandidateHarvester
import com.streamify.brain.candidate.DiscoveryRingBuffer
import com.streamify.brain.candidate.HarvestSource
import com.streamify.brain.candidate.HarvestedPool
import com.streamify.brain.candidate.ProvenanceEdge
import com.streamify.brain.config.HomeBrainConfig
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoveryRingBufferAndSeedingTest {
    private val nowMs = 1_800_000_000_000L
    private val dayMs = 86_400_000L

    @Test
    fun ringBufferEvictsHistoryThenHighImpressionsThenLowestTriangulation() = runTest {
        val buffer = DiscoveryRingBuffer(maxCapacity = 3)
        buffer.upsert(
            track = testCandidate("played_in_hist", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s1", HarvestSource.RDAMVM_HOP1, 1, 0, 1, nowMs),
            nowEpochMs = nowMs,
        )
        buffer.upsert(
            track = testCandidate("ignored_4x", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s1", HarvestSource.RDAMVM_HOP1, 1, 1, 1, nowMs),
            nowEpochMs = nowMs,
        )
        repeat(4) { buffer.recordImpression(TrackKey("ignored_4x"), nowMs + it) }

        buffer.upsert(
            track = testCandidate("weak_single", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s1", HarvestSource.RDAMVM_HOP2, 2, 15, 1, nowMs - 10 * dayMs),
            nowEpochMs = nowMs - 10 * dayMs,
        )
        buffer.upsert(
            track = testCandidate("strong_triangulated", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s1", HarvestSource.RDAMVM_HOP1, 1, 2, 1, nowMs),
            nowEpochMs = nowMs,
        )
        buffer.upsert(
            track = testCandidate("strong_triangulated", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s2", HarvestSource.RDAMVM_HOP1, 1, 3, 2, nowMs),
            nowEpochMs = nowMs,
        )
        buffer.upsert(
            track = testCandidate("medium_recent", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s1", HarvestSource.RDAMVM_HOP1, 1, 1, 1, nowMs),
            nowEpochMs = nowMs,
        )

        buffer.evictIfNeeded(
            localHistoryKeys = setOf(TrackKey("played_in_hist")),
            vetoedKeys = emptySet(),
            nowEpochMs = nowMs,
        )

        assertEquals(3, buffer.size())
        assertNull(buffer.get(TrackKey("played_in_hist")))
        assertNotNull(buffer.get(TrackKey("strong_triangulated")))
        assertNotNull(buffer.get(TrackKey("medium_recent")))

        // Add one more to force eviction of impressionCount >= 4
        buffer.upsert(
            track = testCandidate("newest", pool = SlotPool.DISCOVERY),
            edge = ProvenanceEdge("s3", HarvestSource.RDAMVM_HOP1, 1, 0, 1, nowMs),
            nowEpochMs = nowMs,
        )
        buffer.evictIfNeeded(emptySet(), emptySet(), nowMs)
        assertEquals(3, buffer.size())
        assertNull(buffer.get(TrackKey("ignored_4x")))
    }

    @Test
    fun personaSeedsAndPositiveSignalHop2WalkPopulateRingBuffer() = runTest {
        val fakeCatalog = object : FakeCatalogPort() {
            override suspend fun fetchTrackRadioWithContinuation(
                seedTrackId: TrackKey,
                limit: Int,
            ): ProviderOutcome<List<CandidateItem>> {
                return when (seedTrackId.value) {
                    "seed_active" -> ProviderOutcome.Ok(
                        (0 until 15).map { idx ->
                            testCandidate("hop1_$idx", artistId = "a_h1_$idx", pool = SlotPool.DISCOVERY)
                        },
                    )
                    "hop1_6" -> ProviderOutcome.Ok(
                        (0 until 5).map { idx ->
                            testCandidate("hop2_$idx", artistId = "a_h2_$idx", pool = SlotPool.DISCOVERY)
                        },
                    )
                    else -> ProviderOutcome.Ok(emptyList())
                }
            }
        }
        val harvester = CandidateHarvester(
            library = FakeLibraryPort(),
            catalog = fakeCatalog,
            candidateCache = FakeCandidateCachePort(),
            clock = FakeClock(nowMs, hour = 23),
        )
        val buffer = DiscoveryRingBuffer()
        harvester.harvestPositiveSignal(
            seedTrackId = TrackKey("seed_active"),
            seedTitle = "Active Seed",
            clusterId = 1,
            ringBuffer = buffer,
            localHistoryKeys = setOf(TrackKey("seed_active")),
            vetoedKeys = emptySet(),
            config = HomeBrainConfig(),
            triggerHop2 = true,
        )

        val hop1Entry = buffer.get(TrackKey("hop1_6"))
        val hop2Entry = buffer.get(TrackKey("hop2_0"))
        assertNotNull(hop1Entry)
        assertNotNull(hop2Entry, "Hop 2 should walk from index #6..#12 of Hop 1")
        assertEquals(HarvestSource.RDAMVM_HOP2, hop2Entry.edges.first().sourceType)
        assertEquals(2, hop2Entry.edges.first().hopDistance)

        val localPool = HarvestedPool(
            candidates = emptyList(),
            artists = emptyList(),
            mixes = emptyList(),
            chart = null,
            playlists = emptyList(),
            ytmSections = emptyList(),
            followedArtists = emptyList(),
            historyRecords = listOf(
                PlayRecord(TrackKey("t_recent"), "t_recent", "Recent", listOf(ArtistId("a1")), listOf("A1"), playedAtEpochMs = nowMs - 3_600_000L, playCount = 3),
                PlayRecord(TrackKey("t_night"), "t_night", "Night", listOf(ArtistId("a2")), listOf("A2"), playedAtEpochMs = nowMs - 2 * dayMs, playCount = 5),
                PlayRecord(TrackKey("t_contrast"), "t_contrast", "Gym", listOf(ArtistId("a3")), listOf("A3"), playedAtEpochMs = nowMs - 3 * dayMs, playCount = 4),
                PlayRecord(TrackKey("t_dormant"), "t_dormant", "Old Gem", listOf(ArtistId("a4")), listOf("A4"), playedAtEpochMs = nowMs - 45 * dayMs, playCount = 8),
            ),
            favoriteTracks = emptyList(),
            audioFeatures = mapOf(
                TrackKey("t_recent") to AudioFeatures(TrackKey("t_recent"), bpm = 100),
                TrackKey("t_night") to AudioFeatures(TrackKey("t_night"), bpm = 75),
                TrackKey("t_contrast") to AudioFeatures(TrackKey("t_contrast"), bpm = 150),
            ),
            discoveredRelatedEdges = emptyMap(),
            degradedProviders = emptyList(),
        )
        val seeds = harvester.selectPersonaSeeds(
            taste = TasteSnapshot.Empty,
            localPool = localPool,
            nowEpochMs = nowMs,
            localHourOfDay = 23,
        )
        assertEquals(4, seeds.size)
        assertTrue(seeds.any { it.trackKey == TrackKey("t_dormant") && it.clusterId == 4 })
    }
}
