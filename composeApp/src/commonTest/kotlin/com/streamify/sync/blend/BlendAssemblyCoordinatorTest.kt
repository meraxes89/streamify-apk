package com.streamify.sync.blend

import com.streamify.brain.adapter.BlendPlaylistRegistry
import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.brain.adapter.TasteCapsuleUploadPort
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.candidate.BufferedCandidate
import com.streamify.brain.candidate.DiscoveryRingBufferSnapshot
import com.streamify.brain.candidate.HarvestSource
import com.streamify.brain.candidate.ProvenanceEdge
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BlendAssemblyCoordinatorTest {
    private class FakeTasteCore(
        initial: TasteSnapshot,
    ) : TasteCore {
        override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(initial)

        override fun scoreArtist(id: ArtistId): Double = 0.0

        override fun scoreGenre(id: GenreId): Double = 0.0

        override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()

        override fun circadianBoost(
            artistIds: List<ArtistId>,
            genres: List<GenreId>,
            hourOfDay: Int,
        ): Double = 1.0

        override suspend fun ingest(signal: Signal) = Unit

        override suspend fun syncFromLog() = Unit

        override suspend fun rebuild() = Unit
    }

    @Test
    fun `assembleAndCommit treats OK status from commit_blend_slate as Committed`() =
        runTest {
            val snapshot =
                TasteSnapshot(
                    cursor = 12L,
                    totalEffectivePlayMass = 40.0,
                    trackScores =
                        mapOf(
                            TrackKey("dQw4w9WgXcQ") to 10.0,
                            TrackKey("9bZkp7q19f0") to 8.0,
                        ),
                    artistScores = mapOf(ArtistId("a1") to 10.0),
                )
            val nowMs = 1_734_400_000_000L
            val coordinator =
                CapsuleExportCoordinator(
                    tasteCore = FakeTasteCore(snapshot),
                    metadataPort =
                        object : CapsuleMetadataPort {
                            override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> =
                                mapOf(
                                    TrackKey("dQw4w9WgXcQ") to TrackSeedMeta("Track 1", "Artist 1", "a1", durationSec = 200),
                                    TrackKey("9bZkp7q19f0") to TrackSeedMeta("Track 2", "Artist 1", "a1", durationSec = 210),
                                )
                        },
                    clock = object : BrainClock {
                        override fun nowEpochMs(): Long = nowMs

                        override fun localHourOfDay(): Int = 12

                        override fun regionCode(): String = "IN"
                    },
                )
            val rpcJson = Json { ignoreUnknownKeys = true }
            val fakeExec =
                object : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
                    override suspend fun <T> invoke(
                        rpcName: String,
                        bodyJson: String,
                        deviceId: String?,
                        decode: (kotlinx.serialization.json.JsonObject) -> T,
                    ): RpcResult<T> {
                        val raw =
                            when (rpcName) {
                                "prepare_blend_assembly" ->
                                    """
                                    {
                                      "status": "OK",
                                      "playlist_id": "blend-1",
                                      "member_set_hash": "hash123",
                                      "blend_epoch": 0,
                                      "members": [
                                        { "user_id": "u1", "display_name": "Me", "capsule_rev": 12 },
                                        { "user_id": "u2", "display_name": "Friend", "capsule_rev": null }
                                      ],
                                      "vetoed_track_ids": [],
                                      "impression_history": []
                                    }
                                    """.trimIndent()
                                "commit_blend_slate" ->
                                    """
                                    {
                                      "status": "OK",
                                      "playlist_id": "blend-1",
                                      "blend_epoch": 1,
                                      "head_seq": "2"
                                    }
                                    """.trimIndent()
                                else -> """{"status":"OK"}"""
                            }
                        val obj = rpcJson.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
                        return RpcResult.Ok(decode(obj))
                    }
                }
            val registry = BlendPlaylistRegistry()
            val overlayStore = BlendOverlayStore(registry = registry)
            var committedPid: String? = null
            val assembler =
                BlendAssemblyCoordinator(
                    client = PlaneHBlendClient(executor = fakeExec),
                    capsuleCoordinator = coordinator,
                    overlayStore = overlayStore,
                    currentUserIdProvider = { "u1" },
                    nowEpochMsProvider = { nowMs },
                    onSlateCommitted = { pid -> committedPid = pid },
                )

            val outcome = assembler.assembleAndCommit("blend-1")
            val committed = assertIs<BlendAssemblyOutcome.Committed>(outcome)
            assertEquals("blend-1", committed.playlistId)
            assertEquals(1L, committed.blendEpoch)
            assertEquals("blend-1", committedPid)
            assertTrue(registry.isBlendPlaylist("blend-1"))
        }

    @Test
    fun `CapsuleExportCoordinator uses ringBufferProvider and persistedStateProvider`() =
        runTest {
            val nowMs = 1_734_400_000_000L
            val snapshot =
                TasteSnapshot(
                    cursor = 15L,
                    totalEffectivePlayMass = 25.0,
                    trackScores = mapOf(TrackKey("dQw4w9WgXcQ") to 10.0),
                )
            val ring =
                DiscoveryRingBufferSnapshot(
                    updatedAtEpochMs = nowMs,
                    entries =
                        listOf(
                            BufferedCandidate(
                                track =
                                    CandidateItem(
                                        trackKey = TrackKey("aA111111111"),
                                        videoId = "aA111111111",
                                        title = "Bridge Song",
                                        artistNames = listOf("Artist B"),
                                        durationSeconds = 195,
                                        sourcePool = SlotPool.DISCOVERY,
                                        originTag = OriginTag.YTM_PERSONALIZED,
                                    ),
                                edges =
                                    listOf(
                                        ProvenanceEdge("dQw4w9WgXcQ", HarvestSource.RDAMVM_HOP1, 1, 0, 0, nowMs),
                                    ),
                                firstSeenMs = nowMs,
                            ),
                        ),
                )
            val persisted =
                PersistedTasteState(
                    cursor = 15L,
                    lastFoldEpochMs = nowMs,
                    trackPlayFastWeights = mapOf(TrackKey("dQw4w9WgXcQ") to 9.0),
                    trackPlaySlowWeights = mapOf(TrackKey("dQw4w9WgXcQ") to 1.0),
                )
            var uploadedJson: String? = null
            val coordinator =
                CapsuleExportCoordinator(
                    tasteCore = FakeTasteCore(snapshot),
                    metadataPort =
                        object : CapsuleMetadataPort {
                            override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> =
                                mapOf(TrackKey("dQw4w9WgXcQ") to TrackSeedMeta("Song 1", "Artist 1", durationSec = 200))
                        },
                    clock = object : BrainClock {
                        override fun nowEpochMs(): Long = nowMs

                        override fun localHourOfDay(): Int = 12

                        override fun regionCode(): String = "IN"
                    },
                    ringBufferProvider = { ring },
                    persistedStateProvider = { persisted },
                    uploadPort =
                        TasteCapsuleUploadPort { _, _, canonicalJsonUtf8 ->
                            uploadedJson = canonicalJsonUtf8.decodeToString()
                            Result.success(Unit)
                        },
                )

            val uploaded = coordinator.maybeUploadPassive().getOrThrow()
            assertTrue(uploaded)
            val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(TasteCapsuleV1.serializer(), uploadedJson!!)
            assertTrue(decoded.discoveryCandidates.isNotEmpty(), "Discovery candidates must come from ringBufferProvider")
            assertTrue(decoded.familiarTracks.first().fastShare > 0.5, "fastShare must come from persistedStateProvider")
        }
}
