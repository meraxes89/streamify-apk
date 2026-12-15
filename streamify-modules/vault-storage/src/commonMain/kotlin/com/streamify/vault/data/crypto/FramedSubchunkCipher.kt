package com.streamify.vault.data.crypto

import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.CryptoEnginePort
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import okio.BufferedSink
import okio.BufferedSource

data class ChunkCryptoSummary(
    val plainSize: Int,
    val storedSize: Int,
    val plainBlake3Hex: String,
    val subframeCount: Int,
)

/**
 * Sequential 1 MiB sub-frame XChaCha20-Poly1305 AEAD cipher (crypto_version = 1).
 *
 * - Keeps memory <= 2 MiB while streaming 64 MiB chunks.
 * - Deterministic 24B nonce = BLAKE3(file_id(16B) || version(4B) || chunk_idx(4B) || subframe_idx(2B))[0..24].
 * - 27B AAD binds (file_id || version || chunk_idx || subframe_idx || is_eof_frame).
 * - `is_eof_frame` is 0x01 ONLY on the final sub-frame of the final chunk of the file,
 *   making silent trailing-frame or trailing-chunk truncation mathematically impossible.
 */
class FramedSubchunkCipher(
    private val crypto: CryptoEnginePort,
) {
    fun buildAad(
        fileIdBytes16: ByteArray,
        version: Int,
        chunkIndex: Int,
        subframeIndex: Int,
        isEofFrame: Boolean,
    ): ByteArray {
        require(fileIdBytes16.size == VaultCryptoConstants.FILE_ID_BYTES) { "fileIdBytes must be 16 bytes" }
        require(subframeIndex in 0..0xFFFF) { "subframeIndex out of 16-bit bounds" }
        val aad = ByteArray(VaultCryptoConstants.AAD_BYTES)
        fileIdBytes16.copyInto(aad, 0)
        writeIntBE(aad, 16, version)
        writeIntBE(aad, 20, chunkIndex)
        aad[24] = ((subframeIndex ushr 8) and 0xFF).toByte()
        aad[25] = (subframeIndex and 0xFF).toByte()
        aad[26] = if (isEofFrame) 0x01 else 0x00
        return aad
    }

    fun deriveNonce(aad27: ByteArray): ByteArray {
        val prefix = aad27.copyOfRange(0, 26)
        return crypto.blake3(prefix).copyOfRange(0, VaultCryptoConstants.NONCE_BYTES)
    }

    suspend fun encryptChunkStream(
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileChunks: Int,
        dek: ByteArray,
        plainSource: BufferedSource,
        cipherSink: BufferedSink,
        fileHasher: Blake3Hasher? = null,
    ): ChunkCryptoSummary {
        crypto.ensureInitialized()
        val fileIdBytes = parseUuid16(fileId)
        val isLastFileChunk = chunkIndex == totalFileChunks - 1
        val chunkHasher = Blake3.newHasher()

        val maxSubframes = VaultCryptoConstants.CHUNK_SIZE_BYTES / VaultCryptoConstants.SUBFRAME_PLAIN_BYTES
        var currBuf = ByteArray(VaultCryptoConstants.SUBFRAME_PLAIN_BYTES)
        var nextBuf = ByteArray(VaultCryptoConstants.SUBFRAME_PLAIN_BYTES)
        var totalPlain = 0
        var totalStored = 0
        var subframeIdx = 0

        // Handle 0-byte empty file cleanly as 1 empty AEAD frame with isEofFrame = true
        val firstRead = readUpTo(plainSource, currBuf, currBuf.size)
        if (firstRead == 0 && totalFileChunks == 1) {
            val aad = buildAad(fileIdBytes, version, chunkIndex, 0, isEofFrame = true)
            val nonce = deriveNonce(aad)
            val cipher = crypto.aeadEncrypt(ByteArray(0), aad, nonce, dek)
            cipherSink.write(cipher)
            return ChunkCryptoSummary(
                plainSize = 0,
                storedSize = cipher.size,
                plainBlake3Hex = chunkHasher.digestHex(),
                subframeCount = 1,
            )
        }

        var currentLen = firstRead
        while (currentLen > 0) {
            require(subframeIdx < maxSubframes) { "Chunk exceeds 64 MiB plaintext limit" }
            val plainSlice = if (currentLen == currBuf.size) currBuf else currBuf.copyOf(currentLen)
            chunkHasher.update(plainSlice, 0, currentLen)
            fileHasher?.update(plainSlice, 0, currentLen)

            totalPlain += currentLen
            val nextLen =
                if (totalPlain >= VaultCryptoConstants.CHUNK_SIZE_BYTES) {
                    0
                } else {
                    readUpTo(
                        plainSource,
                        nextBuf,
                        minOf(nextBuf.size, VaultCryptoConstants.CHUNK_SIZE_BYTES - totalPlain),
                    )
                }
            val isChunkFinal = nextLen == 0
            val isEofFrame = isLastFileChunk && isChunkFinal && plainSource.exhausted()

            val aad = buildAad(fileIdBytes, version, chunkIndex, subframeIdx, isEofFrame)
            val nonce = deriveNonce(aad)
            val cipher = crypto.aeadEncrypt(plainSlice, aad, nonce, dek)

            cipherSink.write(cipher)
            totalStored += cipher.size
            subframeIdx++

            val tmp = currBuf
            currBuf = nextBuf
            nextBuf = tmp
            currentLen = nextLen
        }

        return ChunkCryptoSummary(
            plainSize = totalPlain,
            storedSize = totalStored,
            plainBlake3Hex = chunkHasher.digestHex(),
            subframeCount = subframeIdx,
        )
    }

    /**
     * Zero-staging chunk encryption directly into a Ktor [ByteWriteChannel].
     * Uses two alternating 1 MiB plaintext buffers (<= 2 MiB heap per active stream).
     */
    suspend fun encryptChunkToChannel(
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileChunks: Int,
        dek: ByteArray,
        plainSource: BufferedSource,
        channel: ByteWriteChannel,
    ) {
        crypto.ensureInitialized()
        val fileIdBytes = parseUuid16(fileId)
        val isLastFileChunk = chunkIndex == totalFileChunks - 1
        val maxSubframes = VaultCryptoConstants.CHUNK_SIZE_BYTES / VaultCryptoConstants.SUBFRAME_PLAIN_BYTES
        var currBuf = ByteArray(VaultCryptoConstants.SUBFRAME_PLAIN_BYTES)
        var nextBuf = ByteArray(VaultCryptoConstants.SUBFRAME_PLAIN_BYTES)
        var totalPlain = 0
        var subframeIdx = 0

        val firstRead = readUpTo(plainSource, currBuf, currBuf.size)
        if (firstRead == 0 && totalFileChunks == 1) {
            val aad = buildAad(fileIdBytes, version, chunkIndex, 0, isEofFrame = true)
            val nonce = deriveNonce(aad)
            val cipher = crypto.aeadEncrypt(ByteArray(0), aad, nonce, dek)
            channel.writeFully(cipher, 0, cipher.size)
            return
        }

        var currentLen = firstRead
        while (currentLen > 0) {
            require(subframeIdx < maxSubframes) { "Chunk exceeds 64 MiB plaintext limit" }
            val plainSlice = if (currentLen == currBuf.size) currBuf else currBuf.copyOf(currentLen)
            totalPlain += currentLen
            val nextLen =
                if (totalPlain >= VaultCryptoConstants.CHUNK_SIZE_BYTES) {
                    0
                } else {
                    readUpTo(
                        plainSource,
                        nextBuf,
                        minOf(nextBuf.size, VaultCryptoConstants.CHUNK_SIZE_BYTES - totalPlain),
                    )
                }
            val isChunkFinal = nextLen == 0
            val isEofFrame = isLastFileChunk && isChunkFinal && plainSource.exhausted()
            val aad = buildAad(fileIdBytes, version, chunkIndex, subframeIdx, isEofFrame)
            val nonce = deriveNonce(aad)
            val cipher = crypto.aeadEncrypt(plainSlice, aad, nonce, dek)
            channel.writeFully(cipher, 0, cipher.size)
            subframeIdx++

            val tmp = currBuf
            currBuf = nextBuf
            nextBuf = tmp
            currentLen = nextLen
        }
    }

    suspend fun decryptChunkStream(
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileChunks: Int,
        expectedPlainSize: Int,
        expectedPlainBlake3Hex: String?,
        dek: ByteArray,
        cipherSource: BufferedSource,
        plainSink: BufferedSink,
        fileHasher: Blake3Hasher? = null,
    ): ByteArray {
        crypto.ensureInitialized()
        val fileIdBytes = parseUuid16(fileId)
        val isLastFileChunk = chunkIndex == totalFileChunks - 1
        val chunkHasher = Blake3.newHasher()

        val expectedSubframes =
            if (expectedPlainSize == 0) {
                1
            } else {
                (expectedPlainSize + VaultCryptoConstants.SUBFRAME_PLAIN_BYTES - 1) / VaultCryptoConstants.SUBFRAME_PLAIN_BYTES
            }

        var remainingPlain = expectedPlainSize
        var subframeIdx = 0

        while (subframeIdx < expectedSubframes) {
            val plainFrameLen =
                if (expectedPlainSize == 0) {
                    0
                } else {
                    minOf(remainingPlain, VaultCryptoConstants.SUBFRAME_PLAIN_BYTES)
                }
            val cipherFrameLen = plainFrameLen + VaultCryptoConstants.AEAD_TAG_BYTES
            val cipherFrame = ByteArray(cipherFrameLen)
            var readTotal = 0
            while (readTotal < cipherFrameLen) {
                val n = cipherSource.read(cipherFrame, readTotal, cipherFrameLen - readTotal)
                if (n < 0) {
                    throw VaultError.CryptoTampered("Truncated ciphertext in chunk $chunkIndex frame $subframeIdx")
                }
                readTotal += n
            }

            val isEofFrame = isLastFileChunk && (subframeIdx == expectedSubframes - 1)
            val aad = buildAad(fileIdBytes, version, chunkIndex, subframeIdx, isEofFrame)
            val nonce = deriveNonce(aad)

            val plain =
                try {
                    crypto.aeadDecrypt(cipherFrame, aad, nonce, dek)
                } catch (e: VaultError) {
                    throw e
                } catch (e: Throwable) {
                    throw VaultError.CryptoTampered(
                        "Authentication failed at chunk $chunkIndex frame $subframeIdx (isEof=$isEofFrame)",
                        e,
                    )
                }

            if (plain.size != plainFrameLen) {
                throw VaultError.CryptoTampered("Unexpected plaintext frame length ${plain.size} != $plainFrameLen")
            }

            if (plain.isNotEmpty()) {
                chunkHasher.update(plain, 0, plain.size)
                fileHasher?.update(plain, 0, plain.size)
                plainSink.write(plain)
            }

            remainingPlain -= plainFrameLen
            subframeIdx++
        }

        if (!cipherSource.exhausted()) {
            throw VaultError.CryptoTampered("Trailing unexpected bytes after chunk $chunkIndex")
        }

        val actualDigest = chunkHasher.digest()
        if (expectedPlainBlake3Hex != null && !actualDigest.toHexStringLower().equals(expectedPlainBlake3Hex, ignoreCase = true)) {
            throw VaultError.CryptoTampered("BLAKE3 mismatch on chunk $chunkIndex")
        }
        return actualDigest
    }

    private fun readUpTo(
        source: BufferedSource,
        dst: ByteArray,
        maxBytes: Int,
    ): Int {
        var total = 0
        while (total < maxBytes) {
            val n = source.read(dst, total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    companion object {
        fun parseUuid16(uuid: String): ByteArray {
            val hex = uuid.replace("-", "")
            require(hex.length == 32) { "Expected 32-hex UUID, got '$uuid'" }
            val out = ByteArray(16)
            for (i in 0 until 16) {
                val hi = hex[i * 2].digitToInt(16)
                val lo = hex[i * 2 + 1].digitToInt(16)
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        private fun writeIntBE(
            dst: ByteArray,
            offset: Int,
            value: Int,
        ) {
            dst[offset] = ((value ushr 24) and 0xFF).toByte()
            dst[offset + 1] = ((value ushr 16) and 0xFF).toByte()
            dst[offset + 2] = ((value ushr 8) and 0xFF).toByte()
            dst[offset + 3] = (value and 0xFF).toByte()
        }
    }
}