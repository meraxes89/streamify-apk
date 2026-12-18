package com.streamify.brain.adapter

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CapsuleMetadataPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CapsuleExportAndAcousticCacheTest {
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
    fun `triggerCapsuleSyncAsync coalesces concurrent callers into single upload`() =
        runTest {
            val uploadGate = CompletableDeferred<Unit>()
            var uploadCalls = 0
            val snapshot =
                TasteSnapshot(
                    cursor = 10L,
                    trackScores = mapOf(TrackKey("dQw4w9WgXcQ") to 1.0),
                )
            val metadataPort =
                object : CapsuleMetadataPort {
                    override suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta> =
                        keys.associateWith {
                            TrackSeedMeta(title = "Track", artistName = "Artist", durationSec = 200)
                        }
                }
            val coordinator =
                CapsuleExportCoordinator(
                    tasteCore = FakeTasteCore(snapshot),
                    metadataPort = metadataPort,
                    clock =
                        object : BrainClock {
                            override fun nowEpochMs(): Long = 1_700_000_000_000L

                            override fun localHourOfDay(): Int = 12

                            override fun regionCode(): String = "IN"
                        },
                    uploadPort =
                        TasteCapsuleUploadPort { _, _, _ ->
                            uploadCalls += 1
                            uploadGate.await()
                            Result.success(Unit)
                        },
                    syncScope = backgroundScope,
                )

            val first = coordinator.triggerCapsuleSyncAsync()
            val second = coordinator.triggerCapsuleSyncAsync()
            assertTrue(first.isActive)
            assertTrue(second === first, "Concurrent callers should share the active single-flight Deferred")

            uploadGate.complete(Unit)
            assertTrue(first.await().getOrThrow())
            assertEquals(1, uploadCalls)

            // Subsequent eager call within EAGER_CURSOR_DELTA skips upload immediately
            val third = coordinator.triggerCapsuleSyncAsync()
            assertFalse(third.await().getOrThrow())
            assertEquals(1, uploadCalls)
        }

    @Test
    fun `AcousticFeatureCache caches batch entries, evicts LRU, and persists once`() =
        runTest {
            var persistedJson: String? = null
            var readCount = 0
            val cache =
                AcousticFeatureCache(
                    readSnapshot = {
                        readCount += 1
                        persistedJson
                    },
                    writeSnapshot = { payload ->
                        persistedJson = payload
                    },
                    maxEntries = 2,
                )

            cache.putAll(
                mapOf(
                    "trk_1" to CachedAcousticFeature(bpm = 120, energy = 0.7f),
                    "trk_2" to CachedAcousticFeature(bpm = 90, energy = 0.4f),
                ),
            )
            val hit1 = cache.getBatch(listOf("trk_1", "trk_2"))
            assertEquals(120, hit1["trk_1"]?.bpm)
            assertEquals(90, hit1["trk_2"]?.bpm)

            // Touch trk_1 so trk_2 becomes LRU, then insert trk_3
            assertNotNull(cache.getBatch(listOf("trk_1"))["trk_1"])
            cache.putAll(mapOf("trk_3" to CachedAcousticFeature(bpm = 140, energy = 0.9f)))

            val afterEvict = cache.getBatch(listOf("trk_1", "trk_2", "trk_3"))
            assertNotNull(afterEvict["trk_1"])
            assertNull(afterEvict["trk_2"])
            assertNotNull(afterEvict["trk_3"])
            assertEquals(1, readCount)

            // New instance hydrates from persisted JSON
            val reloaded =
                AcousticFeatureCache(
                    readSnapshot = { persistedJson },
                    maxEntries = 2,
                )
            val reloadedHits = reloaded.getBatch(listOf("trk_1", "trk_3"))
            assertEquals(120, reloadedHits["trk_1"]?.bpm)
            assertEquals(140, reloadedHits["trk_3"]?.bpm)
        }

    @Test
    fun `AcousticFeatureCache computeEnergy handles bounds and missing fields`() {
        assertNull(AcousticFeatureCache.computeEnergy(null, null))
        val e = AcousticFeatureCache.computeEnergy(120, -10f)
        assertNotNull(e)
        assertTrue(e in 0f..1f)
        assertEquals(0.5f, e, 0.001f)
    }
}
