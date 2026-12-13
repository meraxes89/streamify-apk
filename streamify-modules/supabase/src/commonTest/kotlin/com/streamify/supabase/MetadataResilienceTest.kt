package com.streamify.supabase

import com.streamify.supabase.v5.PlaneDCatalogClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.SupabaseRpcExecutor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetadataResilienceTest {

    @Test
    fun sanitizerRejectsPlaceholdersAndPreservesRealMetadata() {
        assertTrue(MetadataSanitizer.isPlaceholderTitle(null))
        assertTrue(MetadataSanitizer.isPlaceholderTitle("  Synced Track "))
        assertTrue(MetadataSanitizer.isPlaceholderTitle("Unknown Track"))
        assertTrue(MetadataSanitizer.isPlaceholderArtist("Unknown Artist"))
        assertFalse(MetadataSanitizer.isPlaceholderTitle("Midnight City"))
        assertFalse(MetadataSanitizer.isPlaceholderArtist("M83"))

        assertNull(MetadataSanitizer.cleanTitleOrNull("Synced Track"))
        assertEquals("Midnight City", MetadataSanitizer.cleanTitleOrNull("  Midnight City  "))
        assertNull(MetadataSanitizer.cleanArtistOrNull("Unknown Artist"))
        assertEquals("M83", MetadataSanitizer.cleanArtistOrNull(" M83 "))
    }

    @Test
    fun getTracksBatchIsolatesPoisonRowsAndNullTitles() = runBlocking {
        val payload = Json.parseToJsonElement(
            """
            {
              "status": "OK",
              "tracks": {
                "yt:good1": {
                  "id": "yt:good1",
                  "source": "yt",
                  "external_id": "good1",
                  "title": "Real Song",
                  "artist_name": "Real Artist",
                  "metadata_authority": 100
                },
                "yt:nulltitle": {
                  "id": "yt:nulltitle",
                  "source": "yt",
                  "external_id": "nulltitle",
                  "title": null,
                  "artist_name": null
                },
                "yt:placeholder": {
                  "id": "yt:placeholder",
                  "source": "yt",
                  "external_id": "placeholder",
                  "title": "Synced Track",
                  "artist_name": "Unknown Artist"
                },
                "yt:malformed": {
                  "id": 12345,
                  "source": ["bad"]
                }
              },
              "missing_ids": []
            }
            """.trimIndent(),
        ).jsonObject

        val executor = object : SupabaseRpcExecutor() {
            override suspend fun <T> invoke(
                rpcName: String,
                bodyJson: String,
                deviceId: String?,
                decode: (kotlinx.serialization.json.JsonObject) -> T,
            ): RpcResult<T> = RpcResult.Ok(decode(payload))
        }
        val client = PlaneDCatalogClient(executor)
        val res = client.getTracksBatch(listOf("yt:good1", "yt:nulltitle", "yt:placeholder", "yt:malformed"))
        assertTrue(res is RpcResult.Ok)
        assertEquals(setOf("yt:good1"), res.data.tracks.keys)
        assertEquals("Real Song", res.data.tracks["yt:good1"]?.title)
        assertTrue(res.data.missingIds.containsAll(listOf("yt:nulltitle", "yt:placeholder", "yt:malformed")))
    }

    @Test
    fun buildLikedTrackSyncOpOmitsPlaceholderMeta() {
        val op = SupabaseLibrarySync.buildLikedTrackSyncOp(
            track = CloudTrack(
                id = "vid123",
                title = "Synced Track",
                artist = "Unknown Artist",
            ),
            hlc = 100L,
        )
        val data = op["data"]!!.jsonObject
        assertFalse("meta" in data)
        assertFalse("catalog" in data)

        val validOp = SupabaseLibrarySync.buildLikedTrackSyncOp(
            track = CloudTrack(
                id = "vid456",
                title = "Actual Title",
                artist = "Actual Artist",
            ),
            hlc = 101L,
        )
        val validData = validOp["data"]!!.jsonObject
        assertTrue("meta" in validData)
        assertTrue("catalog" in validData)
        assertEquals("Actual Title", validData["catalog"]!!.jsonObject["title"]?.toString()?.trim('"'))
    }

    @Test
    fun buildLibraryTrackSyncOpAttachesSanitizedHintsAndOmitsPlaceholders() {
        val placeholderOp = SupabaseLibrarySync.buildLibraryTrackSyncOp(
            track = CloudTrack(id = "lib1", title = "Synced Track", artist = "Unknown Artist"),
            hlc = 200L,
        )
        assertFalse("meta" in placeholderOp["data"]!!.jsonObject)
        assertFalse("catalog" in placeholderOp["data"]!!.jsonObject)

        val validOp = SupabaseLibrarySync.buildLibraryTrackSyncOp(
            track = CloudTrack(id = "lib2", title = "Starboy", artist = "The Weeknd"),
            hlc = 201L,
        )
        val validData = validOp["data"]!!.jsonObject
        assertTrue("meta" in validData)
        assertTrue("catalog" in validData)
        assertEquals("Starboy", validData["catalog"]!!.jsonObject["title"]?.toString()?.trim('"'))
    }
}
