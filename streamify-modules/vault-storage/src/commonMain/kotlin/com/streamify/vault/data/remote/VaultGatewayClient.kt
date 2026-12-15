package com.streamify.vault.data.remote

import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.ChunkUploadResult
import com.streamify.vault.spi.PackItemDescriptor
import com.streamify.vault.spi.SignedChunkUrl
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import com.streamify.vault.spi.useStream
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.BufferedSink
import okio.BufferedSource
import kotlin.io.encoding.Base64

@Serializable
internal data class ChunkUploadResponseDto(
    @SerialName("file_id") val fileId: String,
    val version: Int,
    @SerialName("chunk_index") val chunkIndex: Int,
    @SerialName("release_pk") val releasePk: Long,
    @SerialName("remote_asset_id") val remoteAssetId: String,
    @SerialName("stored_size") val storedSize: Int,
)

@Serializable
internal data class PackUploadResponseDto(
    @SerialName("release_pk") val releasePk: Long,
    @SerialName("remote_asset_id") val remoteAssetId: String,
    @SerialName("committed_file_ids") val committedFileIds: List<String> = emptyList(),
    @SerialName("added_bytes") val addedBytes: Long = 0L,
    @SerialName("added_files") val addedFiles: Int = 0,
)

@Serializable
internal data class PackManifestItemWireDto(
    val kind: String,
    @SerialName("file_id") val fileId: String? = null,
    @SerialName("folder_id") val folderId: String? = null,
    val name: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("media_category") val mediaCategory: String? = null,
    @SerialName("wrapped_dek_b64") val wrappedDekB64: String? = null,
    @SerialName("blake3_hex") val blake3Hex: String? = null,
    @SerialName("pack_offset") val packOffset: Long,
    @SerialName("stored_size") val storedSize: Int,
    @SerialName("thumb_pack_offset") val thumbPackOffset: Long? = null,
    @SerialName("thumb_stored_size") val thumbStoredSize: Int? = null,
)

@Serializable
internal data class SignRequestWireDto(
    @SerialName("file_id") val fileId: String? = null,
    val version: Int? = null,
    @SerialName("chunk_indices") val chunkIndices: List<Int>? = null,
    @SerialName("include_thumb") val includeThumb: Boolean? = null,
    @SerialName("thumb_file_ids") val thumbFileIds: List<String>? = null,
)

@Serializable
internal data class SignedUrlEntryWireDto(
    val url: String,
    @SerialName("pack_offset") val packOffset: Long = 0L,
    @SerialName("stored_size") val storedSize: Int = 0,
    @SerialName("expires_at") val expiresAt: Long = 0L,
    @SerialName("cache_hit") val cacheHit: Boolean = false,
) {
    fun toDomain(): SignedChunkUrl =
        SignedChunkUrl(
            url = url,
            packOffset = packOffset,
            storedSize = storedSize,
            expiresAtEpochSec = expiresAt,
            cacheHit = cacheHit,
        )
}

@Serializable
internal data class SignResponseWireDto(
    val urls: Map<String, SignedUrlEntryWireDto> = emptyMap(),
    val thumbs: Map<String, SignedUrlEntryWireDto> = emptyMap(),
)

/**
 * Ktor implementation of [StorageGatewayPort] communicating with the stateless
 * Cloudflare Worker (`vault-gateway`) and pulling encrypted blobs directly from CDN.
 */
