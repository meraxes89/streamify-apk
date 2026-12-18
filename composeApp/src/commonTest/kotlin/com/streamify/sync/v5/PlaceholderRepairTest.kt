package com.streamify.sync.v5

import com.streamify.supabase.v5.CatalogTrackDto
import com.streamify.supabase.v5.PlaneDCatalogClient
import com.streamify.sync.v5.planed.CatalogHydrationCoordinator
import com.streamify.sync.v5.planed.ClientMetadataFallbackResolver
import com.streamify.sync.v5.planed.FallbackResolveResult
import com.streamify.sync.v5.planed.InMemorySongCatalogStore
import com.streamify.sync.v5.planed.LocalSongCatalogRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaceholderRepairTest {

    @Test
    fun applyServerCatalogRejectsNullAndSyncedTrackOverwrites() = runBlocking {
        val store = InMemorySongCatalogStore()
        store.upsertMonotonic(
            LocalSongCatalogRecord(
                id = "yt:real1",
                title = "Blinding Lights",
                artistName = "The Weeknd",
                durationSec = 200,
                catalogAuthority = 10,
                catalogVersion = 1,
            ),
        )
        val coordinator = CatalogHydrationCoordinator(
            store = store,
            client = PlaneDCatalogClient(FakeRpcExecutor { _, _ -> error("unused") }),
            nowMs = { 1000L },
        )

        val applied = coordinator.applyServerCatalog(
            mapOf(
                "yt:real1" to CatalogTrackDto(
                    id = "yt:real1",
                    source = "yt",
                    externalId = "real1",
                    title = "Synced Track",
                    artistName = "Unknown Artist",
                    metadataAuthority = 100,
                ),
                "yt:null1" to CatalogTrackDto(
                    id = "yt:null1",
                    source = "yt",
                    externalId = "null1",
                    title = null,
                    artistName = null,
                    metadataAuthority = 100,
                ),
            ),
        )

        assertEquals(0, applied)
        assertEquals("Blinding Lights", store.getById("yt:real1")?.title)
        assertEquals("The Weeknd", store.getById("yt:real1")?.artistName)
        assertEquals(null, store.getById("yt:null1"))
    }

    @Test
    fun repairPendingAndSweepContinuesPastFailedChunk() = runBlocking {
        val store = InMemorySongCatalogStore()
        var chunkCalls = 0
        val client = PlaneDCatalogClient(
            FakeRpcExecutor { rpcName, bodyJson ->
                assertEquals("get_tracks_batch", rpcName)
                chunkCalls++
                val ids = Json.parseToJsonElement(bodyJson).jsonObject["p_track_ids"]!!.jsonArray
                    .map { it.jsonPrimitive.content }
                if (chunkCalls == 1) {
                    FakeRpcResponse(httpStatus = 500, body = """{"message":"transient"}""")
                } else {
                    val firstId = ids.first()
                    FakeRpcResponse(
                        httpStatus = 200,
                        body = """
                        {
                          "status": "OK",
                          "tracks": {
                            "$firstId": {
                              "id": "$firstId",
                              "source": "yt",
                              "external_id": "$firstId",
                              "title": "Recovered Track",
                              "artist_name": "Recovered Artist",
                              "metadata_authority": 100,
                              "catalog_version": 2,
                              "enrichment_status": "enriched"
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                }
            },
        )
        val coordinator = CatalogHydrationCoordinator(store = store, client = client, nowMs = { 5000L })
        for (i in 1..205) {
            coordinator.enqueueMissingId("vid_$i")
        }

        val repaired = coordinator.repairPendingAndSweep(songRepository = null, force = true)
        assertEquals(2, chunkCalls)
        assertEquals(1, repaired)
        assertEquals("Recovered Track", store.getById("vid_201")?.title)
    }

    @Test
    fun hydratePlaylistTracksRoutesYtmAndSaavnAndDrainsBeyond25Tracks() = runBlocking {
        val store = InMemorySongCatalogStore()
        val client = PlaneDCatalogClient(
            executor = FakeRpcExecutor { rpcName, body ->
                when (rpcName) {
                    "get_tracks_batch" -> {
                        val ids = body.substringAfter("\"p_track_ids\":[").substringBefore("]")
                        FakeRpcResponse(
                            httpStatus = 200,
                            body = """{"status":"OK","tracks":{},"missing_ids":[$ids]}""",
                        )
                    }
                    else -> FakeRpcResponse(200, """{"status":"OK","accepted":0}""")
                }
            },
        )
        val ytmFetched = mutableListOf<String>()
        val saavnFetched = mutableListOf<String>()
        val resolver = ClientMetadataFallbackResolver(
            store = store,
            nowMs = { 10_000L },
            pacingDelayMs = 0L,
            maxConcurrency = 4,
            saavnFetcher = { saavnId ->
                saavnFetched.add(saavnId)
                FallbackResolveResult.Resolved(
                    trackId = saavnId,
                    title = "Saavn Song $saavnId",
                    artistName = "Saavn Artist",
                    thumbUrl = "https://img.saavn/$saavnId.jpg",
                )
            },
            fetcher = { videoId ->
                ytmFetched.add(videoId)
                FallbackResolveResult.Resolved(
                    trackId = videoId,
                    title = "YTM Song $videoId",
                    artistName = "YTM Artist",
                    thumbUrl = "https://img.yt/$videoId.jpg",
                )
            },
        )
        val coordinator = CatalogHydrationCoordinator(
            store = store,
            client = client,
            fallbackResolver = resolver,
            nowMs = { 10_000L },
        )

        val ids = (1..30).map { "vid_$it" } + listOf("saavn:9988")
        val hydrated = coordinator.hydratePlaylistTracks(ids, songRepository = null)

        assertEquals(31, hydrated)
        assertEquals(30, ytmFetched.size)
        assertEquals(listOf("9988"), saavnFetched)
        assertEquals("YTM Song vid_30", store.getById("yt:vid_30")?.title)
        assertEquals("Saavn Song 9988", store.getById("saavn:9988")?.title)
    }

    @Test
    fun applyServerCatalogBatchesWritesViaUpsertBatchMonotonic() = runBlocking {
        val batchCalls = mutableListOf<List<String>>()
        val delegate = InMemorySongCatalogStore()
        val recordingStore = object : SongCatalogStore by delegate {
            override suspend fun upsertBatchMonotonic(records: List<LocalSongCatalogRecord>) {
                batchCalls.add(records.map { it.id })
                records.forEach { delegate.upsertMonotonic(it) }
            }
        }
        val client = PlaneDCatalogClient(
            SupabaseRpcExecutor(
                httpClient = HttpClient(MockEngine { respondOk("{}") }),
                rpcTransport = { _, _ ->
                    FakeRpcResponse(
                        httpStatus = 200,
                        body = """
                        {
                          "status": "OK",
                          "tracks": {
                            "yt:vidA": {"id":"yt:vidA","title":"Real A","artist_name":"Artist A","metadata_authority":80,"catalog_version":2},
                            "yt:vidB": {"id":"yt:vidB","title":"Real B","artist_name":"Artist B","metadata_authority":80,"catalog_version":2}
                          },
                          "missing_ids": []
                        }
                        """.trimIndent(),
                    )
                },
            ),
        )
        val coordinator = CatalogHydrationCoordinator(
            store = recordingStore,
            client = client,
            nowMs = { 20_000L },
        )

        val hydrated = coordinator.hydratePlaylistTracks(listOf("vidA", "vidB"), songRepository = null)

        assertEquals(2, hydrated)
        assertEquals(listOf(listOf("yt:vidA", "yt:vidB")), batchCalls)
        assertEquals("Artist A", recordingStore.getById("yt:vidA")?.artistName)
        assertEquals("Real B", recordingStore.getById("yt:vidB")?.title)
    }
}
