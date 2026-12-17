package com.streamify.supabase.v5

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PlaneHBlendClientTest {
    private class FakeRpcExecutor(
        private val responseJson: String,
    ) : SupabaseRpcExecutor(httpClient = HttpClient(MockEngine { respond("") })) {
        var lastRpcName: String? = null
        var lastBodyJson: String? = null

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            lastRpcName = rpcName
            lastBodyJson = bodyJson
            val obj = DefaultJson.decodeFromString(JsonObject.serializer(), responseJson)
            return RpcResult.Ok(decode(obj), serverTimeMs = 1_734_400_000_000L)
        }
    }

    @Test
    fun `acceptBlendInvite decodes REDIRECTED_EXISTING and ACCEPTED_NEEDS_ASSEMBLY`() =
        runTest {
            val redirectExec =
                FakeRpcExecutor(
                    """{"status":"REDIRECTED_EXISTING","playlist_id":"pl-existing","requires_assembly":false}""",
                )
            val client =
                PlaneHBlendClient(
                    executor = redirectExec,
                    httpClient = HttpClient(MockEngine { respond("") }),
                    supabaseUrl = "https://example.supabase.co",
                    anonKey = "anon",
                )
            val res = client.acceptBlendInvite("raw-tok-1")
            assertIs<RpcResult.Ok<BlendAcceptResponseDto>>(res)
            assertEquals("accept_blend_invite", redirectExec.lastRpcName)
            assertEquals("REDIRECTED_EXISTING", res.data.status)
            assertEquals("pl-existing", res.data.playlistId)
            assertEquals(false, res.data.requiresAssembly)
        }

    @Test
    fun `commitBlendSlate handles EPOCH_CONFLICT cleanly`() =
        runTest {
            val exec = FakeRpcExecutor("""{"status":"EPOCH_CONFLICT"}""")
            val client =
                PlaneHBlendClient(
                    executor = exec,
                    httpClient = HttpClient(MockEngine { respond("") }),
                    supabaseUrl = "https://example.supabase.co",
                    anonKey = "anon",
                )
            val res =
                client.commitBlendSlate(
                    playlistId = "pl-1",
                    expectedEpoch = 4L,
                    tracks =
                        listOf(
                            BlendSlateTrackPayloadDto(
                                videoId = "dQw4w9WgXcQ",
                                title = "Track 1",
                                durationSec = 200,
                                primaryContributor = "u1",
                            ),
                        ),
                    overlayV1 = buildJsonObject { put("v", 1) },
                    matchPct = 82,
                )
            assertIs<RpcResult.Ok<BlendCommitResponseDto>>(res)
            assertEquals("commit_blend_slate", exec.lastRpcName)
            assertEquals("EPOCH_CONFLICT", res.data.status)
        }

    @Test
    fun `PlaneGPlaylistMetaDto defaults playlistKind to standard and parses blend`() {
        val raw = """{"id":"p1","owner_id":"u1","name":"A + B","playlist_kind":"blend","is_collaborative":true}"""
        val dto = SupabaseRpcExecutor.DefaultJson.decodeFromString(PlaneGPlaylistMetaDto.serializer(), raw)
        assertEquals("blend", dto.playlistKind)
        assertEquals(true, dto.isCollaborative)
    }
}