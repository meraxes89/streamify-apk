package com.streamify.supabase

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `SupabaseLibrarySync` HTTP round-trip suite (#622): paginated `user_likes`
 * fetch with auth headers on every request, the 500-row pagination boundary,
 * 4xx/5xx resilience (Result.failure instead of exceptions), and the
 * unauthenticated no-op path. Served entirely by the MockEngine seam.
 */
class SupabaseLibrarySyncClientTest {

    private val me = UserProfile(id = "user-1", email = "l@streamify.app", displayName = "Library Tester")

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

    private fun signIn(user: UserProfile = me) {
        SupabaseClient.setSession(
            token = "valid_user_jwt",
            profile = user,
            refreshToken = "valid_refresh_token",
            expiresAtEpochMs = 0L,
        )
    }

    private fun likesPage(trackIds: List<String>): String =
        trackIds.joinToString(",", prefix = "[", postfix = "]") { tid ->
            """{"user_id":"user-1","track_id":"$tid","created_at":"2026-11-26T01:30:00Z"}"""
        }

    @Test
    fun fetchCloudLikesPaginatesUntilShortPageAndSendsAuthHeaders(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        val requests = mutableListOf<Pair<String, String>>() // url to Authorization header
        val engine = MockEngine { req ->
            requests.add(req.url.toString() to (req.headers[HttpHeaders.Authorization] ?: ""))
            val offset = req.url.parameters["offset"]?.toIntOrNull() ?: 0
            val page =
                when (offset) {
                    0 -> likesPage((1..500).map { "trk-$it" }) // full page -> keep paging
                    500 -> likesPage(listOf("trk-501", "trk-502")) // short page -> stop
                    else -> "[]"
                }
            respond(
                content = page,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString())),
            )
        }
        SupabaseClient.setTestingEnvironment(HttpClient(engine))

        val result = SupabaseLibrarySync.fetchCloudLikesWithTimeResult()

        assertTrue(result.isSuccess)
        val map = result.getOrThrow()
        assertEquals(502, map.size, "both pages merge: 500 full + 2 short")
        assertEquals("2026-11-26T01:30:00Z", map["trk-501"])

        // Two page requests, both with the bearer token and PostgREST filters.
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.second == "Bearer valid_user_jwt" }, "every page request is authenticated")
        assertTrue(requests[0].first.contains("/rest/v1/user_likes"))
        assertTrue(requests[0].first.contains("offset=0"))
        assertTrue(requests[1].first.contains("offset=500"))
    }

    @Test
    fun fetchCloudLikesMapsHttpErrorsToResultFailure(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        val engine = MockEngine { _ ->
            respond(
                content = "{}",
                status = HttpStatusCode.InternalServerError,
                headers = headersOf(HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString())),
            )
        }
        SupabaseClient.setTestingEnvironment(HttpClient(engine))

        val result = SupabaseLibrarySync.fetchCloudLikesWithTimeResult()

        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("500") == true,
            "HTTP status must ride the failure message",
        )
        assertEquals(emptyMap(), SupabaseLibrarySync.fetchCloudLikesWithTime())
    }

    @Test
    fun fetchCloudLikesIsANoOpWhenSignedOut(): Unit = kotlinx.coroutines.runBlocking {
        var calls = 0
        val engine = MockEngine { _ ->
            calls++
            respond(content = "[]", status = HttpStatusCode.OK)
        }
        SupabaseClient.setTestingEnvironment(HttpClient(engine))
        // No signIn.

        assertTrue(SupabaseLibrarySync.fetchCloudLikesWithTimeResult().isFailure)
        assertEquals(0, calls, "unauthenticated path must not hit the network")
        assertEquals(emptyList(), SupabaseLibrarySync.fetchCloudLikes())
    }

    @Test
    fun decodeCloudUserLikesDefaultsMissingOptionalFields() {
        val raw = """
            [
              {"track_id":"full-row","created_at":"2026-11-26T01:30:00Z"},
              {"track_id":"missing-created-at"}
            ]
        """.trimIndent()
        val decoded = SupabaseLibrarySync.decodeCloudUserLikes(raw)
        assertEquals(2, decoded.size, "rows with missing optional fields survive lenient decoding")
        assertEquals("full-row", decoded[0].track_id)
        assertEquals("2026-11-26T01:30:00Z", decoded[0].created_at)
        assertEquals("", decoded[0].user_id, "user_id is defaulted, not crashed on")
        assertNull(decoded[1].created_at, "absent created_at decodes as the null default")
    }
}
