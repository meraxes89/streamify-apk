package com.streamify.vault.data.remote

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Ktor PostgREST & RPC implementation of [VaultMetadataPort].
 */
class SupabaseVaultMetadataClient(
    private val supabaseUrl: String,
    private val supabaseAnonKey: String,
    private val authTokenPort: VaultAuthTokenPort,
    private val httpClient: HttpClient = createDefaultHttpClient(),
    private val json: Json = defaultJson,
) : VaultMetadataPort {
    private val cleanBaseUrl: String = supabaseUrl.trimEnd('/')

    override suspend fun fetchUserVaultKeys(): Result<UserVaultKeysRecord?> =
        withAuth { userId, token ->
            val response =
                httpClient.get("$cleanBaseUrl/rest/v1/user_vault_keys") {
                    applySupabaseHeaders(token)
                    parameter("user_id", "eq.$userId")
                    parameter("select", "*")
                    parameter("limit", "1")
                }
            response.ensureSuccessOrThrow()
            val list: List<RemoteUserVaultKeysDto> = response.body()
            list.firstOrNull()?.toDomain()
        }

    override suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord): Result<Unit> =
        withAuth { _, token ->
            val dto = RemoteUserVaultKeysDto.fromDomain(record)
            val response =
                httpClient.post("$cleanBaseUrl/rest/v1/user_vault_keys") {
                    applySupabaseHeaders(token)
                    header("Prefer", "resolution=merge-duplicates,return=minimal")
                    contentType(ContentType.Application.Json)
                    setBody(dto)
                }
            response.ensureSuccessOrThrow()
            Unit
        }

    override suspend fun ensureUserQuota(): Result<RemoteQuotaDto> =
        withAuth { _, token ->
            val response =
                httpClient.post("$cleanBaseUrl/rest/v1/rpc/ensure_user_quota") {
                    applySupabaseHeaders(token)
                    contentType(ContentType.Application.Json)
                    setBody(JsonObject(emptyMap()))
                }
            response.ensureSuccessOrThrow()
            response.body()
        }

    override suspend fun fetchAllActiveAndTrashedFolders(): Result<List<RemoteFolderDto>> =
        withAuth { userId, token ->
            fetchPaged { offset, pageSize ->
                val response =
                    httpClient.get("$cleanBaseUrl/rest/v1/vault_folders") {
                        applySupabaseHeaders(token)
                        parameter("user_id", "eq.$userId")
                        parameter("state", "in.(ACTIVE,TRASHED)")
                        parameter("select", "*")
                        parameter("order", "created_at.asc")
                        parameter("limit", pageSize.toString())
                        parameter("offset", offset.toString())
                    }
                response.ensureSuccessOrThrow()
                response.body<List<RemoteFolderDto>>()
            }
        }

    override suspend fun fetchAllActiveAndTrashedFiles(): Result<List<RemoteFileDto>> =
        withAuth { userId, token ->
            fetchPaged { offset, pageSize ->
                val response =
                    httpClient.get("$cleanBaseUrl/rest/v1/vault_files") {
                        applySupabaseHeaders(token)
                        parameter("user_id", "eq.$userId")
                        parameter("state", "in.(UPLOADING,ACTIVE,TRASHED)")
                        parameter("select", "*")
                        parameter("order", "created_at.asc")
                        parameter("limit", pageSize.toString())
                        parameter("offset", offset.toString())
                    }
                response.ensureSuccessOrThrow()
                response.body<List<RemoteFileDto>>()
            }
        }

    override suspend fun fetchChunksForFile(
        fileId: String,
        version: Int,
    ): Result<List<RemoteChunkDto>> =
        withAuth { _, token ->
            val response =
                httpClient.get("$cleanBaseUrl/rest/v1/vault_chunks") {
                    applySupabaseHeaders(token)
                    parameter("file_id", "eq.$fileId")
                    parameter("version", "eq.$version")
                    parameter("select", "*")
                    parameter("order", "chunk_index.asc")
                }
            response.ensureSuccessOrThrow()
            response.body()
        }

    override suspend fun fetchSyncLogSince(
        afterSeq: Long,
        limit: Int,
    ): Result<List<RemoteSyncLogDto>> =
        withAuth { userId, token ->
            val response =
                httpClient.get("$cleanBaseUrl/rest/v1/vault_sync_log") {
                    applySupabaseHeaders(token)
                    parameter("user_id", "eq.$userId")
                    parameter("seq", "gt.$afterSeq")
                    parameter("select", "*")
                    parameter("order", "seq.asc")
                    parameter("limit", limit.toString())
                }
            response.ensureSuccessOrThrow()
            response.body()
        }

    override suspend fun createFolder(
        parentId: String?,
        name: String,
        colorHex: String?,
    ): Result<RemoteFolderDto> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_parent_id", parentId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_name", name)
                    put("p_color_hex", colorHex?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            postRpc(token, "create_vault_folder", payload).body()
        }

    override suspend fun renameItem(
        id: String,
        isFolder: Boolean,
        newName: String,
    ): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_id", id)
                    put("p_is_folder", isFolder)
                    put("p_new_name", newName)
                }
            postRpc(token, "rename_vault_item", payload)
            Unit
        }

    override suspend fun setStarred(
        id: String,
        isFolder: Boolean,
        starred: Boolean,
    ): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_id", id)
                    put("p_is_folder", isFolder)
                    put("p_starred", starred)
                }
            postRpc(token, "set_vault_starred", payload)
            Unit
        }

    override suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_folder_ids", buildJsonArray { folderIds.forEach { add(JsonPrimitive(it)) } })
                    put("p_file_ids", buildJsonArray { fileIds.forEach { add(JsonPrimitive(it)) } })
                    put("p_target_folder_id", targetFolderId?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            postRpc(token, "move_vault_items", payload)
            Unit
        }

    override suspend fun touchFileOpened(fileId: String): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_file_id", fileId)
                }
            postRpc(token, "touch_vault_file_opened", payload)
            Unit
        }

    override suspend fun trashFolderRecursive(folderId: String): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_folder_id", folderId)
                }
            postRpc(token, "trash_folder_recursive", payload)
            Unit
        }

    override suspend fun trashFiles(fileIds: List<String>): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_file_ids", buildJsonArray { fileIds.forEach { add(JsonPrimitive(it)) } })
                }
            postRpc(token, "trash_vault_files", payload)
            Unit
        }

    override suspend fun restoreItems(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_folder_ids", buildJsonArray { folderIds.forEach { add(JsonPrimitive(it)) } })
                    put("p_file_ids", buildJsonArray { fileIds.forEach { add(JsonPrimitive(it)) } })
                }
            postRpc(token, "restore_vault_items", payload)
            Unit
        }

    override suspend fun emptyTrash(): Result<Long> =
        withAuth { _, token ->
            postRpc(token, "empty_vault_trash", JsonObject(emptyMap())).body()
        }

    override suspend fun reserveVaultUpload(
        folderId: String?,
        name: String,
        sizeBytes: Long,
        mimeType: String,
        mediaCategory: MediaCategory,
        chunkSize: Int,
        chunkCount: Int,
        frameSize: Int,
        wrappedDekB64: String,
        blake3Hex: String,
        mediaMeta: JsonElement?,
        fileId: String?,
    ): Result<RemoteUploadReservationDto> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_folder_id", folderId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_name", name)
                    put("p_size_bytes", sizeBytes)
                    put("p_mime_type", mimeType)
                    put("p_media_category", mediaCategory.name)
                    put("p_chunk_size", chunkSize)
                    put("p_chunk_count", chunkCount)
                    put("p_frame_size", frameSize)
                    put("p_wrapped_dek", wrappedDekB64)
                    put("p_blake3_hex", blake3Hex)
                    put("p_media_meta", mediaMeta ?: JsonNull)
                    put("p_file_id", fileId?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            val rows: List<RemoteUploadReservationDto> = postRpc(token, "reserve_vault_upload", payload).body()
            rows.firstOrNull()
                ?: throw VaultError.GatewayUnavailable("reserve_vault_upload returned empty set")
        }

    override suspend fun commitVaultFile(
        fileId: String,
        thumbReleasePk: Long?,
        thumbAssetId: String?,
        thumbPackOffset: Long?,
        thumbStoredSize: Int?,
        blake3Hex: String?,
    ): Result<RemoteFileDto> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_file_id", fileId)
                    put("p_thumb_release_pk", thumbReleasePk?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_thumb_asset_id", thumbAssetId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_thumb_pack_offset", thumbPackOffset?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_thumb_stored_size", thumbStoredSize?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("p_blake3_hex", blake3Hex?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            postRpc(token, "commit_vault_file", payload).body()
        }

    override suspend fun abortVaultUpload(
        fileId: String,
        uploadedAssets: List<RemoteOrphanAssetDto>,
    ): Result<Boolean> =
        withAuth { _, token ->
            val payload =
                buildJsonObject {
                    put("p_file_id", fileId)
                    put(
                        "p_uploaded_assets",
                        buildJsonArray {
                            uploadedAssets.forEach { asset ->
                                add(
                                    buildJsonObject {
                                        put("release_pk", asset.releasePk)
                                        put("remote_asset_id", asset.remoteAssetId)
                                    },
                                )
                            }
                        },
                    )
                }
            postRpc(token, "abort_vault_upload", payload).body()
        }

    private suspend fun postRpc(
        token: String,
        rpcName: String,
        body: JsonObject,
    ): HttpResponse {
        val response =
            httpClient.post("$cleanBaseUrl/rest/v1/rpc/$rpcName") {
                applySupabaseHeaders(token)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        response.ensureSuccessOrThrow()
        return response
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applySupabaseHeaders(accessToken: String) {
        header("apikey", supabaseAnonKey)
        header(HttpHeaders.Authorization, "Bearer $accessToken")
    }

    private suspend inline fun <T> withAuth(block: (userId: String, accessToken: String) -> T): Result<T> {
        val userId = authTokenPort.currentUserId()
        val token = authTokenPort.currentAccessToken()
        if (userId.isNullOrBlank() || token.isNullOrBlank()) {
            return Result.failure(VaultError.Unauthenticated())
        }
        return try {
            Result.success(block(userId, token))
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.Network(t.message ?: "Supabase request failed", t))
        }
    }

    private suspend fun HttpResponse.ensureSuccessOrThrow() {
        if (status.isSuccess()) return
        val rawBody = runCatching { bodyAsText() }.getOrDefault("")
        val parsed = runCatching { json.decodeFromString<PostgrestErrorDto>(rawBody) }.getOrNull()
        val msg = parsed?.message?.takeIf { it.isNotBlank() } ?: rawBody.ifBlank { status.description }
        val code = parsed?.code
        throw when {
            status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden || code == "42501" -> {
                VaultError.Unauthenticated(msg)
            }

            code == "53100" -> {
                VaultError.QuotaExceeded(msg)
            }
            code == "23505" -> {
                VaultError.NameConflict(msg)
            }
            status.value >= 500 -> {
                VaultError.GatewayUnavailable(msg, status.value)
            }
            else -> {
                VaultError.Network("Supabase error (${code ?: status.value}): $msg")
            }
        }
    }

    private suspend fun <T> fetchPaged(
        pageSize: Int = DEFAULT_PAGE_SIZE,
        fetchPage: suspend (offset: Int, limit: Int) -> List<T>,
    ): List<T> {
        val all = mutableListOf<T>()
        var offset = 0
        while (true) {
            val page = fetchPage(offset, pageSize)
            all += page
            if (page.size < pageSize) break
            offset += page.size
        }
        return all
    }

    companion object {
        private const val DEFAULT_PAGE_SIZE = 1000

        val defaultJson: Json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                explicitNulls = false
            }

        fun createDefaultHttpClient(jsonConfig: Json = defaultJson): HttpClient =
            HttpClient {
                install(ContentNegotiation) {
                    json(jsonConfig)
                }
            }
    }
}