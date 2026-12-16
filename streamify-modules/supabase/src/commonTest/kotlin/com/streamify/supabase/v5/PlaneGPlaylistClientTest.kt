package com.streamify.supabase.v5

import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PlaneGPlaylistClientTest {
    private val json = SupabaseRpcExecutor.DefaultJson

    @AfterTest
    fun tearDown() {
        SupabaseClient.clearSession()
        SupabaseClient.setTestingEnvironment(null)
    }

    @Test
    fun pushOpDtoSerializes64BitHlcAsBase10String() {
        val hlc = 7531942184960009L
        val op =
            PlaneGPushOpDto(
                mutationId = "019a8f10-3b2c-7d1e-9a44-112233445566",
                opKind = "track_moved",
                targetKey = "trk-1",
                hlc = hlc,
                expectedEntryEpoch = "42",
                payload = buildJsonObject { put("sort_key", "Vm4K") },
            )
        val encoded = json.encodeToString(op)
        assertTrue(encoded.contains("\"hlc\":\"7531942184960009\""))
        assertTrue(encoded.contains("\"expected_entry_epoch\":\"42\""))
    }

    @Test
    fun previewPlaylistInviteDecodes8FieldPreviewCardViaMockEngine() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        content =
                            """
                            {
                              "status": "OK",
                              "playlist_id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                              "preview": {
                                "playlist_name": "Roadtrip",
                                "cover_url": "https://cdn.example/cover.jpg",
                                "owner_display_name": "Alice",
                                "owner_avatar_url": null,
                                "track_count": 28,
                                "member_count": 3,
                                "granted_role": "editor",
                                "expires_at": "2026-12-23T00:00:00Z"
                              }
                            }
                            """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt-token", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))

            val result = client.previewPlaylistInvite("deadbeef".repeat(8))
            val ok = assertIs<RpcResult.Ok<PlaneGInvitePreviewResponse>>(result)
            assertEquals("Roadtrip", ok.data.preview?.playlistName)
            assertEquals("editor", ok.data.preview?.grantedRole)
            assertEquals(28, ok.data.preview?.trackCount)
        }

    @Test
    fun pushPlaylistOpsHandlesStaleMoveAnd429RateLimit() =
        runTest {
            var callCount = 0
            val engine =
                MockEngine {
                    callCount++
                    if (callCount == 1) {
                        respond(
                            content =
                                """
                                {
                                  "status": "OK",
                                  "head_seq": "17",
                                  "rebalanced": false,
                                  "server_time_ms": "1795738504200",
                                  "results": [
                                    { "mutation_id": "m1", "status": "stale_move", "error_code": "STALE_MOVE" }
                                  ]
                                }
                                """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    } else {
                        respond(
                            content = """{"message":"Too Many Requests"}""",
                            status = HttpStatusCode.TooManyRequests,
                            headers =
                                headersOf(
                                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                                    HttpHeaders.RetryAfter to listOf("12"),
                                ),
                        )
                    }
                }
            SupabaseClient.setSession(token = "jwt-token", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))

            val first =
                client.pushPlaylistOps(
                    playlistId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                    deviceId = "dev-1",
                    ops =
                        listOf(
                            PlaneGPushOpDto(
                                mutationId = "m1",
                                opKind = "track_moved",
                                targetKey = "trk-1",
                                hlc = 100L,
                                expectedEntryEpoch = "1",
                                payload = buildJsonObject { put("sort_key", "Z") },
                            ),
                        ),
                )
            val ok = assertIs<RpcResult.Ok<PlaneGPushResponse>>(first)
            assertEquals(17L, ok.data.headSeq)
            assertEquals("STALE_MOVE", ok.data.results.single().errorCode)

            val second = client.syncPlaylistHeads()
            val limited = assertIs<RpcResult.RateLimited>(second)
            assertEquals(12_000L, limited.retryAfterMs)
        }

    @Test
    fun phase3RpcsDecodeActivityCandidatesInboxTrashAndReportViaMockEngine() =
        runTest {
            val engine =
                MockEngine { req ->
                    val path = req.url.encodedPath
                    val body =
                        when {
                            path.endsWith("pull_playlist_activity") ->
                                """
                                {
                                  "status": "OK",
                                  "entries": [
                                    {"seq": "42", "actor_id": "u1", "actor_name": "Alice", "op_kind": "track_added", "target_key": "vid1", "payload": {"title": "Song"}, "occurred_hlc": "1001"}
                                  ],
                                  "has_more": true,
                                  "next_before_seq": "42"
                                }
                                """.trimIndent()
                            path.endsWith("search_collaborator_candidates") ->
                                """
                                {
                                  "status": "OK",
                                  "candidates": [{"user_id": "u2", "display_name": "Bob", "avatar_url": null}]
                                }
                                """.trimIndent()
                            path.endsWith("get_my_playlist_invites") ->
                                """
                                {
                                  "status": "OK",
                                  "invites": [{"invite_id": "inv1", "playlist_id": "pl1", "playlist_title": "Mix", "track_count": 5, "role": "editor", "inviter_name": "Alice"}]
                                }
                                """.trimIndent()
                            path.endsWith("get_deleted_collaborative_playlists") ->
                                """
                                {
                                  "status": "OK",
                                  "playlists": [{"playlist_id": "pl2", "title": "Old Mix", "member_count": 2, "track_count": 10, "deleted_at": "2026-12-10T00:00:00Z", "expires_at": "2027-01-09T00:00:00Z"}]
                                }
                                """.trimIndent()
                            path.endsWith("report_playlist") ->
                                """{"status": "OK", "report_id": "rep-1"}"""
                            else -> """{"status": "OK"}"""
                        }
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt-token", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val client = PlaneGPlaylistClient(SupabaseRpcExecutor(httpClient = HttpClient(engine)))

            val activity = assertIs<RpcResult.Ok<PlaneGActivityResponse>>(client.pullPlaylistActivity("pl1"))
            assertEquals(42L, activity.data.entries.single().seq)
            assertTrue(activity.data.hasMore)

            val candidates = assertIs<RpcResult.Ok<PlaneGSearchCandidatesResponse>>(client.searchCollaboratorCandidates("pl1", "Bo"))
            assertEquals("Bob", candidates.data.candidates.single().displayName)

            val invites = assertIs<RpcResult.Ok<PlaneGMyInvitesResponse>>(client.getMyPlaylistInvites())
            assertEquals("inv1", invites.data.invites.single().inviteId)

            val trash = assertIs<RpcResult.Ok<PlaneGDeletedPlaylistsResponse>>(client.getDeletedCollaborativePlaylists())
            assertEquals("Old Mix", trash.data.playlists.single().title)

            val report = assertIs<RpcResult.Ok<PlaneGReportResponse>>(client.reportPlaylist("pl1", "spam", "bad"))
            assertEquals("rep-1", report.data.reportId)
        }
}
