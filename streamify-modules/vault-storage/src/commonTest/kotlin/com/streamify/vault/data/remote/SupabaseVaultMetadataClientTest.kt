package com.streamify.vault.data.remote

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SupabaseVaultMetadataClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun testClient(
        userId: String? = "user-123",
        token: String? = "jwt-abc",
        engine: MockEngine,
    ): SupabaseVaultMetadataClient {
        val http =
            HttpClient(engine) {
                install(ContentNegotiation) {
                    json(SupabaseVaultMetadataClient.defaultJson)
                }
            }
        val auth =
            object : VaultAuthTokenPort {
                override fun currentUserId(): String? = userId

                override fun currentAccessToken(): String? = token
            }
        return SupabaseVaultMetadataClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key-xyz",
            authTokenPort = auth,
            httpClient = http,
        )
    }

    @Test
    fun unauthenticatedRequestsFailWithoutNetworkCall() =
        runTest {
            var called = false
            val engine =
                MockEngine {
                    called = true
                    respond("{}", HttpStatusCode.OK, jsonHeaders)
                }
            val client = testClient(userId = null, token = null, engine = engine)

            val res = client.fetchUserVaultKeys()
            assertTrue(res.isFailure)
            assertIs<VaultError.Unauthenticated>(res.exceptionOrNull())
            assertEquals(false, called)
        }

    @Test
    fun postgresQuotaAndNameConflictErrorsMapCleanly() =
        runTest {
            val engine =
                MockEngine { req ->
                    when {
                        req.url.encodedPath.endsWith("/rpc/reserve_vault_upload") -> {
                            respond(
                                content = """{"code":"53100","message":"Storage quota exceeded"}""",
                                status = HttpStatusCode.BadRequest,
                                headers = jsonHeaders,
                            )
                        }

                        req.url.encodedPath.endsWith("/rpc/create_vault_folder") -> {
                            respond(
                                content = """{"code":"23505","message":"duplicate key value violates unique constraint"}""",
                                status = HttpStatusCode.Conflict,
                                headers = jsonHeaders,
                            )
                        }

                        else -> {
                            respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                        }
                    }
                }
            val client = testClient(engine = engine)

            val reserveErr =
                client.reserveVaultUpload(
                    folderId = null,
                    name = "big.bin",
                    sizeBytes = 10_000L,
                    mimeType = "application/octet-stream",
                    mediaCategory = MediaCategory.OTHER,
                    chunkSize = 67_108_864,
                    chunkCount = 1,
                    frameSize = 1_048_576,
                    wrappedDekB64 = "dek",
                    blake3Hex = "00".repeat(32),
                )
            assertIs<VaultError.QuotaExceeded>(reserveErr.exceptionOrNull())

            val folderErr = client.createFolder(parentId = null, name = "Movies")
            assertIs<VaultError.NameConflict>(folderErr.exceptionOrNull())
        }

    @Test
    fun reserveCommitKeyringAndEmptyTrashDecodeProperly() =
        runTest {
            val capturedPaths = mutableListOf<String>()
            val engine =
                MockEngine { req ->
                    assertEquals("anon-key-xyz", req.headers["apikey"])
                    assertEquals("Bearer jwt-abc", req.headers[HttpHeaders.Authorization])
                    capturedPaths += req.url.encodedPath

                    when {
                        req.url.encodedPath.endsWith("/rest/v1/user_vault_keys") && req.method.value == "GET" -> {
                            respond(
                                content =
                                    """
                                    [{
                                      "user_id":"user-123",
                                      "kdf_salt_b64":"c2FsdA==",
                                      "kdf_params_json":{"alg":"argon2id","m":65536,"t":3,"p":2},
                                      "wrapped_umk_passphrase":"wp",
                                      "wrapped_umk_recovery":"wr",
                                      "key_version":1
                                    }]
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        req.url.encodedPath.endsWith("/rpc/reserve_vault_upload") -> {
                            respond(
                                content = """[{"file_id":"f-1","version":1,"upload_expires_at":"2026-12-16T00:00:00Z"}]""",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        req.url.encodedPath.endsWith("/rpc/commit_vault_file") -> {
                            respond(
                                content =
                                    """
                                    {
                                      "file_id":"f-1",
                                      "user_id":"user-123",
                                      "folder_id":null,
                                      "name":"movie.mkv",
                                      "version":1,
                                      "size_bytes":70000000,
                                      "mime_type":"video/x-matroska",
                                      "media_category":"VIDEO",
                                      "crypto_version":1,
                                      "chunk_size":67108864,
                                      "chunk_count":2,
                                      "frame_size":1048576,
                                      "wrapped_dek_b64":"dek",
                                      "blake3_hex":"abcd",
                                      "is_starred":false,
                                      "state":"ACTIVE",
                                      "created_at":"2026-12-14T10:00:00Z",
                                      "updated_at":"2026-12-14T10:01:00Z"
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        req.url.encodedPath.endsWith("/rpc/empty_vault_trash") -> {
                            respond(
                                content = "4096",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        else -> {
                            respond("", HttpStatusCode.NoContent)
                        }
                    }
                }

            val client = testClient(engine = engine)

            val keys = client.fetchUserVaultKeys().getOrThrow()
            assertEquals(
                UserVaultKeysRecord(
                    userId = "user-123",
                    kdfSaltB64 = "c2FsdA==",
                    kdfMemLimit = 65536,
                    kdfOpsLimit = 3,
                    kdfParallelism = 2,
                    wrappedUmkPassphrase = "wp",
                    wrappedUmkRecovery = "wr",
                    keyVersion = 1,
                ),
                keys,
            )

            val reserved =
                client
                    .reserveVaultUpload(
                        folderId = null,
                        name = "movie.mkv",
                        sizeBytes = 70_000_000L,
                        mimeType = "video/x-matroska",
                        mediaCategory = MediaCategory.VIDEO,
                        chunkSize = 67_108_864,
                        chunkCount = 2,
                        frameSize = 1_048_576,
                        wrappedDekB64 = "dek",
                        blake3Hex = "abcd",
                    ).getOrThrow()
            assertEquals("f-1", reserved.fileId)
            assertEquals(1, reserved.version)

            val committed = client.commitVaultFile("f-1").getOrThrow()
            assertEquals("movie.mkv", committed.name)
            assertEquals("ACTIVE", committed.state)

            val freed = client.emptyTrash().getOrThrow()
            assertEquals(4096L, freed)
            assertEquals(4, capturedPaths.size)
        }

    @Test
    fun v31IdempotentReserveCommitWithBlake3AndAbort() =
        runTest {
            val capturedBodies = mutableMapOf<String, String>()
            val engine =
                MockEngine { req ->
                    val path = req.url.encodedPath
                    capturedBodies[path] =
                        (req.body as? io.ktor.http.content.OutgoingContent.ByteArrayContent)
                            ?.bytes()
                            ?.decodeToString()
                            .orEmpty()
                    when {
                        path.endsWith("/rpc/reserve_vault_upload") -> {
                            respond(
                                content =
                                    """[{"file_id":"f-31","version":1,"upload_expires_at":"2026-12-17T00:00:00Z","status":"RESUMED"}]""",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        path.endsWith("/rpc/commit_vault_file") -> {
                            respond(
                                content =
                                    """
                                    {
                                      "file_id":"f-31",
                                      "user_id":"user-123",
                                      "folder_id":null,
                                      "name":"big.mkv",
                                      "version":1,
                                      "size_bytes":5000000000,
                                      "mime_type":"video/x-matroska",
                                      "media_category":"VIDEO",
                                      "crypto_version":1,
                                      "chunk_size":67108864,
                                      "chunk_count":75,
                                      "frame_size":1048576,
                                      "wrapped_dek_b64":"dek-31",
                                      "blake3_hex":"deadbeef",
                                      "is_starred":false,
                                      "state":"ACTIVE",
                                      "created_at":"2026-12-15T10:00:00Z",
                                      "updated_at":"2026-12-15T10:05:00Z"
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        path.endsWith("/rpc/abort_vault_upload") -> {
                            respond(
                                content = "true",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }

                        else -> {
                            respond("", HttpStatusCode.NoContent)
                        }
                    }
                }

            val client = testClient(engine = engine)
            val resumed =
                client
                    .reserveVaultUpload(
                        folderId = null,
                        name = "big.mkv",
                        sizeBytes = 5_000_000_000L,
                        mimeType = "video/x-matroska",
                        mediaCategory = MediaCategory.VIDEO,
                        chunkSize = 67_108_864,
                        chunkCount = 75,
                        frameSize = 1_048_576,
                        wrappedDekB64 = "dek-31",
                        fileId = "f-31",
                    ).getOrThrow()
            assertEquals("RESUMED", resumed.status)

            val committed = client.commitVaultFile(fileId = "f-31", blake3Hex = "deadbeef").getOrThrow()
            assertEquals("deadbeef", committed.blake3Hex)
            assertTrue(capturedBodies["/rest/v1/rpc/commit_vault_file"]?.contains("deadbeef") == true)

            val aborted =
                client
                    .abortVaultUpload(
                        fileId = "f-31",
                        uploadedAssets = listOf(RemoteOrphanAssetDto(releasePk = 7L, remoteAssetId = "999")),
                    ).getOrThrow()
            assertTrue(aborted)
            assertTrue(capturedBodies["/rest/v1/rpc/abort_vault_upload"]?.contains("999") == true)
        }
}