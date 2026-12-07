package com.streamify.brain.prior

/**
 * Pure-Kotlin SipHash-2-4 (64-bit) + little-endian binary reader for `SPRA v1` public prior assets.
 */
internal object SipHash24 {
    // Fixed public domain-separation keys matching tools/prior-builder/build_spra.py
    private const val K0 = 0x535052415F323032L // "SPRA_202"
    private const val K1 = 0x365F5052494F5221L // "6_PRIOR!"

    fun hash64Utf8(text: String): Long = hash64(text.encodeToByteArray())

    fun hash64(
        data: ByteArray,
        k0: Long = K0,
        k1: Long = K1,
    ): Long {
        var v0 = 0x736f6d6570736575L xor k0
        var v1 = 0x646f72616e646f6dL xor k1
        var v2 = 0x6c7967656e657261L xor k0
        var v3 = 0x7465646279746573L xor k1

        val blocks = data.size / 8
        for (i in 0 until blocks) {
            val m = readLeLong(data, i * 8)
            v3 = v3 xor m
            repeat(2) {
                v0 += v1
                v1 = v1.rotateLeft(13)
                v1 = v1 xor v0
                v0 = v0.rotateLeft(32)
                v2 += v3
                v3 = v3.rotateLeft(16)
                v3 = v3 xor v2
                v0 += v3
                v3 = v3.rotateLeft(21)
                v3 = v3 xor v0
                v2 += v1
                v1 = v1.rotateLeft(17)
                v1 = v1 xor v2
                v2 = v2.rotateLeft(32)
            }
            v0 = v0 xor m
        }

        var b = (data.size.toLong() and 0xFFL) shl 56
        val tailStart = blocks * 8
        for (i in tailStart until data.size) {
            b = b or ((data[i].toLong() and 0xFFL) shl ((i - tailStart) * 8))
        }

        v3 = v3 xor b
        repeat(2) {
            v0 += v1
            v1 = v1.rotateLeft(13)
            v1 = v1 xor v0
            v0 = v0.rotateLeft(32)
            v2 += v3
            v3 = v3.rotateLeft(16)
            v3 = v3 xor v2
            v0 += v3
            v3 = v3.rotateLeft(21)
            v3 = v3 xor v0
            v2 += v1
            v1 = v1.rotateLeft(17)
            v1 = v1 xor v2
            v2 = v2.rotateLeft(32)
        }
        v0 = v0 xor b
        v2 = v2 xor 0xFFL
        repeat(4) {
            v0 += v1
            v1 = v1.rotateLeft(13)
            v1 = v1 xor v0
            v0 = v0.rotateLeft(32)
            v2 += v3
            v3 = v3.rotateLeft(16)
            v3 = v3 xor v2
            v0 += v3
            v3 = v3.rotateLeft(21)
            v3 = v3 xor v0
            v2 += v1
            v1 = v1.rotateLeft(17)
            v1 = v1 xor v2
            v2 = v2.rotateLeft(32)
        }
        return v0 xor v1 xor v2 xor v3
    }

