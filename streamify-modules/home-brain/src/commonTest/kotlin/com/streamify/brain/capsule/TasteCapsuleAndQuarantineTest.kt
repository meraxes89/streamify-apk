package com.streamify.brain.capsule

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaybackOriginContext
import com.streamify.brain.api.PlaybackOriginKind
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.candidate.BufferedCandidate
import com.streamify.brain.candidate.DiscoveryRingBufferSnapshot
import com.streamify.brain.candidate.HarvestSource
import com.streamify.brain.candidate.ProvenanceEdge
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.Pillar1Config
import com.streamify.brain.pillar1.Pillar1PersistedState
import com.streamify.brain.pillar1.Pillar1Pipeline
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.taste.TasteReducer
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TasteCapsuleAndQuarantineTest {
    private val nowMs = 1_734_400_000_000L

    @Test
    fun `social blend played and skipped are quarantined from TasteReducer while Liked pierces`() {
        val cfg = HomeBrainConfig()
        var state = PersistedTasteState()

        val soloPlay =
            Signal.Played(
                id = "s1",
                atEpochMs = nowMs,
                localHourOfDay = 14,
                trackKey = TrackKey("dQw4w9WgXcQ"),
                artistIds = listOf(ArtistId("a1")),
                genres = listOf(GenreId("pop")),
                playedMs = 180_000L,
                durationMs = 200_000L,
                origin = PlaybackOriginContext.SOLO,
            )
        state = TasteReducer.foldOne(state, SignalEnvelope(1L, soloPlay), cfg)
        val soloTrackWeight = state.trackPlayWeights[TrackKey("dQw4w9WgXcQ")] ?: 0.0
        assertTrue(soloTrackWeight > 0.0, "Solo play should contribute taste weight")

        val blendPlay =
            Signal.Played(
                id = "b1",
                atEpochMs = nowMs + 10_000L,
                localHourOfDay = 14,
                trackKey = TrackKey("9bZkp7q19f0"),
                artistIds = listOf(ArtistId("a_friend")),
                genres = listOf(GenreId("kpop")),
                playedMs = 180_000L,
                durationMs = 200_000L,
                origin = PlaybackOriginContext(playlistId = "blend-uuid-1", kind = PlaybackOriginKind.BLEND),
            )
        state = TasteReducer.foldOne(state, SignalEnvelope(2L, blendPlay), cfg)
        assertEquals(2L, state.cursor)
        assertFalse(state.trackPlayWeights.containsKey(TrackKey("9bZkp7q19f0")), "Blend play must not mutate trackPlayWeights")
        assertFalse(state.artistWeights.containsKey(ArtistId("a_friend")), "Blend play must not mutate artistWeights")
        assertTrue(state.coPlayEdges[TrackKey("dQw4w9WgXcQ")].isNullOrEmpty(), "Blend play must not create coPlayEdges")

        val blendSkip =
            Signal.Skipped(
                id = "b2",
                atEpochMs = nowMs + 20_000L,
                localHourOfDay = 14,
                trackKey = TrackKey("kJQP7kiw5Fk"),
                artistIds = listOf(ArtistId("a_friend2")),
                playedMs = 4_000L,
                durationMs = 200_000L,
                origin = PlaybackOriginContext(playlistId = "blend-uuid-1", kind = PlaybackOriginKind.BLEND),
            )
        state = TasteReducer.foldOne(state, SignalEnvelope(3L, blendSkip), cfg)
        assertEquals(3L, state.cursor)
        assertFalse(state.trackSkipWeights.containsKey(TrackKey("kJQP7kiw5Fk")), "Blend skip must not mutate trackSkipWeights")

        // High-agency Liked signal pierces quarantine
        val likedFromBlend =
            Signal.Liked(
                id = "l1",
                atEpochMs = nowMs + 30_000L,
                localHourOfDay = 14,
                trackKey = TrackKey("9bZkp7q19f0"),
                artistIds = listOf(ArtistId("a_friend")),
                genres = listOf(GenreId("kpop")),
                isLiked = true,
            )
        state = TasteReducer.foldOne(state, SignalEnvelope(4L, likedFromBlend), cfg)
        assertTrue((state.trackFavWeights[TrackKey("9bZkp7q19f0")] ?: 0.0) > 0.0, "Explicit Liked must pierce quarantine")
    }

    @Test
    fun `pillar1 maps blend origin to HARD_QUARANTINE and SOCIAL_BLEND without read-blocking`() {
        val pipeline = Pillar1Pipeline()
        val p1Cfg = Pillar1Config(enabled = true, enableUtilityQuarantine = true)
        val wCfg = HomeBrainConfig().weights
        val blendPlay =
            Signal.Played(
                id = "p_blend",
                atEpochMs = nowMs,
                localHourOfDay = 20,
                trackKey = TrackKey("9bZkp7q19f0"),
                artistIds = listOf(ArtistId("a_friend")),
                playedMs = 120_000L,
                durationMs = 180_000L,
                origin = PlaybackOriginContext("blend-1", PlaybackOriginKind.BLEND),
            )
        val (nextState, batch) =
            pipeline.stageSignal(
                envelope = SignalEnvelope(1L, blendPlay),
                state = Pillar1PersistedState(),
                config = p1Cfg,
                weights = wCfg,
            )
        // Flush staging buffer via session boundary
        val (_, flushed) = pipeline.onSessionBoundary(nextState, p1Cfg, wCfg)
        val interpreted = (batch + flushed).single()
        assertEquals(QuarantineTier.HARD_QUARANTINE, interpreted.quarantineTier)
        assertEquals(UtilityScope.SOCIAL_BLEND, interpreted.utilityScope)

        val readContract = pipeline.currentReadContract(nextState, nowMs + 1000L)
        assertFalse("9bZkp7q19f0" in readContract.blockedTrackIdsForSpace)
    }

    @Test
    fun `distiller enforces deterministic tie-break, placeholder backfill, and pareto normalization`() =
        runTest {
            val snapshot =
                TasteSnapshot(
                    cursor = 42L,
                    totalEffectivePlayMass = 120.5,
                    trackScores =
                        mapOf(
                            TrackKey("sig:invalid|key") to 99.0,
                            TrackKey("zZ999999999") to 10.0,
                            TrackKey("aA111111111") to 10.0,
                            TrackKey("bB222222222") to 5.0,
                            TrackKey("cC333333333") to 4.0,
                            TrackKey("vV444444444") to 50.0, // vetoed
                        ),
                    vetoedTracks = setOf(TrackKey("vV444444444")),
                    artistScores = mapOf(ArtistId("a_a") to 12.0),
                )
            val metadataPort =
                object : CapsuleMetadataPort {
                    override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> =
                        mapOf(
                            TrackKey("zZ999999999") to TrackSeedMeta("Song Z", "Artist Z", durationSec = 200),
                            TrackKey("aA111111111") to TrackSeedMeta("Song A", "Artist A", primaryArtistId = "a_a", durationSec = 210),
                            TrackKey("bB222222222") to TrackSeedMeta("Synced Track", "Unknown", durationSec = 180), // placeholder!
                            TrackKey("cC333333333") to TrackSeedMeta("Song C", "Artist C", durationSec = 190),
                        )
                }
            val ring =
                DiscoveryRingBufferSnapshot(
                    updatedAtEpochMs = nowMs,
                    entries =
                        listOf(
                            BufferedCandidate(
                                track =
                                    CandidateItem(
                                        trackKey = TrackKey("dD555555555"),
                                        videoId = "dD555555555",
                                        title = "Bridge Song D",
                                        artistNames = listOf("Artist D"),
                                        durationSeconds = 220,
                                        sourcePool = SlotPool.DISCOVERY,
                                        originTag = OriginTag.YTM_PERSONALIZED,
                                    ),
                                edges =
                                    listOf(
                                        ProvenanceEdge("aA111111111", HarvestSource.RDAMVM_HOP1, 1, 0, 0, nowMs),
                                    ),
                                firstSeenMs = nowMs,
                            ),
                        ),
                )

            val capsule =
                TasteCapsuleDistiller.distill(
                    snapshot = snapshot,
                    ringBuffer = ring,
                    metadataPort = metadataPort,
                    nowEpochMs = nowMs,
                )

            assertEquals(listOf("aA111111111", "zZ999999999", "cC333333333"), capsule.familiarTracks.map { it.videoId })
            assertEquals(1.0, capsule.familiarTracks[0].normScore)
            assertEquals(1.0, capsule.familiarTracks[1].normScore)
            assertEquals(listOf("dD555555555"), capsule.discoveryCandidates.map { it.videoId })
            assertEquals(setOf("aA111111111", "zZ999999999", "cC333333333", "dD555555555"), capsule.trackCatalog.keys)
            assertEquals(listOf("vV444444444"), capsule.vetoedVideoIds)
            assertEquals("Artist A", capsule.topArtists.first { it.artistId == "a_a" }.name)
        }
}