package com.streamify.vault.data.transfer

import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultError
import com.streamify.vault.data.VaultLeaseRegistry
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.useStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Buffer

/**
 * Handles:
 *  1. Zero-Supabase-Storage thumbnail hydration via batch `POST /v2/sign` + direct CDN Range slices.
 *  2. Ephemeral `< 16 MiB` inline preview decryption into a protected temp directory, wiped on [closePreview].
 */
class ThumbnailAndPreviewManager(
    private val database: VaultDatabase?,
    private val authTokenPort: VaultAuthTokenPort,
    private val gateway: StorageGatewayPort,
    private val cdnDownloader: VaultCdnDownloadPort,
    private val metadata: VaultMetadataPort,
    private val keyringEngine: VaultKeyringEngine,
    private val cipher: FramedSubchunkCipher,
    private val packfileArenaBuilder: PackfileArenaBuilder,
    private val fileStore: VaultLocalFileStore,
    private val leaseRegistry: VaultLeaseRegistry = VaultLeaseRegistry(),
) {
    suspend fun hydrateThumbnails(
        fileIds: List<String>,
        umk: ByteArray,
    ): Result<Unit> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        if (!fileStore.isSupported) return Result.failure(VaultError.UnsupportedPlatform())
        val token = authTokenPort.currentAccessToken() ?: return Result.failure(VaultError.Unauthenticated())
        if (fileIds.isEmpty()) return Result.success(Unit)

        val queries = db.vaultDatabaseQueries
        val dirs = fileStore.directories()
        val missingIds =
            fileIds.distinct().filter { fileId ->
                val row = queries.getFileById(fileId).executeAsOneOrNull() ?: return@filter false
                val hasRemoteThumb = row.thumb_asset_id != null && (row.thumb_stored_size ?: 0L) > 0L
                val alreadyCached = row.local_thumb_path != null && fileStore.exists(row.local_thumb_path)
                hasRemoteThumb && !alreadyCached
            }

        if (missingIds.isEmpty()) return Result.success(Unit)

        val signedMap =
            gateway.signThumbnails(token, missingIds).getOrElse { err ->
                return Result.failure(err)
            }
        if (signedMap.isEmpty()) return Result.success(Unit)

        return try {
            val semaphore = Semaphore(MAX_THUMB_CONCURRENCY)
            coroutineScope {
                signedMap.entries
                    .map { (fileId, signedUrl) ->
                        async {
                            semaphore.withPermit {
                                val row = queries.getFileById(fileId).executeAsOneOrNull() ?: return@withPermit
                                val cipherBytes =
                                    cdnDownloader
                                        .downloadRangeBytes(
                                            signedUrl = signedUrl.url,
                                            packOffset = signedUrl.packOffset,
                                            storedSize = signedUrl.storedSize,
                                        ).getOrThrow()

                                val dek = keyringEngine.unwrapDek(umk, row.wrapped_dek_b64, fileId)
                                val plainThumb =
                                    try {
                                        packfileArenaBuilder.decryptThumbnailBytes(fileId, dek, cipherBytes)
                                    } finally {
                                        dek.fill(0)
                                    }

                                val targetPath = fileStore.joinPath(dirs.thumbsDir, "$fileId.thumb")
                                fileStore.writeBytes(targetPath, plainThumb)
                                queries.updateLocalThumbPath(targetPath, fileId)
                            }
                        }
                    }.awaitAll()
            }
            Result.success(Unit)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.Network(t.message ?: "Thumbnail hydration failed", t))
        }
    }

    suspend fun prepareInlinePreview(
        fileId: String,
        umk: ByteArray,
    ): Result<InlinePreviewHandle> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        if (!fileStore.isSupported) return Result.failure(VaultError.UnsupportedPlatform())
        val token = authTokenPort.currentAccessToken() ?: return Result.failure(VaultError.Unauthenticated())

        val row =
            db.vaultDatabaseQueries.getFileById(fileId).executeAsOneOrNull()
                ?: return Result.failure(VaultError.Network("File not found in local catalog: $fileId"))

        // 0-network offline cache hit if the file is already downloaded locally.
        // A fully-downloaded IMAGE/DOCUMENT previews from the plaintext copy at any
        // size (the 16 MiB cap only bounds chunk-0 ephemeral decryption below).
        val cachedOffline =
            row.local_offline_path?.takeIf {
                row.is_offline_cached != 0L && it.isNotBlank() && fileStore.exists(it)
            }
        val previewableOffline =
            cachedOffline != null &&
                (row.media_category == MediaCategory.IMAGE.name || row.media_category == MediaCategory.DOCUMENT.name)

        if (row.size_bytes > VaultCryptoConstants.INLINE_PREVIEW_MAX_BYTES && !previewableOffline) {
            return Result.failure(
                VaultError.Network("Inline preview supports files up to 16 MiB; download offline instead"),
            )
        }

        if (cachedOffline != null) {
            leaseRegistry.acquirePreview(fileId)
            runCatching { metadata.touchFileOpened(fileId) }
            return Result.success(
                InlinePreviewHandle(
                    fileId = fileId,
                    mimeType = row.mime_type,
                    localPreviewPath = cachedOffline,
                    fileName = row.name,
                ),
            )
        }

        val dirs = fileStore.directories()
        val previewPath = fileStore.joinPath(dirs.previewsDir, "$fileId.preview")
        val tempPath = "$previewPath.part"

        return try {
            val signed =
                gateway
                    .signChunks(token, fileId, row.version.toInt(), listOf(0))
                    .getOrThrow()[0]
                    ?: return Result.failure(VaultError.GatewayUnavailable("Missing signed URL for preview"))

            val cipherBytes =
                cdnDownloader
                    .downloadRangeBytes(
                        signedUrl = signed.url,
                        packOffset = signed.packOffset,
                        storedSize = signed.storedSize,
                    ).getOrThrow()

            val dek = keyringEngine.unwrapDek(umk, row.wrapped_dek_b64, fileId)
            try {
                val cipherSrc = Buffer().write(cipherBytes)
                fileStore.openSink(tempPath).useStream { sink ->
                    cipher.decryptChunkStream(
                        fileId = fileId,
                        version = row.version.toInt(),
                        chunkIndex = 0,
                        totalFileChunks = 1,
                        expectedPlainSize = row.size_bytes.toInt(),
                        expectedPlainBlake3Hex = row.blake3_hex,
                        dek = dek,
                        cipherSource = cipherSrc,
                        plainSink = sink,
                    )
                }
            } finally {
                dek.fill(0)
            }

            fileStore.atomicMove(tempPath, previewPath)
            leaseRegistry.acquirePreview(fileId)
            runCatching { metadata.touchFileOpened(fileId) }
            Result.success(
                InlinePreviewHandle(
                    fileId = fileId,
                    mimeType = row.mime_type,
                    localPreviewPath = previewPath,
                    fileName = row.name,
                ),
            )
        } catch (err: VaultError) {
            leaseRegistry.releasePreview(fileId)
            fileStore.deleteIfExists(tempPath)
            fileStore.deleteIfExists(previewPath)
            Result.failure(err)
        } catch (t: Throwable) {
            leaseRegistry.releasePreview(fileId)
            fileStore.deleteIfExists(tempPath)
            fileStore.deleteIfExists(previewPath)
            Result.failure(VaultError.Network(t.message ?: "Inline preview failed", t))
        }
    }

    suspend fun closePreview(fileId: String) {
        leaseRegistry.releasePreview(fileId)
        if (!fileStore.isSupported) return
        val dirs = fileStore.directories()
        fileStore.deleteIfExists(fileStore.joinPath(dirs.previewsDir, "$fileId.preview"))
        fileStore.deleteIfExists(fileStore.joinPath(dirs.previewsDir, "$fileId.preview.part"))
    }

    /**
     * Deterministically purges all decrypted preview files in `previews/` on cold startup
     * or Vault lock so plaintext previews never survive process death or lock transitions.
     */
    suspend fun purgeAllPreviews() {
        leaseRegistry.clearAllPreviews()
        if (!fileStore.isSupported) return
        runCatching {
            fileStore.purgeDirectory(fileStore.directories().previewsDir)
        }
    }

    companion object {
        private const val MAX_THUMB_CONCURRENCY = 4
    }
}