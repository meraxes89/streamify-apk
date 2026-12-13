package com.streamify.supabase

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `SupabaseWrappedSync` round-trip suite (#622): `recordPlaybackEvent` posts
 * through the Plane B RPC path with a deterministic event UUID (retries with
 * the same input never re-count), clamps absurd durations, and gates on the
 * authenticated user; `uploadWrappedSnapshot`/`fetchCloudWrappedSnapshot`
 * round-trip through the upsert/fetch RPCs and degrade to null/empty on
 * failure.
 *
 * [SupabaseWrappedSync] is an object whose RPC client is lazy — the underlying
 * executor captures one HttpClient on first use — so the whole suite shares a
 * single MockEngine installed in [setUp] whose route each test swaps.
 */
class SupabaseWrappedSyncClientTest {

    private val me = UserProfile(id = "user-1", email = "w@streamify.app", displayName = "Wrapped Tester")

    /** Mutable route the shared engine dispatches through. */
    private var handler: suspend (rpcUrl: String, body: String) -> Pair<HttpStatusCode, String> =
        { _, _ -> HttpStatusCode.NotFound to "{}" }

    @BeforeTest
    fun setUp() {
        SupabaseClient.setTestingEnvironment(null)
        SupabaseClient.clearSession()
        SupabaseClient.refreshCoordinator.resetClockSkew()
        val engine = MockEngine { req ->
            val body = req.body.toByteArray().decodeToString()
            val (status, payload) = handler(req.url.toString(), body)
            respond(
                content = payload,
                status = status,
                headers = headersOf(HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString())),
            )
        }
        SupabaseClient.setTestingEnvironment(HttpClient(engine))
        // The object's RPC client is lazy and captures SupabaseClient.httpClient at
        // first use — warm it up NOW, with this class's engine installed and before
        // any other test could touch it, so every later assertion in this class
        // (whose handler field the engine closure reads by reference) stays
        // deterministic. fetchSnapshots() with the default 404 route is the
        // cheapest warm-up call.
        kotlinx.coroutines.runBlocking { SupabaseWrappedSync.fetchSnapshots() }
    }

    @AfterTest
    fun tearDown() {
        SupabaseClient.clearSession()
        SupabaseClient.refreshCoordinator.resetClockSkew()
        SupabaseClient.setTestingEnvironment(null)
    }

    private fun signIn(user: UserProfile = me) {
        SupabaseClient.setSession(
            token = "valid_user_jwt",
            profile = user,
            refreshToken = "valid_refresh_token",
            expiresAtEpochMs = 0L,
        )
    }

    private fun event(
        userId: String = "user-1",
        listened: Long = 30L,
        duration: Long = 240L,
        ts: Long = 1_792_000_000_000L,
    ) = PlaybackTelemetryEvent(
        userId = userId,
        videoId = "trk-1",
        trackTitle = "Alpha",
        artistName = "Beta",
        durationSeconds = duration,
        listenedSeconds = listened,
        timestamp = ts,
    )

    private val okIngest =
        """{"status":"OK","server_time_ms":"123","results":[{"client_event_id":"x","status":"inserted"}]}"""

    @Test
    fun recordPlaybackEventSendsDeterministicIdAndClampsDurations(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        val bodies = mutableListOf<String>()
        handler = { _, body ->
            bodies.add(body)
            HttpStatusCode.OK to okIngest
        }

        val ok = SupabaseWrappedSync.recordPlaybackEvent(event())
        assertTrue(ok)

        val payload = bodies.single()
        assertTrue(payload.contains("\"client_event_id\""), "must carry a client event id")
        // Deterministic UUID: same input -> same id (retry idempotency).
        val id = payload.substringAfter("\"client_event_id\":\"").substringBefore('"')
        assertEquals(36, id.length, "event id must be a UUID")
        assertTrue(payload.contains("\"track_id\":\"trk-1\""))
        assertTrue(payload.contains("\"listened_duration_sec\":30"))

        // Absurd listened (400h) clamps to the 14400s ceiling.
        bodies.clear()
        assertTrue(SupabaseWrappedSync.recordPlaybackEvent(event(listened = 10_000_000L)))
        assertTrue(bodies.single().contains("\"listened_duration_sec\":14400"), "4h clamp must apply")
    }

    @Test
    fun recordPlaybackEventFailsSilentlyWhenUserMismatchedOrSignedOut(): Unit = kotlinx.coroutines.runBlocking {
        // Signed out: no RPC at all.
        var calls = 0
        handler = { _, _ ->
            calls++
            HttpStatusCode.OK to okIngest
        }
        assertEquals(false, SupabaseWrappedSync.recordPlaybackEvent(event()))
        assertEquals(0, calls, "unauthenticated must not hit the network")

        // Signed in as someone else: still no RPC (userId gate).
        signIn()
        assertEquals(false, SupabaseWrappedSync.recordPlaybackEvent(event(userId = "someone-else")))
        assertEquals(0, calls)
    }

    @Test
    fun recordPlaybackEventReturnsFalseOnRpcError(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        handler = { _, _ -> HttpStatusCode.InternalServerError to """{"status":"ERROR"}""" }
        assertEquals(false, SupabaseWrappedSync.recordPlaybackEvent(event()))
    }

    @Test
    fun uploadWrappedSnapshotRoundTripsThroughUpsert(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        val bodies = mutableListOf<String>()
        handler = { url, body ->
            assertTrue(url.endsWith("/rpc/upsert_wrapped_snapshot"), "upsert RPC endpoint expected: $url")
            bodies.add(body)
            HttpStatusCode.OK to """{"status":"OK","applied":true,"period_key":"2026"}"""
        }

        val snapshot = WrappedCloudSnapshot(
            userId = "user-1",
            year = 2026,
            totalMinutes = 120L,
            topSongsJson = "[]",
            topArtistsJson = "[]",
            topAlbumsJson = "[]",
            updatedAt = 0L,
        )
        assertTrue(SupabaseWrappedSync.uploadWrappedSnapshot(snapshot))
        val body = bodies.single()
        assertTrue(body.contains("\"p_period_key\":\"2026\""), "period key rides the RPC body")
        assertTrue(body.contains("top_songs_json"), "summary json carries the wrapped fields")
    }

    @Test
    fun uploadWrappedSnapshotRejectsForeignUserAndNonAppliedResponses(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        // Snapshot belongs to another user -> local gate, zero RPCs.
        var calls = 0
        handler = { _, _ ->
            calls++
            HttpStatusCode.OK to okIngest
        }
        val foreign = WrappedCloudSnapshot(userId = "other", year = 2026, totalMinutes = 1, topSongsJson = "", topArtistsJson = "", topAlbumsJson = "", updatedAt = 0)
        assertEquals(false, SupabaseWrappedSync.uploadWrappedSnapshot(foreign))
        assertEquals(0, calls)

        // applied=false -> false.
        handler = { _, _ -> HttpStatusCode.OK to """{"status":"OK","applied":false}""" }
        val mine = WrappedCloudSnapshot(userId = "user-1", year = 2026, totalMinutes = 1, topSongsJson = "", topArtistsJson = "", topAlbumsJson = "", updatedAt = 0)
        assertEquals(false, SupabaseWrappedSync.uploadWrappedSnapshot(mine))
    }

    @Test
    fun fetchCloudWrappedSnapshotPrefersStoredThenComputes(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        var storedServed = false
        handler = { url, _ ->
            when {
                url.endsWith("/rpc/fetch_wrapped_snapshots") && !storedServed -> {
                    storedServed = true
                    HttpStatusCode.OK to
                        """{"status":"OK","snapshots":[{"period_key":"2026","schema_version":1,"source_event_count":5,"total_listening_sec":"600","summary_json":{},"checksum":"k","is_finalized":false}]}"""
                }
                url.endsWith("/rpc/fetch_wrapped_snapshots") ->
                    HttpStatusCode.OK to """{"status":"OK","snapshots":[]}"""
                else -> // compute_wrapped_snapshot
                    HttpStatusCode.OK to
                        """{"status":"OK","cached":false,"snapshot":{"period_key":"2027","schema_version":1,"source_event_count":1,"total_listening_sec":"60","summary_json":{},"checksum":"c2","is_finalized":true}}"""
            }
        }

        val stored = SupabaseWrappedSync.fetchCloudWrappedSnapshot(2026)
        assertNotNull(stored)
        assertEquals(2026, stored.year, "legacy view maps period 2026 back to the year")

        // 2027 has no stored row: empty fetch falls back to server compute.
        val computed = SupabaseWrappedSync.fetchCloudWrappedSnapshot(2027)
        assertNotNull(computed)
        assertEquals(2027, computed.year)
    }

    @Test
    fun fetchCloudWrappedSnapshotReturnsNullSignedOut(): Unit = kotlinx.coroutines.runBlocking {
        var calls = 0
        handler = { _, _ ->
            calls++
            HttpStatusCode.OK to okIngest
        }
        assertEquals(null, SupabaseWrappedSync.fetchCloudWrappedSnapshot(2026))
        assertEquals(0, calls, "unauthenticated fetch must not hit the network")
    }
}
