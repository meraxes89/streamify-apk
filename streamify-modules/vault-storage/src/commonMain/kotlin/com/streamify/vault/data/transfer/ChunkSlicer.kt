package com.streamify.vault.data.transfer

import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.data.crypto.Blake3TreeFolder
import com.streamify.vault.data.crypto.ChunkCryptoSummary
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.useStream
import io.ktor.utils.io.ByteWriteChannel
import okio.Buffer

data class ChunkPlainDigest(
    val plainSize: Int,
    val plainBlake3Hex: String,
    val subtreeCv: ByteArray,
    val storedSize: Long,
)

/**
 * Slices arbitrary local files into `<= 64 MiB` encrypted chunks using single-pass
 * streaming BLAKE3 and sequential 1 MiB sub-frames with `is_eof_frame` binding.
 */
class ChunkSlicer(
    private val cipher: FramedSubchunkCipher,
    private val fileStore: VaultLocalFileStore,
    private val sourceResolver: PlatformRandomAccessSource = LocalFileStoreRandomAccessSource(fileStore),
) {
    fun computeChunkCount(sizeBytes: Long): Int {
        if (sizeBytes <= 0L) return 1
        return ((sizeBytes + VaultCryptoConstants.CHUNK_SIZE_BYTES - 1L) / VaultCryptoConstants.CHUNK_SIZE_BYTES).toInt()
    }

    /**
     * Streams a local file in 256 KiB slices through a single BLAKE3 hasher
     * without loading the full file into memory.
     */
    fun computeFileBlake3Hex(
        localPath: String,
        knownSize: Long? = null,
    ): String {
        val totalSize = knownSize?.takeIf { it >= 0L } ?: sourceResolver.fileSize(localPath)
        val hasher = Blake3.newHasher()
        if (totalSize == 0L) return hasher.digestHex()

        val buf = ByteArray(HASH_BUFFER_BYTES)
        sourceResolver.openRangeSource(localPath, 0L, totalSize).useStream { source ->
            while (true) {
                val n = source.read(buf, 0, buf.size)
                if (n < 0) break
                if (n > 0) hasher.update(buf, 0, n)
            }
        }
        return hasher.digestHex()
    }

    /**
     * Encrypts chunk [chunkIndex] directly to a staged ciphertext file on disk
     * so mobile RAM usage remains <= 2 MiB even for 5+ GiB uploads.
     */
    suspend fun encryptChunkToStagingFile(
        localPath: String,
        stagingCipherPath: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileSize: Long,
        totalFileChunks: Int,
        dek: ByteArray,
    ): ChunkCryptoSummary {
        val chunkOffset = chunkIndex.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong()
        val plainSize =
            if (totalFileSize == 0L) {
                0L
            } else {
                minOf(VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong(), (totalFileSize - chunkOffset).coerceAtLeast(0L))
            }

        sourceResolver.openRangeSource(localPath, chunkOffset, plainSize).useStream { plainSrc ->
            fileStore.openSink(stagingCipherPath).useStream { cipherSink ->
                return cipher.encryptChunkStream(
                    fileId = fileId,
                    version = version,
                    chunkIndex = chunkIndex,
                    totalFileChunks = totalFileChunks,
                    dek = dek,
                    plainSource = plainSrc,
                    cipherSink = cipherSink,
                )
            }
        }
    }

    /**
     * In-memory chunk encryption for smaller buffers and unit tests.
     */
    suspend fun encryptChunkBytes(
        localPath: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileSize: Long,
        totalFileChunks: Int,
        dek: ByteArray,
    ): Pair<ByteArray, ChunkCryptoSummary> {
        val chunkOffset = chunkIndex.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong()
        val plainSize =
            if (totalFileSize == 0L) {
                0L
            } else {
                minOf(VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong(), (totalFileSize - chunkOffset).coerceAtLeast(0L))
            }
        val outBuffer = Buffer()
        val summary =
            sourceResolver.openRangeSource(localPath, chunkOffset, plainSize).useStream { plainSrc ->
                cipher.encryptChunkStream(
                    fileId = fileId,
                    version = version,
                    chunkIndex = chunkIndex,
                    totalFileChunks = totalFileChunks,
                    dek = dek,
                    plainSource = plainSrc,
                    cipherSink = outBuffer,
                )
            }
        return outBuffer.readByteArray() to summary
    }

    /**
     * Computes both the chunk-local BLAKE3 hex (for `x-vault-blake3` gateway verification)
     * and the 32-byte global subtree Chaining Value (for `Blake3TreeFolder` at commit) in a single
     * slice read, plus exact O(1) encrypted [storedSize].
     */
    fun computeChunkPlainAndSubtreeCv(
        localPath: String,
        chunkIndex: Int,
        totalFileSize: Long,
        totalFileChunks: Int,
    ): ChunkPlainDigest {
        val chunkOffset = chunkIndex.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong()
        val plainSize =
            if (totalFileSize == 0L) {
                0L
            } else {
                minOf(VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong(), (totalFileSize - chunkOffset).coerceAtLeast(0L))
            }
        val chunkHasher = Blake3.newHasher()
        val subtreeHasher =
            Blake3.newHasher(
                startChunkCounter = chunkIndex.toLong() * Blake3TreeFolder.CHUNKS_PER_64_MIB,
            )

        if (plainSize > 0L) {
            val buf = ByteArray(HASH_BUFFER_BYTES)
            sourceResolver.openRangeSource(localPath, chunkOffset, plainSize).useStream { src ->
                while (true) {
                    val n = src.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n > 0) {
                        chunkHasher.update(buf, 0, n)
                        subtreeHasher.update(buf, 0, n)
                    }
                }
            }
        }

        val subtreeCv =
            if (totalFileChunks <= 1) {
                subtreeHasher.digest()
            } else {
                subtreeHasher.digestSubtreeCv()
            }

        return ChunkPlainDigest(
            plainSize = plainSize.toInt(),
            plainBlake3Hex = chunkHasher.digestHex(),
            subtreeCv = subtreeCv,
            storedSize = computeEncryptedChunkStoredSize(plainSize.toInt(), totalFileChunks),
        )
    }

    fun computeEncryptedChunkStoredSize(
        plainSize: Int,
        totalFileChunks: Int,
    ): Long {
        if (plainSize == 0 && totalFileChunks == 1) {
            return VaultCryptoConstants.AEAD_TAG_BYTES.toLong()
        }
        val subframeCount =
            (plainSize + VaultCryptoConstants.SUBFRAME_PLAIN_BYTES - 1) / VaultCryptoConstants.SUBFRAME_PLAIN_BYTES
        return plainSize.toLong() + subframeCount.toLong() * VaultCryptoConstants.AEAD_TAG_BYTES.toLong()
    }

    /**
     * Zero-staging streaming encryption directly from [sourceResolver] into Ktor [ByteWriteChannel].
     */
    suspend fun streamEncryptedChunkToChannel(
        localPath: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        totalFileSize: Long,
        totalFileChunks: Int,
        dek: ByteArray,
        channel: ByteWriteChannel,
    ) {
        val chunkOffset = chunkIndex.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong()
        val plainSize =
            if (totalFileSize == 0L) {
                0L
            } else {
                minOf(VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong(), (totalFileSize - chunkOffset).coerceAtLeast(0L))
            }
        sourceResolver.openRangeSource(localPath, chunkOffset, plainSize).useStream { plainSrc ->
            cipher.encryptChunkToChannel(
                fileId = fileId,
                version = version,
                chunkIndex = chunkIndex,
                totalFileChunks = totalFileChunks,
                dek = dek,
                plainSource = plainSrc,
                channel = channel,
            )
        }
    }

    companion object {
        private const val HASH_BUFFER_BYTES = 256 * 1024
    }
}