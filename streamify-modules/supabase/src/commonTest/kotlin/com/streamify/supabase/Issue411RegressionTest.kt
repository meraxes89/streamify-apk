package com.streamify.supabase

import com.streamify.supabase.v5.SupabaseRpcExecutor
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

class Issue411RegressionTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val authenticatedUser = UserProfile(
        id = "11111111-1111-4111-8111-111111111111",
        email = "listener@streamify.app",
        displayName = "Listener",
        isAdmin = false,
    )

    private val adminUser = authenticatedUser.copy(isAdmin = true)

    @BeforeTest
    fun setUp() {
        SupabaseClient.setTestingEnvironment(null)
        SupabaseClient.clearSession()
        SupabaseClient.refreshCoordinator.resetClockSkew()
    }

    @AfterTest
    fun tearDown() {
        SupabaseClient.clearSession()
        SupabaseClient.refreshCoordinator.resetClockSkew()
        SupabaseClient.setTestingEnvironment(null)
    }

    private fun installMockClient(
        handler: suspend (url: String, bodyText: String) -> Pair<HttpStatusCode, Pair<String, Map<String, String>>>,
    ) {
        val engine = MockEngine { req ->
            val rawBody = when (val b = req.body) {
                is TextContent -> b.text
                else -> b.toByteArray().decodeToString()
            }
            val (status, payloadAndHeaders) = handler(req.url.toString(), rawBody)
            val (payload, extraHeaders) = payloadAndHeaders
            val hdrs = headersOf(
                HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                *extraHeaders.map { (k, v) -> k to listOf(v) }.toTypedArray(),
            )
            respond(content = payload, status = status, headers = hdrs)
        }
        val client = HttpClient(engine) {
            install(ContentNegotiation) { json(json) }
        }
        SupabaseClient.setTestingEnvironment(client)
    }

    private fun signIn(user: UserProfile = authenticatedUser, expiresAtMs: Long = 0L) {
        SupabaseClient.setSession(
            token = "valid_user_jwt",
            profile = user,
            refreshToken = "valid_refresh_token",
            expiresAtEpochMs = expiresAtMs,
        )
    }

    // ── Finding 1: sync_push translation & non-empty failure on applied == 0 ──

    @Test
    fun syncPushTranslatesLegacyOpsToV5AndMapsResponse() = runTest {
        signIn()
        val capturedUrls = mutableListOf<String>()
        var capturedPushBody: String? = null

        installMockClient { url, body ->
            capturedUrls.add(url)
            when {
                url.endsWith("/rpc/sync_push_v5") -> {
                    capturedPushBody = body
                    val parsed = json.parseToJsonElement(body).jsonObject
                    val muts = parsed["p_mutations"]!!.jsonArray
                    val resultsJson = buildJsonArray {
                        for (m in muts) {
                            val mutId = m.jsonObject["mutation_id"]!!.jsonPrimitive.content
                            add(buildJsonObject {
                                put("mutation_id", mutId)
                                put("status", "applied")
                                put("rev", "42")
                            })
                        }
                    }
                    HttpStatusCode.OK to (
                        buildJsonObject {
                            put("protocol_version", 5)
                            put("status", "OK")
                            put("server_time_ms", "1795656600000")
                            put("own_rev", "42")
                            put("head_rev", "42")
                            put("results", resultsJson)
                        }.toString() to emptyMap()
                    )
                }
                url.endsWith("/rpc/ingest_playback_events") -> {
                    val parsed = json.parseToJsonElement(body).jsonObject
                    val events = parsed["p_events"]!!.jsonArray
                    val evId = events[0].jsonObject["client_event_id"]!!.jsonPrimitive.content
                    HttpStatusCode.OK to (
                        """{"status":"OK","results":[{"client_event_id":"$evId","status":"applied"}]}""" to emptyMap()
                    )
                }
                url.endsWith("/rpc/upsert_search_query") -> {
                    HttpStatusCode.OK to ("""{"status":"OK","applied_count":1}""" to emptyMap())
                }
                else -> HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val ops = buildJsonArray {
            add(SupabaseLibrarySync.buildSyncOp("like", "U", "dQw4w9WgXcQ", 1000L))
            add(
                SupabaseLibrarySync.buildSyncOp(
                    entity = "settings",
                    op = "U",
                    key = "settings",
                    hlc = 1001L,
                    data = buildJsonObject {
                        put("settings", buildJsonObject {
                            put("theme_mode", "DARK")
                            put("normalize_volume", "true")
                        })
                    },
                )
            )
            add(
                SupabaseLibrarySync.buildSyncOp(
                    entity = "history",
                    op = "I",
                    key = "ev-1",
                    hlc = 1002L,
                    data = buildJsonObject {
                        put("track_id", "dQw4w9WgXcQ")
                        put("listened_duration_sec", 45)
                        put("listened_at", "2026-11-26T01:30:00Z")
                    },
                )
            )
            add(SupabaseLibrarySync.buildSyncOp("search", "U", "lofi beats", 1003L))
        }

        val res = SupabaseLibrarySync.syncPush(ops, "dev-test").getOrThrow()
        assertEquals(4, res.applied)
        assertEquals(0, res.rejected)
        assertEquals(42L, res.cursor)
        assertEquals(4, res.results.size)
        assertTrue(capturedUrls.any { it.endsWith("/rpc/sync_push_v5") })
        assertTrue(capturedUrls.any { it.endsWith("/rpc/ingest_playback_events") })
        assertTrue(capturedUrls.any { it.endsWith("/rpc/upsert_search_query") })
        assertTrue(capturedUrls.none { it.endsWith("/rpc/sync_push") })

        val v5Muts = json.parseToJsonElement(capturedPushBody!!).jsonObject["p_mutations"]!!.jsonArray
        assertEquals(3, v5Muts.size) // 1 like + 2 split settings
        assertEquals("user_like", v5Muts[0].jsonObject["entity_type"]!!.jsonPrimitive.content)
        assertEquals("dQw4w9WgXcQ", v5Muts[0].jsonObject["payload"]!!.jsonObject["track_id"]!!.jsonPrimitive.content)
        assertEquals("user_setting", v5Muts[1].jsonObject["entity_type"]!!.jsonPrimitive.content)
        assertEquals("user_setting", v5Muts[2].jsonObject["entity_type"]!!.jsonPrimitive.content)
    }

    @Test
    fun syncLikeFailsWhenServerAppliesZeroOpsForNonEmptyInput() = runTest {
        signIn()
        installMockClient { url, _ ->
            if (url.endsWith("/rpc/sync_push_v5")) {
                HttpStatusCode.OK to (
                    """{"protocol_version":5,"status":"OK","head_rev":"10","results":[]}""" to emptyMap()
                )
            } else {
                HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val res = SupabaseLibrarySync.syncLike(
            trackId = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            isLiked = true,
            hlc = 5000L,
        )
        assertTrue(res.isFailure, "Non-empty compat push with 0 applied ops must fail")
    }

    @Test
    fun syncPushRejectsUnknownEntityKind() = runTest {
        signIn()
        installMockClient { _, _ ->
            HttpStatusCode.InternalServerError to ("should not be called" to emptyMap())
        }
        val ops = buildJsonArray {
            add(SupabaseLibrarySync.buildSyncOp("unknown_kind", "U", "k1", 100L))
        }
        val res = SupabaseLibrarySync.syncPush(ops, "dev-1").getOrThrow()
        assertEquals(0, res.applied)
        assertEquals(1, res.rejected)
        assertEquals("rejected", res.results.single().status)
    }

    // ── Finding 2: sync_pull v5 DTO decoding & status handling ──

    @Test
    fun syncPullDecodesV5ChangesIntoLegacySyncPullOps() = runTest {
        signIn()
        installMockClient { url, _ ->
            assertTrue(url.endsWith("/rpc/sync_pull_v5"))
            HttpStatusCode.OK to (
                """
                {
                  "protocol_version": 5,
                  "status": "OK",
                  "server_time_ms": "1795656600000",
                  "head_rev": "25",
                  "min_available_rev": "1",
                  "next_rev": "25",
                  "has_more": true,
                  "changes": [
                    {
                      "rev": "24",
                      "mutation_id": "m1",
                      "entity_type": "user_like",
                      "entity_key": "dQw4w9WgXcQ",
                      "op": "upsert",
                      "hlc": "7558000000000000000",
                      "origin_device_id": "dev-remote",
                      "payload": { "track_id": "dQw4w9WgXcQ" }
                    },
                    {
                      "rev": "25",
                      "mutation_id": "m2",
                      "entity_type": "playlist_track",
                      "entity_key": "pl-uuid:trk-1",
                      "op": "delete",
                      "hlc": "7558000000000000001",
                      "origin_device_id": "dev-remote",
                      "payload": { "playlist_id": "pl-uuid", "track_id": "trk-1" }
                    }
                  ]
                }
                """.trimIndent() to emptyMap()
            )
        }

        val pull = SupabaseLibrarySync.syncPull(since = 20L, limit = 100, deviceId = "dev-local").getOrThrow()
        assertEquals(25L, pull.cursor)
        assertEquals(25L, pull.headCursor)
        assertTrue(pull.hasMore)
        assertEquals(2, pull.ops.size)
        assertEquals("like", pull.ops[0].entity)
        assertEquals("U", pull.ops[0].op)
        assertEquals("dQw4w9WgXcQ", pull.ops[0].key)
        assertEquals("dev-remote", pull.ops[0].data?.get("modified_by")?.jsonPrimitive?.content)
        assertEquals("playlist_track", pull.ops[1].entity)
        assertEquals("D", pull.ops[1].op)
        assertEquals("pl-uuid|trk-1", pull.ops[1].key)
    }

    @Test
    fun syncPullPropagatesCursorExpiredAsFailure() = runTest {
        signIn()
        installMockClient { _, _ ->
            HttpStatusCode.OK to (
                """{"protocol_version":5,"status":"CURSOR_EXPIRED","head_rev":"100","min_available_rev":"50"}""" to emptyMap()
            )
        }
        val res = SupabaseLibrarySync.syncPull(since = 5L)
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message?.contains("CURSOR_EXPIRED") == true)
    }

    // ── Finding 3: playlist_track UUID key consistency ──

    @Test
    fun syncPlaylistUsesUuidRowKeysAndSortKeysConsistently() = runTest {
        signIn()
        val playlistId = "22222222-2222-4222-8222-222222222222"
        val existingRowId = "33333333-3333-4333-8333-333333333333"
        val uuidRegex = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        var pushBody: String? = null

        installMockClient { url, body ->
            when {
                url.contains("/rest/v1/playlist_tracks") -> {
                    HttpStatusCode.OK to (
                        """[{"id":"$existingRowId","playlist_id":"$playlistId","track_id":"oldTrack123","position":0}]""" to emptyMap()
                    )
                }
                url.endsWith("/rpc/sync_push_v5") -> {
                    pushBody = body
                    val muts = json.parseToJsonElement(body).jsonObject["p_mutations"]!!.jsonArray
                    val resultsJson = buildJsonArray {
                        for (m in muts) {
                            add(buildJsonObject {
                                put("mutation_id", m.jsonObject["mutation_id"]!!.jsonPrimitive.content)
                                put("status", "applied")
                                put("rev", "1")
                            })
                        }
                    }
                    HttpStatusCode.OK to (
                        """{"protocol_version":5,"status":"OK","head_rev":"1","results":$resultsJson}""" to emptyMap()
                    )
                }
                else -> HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val res = SupabaseLibrarySync.syncPlaylist(
            playlistId = playlistId,
            name = "My Mix",
            trackIds = listOf("dQw4w9WgXcQ"),
            hlc = 9000L,
        )
        assertTrue(res.isSuccess)

        val muts = json.parseToJsonElement(pushBody!!).jsonObject["p_mutations"]!!.jsonArray
        val trackMuts = muts.filter { it.jsonObject["entity_type"]!!.jsonPrimitive.content == "playlist_track" }
        assertEquals(2, trackMuts.size) // 1 delete (oldTrack123) + 1 upsert (dQw4w9WgXcQ)

        val deletePayload = trackMuts[0].jsonObject["payload"]!!.jsonObject
        val upsertPayload = trackMuts[1].jsonObject["payload"]!!.jsonObject
        assertEquals(existingRowId, deletePayload["id"]!!.jsonPrimitive.content)
        assertTrue(uuidRegex.matches(upsertPayload["id"]!!.jsonPrimitive.content))
        assertNotEquals("dQw4w9WgXcQ", upsertPayload["id"]!!.jsonPrimitive.content)
        assertEquals("dQw4w9WgXcQ", upsertPayload["track_id"]!!.jsonPrimitive.content)
        assertTrue(Regex("^[0-9A-Za-z]+$").matches(upsertPayload["sort_key"]!!.jsonPrimitive.content))
    }

    // ── Finding 4: No fabricated friend activity ──

    @Test
    fun fetchLiveFriendActivityReturnsEmptyInsteadOfFabricatingWhenNoLivePresence() = runTest {
        signIn()
        installMockClient { url, _ ->
            when {
                url.contains("/rest/v1/v_live_presence") -> HttpStatusCode.OK to ("[]" to emptyMap())
                url.contains("/rest/v1/profiles") -> HttpStatusCode.OK to (
                    """[{"id":"99999999-9999-4999-8999-999999999999","display_name":"Friend A","listening_seconds":3600,"total_plays":50}]""" to emptyMap()
                )
                else -> HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val activity = SupabaseFriendSync.fetchLiveFriendActivity()
        assertTrue(activity.isEmpty(), "Must not fabricate Starboy/Blinding Lights activity when v_live_presence is empty")
    }

    @Test
    fun fetchLiveFriendActivityMapsRealPresenceRowsOnly() = runTest {
        signIn()
        installMockClient { url, _ ->
            when {
                url.contains("/rest/v1/v_live_presence") -> HttpStatusCode.OK to (
                    """[{"user_id":"99999999-9999-4999-8999-999999999999","track_id":"trk99","track_title":"Real Song","artist_name":"Real Artist","artwork_url":"https://example.com/a.jpg","is_playing":true,"effective_position_ms":12000,"duration_ms":180000}]""" to emptyMap()
                )
                url.contains("/rest/v1/profiles") -> HttpStatusCode.OK to (
                    """[{"id":"99999999-9999-4999-8999-999999999999","display_name":"Friend A","avatar_url":"","listening_seconds":1800,"total_plays":10}]""" to emptyMap()
                )
                else -> HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val activity = SupabaseFriendSync.fetchLiveFriendActivity()
        assertEquals(1, activity.size)
        assertEquals("Friend A", activity[0].displayName)
        assertEquals("Real Song", activity[0].trackTitle)
        assertEquals("Real Artist", activity[0].trackArtist)
        assertNull(activity[0].jamCode)
    }

    // ── Finding 5: No fabricated admin telemetry ──

    @Test
    fun getAdminTelemetryFailsOnTotalBackendOutage() = runTest {
        signIn(adminUser)
        installMockClient { _, _ ->
            HttpStatusCode.InternalServerError to ("backend down" to emptyMap())
        }

        val res = SupabaseAdminClient.getAdminTelemetry()
        assertTrue(res.isFailure, "Total backend failure must return failure instead of fabricated metrics")
    }

    @Test
    fun getAdminTelemetryComputes24hDauAndReportsDegradedOnPartialFailure() = runTest {
        signIn(adminUser)
        val recentIso = (Clock.System.now() - 2.hours).toString()
        val staleIso = (Clock.System.now() - 72.hours).toString()

        installMockClient { url, _ ->
            when {
                url.contains("/rest/v1/profiles") -> HttpStatusCode.OK to (
                    """
                    [
                      {"id":"u1","total_plays":5,"last_active_at":"$recentIso"},
                      {"id":"u2","total_plays":3,"last_active_at":"$staleIso"},
                      {"id":"u3","total_plays":0,"last_active_at":""}
                    ]
                    """.trimIndent() to emptyMap()
                )
                url.contains("/rest/v1/tracks") -> HttpStatusCode.InternalServerError to ("err" to emptyMap())
                url.contains("/rest/v1/playlists") -> HttpStatusCode.OK to ("[]" to mapOf("content-range" to "0-0/7"))
                url.contains("/rest/v1/user_likes") -> HttpStatusCode.OK to ("[]" to mapOf("content-range" to "0-0/19"))
                else -> HttpStatusCode.NotFound to ("{}" to emptyMap())
            }
        }

        val telemetry = SupabaseAdminClient.getAdminTelemetry().getOrThrow()
        assertEquals(3, telemetry.totalUsers)
        assertEquals(1, telemetry.dau24h)
        assertEquals(0, telemetry.totalTracks)
        assertEquals(7, telemetry.totalPlaylists)
        assertEquals(19, telemetry.totalLikes)
        assertFalse(telemetry.rpcHealthy)
        assertEquals("Degraded", telemetry.serverStatus)
    }

    // ── Finding 6: Fail closed when signed out / no DEFAULT_USER fallback ──

    @Test
    fun signedOutReadsAndSyncFailClosedWithoutDefaultUserFallback() = runTest {
        assertNull(SupabaseClient.currentUser.value)
        @Suppress("DEPRECATION")
        assertEquals("", SupabaseConfig.DEFAULT_USER.id)

        var networkCalled = false
        installMockClient { _, _ ->
            networkCalled = true
            HttpStatusCode.OK to ("[]" to emptyMap())
        }

        assertTrue(SupabaseLibrarySync.fetchCloudLikesWithTimeResult().isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudItemFavoritesResult("artist").isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudItemFavoritesWithMetadataResult("album").isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudLibraryTracksResult().isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudEpisodeStatesResult().isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudPlaylistsResult().isFailure)
        assertTrue(SupabaseLibrarySync.fetchCloudSearchHistoryResult().isFailure)
        assertTrue(SupabaseLibrarySync.syncPull(0L).isFailure)
        assertTrue(
            SupabaseLibrarySync.syncPush(
                buildJsonArray { add(SupabaseLibrarySync.buildSyncOp("like", "U", "trk", 1L)) },
                "dev",
            ).isFailure
        )
        assertTrue(SupabaseFriendSync.reportPlayback("trk", "Title", "Artist").isFailure)
        assertTrue(SupabaseFriendSync.fetchLiveFriendActivity().isEmpty())
        assertTrue(StreamifyAuthManager.signInAsDefaultUser().isFailure)
        assertFalse(networkCalled, "Signed-out calls must fail closed before issuing network requests")
    }

    // ── Finding 8: Clock-skew wired from RPC & HTTP Date headers into refreshCoordinator ──

    @Test
    fun clockSkewFromRpcAndHttpDateTriggersProactiveRefresh() = runTest {
        val localNow = Clock.System.now().toEpochMilliseconds()
        // Token expires in 9 minutes locally; without skew (>5m buffer) it would NOT refresh.
        signIn(expiresAtMs = localNow + 540_000L)

        var refreshCalled = false
        installMockClient { url, _ ->
            if (url.endsWith("/auth/v1/token?grant_type=refresh_token")) {
                refreshCalled = true
                HttpStatusCode.OK to (
                    """{"access_token":"refreshed_jwt","refresh_token":"rotated_rt","expires_in":3600}""" to emptyMap()
                )
            } else {
                HttpStatusCode.OK to ("{}" to emptyMap())
            }
        }

        // Feed server_time_ms = localNow + 10 minutes via SupabaseRpcExecutor -> updates refreshCoordinator.
        val executor = object : SupabaseRpcExecutor(httpClient = SupabaseClient.httpClient) {
            fun testDecode(serverMs: Long) =
                decodeRawResponse(200, """{"status":"OK","server_time_ms":"$serverMs"}""", "dev") { it }
        }
        executor.testDecode(localNow + 600_000L)
        assertTrue(SupabaseClient.refreshCoordinator.serverClockSkewMs > 500_000L)

        val token = SupabaseClient.ensureValidAccessToken()
        assertTrue(refreshCalled, "Clock skew +10m must trigger proactive refresh when token expires in 9m locally")
        assertEquals("refreshed_jwt", token)
    }
}
