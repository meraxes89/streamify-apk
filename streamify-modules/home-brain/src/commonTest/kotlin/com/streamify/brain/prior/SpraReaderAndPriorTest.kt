package com.streamify.brain.prior

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.candidate.HarvestedPool
import com.streamify.brain.candidate.ResolveAndVetoKernel
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.testCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpraReaderAndPriorTest {
    private fun writeLe16(
        buf: ByteArray,
        off: Int,
        v: Int,
    ) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeLe32(
        buf: ByteArray,
        off: Int,
        v: Int,
    ) {
        for (i in 0 until 4) buf[off + i] = ((v ushr (i * 8)) and 0xFF).toByte()
    }

    private fun writeLe64(
        buf: ByteArray,
        off: Int,
        v: Long,
    ) {
        for (i in 0 until 8) buf[off + i] = ((v ushr (i * 8)) and 0xFFL).toByte()
    }

    private fun buildTestSpra(priorVersion: Long = 7L): ByteArray {
        val aliases =
            listOf(
                "aurora" to 0,
                "low" to 1,
            ).map { (name, idx) -> SipHash24.hash64Utf8(name) to idx }.sortedBy { it.first }

        val artistCount = 2
        val aliasCount = aliases.size
        val genreCount = 2
        val edgeCount = 1

        val totalSize =
            64 + aliasCount * 8 + aliasCount * 4 + artistCount + artistCount * 2 +
                (genreCount + 1) * 4 + edgeCount * 2 + edgeCount
        val bytes = ByteArray(totalSize)
        bytes[0] = 'S'.code.toByte()
        bytes[1] = 'P'.code.toByte()
        bytes[2] = 'R'.code.toByte()
        bytes[3] = 'A'.code.toByte()
        writeLe16(bytes, 4, 1)
        writeLe16(bytes, 6, 0)
        writeLe64(bytes, 8, priorVersion)
        writeLe32(bytes, 16, artistCount)
        writeLe32(bytes, 20, aliasCount)
        writeLe32(bytes, 24, genreCount)
        writeLe32(bytes, 28, edgeCount)

        var pos = 64
        for ((h, _) in aliases) {
            writeLe64(bytes, pos, h)
            pos += 8
        }
        for ((_, idx) in aliases) {
            writeLe32(bytes, pos, idx)
            pos += 4
        }
        // artistConfBits: 0 -> high confidence, 1 -> ambiguous
        bytes[pos++] = PublicPriorAsset.FLAG_HIGH_CONFIDENCE.toByte()
        bytes[pos++] = PublicPriorAsset.FLAG_AMBIGUOUS_NAME.toByte()
        // artistPrimaryGenre
        writeLe16(bytes, pos, 0)
        pos += 2
        writeLe16(bytes, pos, 1)
        pos += 2
        // genreRowOffsets: [0, 1, 1]
        writeLe32(bytes, pos, 0)
        pos += 4
        writeLe32(bytes, pos, 1)
        pos += 4
        writeLe32(bytes, pos, 1)
        pos += 4
        // edgeTargetGenre = [1], edgeWeightQ8 = [204] (~0.8f)
        writeLe16(bytes, pos, 1)
        pos += 2
        bytes[pos] = 204.toByte()
        return bytes
    }

    @Test
    fun g4_parsesSpraV1AndRespectsRamBudgetAndRejectsCorruptBytes() {
        val raw = buildTestSpra(priorVersion = 42L)
        val asset = SpraReader.parse(raw)
        assertNotNull(asset)
        assertEquals(42L, asset.priorVersion)
        assertTrue(asset.estimatedRamBytes() <= PublicPriorAsset.MAX_RAM_BUDGET_BYTES)

        val low = asset.lookupArtist("low")
        assertNotNull(low)
        assertTrue(low.isAmbiguous)
        assertEquals(1, low.primaryGenreIdx)

        val aurora = asset.lookupArtist("aurora")
        assertNotNull(aurora)
        assertTrue(aurora.isHighConfidence)
        assertEquals(0, aurora.primaryGenreIdx)

        assertTrue(asset.genreSimilarity(0, 1) > 0.79f)
        assertEquals(0.0f, asset.genreSimilarity(1, 0))

        // Corrupt magic header -> returns null
        val corrupt = raw.copyOf()
        corrupt[0] = 'X'.code.toByte()
        assertNull(SpraReader.parse(corrupt))
    }

    @Test
    fun spraAmbiguousFlagBlocksBareNameVetoCollision() {
        val asset = SpraReader.parse(buildTestSpra())
        assertNotNull(asset)

        val kernel = ResolveAndVetoKernel(DefaultIdentityResolver())
        val taste =
            TasteSnapshot(
                vetoedArtists = setOf(ArtistId("UC_band_low")),
                vetoedArtistLabels = mapOf(ArtistId("UC_band_low") to "Low"),
                artistGenres = mapOf(ArtistId("UC_band_low") to listOf(GenreId("slowcore"))),
            )
        val unrelated =
            testCandidate(
                id = "t_unrelated",
                artistId = "UC_other_99",
                origin = OriginTag.RELATED_ARTIST_TOP,
            ).copy(artistNames = listOf("Low"), genres = listOf(GenreId("pop")))

        val filtered =
            kernel.resolveAndFilterTracks(
                pool =
                    HarvestedPool(
                        candidates = listOf(unrelated),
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
                nowEpochMs = 1_000L,
                fatiguePolicy = HomeBrainConfig().fatigue,
                priorAsset = asset,
            )
        assertEquals(listOf(TrackKey("t_unrelated")), filtered.map { it.primary.trackKey })
    }
}