    private fun readLeLong(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = r or ((bytes[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return r
    }
}

object SpraReader {
    private const val HEADER_SIZE = 64
    private const val FORMAT_VERSION = 1

    fun parse(bytes: ByteArray): PublicPriorAsset? {
        if (bytes.size < HEADER_SIZE) return null
        if (
            bytes[0] != 'S'.code.toByte() ||
            bytes[1] != 'P'.code.toByte() ||
            bytes[2] != 'R'.code.toByte() ||
            bytes[3] != 'A'.code.toByte()
        ) {
            return null
        }
        val version = readU16(bytes, 4)
        if (version != FORMAT_VERSION) return null
        val flags = readU16(bytes, 6)
        val priorVersion = readI64(bytes, 8)
        val artistCount = readI32(bytes, 16)
        val aliasCount = readI32(bytes, 20)
        val genreCount = readI32(bytes, 24)
        val edgeCount = readI32(bytes, 28)
        if (artistCount < 0 || aliasCount < 0 || genreCount < 0 || edgeCount < 0) return null
        if (genreCount > 65_535 || artistCount > 500_000 || aliasCount > 1_000_000 || edgeCount > 1_000_000) {
            return null
        }

        val sha256 = bytes.copyOfRange(32, 64)

        val hasMusic = (flags and PublicPriorAsset.FLAG_HAS_MUSIC_PROTOTYPES) != 0
        val expectedBytes =
            HEADER_SIZE.toLong() +
                aliasCount.toLong() * 8L +
                aliasCount.toLong() * 4L +
                artistCount.toLong() +
                artistCount.toLong() * 2L +
                (genreCount.toLong() + 1L) * 4L +
                edgeCount.toLong() * 2L +
                edgeCount.toLong() +
                if (hasMusic) genreCount.toLong() * 5L else 0L

        if (expectedBytes > PublicPriorAsset.MAX_RAM_BUDGET_BYTES) return null
        if (bytes.size.toLong() != expectedBytes) return null

        var pos = HEADER_SIZE
        val aliasHash64 =
            LongArray(aliasCount) {
                val v = readI64(bytes, pos)
                pos += 8
                v
            }
        for (i in 1 until aliasCount) {
            if (aliasHash64[i] < aliasHash64[i - 1]) return null
        }

        val canonicalIdIdx =
            IntArray(aliasCount) {
                val v = readI32(bytes, pos)
                pos += 4
                if (v !in 0 until artistCount) return null
                v
            }
        val artistConfBits = bytes.copyOfRange(pos, pos + artistCount)
        pos += artistCount

        val artistPrimaryGenre =
            ShortArray(artistCount) {
                val v = readI16(bytes, pos)
                pos += 2
                val g = v.toInt()
                if (g != -1 && g !in 0 until genreCount) return null
                v
            }

        val genreRowOffsets =
            IntArray(genreCount + 1) {
                val v = readI32(bytes, pos)
                pos += 4
                if (v < 0 || v > edgeCount) return null
                v
            }
        if (genreRowOffsets.firstOrNull() != 0 || genreRowOffsets.lastOrNull() != edgeCount) return null
        for (i in 1 until genreRowOffsets.size) {
            if (genreRowOffsets[i] < genreRowOffsets[i - 1]) return null
        }

        val edgeTargetGenre =
            ShortArray(edgeCount) {
                val v = readI16(bytes, pos)
                pos += 2
                if (v.toInt() !in 0 until genreCount) return null
                v
            }
        val edgeWeightQ8 = bytes.copyOfRange(pos, pos + edgeCount)
        pos += edgeCount

        val genreMusicQ8 =
            if (hasMusic) {
                bytes.copyOfRange(pos, pos + genreCount * 5)
            } else {
                ByteArray(0)
            }

        val asset =
            PublicPriorAsset(
                priorVersion = priorVersion,
                flags = flags,
                artistCount = artistCount,
                aliasCount = aliasCount,
                genreCount = genreCount,
                edgeCount = edgeCount,
                payloadSha256 = sha256,
                aliasHash64 = aliasHash64,
                canonicalIdIdx = canonicalIdIdx,
                artistConfBits = artistConfBits,
                artistPrimaryGenre = artistPrimaryGenre,
                genreRowOffsets = genreRowOffsets,
                edgeTargetGenre = edgeTargetGenre,
                edgeWeightQ8 = edgeWeightQ8,
                genreMusicQ8 = genreMusicQ8,
            )
        return if (asset.estimatedRamBytes() <= PublicPriorAsset.MAX_RAM_BUDGET_BYTES) asset else null
    }

    private fun readU16(
        b: ByteArray,
        o: Int,
    ): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun readI16(
        b: ByteArray,
        o: Int,
    ): Short = ((b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)).toShort()

    private fun readI32(
        b: ByteArray,
        o: Int,
    ): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readI64(
        b: ByteArray,
        o: Int,
    ): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = r or ((b[o + i].toLong() and 0xFFL) shl (i * 8))
        }
        return r
    }
}