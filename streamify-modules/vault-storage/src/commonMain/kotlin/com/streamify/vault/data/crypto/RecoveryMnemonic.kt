package com.streamify.vault.data.crypto

/**
 * Encodes and decodes 32-byte (256-bit) secrets as 24-word recovery mnemonics
 * using the canonical 2048-word dictionary and an 8-bit BLAKE3 checksum.
 */
object RecoveryMnemonic {
    private val wordToIndex: Map<String, Int> by lazy {
        RecoveryWordlist.words.withIndex().associate { (idx, word) -> word to idx }
    }

    fun encode(entropy32: ByteArray): String {
        require(entropy32.size == 32) { "Recovery key entropy must be 32 bytes" }
        val checksum = Blake3.hash(entropy32)[0]
        val bits = ByteArray(33)
        entropy32.copyInto(bits, 0)
        bits[32] = checksum

        val words = ArrayList<String>(24)
        for (wordIdx in 0 until 24) {
            var value = 0
            for (bitOffset in 0 until 11) {
                val bitPos = wordIdx * 11 + bitOffset
                val byteVal = bits[bitPos / 8].toInt() and 0xFF
                val bit = (byteVal ushr (7 - (bitPos % 8))) and 1
                value = (value shl 1) or bit
            }
            words += RecoveryWordlist.words[value]
        }
        return words.joinToString(" ")
    }

    fun decode(phrase: String): ByteArray {
        val tokens =
            phrase
                .trim()
                .lowercase()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        require(tokens.size == 24) { "Recovery key must contain exactly 24 words" }

        val bits = ByteArray(33)
        for ((wordIdx, token) in tokens.withIndex()) {
            val index = wordToIndex[token] ?: throw IllegalArgumentException("Unknown recovery word: $token")
            for (bitOffset in 0 until 11) {
                val bitPos = wordIdx * 11 + bitOffset
                val bit = (index ushr (10 - bitOffset)) and 1
                if (bit == 1) {
                    bits[bitPos / 8] = (bits[bitPos / 8].toInt() or (1 shl (7 - (bitPos % 8)))).toByte()
                }
            }
        }

        val entropy = bits.copyOfRange(0, 32)
        val expectedChecksum = Blake3.hash(entropy)[0]
        require(bits[32] == expectedChecksum) { "Recovery key checksum mismatch" }
        return entropy
    }
}