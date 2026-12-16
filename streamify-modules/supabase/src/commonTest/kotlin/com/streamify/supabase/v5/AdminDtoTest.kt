package com.streamify.supabase.v5

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract tests for the Plane F admin RPC DTOs (#527). Fixture shapes mirror
 * the `jsonb_build_object` construction in
 * `20261201000500_v5_plane_f_companions_and_shelves.sql` (`get_admin_dashboard_stats`
 * :291-326, `get_admin_top_tracks` :448-473).
 */
class AdminDtoTest {

    private val json = SupabaseRpcExecutor.DefaultJson

    private fun decodeDashboard(body: String): AdminDashboardStatsDto =
        json.decodeFromString<AdminDashboardStatsDto>(body)

    private fun decodeTopTracks(body: String): AdminTopTracksResponseDto =
        json.decodeFromString<AdminTopTracksResponseDto>(body)

    @Test
    fun dashboardStatsDecodeFullShape() {
        val dto = decodeDashboard(
            """
            {
              "computed_at": "2026-12-09T09:41:00.123456+00:00",
              "users": {"online_5m": 42, "playing_now": 7, "dau_24h": 310, "wau_7d": 1200,
                        "mau_30d": 5400, "stickiness_dau_mau_pct": 5.7, "total_profiles": 8123},
              "devices": {"online_5m": 40, "playing_now": 7, "active_24h": 512,
                          "total_registered": 9011, "revoked": 3},
              "playback": {"plays_24h": 1823, "listening_seconds_24h": 411000,
                           "plays_7d": 10240, "listening_seconds_7d": 2300000,
                           "plays_30d": 40210, "listening_seconds_30d": 9100000,
                           "lifetime_plays": 812345, "lifetime_listening_seconds": 180000000},
              "catalog": {"total_tracks": 52310, "verified_tracks": 40112,
                          "zero_duration_tracks": 318, "avg_quality_score": 87.5},
              "trend_14d": [
                {"date": "2026-12-08", "dau": 291, "plays": 1701, "listening_seconds": 388000},
                {"date": "2026-12-09", "dau": 310, "plays": 1823, "listening_seconds": 411000}
              ]
            }
            """.trimIndent(),
        )

        assertEquals("2026-12-09T09:41:00.123456+00:00", dto.computedAt)
        assertEquals(42, dto.users.online5m)
        assertEquals(7, dto.users.playingNow)
        assertEquals(310, dto.users.dau24h)
        assertEquals(1200, dto.users.wau7d)
        assertEquals(5400, dto.users.mau30d)
        assertEquals(5.7, dto.users.stickinessDauMauPct)
        assertEquals(8123L, dto.users.totalProfiles)
        assertEquals(9011L, dto.devices.totalRegistered)
        assertEquals(3, dto.devices.revoked)
        assertEquals(1823L, dto.playback.plays24h)
        assertEquals(411000L, dto.playback.listeningSeconds24h)
        assertEquals(812345L, dto.playback.lifetimePlays)
        assertEquals(52310L, dto.catalog.totalTracks)
        assertEquals(318L, dto.catalog.zeroDurationTracks)
        assertEquals(87.5, dto.catalog.avgQualityScore)
        assertEquals(2, dto.trend14d.size)
        assertEquals("2026-12-09", dto.trend14d[1].date)
        assertEquals(310, dto.trend14d[1].dau)
        assertEquals(411000L, dto.trend14d[1].listeningSeconds)
    }

    @Test
    fun dashboardStatsToleratesUnknownAndMissingKeys() {
        val dto = decodeDashboard("""{"computed_at": "2026-12-09T00:00:00Z", "future_field": {"x": 1}}""")
        assertEquals("2026-12-09T00:00:00Z", dto.computedAt)
        assertEquals(0, dto.users.dau24h)
        assertEquals(0L, dto.catalog.totalTracks)
        assertTrue(dto.trend14d.isEmpty())

        val empty = decodeDashboard("{}")
        assertNull(empty.computedAt)
        assertEquals(0L, dto.playback.lifetimePlays)
    }

    @Test
    fun topTracksDecodeFullShapeWithNullableCatalogFields() {
        val dto = decodeTopTracks(
            """
            {
              "computed_at": "2026-12-09T09:41:00Z",
              "window_days": 7,
              "items": [
                {"track_id": "t1", "title": "Song One", "artist_name": "Artist A",
                 "album_name": "Album A", "duration_sec": 214, "thumb_url": "https://img/1.jpg",
                 "metadata_authority": 83, "play_count": 954, "unique_listeners": 301,
                 "total_listened_sec": 181000, "last_played_at": "2026-12-09T08:15:00Z"},
                {"track_id": "t2", "title": "Unknown Track", "artist_name": "Unknown Artist",
                 "album_name": null, "duration_sec": null, "thumb_url": null,
                 "metadata_authority": 0, "play_count": 12, "unique_listeners": 4,
                 "total_listened_sec": 900, "last_played_at": null}
              ]
            }
            """.trimIndent(),
        )

        assertEquals(7, dto.windowDays)
        assertEquals(2, dto.items.size)
        val first = dto.items[0]
        assertEquals("t1", first.trackId)
        assertEquals(214, first.durationSec)
        assertEquals(83, first.metadataAuthority)
        assertEquals(954L, first.playCount)
        assertEquals(301, first.uniqueListeners)
        assertEquals(181000L, first.totalListenedSec)
        val second = dto.items[1]
        assertNull(second.albumName)
        assertNull(second.durationSec)
        assertNull(second.lastPlayedAt)
    }

    @Test
    fun topTracksDefaultsOnEmptyObject() {
        val dto = decodeTopTracks("{}")
        assertEquals(30, dto.windowDays)
        assertTrue(dto.items.isEmpty())
        assertNull(dto.computedAt)
    }

    private class FakeExecutor(
        private val fixtures: Map<String, String>,
    ) : SupabaseRpcExecutor(
        httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
    ) {
        val calls = mutableListOf<Pair<String, String>>()

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): RpcResult<T> {
            calls += rpcName to bodyJson
            val root = SupabaseRpcExecutor.DefaultJson.parseToJsonElement(fixtures.getValue(rpcName)).jsonObject
            return RpcResult.Ok(decode(root))
        }
    }

    @Test
    fun clientSendsWindowParamsAndDecodesTopTracks() = runTest {
        val executor = FakeExecutor(
            mapOf(
                "get_admin_top_tracks" to """{"computed_at":"2026-12-09T00:00:00Z","window_days":90,"items":[]}""",
                "get_admin_dashboard_stats" to """{"computed_at":"2026-12-09T00:00:00Z","users":{"dau_24h":5}}""",
            ),
        )
        val client = PlaneFCompanionClient(executor)

        val top = client.getAdminTopTracks(limit = 50, windowDays = 90)
        assertTrue(top is RpcResult.Ok)
        val sentBody = executor.calls.single { it.first == "get_admin_top_tracks" }.second
        val sent = SupabaseRpcExecutor.DefaultJson.parseToJsonElement(sentBody).jsonObject
        assertEquals("50", sent["p_limit"]?.jsonPrimitive?.content)
        assertEquals("90", sent["p_window_days"]?.jsonPrimitive?.content)

        val stats = client.getAdminDashboardStats()
        assertTrue(stats is RpcResult.Ok)
        assertEquals(5, (stats as RpcResult.Ok).data.users.dau24h)
    }

    @Test
    fun clientSendsAuditActionParams() = runTest {
        val executor = FakeExecutor(
            mapOf("log_admin_action" to """{"id":9,"created_at":"2026-12-09T10:00:00Z"}"""),
        )
        val client = PlaneFCompanionClient(executor)

        val result = client.logAdminAction(
            action = "admin_promoted",
            targetId = "u-ada",
            metadata = SupabaseRpcExecutor.DefaultJson.parseToJsonElement("""{"previous_is_admin":false}""").jsonObject,
        )

        assertTrue(result is RpcResult.Ok)
        val sentBody = executor.calls.single { it.first == "log_admin_action" }.second
        val sent = SupabaseRpcExecutor.DefaultJson.parseToJsonElement(sentBody).jsonObject
        assertEquals("admin_promoted", sent["p_action"]?.jsonPrimitive?.content)
        assertEquals("u-ada", sent["p_target_id"]?.jsonPrimitive?.content)
        assertEquals("false", sent["p_metadata"]?.jsonObject?.get("previous_is_admin")?.jsonPrimitive?.content)
    }

    @Test
    fun clientDecodesFleetOverviewAndListenerDevices() = runTest {
        val executor = FakeExecutor(
            mapOf(
                "get_admin_fleet_overview" to """{
                    "computed_at": "2026-12-14T10:00:00Z",
                    "fleet": [{
                        "app_version": "2.0.0",
                        "version_code": 72,
                        "platform": "android",
                        "build_flavor": "standard",
                        "online_devices_5m": 4,
                        "active_devices_24h": 19,
                        "total_registered_devices": 42,
                        "online_users_5m": 4
                    }]
                }""",
                "get_admin_listener_devices" to """{
                    "user_id": "u-ada",
                    "devices": [{
                        "device_id": "dev-1",
                        "device_name": "Pixel 9",
                        "platform": "android",
                        "app_version": "2.0.0",
                        "version_code": 72,
                        "build_flavor": "standard",
                        "git_sha": "abc123",
                        "device_model": "Pixel 9",
                        "os_version": "16",
                        "architecture": "arm64-v8a",
                        "first_seen_at": "2026-12-01T10:00:00Z",
                        "last_active_at": "2026-12-14T09:58:00Z",
                        "is_revoked": true,
                        "revoked_at": "2026-12-15T11:00:00Z",
                        "revoke_reason": "replaced"
                    }, {
                        "device_id": "dev-2",
                        "platform": "ios",
                        "is_revoked": false
                    }]
                }""",
            ),
        )
        val client = PlaneFCompanionClient(executor)

        val fleet = client.getAdminFleetOverviewTyped()
        assertTrue(fleet is RpcResult.Ok)
        val fleetRow = (fleet as RpcResult.Ok).data.fleet.single()
        assertEquals("2.0.0", fleetRow.appVersion)
        assertEquals(72, fleetRow.versionCode)
        assertEquals(19, fleetRow.activeDevices24h)

        val devices = client.getAdminListenerDevices("u-ada")
        assertTrue(devices is RpcResult.Ok)
        val sentBody = executor.calls.single { it.first == "get_admin_listener_devices" }.second
        assertEquals("u-ada", SupabaseRpcExecutor.DefaultJson.parseToJsonElement(sentBody).jsonObject["p_user_id"]?.jsonPrimitive?.content)
        val devRows = (devices as RpcResult.Ok).data.devices
        assertEquals(2, devRows.size)
        val dev = devRows.first()
        assertEquals("2.0.0", dev.appVersion)
        assertEquals(72, dev.versionCode)
        assertEquals("android", dev.platform)
        assertEquals("Pixel 9", dev.deviceName)
        assertEquals("Pixel 9", dev.deviceModel)
        assertEquals("16", dev.osVersion)
        assertEquals("arm64-v8a", dev.architecture)
        assertEquals("2026-12-01T10:00:00Z", dev.firstSeenAt)
        assertEquals("abc123", dev.gitSha)
        assertTrue(dev.isRevoked)
        assertEquals("2026-12-15T11:00:00Z", dev.revokedAt)
        assertEquals("replaced", dev.revokeReason)
        // Pre-extension payloads (missing identity columns) decode to defaults.
        val legacy = devRows[1]
        assertNull(legacy.deviceName)
        assertNull(legacy.deviceModel)
        assertNull(legacy.revokedAt)
        assertFalse(legacy.isRevoked)
    }

    @Test
    fun clientSendsActivityAndHistoryParamsAndDecodes() = runTest {
        val executor = FakeExecutor(
            mapOf(
                "get_admin_listener_activity" to """{
                    "user_id": "u-ada",
                    "computed_at": "2026-12-16T10:00:00Z",
                    "window_days": 7,
                    "activity": [{
                        "date": "2026-12-15",
                        "plays": 12,
                        "listening_seconds": 2400,
                        "distinct_tracks": 9
                    }],
                    "totals": {"plays": 12, "listening_seconds": 2400, "active_days": 1},
                    "busiest_day": {"date": "2026-12-15", "plays": 12, "listening_seconds": 2400}
                }""",
                "get_admin_listener_history" to """{
                    "user_id": "u-ada",
                    "computed_at": "2026-12-16T10:00:00Z",
                    "total_count": 41,
                    "items": [{
                        "client_event_id": "e1",
                        "track_id": "t1",
                        "title": "Song One",
                        "artist_name": "Artist A",
                        "artwork_url": null,
                        "duration_sec": null,
                        "listened_duration_sec": 12,
                        "played_at": "2026-12-16T09:00:00Z",
                        "play_counted": false,
                        "source_context": "queue"
                    }]
                }""",
            ),
        )
        val client = PlaneFCompanionClient(executor)

        val activity = client.getAdminListenerActivity("u-ada", windowDays = 7)
        assertTrue(activity is RpcResult.Ok)
        val activityData = (activity as RpcResult.Ok).data
        assertEquals(7, activityData.windowDays)
        assertEquals(12L, activityData.activity.single().plays)
        assertEquals(2400L, activityData.activity.single().listeningSeconds)
        assertEquals(12L, activityData.busiestDay?.plays)
        assertEquals(1, activityData.totals.activeDays)
        val activityBody = SupabaseRpcExecutor.DefaultJson
            .parseToJsonElement(executor.calls.single { it.first == "get_admin_listener_activity" }.second)
            .jsonObject
        assertEquals("u-ada", activityBody["p_user_id"]?.jsonPrimitive?.content)
        assertEquals("7", activityBody["p_days"]?.jsonPrimitive?.content)

        val history = client.getAdminListenerHistory("u-ada", offset = 50)
        assertTrue(history is RpcResult.Ok)
        val historyData = (history as RpcResult.Ok).data
        assertEquals(41L, historyData.totalCount)
        val row = historyData.items.single()
        assertEquals("e1", row.clientEventId)
        assertNull(row.durationSec)
        assertEquals(12L, row.listenedDurationSec)
        assertFalse(row.playCounted)
        val historyBody = SupabaseRpcExecutor.DefaultJson
            .parseToJsonElement(executor.calls.single { it.first == "get_admin_listener_history" }.second)
            .jsonObject
        assertEquals("u-ada", historyBody["p_user_id"]?.jsonPrimitive?.content)
        assertEquals("50", historyBody["p_offset"]?.jsonPrimitive?.content)
        assertEquals("50", historyBody["p_limit"]?.jsonPrimitive?.content)
    }

    @Test
    fun clientSendsTopLibraryPresenceParamsAndDecodes() = runTest {
        val executor = FakeExecutor(
            mapOf(
                "get_admin_listener_top" to """{
                    "user_id": "u-ada",
                    "computed_at": "2026-12-16T10:00:00Z",
                    "window_days": 7,
                    "tracks": [{
                        "track_id": "t1",
                        "title": "Song One",
                        "artist_name": "Artist A",
                        "thumb_url": null,
                        "duration_sec": 214,
                        "metadata_authority": 83,
                        "play_count": 41,
                        "total_listened_sec": 8200,
                        "last_played_at": "2026-12-16T09:00:00Z"
                    }],
                    "artists": [{
                        "artist_name": "Artist A",
                        "play_count": 41,
                        "total_listened_sec": 8200,
                        "thumb_url": null
                    }]
                }""",
                "get_admin_listener_library" to """{
                    "user_id": "u-ada",
                    "computed_at": "2026-12-16T10:00:00Z",
                    "likes_count": 17,
                    "favorites_by_type": [{"item_type": "artist", "count": 5}],
                    "library_tracks_count": 120,
                    "podcasts_in_progress": 3,
                    "playlists": [{
                        "id": "p1",
                        "name": "Morning",
                        "track_count": 25,
                        "is_public": true,
                        "updated_at": "2026-12-10T10:00:00Z"
                    }]
                }""",
                "get_admin_listener_presence" to """{
                    "user_id": "u-ada",
                    "computed_at": "2026-12-16T10:00:00Z",
                    "is_live": true,
                    "device_name": "Pixel 9",
                    "platform": "android",
                    "track_title": "Song One",
                    "artist_name": "Artist A",
                    "position_ms": 61000,
                    "duration_ms": 214000,
                    "is_playing": true,
                    "captured_at": "2026-12-16T09:59:30Z"
                }""",
            ),
        )
        val client = PlaneFCompanionClient(executor)

        val top = client.getAdminListenerTop("u-ada", limit = 10, windowDays = 7)
        assertTrue(top is RpcResult.Ok)
        val topData = (top as RpcResult.Ok).data
        assertEquals(7, topData.windowDays)
        assertEquals(41L, topData.tracks.single().playCount)
        assertEquals(83, topData.tracks.single().metadataAuthority)
        assertEquals("Artist A", topData.artists.single().artistName)
        val topBody = SupabaseRpcExecutor.DefaultJson
            .parseToJsonElement(executor.calls.single { it.first == "get_admin_listener_top" }.second)
            .jsonObject
        assertEquals("u-ada", topBody["p_user_id"]?.jsonPrimitive?.content)
        assertEquals("10", topBody["p_limit"]?.jsonPrimitive?.content)
        assertEquals("7", topBody["p_window_days"]?.jsonPrimitive?.content)

        val library = client.getAdminListenerLibrary("u-ada")
        assertTrue(library is RpcResult.Ok)
        val libraryData = (library as RpcResult.Ok).data
        assertEquals(17L, libraryData.likesCount)
        assertEquals(5L, libraryData.favoritesByType.single().count)
        assertEquals("Morning", libraryData.playlists.single().name)
        assertEquals(25L, libraryData.playlists.single().trackCount)
        assertTrue(libraryData.playlists.single().isPublic)

        val presence = client.getAdminListenerPresence("u-ada")
        assertTrue(presence is RpcResult.Ok)
        val presenceData = (presence as RpcResult.Ok).data
        assertTrue(presenceData.isLive)
        assertEquals("Song One", presenceData.trackTitle)
        assertEquals(61000L, presenceData.positionMs)
        assertNull(presenceData.artworkUrl)
    }
}