class VaultGatewayClient(
    private val gatewayBaseUrl: String,
    private val httpClient: HttpClient = SupabaseVaultMetadataClient.createDefaultHttpClient(),
    private val json: Json = SupabaseVaultMetadataClient.defaultJson,
) : StorageGatewayPort,
    VaultCdnDownloadPort {
    private val cleanBaseUrl: String = gatewayBaseUrl.trimEnd('/')

    override suspend fun uploadChunk(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        blake3Hex: String,
        attemptUlid: String,
        cipherBytes: ByteArray,
    ): Result<String> =
        runVaultCall {
            val response =
                httpClient.put("$cleanBaseUrl/v2/ingest/chunk") {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header("x-vault-file-id", fileId)
                    header("x-vault-version", version.toString())
                    header("x-vault-chunk-index", chunkIndex.toString())
                    header("x-vault-plain-size", plainSize.toString())
                    header("x-vault-blake3", blake3Hex)
                    header("x-vault-attempt", attemptUlid)
                    setBody(ByteArrayContent(cipherBytes, ContentType.Application.OctetStream))
                }
            response.ensureSuccessOrThrow()
            val decoded: ChunkUploadResponseDto = response.body()
            decoded.remoteAssetId
        }

    override suspend fun uploadChunkStreaming(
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
        runVaultCall {
            val response =
                httpClient.put("$cleanBaseUrl/v2/ingest/chunk") {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header("x-vault-file-id", fileId)
                    header("x-vault-version", version.toString())
                    header("x-vault-chunk-index", chunkIndex.toString())
                    header("x-vault-plain-size", plainSize.toString())
                    header("x-vault-blake3", blake3Hex)
                    header("x-vault-attempt", attemptUlid)
                    setBody(
                        object : OutgoingContent.WriteChannelContent() {
                            override val contentType: ContentType = ContentType.Application.OctetStream
                            override val contentLength: Long = contentLength

                            override suspend fun writeTo(channel: ByteWriteChannel) {
                                streamWriter(channel)
                            }
                        },
                    )
                }
            response.ensureSuccessOrThrow()
            val decoded: ChunkUploadResponseDto = response.body()
            ChunkUploadResult(
                remoteAssetId = decoded.remoteAssetId,
                releasePk = decoded.releasePk,
            )
        }

    /**
     * Streams a pre-encrypted chunk directly from an Okio [BufferedSource] with known
     * exact [contentLength] so large uploads never hold full 64 MiB buffers in heap.
     */
    suspend fun uploadChunkStream(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        contentLength: Long,
        blake3Hex: String,
        attemptUlid: String,
        sourceProvider: () -> BufferedSource,
    ): Result<String> =
        runVaultCall {
            val response =
                httpClient.put("$cleanBaseUrl/v2/ingest/chunk") {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header("x-vault-file-id", fileId)
                    header("x-vault-version", version.toString())
                    header("x-vault-chunk-index", chunkIndex.toString())
                    header("x-vault-plain-size", plainSize.toString())
                    header("x-vault-blake3", blake3Hex)
                    header("x-vault-attempt", attemptUlid)
                    setBody(
                        object : OutgoingContent.WriteChannelContent() {
                            override val contentType: ContentType = ContentType.Application.OctetStream
                            override val contentLength: Long = contentLength

                            override suspend fun writeTo(channel: ByteWriteChannel) {
                                sourceProvider().useStream { src ->
                                    val buf = ByteArray(STREAM_BUFFER_BYTES)
                                    while (true) {
                                        val n = src.read(buf, 0, buf.size)
                                        if (n < 0) break
                                        if (n > 0) {
                                            channel.writeFully(buf, 0, n)
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            response.ensureSuccessOrThrow()
            val decoded: ChunkUploadResponseDto = response.body()
            decoded.remoteAssetId
        }

    override suspend fun uploadPack(
        accessToken: String,
        attemptUlid: String,
        manifest: List<PackItemDescriptor>,
        packCipherBytes: ByteArray,
    ): Result<String> =
        runVaultCall {
            val wireManifest =
                manifest.map { item ->
                    PackManifestItemWireDto(
                        kind = item.kind,
                        fileId = item.fileId,
                        folderId = item.folderId,
                        name = item.name,
                        sizeBytes = item.sizeBytes,
                        mimeType = item.mimeType,
                        mediaCategory = item.mediaCategory?.name,
                        wrappedDekB64 = item.wrappedDekB64,
                        blake3Hex = item.blake3Hex,
                        packOffset = item.packOffset,
                        storedSize = item.storedSize,
                        thumbPackOffset = item.thumbPackOffset,
                        thumbStoredSize = item.thumbStoredSize,
                    )
                }
            val manifestJson = json.encodeToString(wireManifest)
            val manifestB64 = Base64.Default.encode(manifestJson.encodeToByteArray())

            val response =
                httpClient.put("$cleanBaseUrl/v2/ingest/pack") {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header("x-vault-attempt", attemptUlid)
                    header("x-pack-manifest", manifestB64)
                    setBody(ByteArrayContent(packCipherBytes, ContentType.Application.OctetStream))
                }
            response.ensureSuccessOrThrow()
            val decoded: PackUploadResponseDto = response.body()
            decoded.remoteAssetId
        }

    override suspend fun signChunks(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndices: List<Int>,
    ): Result<Map<Int, SignedChunkUrl>> =
        runVaultCall {
            if (chunkIndices.isEmpty()) return@runVaultCall emptyMap()
            val merged = mutableMapOf<Int, SignedChunkUrl>()
            for (batch in chunkIndices.distinct().chunked(MAX_SIGN_BATCH)) {
                val response =
                    httpClient.post("$cleanBaseUrl/v2/sign") {
                        header(HttpHeaders.Authorization, "Bearer $accessToken")
                        contentType(ContentType.Application.Json)
                        setBody(
                            SignRequestWireDto(
                                fileId = fileId,
                                version = version,
                                chunkIndices = batch,
                            ),
                        )
                    }
                response.ensureSuccessOrThrow()
                val decoded: SignResponseWireDto = response.body()
                for ((k, v) in decoded.urls) {
                    val idx = k.toIntOrNull() ?: continue
                    merged[idx] = v.toDomain()
                }
            }
            merged
        }

    override suspend fun signThumbnails(
        accessToken: String,
        fileIds: List<String>,
    ): Result<Map<String, SignedChunkUrl>> =
        runVaultCall {
            if (fileIds.isEmpty()) return@runVaultCall emptyMap()
            val merged = mutableMapOf<String, SignedChunkUrl>()
            for (batch in fileIds.distinct().chunked(MAX_THUMB_BATCH)) {
                val response =
                    httpClient.post("$cleanBaseUrl/v2/sign") {
                        header(HttpHeaders.Authorization, "Bearer $accessToken")
                        contentType(ContentType.Application.Json)
                        setBody(SignRequestWireDto(thumbFileIds = batch))
                    }
                response.ensureSuccessOrThrow()
                val decoded: SignResponseWireDto = response.body()
                for ((id, entry) in decoded.thumbs) {
                    merged[id] = entry.toDomain()
                }
            }
            merged
        }

    /**
     * Downloads either a full asset or a byte-range slice (`bytes=start-end`) directly
     * from the pre-signed CDN URL without attaching gateway authorization headers.
     */
    override suspend fun downloadRangeBytes(
        signedUrl: String,
        packOffset: Long?,
        storedSize: Int?,
    ): Result<ByteArray> =
        runVaultCall {
            val response =
                httpClient.get(signedUrl) {
                    if (packOffset != null && storedSize != null && storedSize > 0) {
                        val end = packOffset + storedSize.toLong() - 1L
                        header(HttpHeaders.Range, "bytes=$packOffset-$end")
                    }
                }
            response.ensureSuccessOrThrow()
            response.body()
        }

    /**
     * Streams a signed CDN object or byte-range directly into an Okio [BufferedSink].
     */
    override suspend fun downloadToSink(
        signedUrl: String,
        sink: BufferedSink,
        packOffset: Long?,
        storedSize: Int?,
    ): Result<Long> =
        runVaultCall {
            val response =
                httpClient.get(signedUrl) {
                    if (packOffset != null && storedSize != null && storedSize > 0) {
                        val end = packOffset + storedSize.toLong() - 1L
                        header(HttpHeaders.Range, "bytes=$packOffset-$end")
                    }
                }
            response.ensureSuccessOrThrow()
            val channel = response.bodyAsChannel()
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            var total = 0L
            while (!channel.isClosedForRead) {
                val n = channel.readAvailable(buf, 0, buf.size)
                if (n < 0) break
                if (n > 0) {
                    sink.write(buf, 0, n)
                    total += n
                }
            }
            sink.flush()
            total
        }

    private suspend inline fun <T> runVaultCall(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.Network(t.message ?: "Gateway request failed", t))
        }

    private suspend fun HttpResponse.ensureSuccessOrThrow() {
        if (status.isSuccess()) return
        val body = runCatching { bodyAsText() }.getOrDefault(status.description)
        throw when {
            status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden -> {
                VaultError.Unauthenticated(body)
            }

            else -> {
                VaultError.GatewayUnavailable(body.ifBlank { status.description }, status.value)
            }
        }
    }

    companion object {
        const val MAX_SIGN_BATCH = 8
        const val MAX_THUMB_BATCH = 32
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}