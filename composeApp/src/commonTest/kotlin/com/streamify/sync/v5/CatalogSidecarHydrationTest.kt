package com.streamify.sync.v5

import com.maxrave.simpmusic.utils.normalizeArtworkUrl
import com.streamify.supabase.v5.CatalogContributeTrackDto
import com.streamify.supabase.v5.PlaneDCatalogClient
import com.streamify.sync.v5.planed.CatalogHydrationCoordinator
import com.streamify.sync.v5.planed.InMemorySongCatalogStore
import com.streamify.sync.v5.planed.RoomBackedSongCatalogStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogSidecarHydrationTest {
    @Test
    fun parseCatalogSidecarSkipsPlaceholdersAndIndexesByCanonicalAndExternalId() {
        val raw = Json.parseToJsonElement(
            """
            {
              "tracks": {
                "yt:CKamNm4y3OU": {
                  "id": "yt:CKamNm4y3OU",
                  "source": "yt",
                  "external_id": "CKamNm4y3OU",
                  "title": "Tutor",
                  "artist_name": "Cheema Y & Gur Sidhu",
                  "duration_sec": 214,
                  "thumb_url": "http://i.ytimg.com/vi/CKamNm4y3OU/hqdefault.jpg",
                  "metadata_authority": 100,
                  "catalog_version": 2,
                  "enrichment_status": "enriched"
                },
                "yt:stub0000001": {
                  "id": "yt:stub0000001",
                  "source": "yt",
                  "external_id": "stub0000001",
                  "title": "Synced Track",
                  "artist_name": "Unknown Artist"
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = RoomBackedSongCatalogStore.parseCatalogSidecar(raw)
        assertTrue(parsed.containsKey("yt:CKamNm4y3OU"))
        assertTrue(parsed.containsKey("CKamNm4y3OU"))
        assertFalse(parsed.containsKey("yt:stub0000001"))
    }

    @Test
    fun applySidecarCatalogJsonAndContributeResolvedTracksRoundTrip() = runBlocking {
        val rpcCalls = mutableListOf<String>()
        val client = PlaneDCatalogClient(
            FakeRpcExecutor { rpcName, _ ->
                rpcCalls.add(rpcName)
                when (rpcName) {
                    "get_tracks_batch" -> FakeRpcResponse(
                        httpStatus = 200,
                        body = """
                        {
                          "status": "OK",
                          "tracks": {
                            "yt:miss0000001": {
                              "id": "yt:miss0000001",
                              "source": "yt",
                              "external_id": "miss0000001",
                              "title": "Recovered Song",
                              "artist_name": "Recovered Artist",
                              "duration_sec": 185,
                              "thumb_url": "https://yt3.googleusercontent.com/art=w544-h544-l90-rj",
                              "metadata_authority": 100,
                              "catalog_version": 1,
                              "enrichment_status": "enriched"
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    "sync_contribute_catalog_v5" -> FakeRpcResponse(
                        httpStatus = 200,
                        body = """{"status":"OK","accepted":1,"ignored":0,"rate_limited":false}""",
                    )
                    else -> error("Unexpected RPC $rpcName")
                }
            },
        )

        val store = RoomBackedSongCatalogStore(songRepository = null, l1Cache = InMemorySongCatalogStore())
        val coordinator = CatalogHydrationCoordinator(store, client) { 1_000L }

        val sidecar = Json.parseToJsonElement(
            """
            {
              "tracks": {
                "yt:CKamNm4y3OU": {
                  "id": "yt:CKamNm4y3OU",
                  "source": "yt",
                  "external_id": "CKamNm4y3OU",
                  "title": "Tutor",
                  "artist_name": "Cheema Y",
                  "thumb_url": "http://i.ytimg.com/vi/CKamNm4y3OU/hqdefault.jpg"
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        assertEquals(1, coordinator.applySidecarCatalogJson(sidecar))
        val tutor = store.getById("CKamNm4y3OU")
        assertNotNull(tutor)
        assertEquals("Tutor", tutor.title)
        assertEquals("https://i.ytimg.com/vi/CKamNm4y3OU/mqdefault.jpg", tutor.thumbUrl)

        coordinator.enqueueMissingId("miss0000001")
        assertEquals(1, coordinator.repairPendingAndSweep(songRepository = null, force = true))
        assertEquals("Recovered Song", store.getById("miss0000001")?.title)

        val contributed = coordinator.contributeResolvedTracks(
            listOf(
                CatalogContributeTrackDto(
                    trackId = "CKamNm4y3OU",
                    title = "Tutor",
                    artistName = "Cheema Y",
                ),
            ),
        )
        assertEquals(1, contributed)
        assertTrue("get_tracks_batch" in rpcCalls)
        assertTrue("sync_contribute_catalog_v5" in rpcCalls)
    }

    @Test
    fun normalizeArtworkUrlRewritesHqDefaultAndPreservesSquareArt() {
        assertNull(normalizeArtworkUrl("  "))
        assertEquals(
            "https://i.ytimg.com/vi/abc12345678/mqdefault.jpg",
            normalizeArtworkUrl("http://i.ytimg.com/vi/abc12345678/hqdefault.jpg?sqp=-oaymw"),
        )
        assertEquals(
            "https://yt3.googleusercontent.com/xyz=w544-h544-l90-rj",
            normalizeArtworkUrl("https://yt3.googleusercontent.com/xyz=w544-h544-l90-rj"),
        )
    }
}
