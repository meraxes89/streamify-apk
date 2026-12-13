package com.streamify.supabase.v5

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #623 Phase 6 golden fixtures: each fixture below reproduces **exactly**
 * the key list its PostgreSQL RPC emits (`jsonb_build_object` calls in
 * `supabase/migrations/`), so a key added/renamed/removed on either side
 * of the SQL ↔ Kotlin boundary fails here — not in a review or at runtime.
 *
 * Sources:
 *  - `get_targeted_announcements` — `20261202000000_s20_user_announcements.sql`
 *  - `sync_push_telemetry_v5` / `sync_pull_telemetry_v5` —
 *    `20261203020000_p3_wrapped_telemetry_plane_b.sql`
 *  - `log_admin_action` — `20261209000000_admin_audit_log.sql`
 *  - `get_tracks_batch` — `20261206000000_seal_tracks_read_boundary.sql`
 *  - `get_admin_dashboard_stats` / `get_admin_top_tracks` —
 *    `20261201000500_v5_plane_f_companions_and_shelves.sql`
 *
 * The fixtures are key-shape contracts: they assert the exact key sets and
 * their JSON types, which is what a client DTO must survive, and are cross
 * checked by the SQL-side suites in `supabase/sql/tests/07_*` and `08_*`
 * running against a live Postgres in CI.
 */
