package com.streamify.vault.data.transfer

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PackItemDescriptor
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.useStream
import okio.Buffer

data class PendingSmallFileInput(
    val fileId: String,
    val folderId: String?,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val mediaCategory: MediaCategory,
    val localPath: String,
    val thumbnailWebpBytes: ByteArray? = null,
    val preWrappedDekB64: String? = null,
)

data class PendingStandaloneThumbInput(
    val fileId: String,
    val dek: ByteArray,
    val thumbnailWebpBytes: ByteArray,
)

data class BuiltPackBatch(
    val manifest: List<PackItemDescriptor>,
    val packCipherBytes: ByteArray,
)

/**
 * Packs small files (`< 4 MiB`) and encrypted `~20 KB` WebP thumbnails strictly for a
 * single tenant into `<= 64 MiB` Packfile Arena payloads (up to 500 items per pack)
 * so thousands of small files & thumbnails consume only 1 GitHub asset per batch.
 *
 * Thumbnails are encrypted with [VaultCryptoConstants.THUMBNAIL_STREAM_VERSION] (`-1`),
 * guaranteeing complete AAD + BLAKE3-nonce domain separation from file chunks (`version >= 1`).
 */
class PackfileArenaBuilder(
    private val cipher: FramedSubchunkCipher,
    private val keyringEngine: VaultKeyringEngine,
    private val fileStore: VaultLocalFileStore,
    private val sourceResolver: PlatformRandomAccessSource = LocalFileStoreRandomAccessSource(fileStore),
) {
    suspend fun buildBatches(
        umk: ByteArray,
        smallFiles: List<PendingSmallFileInput>,
        standaloneThumbs: List<PendingStandaloneThumbInput> = emptyList(),
        maxPackBytes: Int = VaultCryptoConstants.CHUNK_SIZE_BYTES,
        maxItemsPerPack: Int = VaultCryptoConstants.PACK_MAX_ITEMS,
    ): List<BuiltPackBatch> {
        if (smallFiles.isEmpty() && standaloneThumbs.isEmpty()) return emptyList()

        val batches = mutableListOf<BuiltPackBatch>()
        var currentBuffer = Buffer()
        var currentManifest = mutableListOf<PackItemDescriptor>()

        fun flushCurrent() {
            if (currentManifest.isNotEmpty()) {
                batches +=
                    BuiltPackBatch(
                        manifest = currentManifest,
                        packCipherBytes = currentBuffer.readByteArray(),
                    )
                currentBuffer = Buffer()
                currentManifest = mutableListOf()
            }
        }

        // Pack standalone thumbnails first (e.g. for large videos uploaded via chunk ingest)
        for (thumb in standaloneThumbs) {
            val encryptedThumb = encryptThumbnailBytes(thumb.fileId, thumb.dek, thumb.thumbnailWebpBytes)
            if (currentManifest.isNotEmpty() &&
                (currentBuffer.size + encryptedThumb.size > maxPackBytes || currentManifest.size + 1 > maxItemsPerPack)
            ) {
                flushCurrent()
            }
            val offset = currentBuffer.size
            currentBuffer.write(encryptedThumb)
            currentManifest +=
                PackItemDescriptor(
                    kind = "THUMB",
                    fileId = thumb.fileId,
                    packOffset = offset,
                    storedSize = encryptedThumb.size,
                )
        }

        // Pack small files together with their encrypted ~20 KB WebP thumbnails (if any)
        for (item in smallFiles) {
            val (dek, wrappedDek) =
                if (!item.preWrappedDekB64.isNullOrBlank()) {
                    keyringEngine.unwrapDek(umk, item.preWrappedDekB64, item.fileId) to item.preWrappedDekB64
                } else {
                    keyringEngine.generateAndWrapDek(umk, item.fileId)
                }
            try {
                val thumbCipher =
                    item.thumbnailWebpBytes?.takeIf { it.isNotEmpty() }?.let { rawThumb ->
                        encryptThumbnailBytes(item.fileId, dek, rawThumb)
                    }

                val fileCipherBuf = Buffer()
                val summary =
                    sourceResolver.openRangeSource(item.localPath, 0L, item.sizeBytes).useStream { src ->
                        cipher.encryptChunkStream(
                            fileId = item.fileId,
                            version = 1,
                            chunkIndex = 0,
                            totalFileChunks = 1,
                            dek = dek,
                            plainSource = src,
                            cipherSink = fileCipherBuf,
                        )
                    }
                val fileCipherBytes = fileCipherBuf.readByteArray()
                val combinedSize = fileCipherBytes.size + (thumbCipher?.size ?: 0)

                if (currentManifest.isNotEmpty() &&
                    (currentBuffer.size + combinedSize > maxPackBytes || currentManifest.size + 1 > maxItemsPerPack)
                ) {
                    flushCurrent()
                }

                var thumbOffset: Long? = null
                var thumbSize: Int? = null
                if (thumbCipher != null) {
                    thumbOffset = currentBuffer.size
                    thumbSize = thumbCipher.size
                    currentBuffer.write(thumbCipher)
                }

                val fileOffset = currentBuffer.size
                currentBuffer.write(fileCipherBytes)

                currentManifest +=
                    PackItemDescriptor(
                        kind = "FILE",
                        fileId = item.fileId,
                        folderId = item.folderId,
                        name = item.name,
                        sizeBytes = item.sizeBytes,
                        mimeType = item.mimeType,
                        mediaCategory = item.mediaCategory,
                        wrappedDekB64 = wrappedDek,
                        blake3Hex = summary.plainBlake3Hex,
                        packOffset = fileOffset,
                        storedSize = fileCipherBytes.size,
                        thumbPackOffset = thumbOffset,
                        thumbStoredSize = thumbSize,
                    )
            } finally {
                dek.fill(0)
            }
        }

        flushCurrent()
        return batches
    }

    suspend fun encryptThumbnailBytes(
        fileId: String,
        dek: ByteArray,
        webpBytes: ByteArray,
    ): ByteArray {
        val src = Buffer().write(webpBytes)
        val dst = Buffer()
        cipher.encryptChunkStream(
            fileId = fileId,
            version = VaultCryptoConstants.THUMBNAIL_STREAM_VERSION,
            chunkIndex = 0,
            totalFileChunks = 1,
            dek = dek,
            plainSource = src,
            cipherSink = dst,
        )
        return dst.readByteArray()
    }

    suspend fun decryptThumbnailBytes(
        fileId: String,
        dek: ByteArray,
        cipherBytes: ByteArray,
    ): ByteArray {
        val expectedPlainSize = cipherBytes.size - VaultCryptoConstants.AEAD_TAG_BYTES
        val src = Buffer().write(cipherBytes)
        val dst = Buffer()
        cipher.decryptChunkStream(
            fileId = fileId,
            version = VaultCryptoConstants.THUMBNAIL_STREAM_VERSION,
            chunkIndex = 0,
            totalFileChunks = 1,
            expectedPlainSize = expectedPlainSize.coerceAtLeast(0),
            expectedPlainBlake3Hex = null,
            dek = dek,
            cipherSource = src,
            plainSink = dst,
        )
        return dst.readByteArray()
    }
}