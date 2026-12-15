package com.streamify.vault.data.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Blake3Test {
    private fun specInput(length: Int): ByteArray = ByteArray(length) { i -> (i % 251).toByte() }

    @Test
    fun matchesOfficialBlake3TestVectors() {
        val expected =
            mapOf(
                0 to "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
                3 to "e1be4d7a8ab5560aa4199eea339849ba8e293d55ca0a81006726d184519e647f",
                64 to "4eed7141ea4a5cd4b788606bd23f46e212af9cacebacdc7d1f4c6dc7f2511b98",
                1024 to "42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7",
                1025 to "d00278ae47eb27b34faecf67b4fe263f82d5412916c1ffd97c8cb7fb814b8444",
                4096 to "015094013f57a5277b59d8475c0501042c0b642e531b0a1c8f58d2163229e969",
            )
        for ((len, hex) in expected) {
            assertEquals(hex, Blake3.hashHex(specInput(len)), "Mismatch for input_len=$len")
        }
    }

    @Test
    fun streamingHasherMatchesOneShotAcrossArbitrarySplits() {
        val input = specInput(4096)
        val hasher = Blake3.newHasher()
        var pos = 0
        val steps = intArrayOf(1, 7, 63, 64, 65, 999, 1025)
        var stepIdx = 0
        while (pos < input.size) {
            val take = minOf(steps[stepIdx % steps.size], input.size - pos)
            hasher.update(input, pos, take)
            pos += take
            stepIdx++
        }
        assertEquals(Blake3.hashHex(input), hasher.digestHex())
    }

    @Test
    fun recoveryMnemonicRoundTripsAndDetectsTampering() {
        val entropy = ByteArray(32) { (it * 13 + 7).toByte() }
        val phrase = RecoveryMnemonic.encode(entropy)
        val words = phrase.split(" ")
        assertEquals(24, words.size)
        assertContentEquals(entropy, RecoveryMnemonic.decode(phrase))

        // Swap word 0 with a different word from wordlist -> checksum must fail
        val replacement = if (words[0] == "abandon") "ability" else "abandon"
        val tampered = (listOf(replacement) + words.drop(1)).joinToString(" ")
        assertFailsWith<IllegalArgumentException> {
            RecoveryMnemonic.decode(tampered)
        }
    }

    @Test
    fun subtreeFoldingMatchesLinearHashAcrossPowersAndUnalignedTails() {
        // Test power-of-two subtree sizes (e.g. 4 KiB = 4 BLAKE3 chunks, 8 KiB = 8 BLAKE3 chunks)
        // across 2, 3, 4, 5, and 7 subtrees with both exact and unaligned tail sizes.
        val subtreeBytes = 4 * 1024 // 4 BLAKE3 1 KiB chunks
        val chunksPerSubtree = 4L
        val testLengths =
            listOf(
                subtreeBytes + 1,
                subtreeBytes * 2,
                subtreeBytes * 2 + 513,
                subtreeBytes * 3 + 1024,
                subtreeBytes * 5 + 3999,
                subtreeBytes * 7,
            )

        for (totalLen in testLengths) {
            val fullData = specInput(totalLen)
            val expectedHex = Blake3.hashHex(fullData)

            val subtrees = mutableListOf<ByteArray>()
            var offset = 0
            var sliceIdx = 0
            while (offset < totalLen) {
                val end = minOf(offset + subtreeBytes, totalLen)
                val hasher = Blake3.newHasher(startChunkCounter = sliceIdx * chunksPerSubtree)
                hasher.update(fullData, offset, end - offset)
                subtrees += hasher.digestSubtreeCv()
                offset = end
                sliceIdx++
            }

            val foldedHex = Blake3TreeFolder.fold64MiBSubtreesToRootHex(subtrees)
            assertEquals(expectedHex, foldedHex, "Subtree fold mismatch for totalLen=$totalLen")
        }
    }

    @Test
    fun singleChunkSubtreeFolderReturnsRootDigestDirectly() {
        val data = specInput(12_345)
        val expectedHex = Blake3.hashHex(data)
        val hasher = Blake3.newHasher(startChunkCounter = 0L)
        hasher.update(data)
        val folded = Blake3TreeFolder.fold64MiBSubtreesToRootHex(listOf(hasher.digest()))
        assertEquals(expectedHex, folded)
    }
}