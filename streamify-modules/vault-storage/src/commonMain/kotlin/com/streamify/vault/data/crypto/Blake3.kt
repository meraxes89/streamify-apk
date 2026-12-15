package com.streamify.vault.data.crypto

/**
 * Streaming pure-Kotlin BLAKE3 implementation (256-bit digest) verified against
 * official BLAKE3 test vectors. Keeps < 2 KiB of state for arbitrarily large
 * single-pass chunk and Merkle-root hashing.
 */
object Blake3 {
    internal val IV =
        intArrayOf(
            0x6A09E667,
            0xBB67AE85.toInt(),
            0x3C6EF372,
            0xA54FF53A.toInt(),
            0x510E527F,
            0x9B05688C.toInt(),
            0x1F83D9AB,
            0x5BE0CD19,
        )

    internal val MSG_PERMUTATION = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)

    internal const val BLOCK_LEN = 64
    internal const val CHUNK_LEN = 1024
    internal const val OUT_LEN = 32

    internal const val CHUNK_START = 1 shl 0
    internal const val CHUNK_END = 1 shl 1
    internal const val PARENT = 1 shl 2
    internal const val ROOT = 1 shl 3

    fun newHasher(): Blake3Hasher = Blake3Hasher()

    fun hash(input: ByteArray): ByteArray {
        val hasher = Blake3Hasher()
        hasher.update(input, 0, input.size)
        return hasher.digest()
    }

    fun hashHex(input: ByteArray): String = hash(input).toHexStringLower()

    internal fun compress(
        chainingValue: IntArray,
        blockBytes: ByteArray,
        blockOffset: Int,
        counter: Long,
        blockLen: Int,
        flags: Int,
    ): IntArray {
        val m = IntArray(16)
        for (i in 0 until 16) {
            val o = blockOffset + i * 4
            m[i] = (blockBytes[o].toInt() and 0xFF) or
                ((blockBytes[o + 1].toInt() and 0xFF) shl 8) or
                ((blockBytes[o + 2].toInt() and 0xFF) shl 16) or
                ((blockBytes[o + 3].toInt() and 0xFF) shl 24)
        }

        val state =
            intArrayOf(
                chainingValue[0],
                chainingValue[1],
                chainingValue[2],
                chainingValue[3],
                chainingValue[4],
                chainingValue[5],
                chainingValue[6],
                chainingValue[7],
                IV[0],
                IV[1],
                IV[2],
                IV[3],
                counter.toInt(),
                (counter ushr 32).toInt(),
                blockLen,
                flags,
            )

        val permuted = IntArray(16)
        for (round in 0 until 7) {
            g(state, 0, 4, 8, 12, m[0], m[1])
            g(state, 1, 5, 9, 13, m[2], m[3])
            g(state, 2, 6, 10, 14, m[4], m[5])
            g(state, 3, 7, 11, 15, m[6], m[7])
            g(state, 0, 5, 10, 15, m[8], m[9])
            g(state, 1, 6, 11, 12, m[10], m[11])
            g(state, 2, 7, 8, 13, m[12], m[13])
            g(state, 3, 4, 9, 14, m[14], m[15])

            if (round < 6) {
                for (i in 0 until 16) {
                    permuted[i] = m[MSG_PERMUTATION[i]]
                }
                permuted.copyInto(m)
            }
        }

        for (i in 0 until 8) {
            state[i] = state[i] xor state[i + 8]
            state[i + 8] = state[i + 8] xor chainingValue[i]
        }
        return state
    }

    private fun g(
        state: IntArray,
        a: Int,
        b: Int,
        c: Int,
        d: Int,
        mx: Int,
        my: Int,
    ) {
        state[a] = state[a] + state[b] + mx
        state[d] = (state[d] xor state[a]).rotateRight(16)
        state[c] = state[c] + state[d]
        state[b] = (state[b] xor state[c]).rotateRight(12)
        state[a] = state[a] + state[b] + my
        state[d] = (state[d] xor state[a]).rotateRight(8)
        state[c] = state[c] + state[d]
        state[b] = (state[b] xor state[c]).rotateRight(7)
    }

    internal fun wordsToBytes(
        words: IntArray,
        wordCount: Int = 8,
    ): ByteArray {
        val out = ByteArray(wordCount * 4)
        for (i in 0 until wordCount) {
            val w = words[i]
            out[i * 4] = (w and 0xFF).toByte()
            out[i * 4 + 1] = ((w ushr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((w ushr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((w ushr 24) and 0xFF).toByte()
        }
        return out
    }
}

class Blake3Hasher {
    private var chunkState = ChunkState(Blake3.IV.copyOf(), 0L)
    private val cvStack = ArrayDeque<IntArray>(54)

    fun update(
        input: ByteArray,
        offset: Int = 0,
        length: Int = input.size - offset,
    ) {
        var pos = offset
        var remaining = length
        while (remaining > 0) {
            if (chunkState.len() == Blake3.CHUNK_LEN) {
                val chunkCv = chunkState.output().chainingValue()
                val totalChunks = chunkState.chunkCounter + 1L
                addChunkChainingValue(chunkCv, totalChunks)
                chunkState = ChunkState(Blake3.IV.copyOf(), totalChunks)
            }
            val want = Blake3.CHUNK_LEN - chunkState.len()
            val take = minOf(want, remaining)
            chunkState.update(input, pos, take)
            pos += take
            remaining -= take
        }
    }

    fun digest(): ByteArray {
        var output = chunkState.output()
        var parentNodesRemaining = cvStack.size
        while (parentNodesRemaining > 0) {
            parentNodesRemaining--
            output = parentOutput(cvStack[parentNodesRemaining], output.chainingValue())
        }
        return output.rootOutputBytes()
    }

    fun digestHex(): String = digest().toHexStringLower()

    private fun addChunkChainingValue(
        newCv: IntArray,
        totalChunksArg: Long,
    ) {
        var cv = newCv
        var totalChunks = totalChunksArg
        while ((totalChunks and 1L) == 0L) {
            cv = parentOutput(cvStack.removeLast(), cv).chainingValue()
            totalChunks = totalChunks ushr 1
        }
        cvStack.addLast(cv)
    }

    private fun parentOutput(
        leftCv: IntArray,
        rightCv: IntArray,
    ): Output {
        val block = ByteArray(Blake3.BLOCK_LEN)
        Blake3.wordsToBytes(leftCv, 8).copyInto(block, 0)
        Blake3.wordsToBytes(rightCv, 8).copyInto(block, 32)
        return Output(
            inputChainingValue = Blake3.IV,
            blockBytes = block,
            counter = 0L,
            blockLen = Blake3.BLOCK_LEN,
            flags = Blake3.PARENT,
        )
    }

    private class ChunkState(
        private var chainingValue: IntArray,
        val chunkCounter: Long,
    ) {
        private val block = ByteArray(Blake3.BLOCK_LEN)
        private var blockLen = 0
        private var blocksCompressed = 0

        fun len(): Int = Blake3.BLOCK_LEN * blocksCompressed + blockLen

        private fun startFlag(): Int = if (blocksCompressed == 0) Blake3.CHUNK_START else 0

        fun update(
            input: ByteArray,
            offset: Int,
            length: Int,
        ) {
            var pos = offset
            var remaining = length
            while (remaining > 0) {
                if (blockLen == Blake3.BLOCK_LEN) {
                    val out =
                        Blake3.compress(
                            chainingValue = chainingValue,
                            blockBytes = block,
                            blockOffset = 0,
                            counter = chunkCounter,
                            blockLen = Blake3.BLOCK_LEN,
                            flags = startFlag(),
                        )
                    chainingValue = out.copyOf(8)
                    blocksCompressed++
                    block.fill(0)
                    blockLen = 0
                }
                val want = Blake3.BLOCK_LEN - blockLen
                val take = minOf(want, remaining)
                input.copyInto(block, destinationOffset = blockLen, startIndex = pos, endIndex = pos + take)
                blockLen += take
                pos += take
                remaining -= take
            }
        }

        fun output(): Output =
            Output(
                inputChainingValue = chainingValue,
                blockBytes = block.copyOf(),
                counter = chunkCounter,
                blockLen = blockLen,
                flags = startFlag() or Blake3.CHUNK_END,
            )
    }

    private class Output(
        private val inputChainingValue: IntArray,
        private val blockBytes: ByteArray,
        private val counter: Long,
        private val blockLen: Int,
        private val flags: Int,
    ) {
        fun chainingValue(): IntArray = Blake3.compress(inputChainingValue, blockBytes, 0, counter, blockLen, flags).copyOf(8)

        fun rootOutputBytes(): ByteArray {
            val words = Blake3.compress(inputChainingValue, blockBytes, 0, 0L, blockLen, flags or Blake3.ROOT)
            return Blake3.wordsToBytes(words, 8)
        }
    }
}

internal fun ByteArray.toHexStringLower(): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = hexChars[v ushr 4]
        out[i * 2 + 1] = hexChars[v and 0x0F]
    }
    return out.concatToString()
}