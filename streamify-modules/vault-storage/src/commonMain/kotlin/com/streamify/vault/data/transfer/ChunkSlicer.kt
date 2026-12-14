package com.streamify.vault.data.transfer

import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.data.crypto.ChunkCryptoSummary
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.useStream
import okio.Buffer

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

    companion object {
        private const val HASH_BUFFER_BYTES = 256 * 1024
    }
}