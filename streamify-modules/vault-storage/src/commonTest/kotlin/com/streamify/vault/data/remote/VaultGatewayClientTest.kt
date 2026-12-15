package com.streamify.vault.data.remote

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.spi.PackItemDescriptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import okio.Buffer
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultGatewayClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun gatewayFor(engine: MockEngine): VaultGatewayClient {
        val http =
            HttpClient(engine) {
                install(ContentNegotiation) {
                    json(SupabaseVaultMetadataClient.defaultJson)
                }
            }
        return VaultGatewayClient("https://vault-gateway.example.workers.dev", http)
    }

    @Test
    fun chunkUploadStreamAndPackUploadEncodeHeadersAccurately() =
        runTest {
            var chunkLengthHeader: Long? = null
            var decodedManifestB64: String? = null
            val engine =
                MockEngine { req ->
                    when {
                        req.url.encodedPath == "/v2/ingest/chunk" -> {
                            assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
                            assertEquals("f-1", req.headers["x-vault-file-id"])
                            assertEquals("2", req.headers["x-vault-chunk-index"])
                            chunkLengthHeader = req.body.contentLength
                            respond(
                                content =
                                    """
                                    {
                                      "file_id":"f-1","version":1,"chunk_index":2,
                                      "release_pk":9,"remote_asset_id":"gh-99","stored_size":5
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.Created,
                                headers = jsonHeaders,
                            )
                        }

                        req.url.encodedPath == "/v2/ingest/pack" -> {
                            decodedManifestB64 = req.headers["x-pack-manifest"]
                            respond(
                                content =
                                    """
                                    {
                                      "release_pk":9,"remote_asset_id":"gh-pack-1",
                                      "committed_file_ids":["f-2"],"added_bytes":4,"added_files":1
                                    }
                                    """.trimIndent(),
                                status = HttpStatusCode.Created,
                                headers = jsonHeaders,
                            )
                        }

                        else -> {
                            respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                        }
                    }
                }

            val client = gatewayFor(engine)
            val streamRes =
                client.uploadChunkStream(
                    accessToken = "tok",
                    fileId = "f-1",
                    version = 1,
                    chunkIndex = 2,
                    plainSize = 5,
                    contentLength = 5L,
                    blake3Hex = "aa".repeat(32),
                    attemptUlid = "att1",
                    sourceProvider = { Buffer().writeUtf8("hello") },
                )
            assertEquals("gh-99", streamRes.getOrThrow())
            assertEquals(5L, chunkLengthHeader)

            val packRes =
                client.uploadPack(
                    accessToken = "tok",
                    attemptUlid = "att2",
                    manifest =
                        listOf(
                            PackItemDescriptor(
                                kind = "FILE",
                                fileId = "f-2",
                                name = "गाना.mp3",
                                sizeBytes = 4L,
                                mimeType = "audio/mpeg",
                                mediaCategory = MediaCategory.AUDIO,
                                wrappedDekB64 = "dek",
                                blake3Hex = "bb".repeat(32),
                                packOffset = 0L,
                                storedSize = 4,
                            ),
                        ),
                    packCipherBytes = byteArrayOf(1, 2, 3, 4),
                )
            assertEquals("gh-pack-1", packRes.getOrThrow())
            val manifestJson = Base64.Default.decode(decodedManifestB64!!).decodeToString()
            assertTrue(manifestJson.contains("गाना.mp3"))
        }

    @Test
    fun batchSigningSplitsOver8AndCdnDownloadSendsRangeWithoutAuthHeader() =
        runTest {
            val chunkBatches = mutableListOf<String>()
            var cdnAuthHeader: String? = "unexpected"
            var cdnRangeHeader: String? = null

            val engine =
                MockEngine { req ->
                    when {
                        req.url.encodedPath == "/v2/sign" -> {
                            val bodyStr =
                                when (val b = req.body) {
                                    is TextContent -> b.text
                                    else -> b.toByteArray().decodeToString()
                                }
                            chunkBatches += bodyStr
                            val indices = Regex("\\d+").findAll(bodyStr.substringAfter("chunk_indices")).map { it.value }.toList()
                            val entries =
                                indices.joinToString(",") { idx ->
                                    "\"$idx\":{\"url\":\"https://objects.githubusercontent.com/blob/$idx\",\"pack_offset\":100,\"stored_size\":25,\"expires_at\":9999999999,\"cache_hit\":false}"
                                }
                            respond("{\"urls\":{$entries},\"thumbs\":{}}", HttpStatusCode.OK, jsonHeaders)
                        }

                        req.url.host == "objects.githubusercontent.com" -> {
                            cdnAuthHeader = req.headers[HttpHeaders.Authorization]
                            cdnRangeHeader = req.headers[HttpHeaders.Range]
                            respond(byteArrayOf(9, 8, 7), HttpStatusCode.PartialContent)
                        }

                        else -> {
                            respond("{}", HttpStatusCode.NotFound)
                        }
                    }
                }

            val client = gatewayFor(engine)
            val signed = client.signChunks("tok", "f-1", 1, (0..10).toList()).getOrThrow()
            assertEquals(2, chunkBatches.size)
            assertEquals(11, signed.size)
            assertEquals("https://objects.githubusercontent.com/blob/10", signed[10]?.url)

            val slice = client.downloadRangeBytes("https://objects.githubusercontent.com/blob/0", 100L, 25).getOrThrow()
            assertEquals(listOf(9.toByte(), 8.toByte(), 7.toByte()), slice.toList())
            assertNull(cdnAuthHeader)
            assertEquals("bytes=100-124", cdnRangeHeader)
        }
}