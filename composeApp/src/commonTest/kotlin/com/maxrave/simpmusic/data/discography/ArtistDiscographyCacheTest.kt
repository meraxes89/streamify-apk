package com.maxrave.simpmusic.data.discography

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ArtistDiscographyCacheTest {
    private class InMemoryWriter : BrainSegmentWriter {
        private val snapshots = HashMap<String, String>()

        override suspend fun appendLine(
            segment: String,
            line: String,
        ): Long = 0L

        override suspend fun writeSnapshot(
            segment: String,
            json: String,
        ) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = emptyList()

        override suspend fun clearSegment(segment: String) {
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) = Unit
    }

    @Test
    fun respectsTtlAndLruCapOf64Artists() =
        runTest {
            var now = 1_000_000L
            val cache = ArtistDiscographyCache(InMemoryWriter(), clockMs = { now })

            for (i in 1..65) {
                cache.save(
                    CachedArtistDiscography(
                        channelId = "UC_$i",
                        artistName = "Artist $i",
                        updatedAtMs = now,
                        headReleaseIds = listOf("ALB_$i"),
                        isComplete = true,
                    ),
                )
                now += 10L
            }

            // Oldest artist UC_1 was evicted when UC_65 was inserted
            assertNull(cache.readIfValid("UC_1"))
            val kept = cache.readIfValid("UC_2")
            assertNotNull(kept)
            assertEquals("Artist 2", kept.artistName)

            // Advance beyond 72h TTL
            now += ArtistDiscographyCache.TTL_MS + 1L
            assertNull(cache.readIfValid("UC_2"))
        }
}