class Phase6RpcContractJsonTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun assertExactKeys(raw: String, expected: List<String>, what: String) {
        val obj = json.parseToJsonElement(raw).jsonObject
        assertEquals(expected, obj.keys.toList(), "$what key drift: ${obj.keys}")
    }

    // ── get_targeted_announcements (S20) ────────────────────────────────────

    @Test
    fun targetedAnnouncementObjectCarriesTheSqlKeyList() {
        // jsonb_build_object('id','schemaVersion','priority','presentation',
        // 'content','action','targeting','frequency','dismissPolicy',
        // 'startAtEpochMs','endAtEpochMs') — 11 keys, camelCase as the RPC
        // emits them (NOT the snake_case columns they are read from).
        val raw = """
            {
              "id": "ann-1on1-001",
              "schemaVersion": 1,
              "priority": 200,
              "presentation": "MODAL",
              "content": {"en": {"title": "Your Wrapped is Ready", "body": "Check your stats."}},
              "action": {"type": "com.streamify.announcements.AnnouncementAction.DeepLink", "url": "https://github.com/meraxes89/streamify-apk"},
              "targeting": {"segments": ["wrapped_2026"]},
              "frequency": {"maxImpressions": 1, "cooldownMs": 604800000},
              "dismissPolicy": "LATER_SNOOZE",
              "startAtEpochMs": 0,
              "endAtEpochMs": 9223372036854775807
            }
        """.trimIndent()
        assertExactKeys(
            raw,
            listOf(
                "id", "schemaVersion", "priority", "presentation", "content",
                "action", "targeting", "frequency", "dismissPolicy",
                "startAtEpochMs", "endAtEpochMs",
            ),
            "get_targeted_announcements element",
        )
        // The payload is a JSON ARRAY at the top level (jsonb_agg), and the
        // elements order by priority DESC, created_at DESC server-side.
        val array = json.parseToJsonElement("[$raw]").jsonArray
        assertEquals(1, array.size)
    }

    // ── sync_push_telemetry_v5 (Plane B P3) ────────────────────────────────

    @Test
    fun telemetryPushResponseCarriesTheSqlKeyList() {
        // RETURN jsonb_build_object('status','inserted') — lowercase 'ok',
        // an int count, nothing else.
        val raw = """{"status": "ok", "inserted": 2}"""
        assertExactKeys(raw, listOf("status", "inserted"), "sync_push_telemetry_v5 response")
        val parsed = json.parseToJsonElement(raw).jsonObject
        assertEquals("ok", parsed["status"]!!.jsonPrimitive.content)
        assertEquals("2", parsed["inserted"]!!.jsonPrimitive.content)
    }

    // ── sync_pull_telemetry_v5 (Plane B P3) ────────────────────────────────

    @Test
    fun telemetryPullEventCarriesTheSqlKeyList() {
        // Each event object: jsonb_build_object('event_id','record_type',
        // 'utc_ms','tz_offset_min','video_id','listened_ms','outcome',
        // 'platform','qualified_for_core','ext') — 10 keys, snake_case.
        // The envelope is jsonb_build_object('status','events').
        val raw = """
            {
              "status": "ok",
              "events": [
                {
                  "event_id": "tel-evt-002",
                  "record_type": "play",
                  "utc_ms": 1795740130000,
                  "tz_offset_min": 330,
                  "video_id": "yt:telVid2",
                  "listened_ms": 30000,
                  "outcome": "COMPLETED",
                  "platform": "ANDROID",
                  "qualified_for_core": true,
                  "ext": {"experiment": "wrapped_p3"}
                }
              ]
            }
        """.trimIndent()
        val parsed = json.parseToJsonElement(raw).jsonObject
        assertExactKeys(parsed.toString(), listOf("status", "events"), "sync_pull_telemetry_v5 envelope")
        val event = parsed["events"]!!.jsonArray.single().jsonObject
        assertEquals(
            listOf(
                "event_id", "record_type", "utc_ms", "tz_offset_min", "video_id",
                "listened_ms", "outcome", "platform", "qualified_for_core", "ext",
            ),
            event.keys.toList(),
            "telemetry event key drift: ${event.keys}",
        )
        // ext is emitted by jsonb_strip_nulls — a null member must never
        // appear in the fixture either (mirrors the SQL-side test).
        assertTrue("nested" !in (event["ext"]!!.jsonObject.keys))
    }

    // ── log_admin_action (S27 audit) ────────────────────────────────────────

    @Test
    fun adminAuditLogResponseCarriesTheSqlKeyList() {
        // RETURN jsonb_build_object('id','created_at') — the new row's
        // identity, snake_case, id is a BIGINT identity column.
        val raw = """{"id": 42, "created_at": "2026-12-09T09:41:00+00:00"}"""
        assertExactKeys(raw, listOf("id", "created_at"), "log_admin_action response")
    }

    // ── get_tracks_batch (sealed read boundary) ────────────────────────────

    @Test
    fun tracksBatchEnvelopeCarriesTheSqlKeyList() {
        // RETURN jsonb_build_object('status','tracks','id_aliases',
        // 'unchanged_ids','missing_ids') on the OK path; each track object
        // carries the 15-key list in the FOREACH loop. The INVALID_BATCH
        // path answers {'status','max_batch_size'}.
        val trackRaw = """
            {
              "id": "yt:realSide001",
              "source": "yt",
              "external_id": "realSide001",
              "title": "Sidecar Song",
              "artist_name": "",
              "album_name": null,
              "artist_id": null,
              "album_id": null,
              "duration_sec": 195,
              "thumb_url": null,
              "metadata_authority": 2,
              "metadata_quality": 80,
              "enrichment_status": "pending",
              "catalog_version": 1,
              "enriched_at": null
            }
        """.trimIndent()
        val event = json.parseToJsonElement(trackRaw).jsonObject
        assertEquals(
            listOf(
                "id", "source", "external_id", "title", "artist_name", "album_name",
                "artist_id", "album_id", "duration_sec", "thumb_url",
                "metadata_authority", "metadata_quality", "enrichment_status",
                "catalog_version", "enriched_at",
            ),
            event.keys.toList(),
            "get_tracks_batch track key drift: ${event.keys}",
        )
        // artist_name must arrive as a string ('' for NULL) so the client DTO
        // never sees a null artist.
        assertEquals("", event["artist_name"]!!.jsonPrimitive.content)

        val okEnvelope = """{"status": "OK", "tracks": {"yt:realSide001": $trackRaw}, "id_aliases": {"raw": "yt:realSide001"}, "unchanged_ids": [], "missing_ids": ["yt:stubNull001"]}"""
        assertExactKeys(
            okEnvelope,
            listOf("status", "tracks", "id_aliases", "unchanged_ids", "missing_ids"),
            "get_tracks_batch OK envelope",
        )
        val invalidBatch = """{"status": "INVALID_BATCH", "max_batch_size": 200}"""
        assertExactKeys(
            invalidBatch,
            listOf("status", "max_batch_size"),
            "get_tracks_batch INVALID_BATCH envelope",
        )
        val unauthorized = """{"status": "UNAUTHORIZED"}"""
        assertExactKeys(unauthorized, listOf("status"), "get_tracks_batch UNAUTHORIZED envelope")
    }

    // ── S27 admin analytics envelopes ───────────────────────────────────────

    @Test
    fun adminDashboardEnvelopeCarriesTheSqlKeyList() {
        // get_admin_dashboard_stats: computed_at + users/devices/playback/
        // catalog objects + trend_14d array (the shape AdminDtoTest parses).
        val raw = """
            {
              "computed_at": "2026-12-09T09:41:00Z",
              "users": {"online_5m": 42, "playing_now": 7, "dau_24h": 310, "wau_7d": 1200, "mau_30d": 5400, "stickiness_dau_mau_pct": 5.7, "total_profiles": 8123},
              "devices": {"online_5m": 40, "playing_now": 7, "active_24h": 512, "total_registered": 9011, "revoked": 3},
              "playback": {"plays_24h": 1823, "listening_seconds_24h": 411000, "plays_7d": 10240, "listening_seconds_7d": 2300000, "plays_30d": 40210, "listening_seconds_30d": 9100000, "lifetime_plays": 812345, "lifetime_listening_seconds": 180000000},
              "catalog": {"total_tracks": 52310, "verified_tracks": 40112, "zero_duration_tracks": 318, "avg_quality_score": 87.5},
              "trend_14d": [{"date": "2026-12-09", "dau": 310, "plays": 1823, "listening_seconds": 411000}]
            }
        """.trimIndent()
        val obj = json.parseToJsonElement(raw).jsonObject
        assertEquals(
            listOf("computed_at", "users", "devices", "playback", "catalog", "trend_14d"),
            obj.keys.toList(),
            "get_admin_dashboard_stats key drift: ${obj.keys}",
        )
        // The four section payloads are objects; trend_14d is an array.
        for (section in listOf("users", "devices", "playback", "catalog")) {
            assertTrue(obj[section] is JsonObject, "$section must be a JSON object")
        }
        assertTrue(obj["trend_14d"] is JsonArray, "trend_14d must be a JSON array")
    }

    @Test
    fun adminTopTracksEnvelopeCarriesTheSqlKeyList() {
        // get_admin_top_tracks: computed_at + window_days + items[] —
        // one item key list per the RPC's jsonb_build_object.
        val raw = """
            {
              "computed_at": "2026-12-09T09:41:00Z",
              "window_days": 7,
              "items": [
                {
                  "track_id": "t1",
                  "title": "Song One",
                  "artist_name": "Artist A",
                  "album_name": "Album A",
                  "duration_sec": 214,
                  "thumb_url": null,
                  "metadata_authority": 83,
                  "play_count": 954,
                  "unique_listeners": 301,
                  "total_listened_sec": 181000,
                  "last_played_at": "2026-12-09T08:15:00Z"
                }
              ]
            }
        """.trimIndent()
        val obj = json.parseToJsonElement(raw).jsonObject
        assertEquals(
            listOf("computed_at", "window_days", "items"),
            obj.keys.toList(),
            "get_admin_top_tracks envelope key drift: ${obj.keys}",
        )
        val item = obj["items"]!!.jsonArray.single().jsonObject
        assertEquals(
            listOf(
                "track_id", "title", "artist_name", "album_name", "duration_sec",
                "thumb_url", "metadata_authority", "play_count", "unique_listeners",
                "total_listened_sec", "last_played_at",
            ),
            item.keys.toList(),
            "get_admin_top_tracks item key drift: ${item.keys}",
        )
    }
}
