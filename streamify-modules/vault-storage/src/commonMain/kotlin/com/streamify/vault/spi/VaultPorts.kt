package com.streamify.vault.spi

import com.streamify.vault.api.MediaCategory
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import okio.BufferedSink

/**
 * Decouples `:streamify-vault-storage` from `:streamify-supabase`.
 * `composeApp` wires the concrete bridge from `SupabaseClient`.
 */
interface VaultAuthTokenPort {
    fun currentUserId(): String?

    fun currentAccessToken(): String?
}

/**
 * Platform-backed cryptographic engine (Libsodium on Android/Desktop JVM;
 * capability-gated stub on unsupported targets).
 */
interface CryptoEnginePort {
    val isSupported: Boolean

    suspend fun ensureInitialized()

    fun randomBytes(length: Int): ByteArray

    fun deriveKekArgon2id(
        passphrase: String,
        salt: ByteArray,
        memLimitBytes: Int,
        opsLimit: ULong,
        outputLength: Int = 32,
    ): ByteArray

    fun aeadEncrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray

    fun aeadDecrypt(
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray

    fun blake3(data: ByteArray): ByteArray
}

/**
 * Local OS keystore/keychain wrapper caching the unwrapped 32-byte UMK
 * after first passphrase unlock on a device.
 */
interface PlatformVaultKeystore {
    val isHardwareBacked: Boolean

    suspend fun cacheUmk(
        userId: String,
        umk: ByteArray,
    )

    suspend fun loadCachedUmk(userId: String): ByteArray?

    suspend fun clearCachedUmk(userId: String)
}

data class UserVaultKeysRecord(
    val userId: String,
    val kdfSaltB64: String,
    val kdfMemLimit: Int,
    val kdfOpsLimit: Int,
    val kdfParallelism: Int,
    val wrappedUmkPassphrase: String,
    val wrappedUmkRecovery: String,
    val keyVersion: Int = 1,
)

data class SignedChunkUrl(
    val url: String,
    val packOffset: Long,
    val storedSize: Int,
    val expiresAtEpochSec: Long,
    val cacheHit: Boolean,
)

data class PackItemDescriptor(
    val kind: String, // "FILE" | "THUMB"
    val fileId: String? = null,
    val folderId: String? = null,
    val name: String? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val mediaCategory: MediaCategory? = null,
    val wrappedDekB64: String? = null,
    val blake3Hex: String? = null,
    val packOffset: Long,
    val storedSize: Int,
    val thumbPackOffset: Long? = null,
    val thumbStoredSize: Int? = null,
)

data class ChunkUploadResult(
    val remoteAssetId: String,
    val releasePk: Long = 0L,
)

/**
 * Gateway contract against Cloudflare Worker `vault-gateway`.
 * Future backends/gateways implement this interface without changing domain logic.
 */
interface StorageGatewayPort {
    suspend fun uploadChunk(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        blake3Hex: String,
        attemptUlid: String,
        cipherBytes: ByteArray,
    ): Result<String> // remote_asset_id

    /**
     * Zero-staging streaming chunk upload. Default implementation adapts [streamWriter]
     * to [uploadChunk] for test fakes; [VaultGatewayClient] overrides with true Ktor streaming.
     */
    suspend fun uploadChunkStreaming(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        contentLength: Long,
        blake3Hex: String,
        attemptUlid: String,
        streamWriter: suspend (ByteWriteChannel) -> Unit,
    ): Result<ChunkUploadResult> =
        coroutineScope {
            val channel =
                io.ktor.utils.io
                    .ByteChannel(autoFlush = true)
            val writerJob =
                launch {
                    try {
                        streamWriter(channel)
                    } finally {
                        channel.close()
                    }
                }
            val packet = (channel as ByteReadChannel).readRemaining()
            val bytes = packet.readByteArray()
            writerJob.join()
            uploadChunk(
                accessToken = accessToken,
                fileId = fileId,
                version = version,
                chunkIndex = chunkIndex,
                plainSize = plainSize,
                blake3Hex = blake3Hex,
                attemptUlid = attemptUlid,
                cipherBytes = bytes,
            ).map { assetId -> ChunkUploadResult(remoteAssetId = assetId, releasePk = 0L) }
        }

    suspend fun uploadPack(
        accessToken: String,
        attemptUlid: String,
        manifest: List<PackItemDescriptor>,
        packCipherBytes: ByteArray,
    ): Result<String> // remote_asset_id

    suspend fun signChunks(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndices: List<Int>,
    ): Result<Map<Int, SignedChunkUrl>>

    suspend fun signThumbnails(
        accessToken: String,
        fileIds: List<String>,
    ): Result<Map<String, SignedChunkUrl>>
}

/**
 * Direct CDN byte-range & stream downloader against pre-signed GitHub CDN URLs.
 */
interface VaultCdnDownloadPort {
    suspend fun downloadRangeBytes(
        signedUrl: String,
        packOffset: Long? = null,
        storedSize: Int? = null,
    ): Result<ByteArray>

    suspend fun downloadToSink(
        signedUrl: String,
        sink: BufferedSink,
        packOffset: Long? = null,
        storedSize: Int? = null,
    ): Result<Long>
}