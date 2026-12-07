package com.streamify.brain.prior

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MusicFactorTableTest {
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

    @Test
    fun parsesSection3MusicPrototypesAndEnforcesShadowGate() {
        val genreCount = 2
        // 64B header + (genreCount+1)*4 rowOffsets + genreCount*5 musicQ8
        val total = 64 + (genreCount + 1) * 4 + genreCount * 5
        val bytes = ByteArray(total)
        bytes[0] = 'S'.code.toByte()
        bytes[1] = 'P'.code.toByte()
        bytes[2] = 'R'.code.toByte()
        bytes[3] = 'A'.code.toByte()
        writeLe16(bytes, 4, 1)
        writeLe16(bytes, 6, PublicPriorAsset.FLAG_HAS_MUSIC_PROTOTYPES)
        writeLe64(bytes, 8, 9L)
        writeLe32(bytes, 16, 0)
        writeLe32(bytes, 20, 0)
        writeLe32(bytes, 24, genreCount)
        writeLe32(bytes, 28, 0)

        val musicOffset = 64 + (genreCount + 1) * 4
        // Genre 0: Mellow
        bytes[musicOffset + 0] = 230.toByte()
        bytes[musicOffset + 1] = 100.toByte()
        // Genre 1: Mellow-adjacent
        bytes[musicOffset + 5] = 220.toByte()
        bytes[musicOffset + 6] = 110.toByte()

        val asset = SpraReader.parse(bytes)
        assertNotNull(asset)
        assertNotNull(asset.musicPrototype(0))
        assertNotNull(asset.musicPrototype(1))

        // Strictly 0.0 when psychologyWeight == 0.0 (shadow gate)
        assertEquals(0.0, MusicFactorTable.shadowGenreSimilarity(asset, 0, 1, psychologyWeight = 0.0), 1e-6)
        assertTrue(MusicFactorTable.shadowGenreSimilarity(asset, 0, 1, psychologyWeight = 0.25) > 0.9)
    }
}