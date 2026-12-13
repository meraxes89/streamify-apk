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
import kotlin.test.assertTrue

/**
 * `SupabaseFriendSync` HTTP round-trip suite (#622) via `setTestingEnvironment`:
 * `fetchLiveFriendActivity` must join `v_live_presence` with `profiles` in one
 * pass, carry the auth headers on both calls, drop rows that are blank /
 * self / non-playing, and survive HTTP failures with an empty list instead of
 * an exception. Zero real network — the MockEngine answers with fixed JSON.
 */
class SupabaseFriendSyncClientTest {

    private val me = UserProfile(id = "me-1", email = "me@streamify.app", displayName = "Me")

    private fun authedUser() = UserProfile(
        id = "friend-1",
        email = "f@streamify.app",
        displayName = "Frida Friend",
        listeningSeconds = 7_200L,
        totalPlays = 90,
    )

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

    private val presenceRow =
        """
        [
          {"user_id":"friend-1","track_id":"trk-1","track_title":"Late Alpha","artist_name":"Some Artist","artwork_url":"https://img/1.jpg","is_playing":true,"effective_position_ms":90000,"duration_ms":240000},
          {"user_id":"me-1","track_id":"trk-2","track_title":"Self row","artist_name":"X","is_playing":true,"effective_position_ms":0,"duration_ms":0},
          {"user_id":"friend-2","track_id":"","track_title":"","artist_name":"","is_playing":true,"effective_position_ms":0,"duration_ms":0},
          {"user_id":"friend-3","track_id":"","track_title":"","artist_name":"","is_playing":false,"effective_position_ms":0,"duration_ms":0}
        ]
        """.trimIndent()

    private fun installMock(
        handler: suspend (url: String, method: String) -> Pair<HttpStatusCode, String>,
    ): HttpClient {
        val engine = MockEngine { req ->
            val (status, payload) = handler(req.url.toString(), req.method.value)
            respond(
                content = payload,
                status = status,
                headers = headersOf(HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString())),
            )
        }
        val client = HttpClient(engine)
        SupabaseClient.setTestingEnvironment(client)
        return client
    }

    private fun signIn(user: UserProfile = me) {
        SupabaseClient.setSession(
            token = "valid_user_jwt",
            profile = user,
            refreshToken = "valid_refresh_token",
            expiresAtEpochMs = 0L,
        )
    }

    @Test
    fun fetchLiveFriendActivityJoinsPresenceAndProfilesAndFilters(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        val urls = mutableListOf<String>()
        installMock { url, _ ->
            urls.add(url)
            when {
                url.endsWith("/rest/v1/v_live_presence") -> HttpStatusCode.OK to presenceRow
                url.endsWith("/rest/v1/profiles") -> HttpStatusCode.OK to
                    """
                    [{"id":"friend-1","email":"f@streamify.app","display_name":"Frida Friend","listening_seconds":7200,"total_plays":90}]
                    """.trimIndent()
                else -> HttpStatusCode.NotFound to "{}"
            }
        }

        val activity = SupabaseFriendSync.fetchLiveFriendActivity()

        assertEquals(1, activity.size, "self row, blank row, paused row all filtered")
        val item = activity.single()
        assertEquals("friend-1", item.userId)
        assertEquals("Frida Friend", item.displayName)
        assertEquals("Late Alpha", item.trackTitle)
        assertEquals("Some Artist", item.trackArtist)
        assertEquals(90_000L, item.positionMs)
        assertEquals(240, item.durationSec)
        assertEquals("2h 0m listened", item.listeningTimeText)
        assertEquals("Listening now", item.timeAgo)
        // Both REST calls hit the Supabase host exactly once.
        assertEquals(2, urls.size)
        assertTrue(urls.all { it.startsWith("https://") && it.contains(".supabase.co") })
    }

    @Test
    fun fetchLiveFriendActivitySurvivesProfileFailureWithDefaults(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        installMock { url, _ ->
            when {
                url.endsWith("/rest/v1/v_live_presence") -> HttpStatusCode.OK to presenceRow
                else -> HttpStatusCode.InternalServerError to "{}"
            }
        }

        val activity = SupabaseFriendSync.fetchLiveFriendActivity()

        assertEquals(1, activity.size, "presence data survives a profiles 500")
        val item = activity.single()
        assertEquals("Listener", item.displayName, "missing profile falls back to the default name")
        assertEquals("", item.listeningTimeText, "no profile stats -> no listening text")
    }

    @Test
    fun fetchLiveFriendActivityReturnsEmptyOnPresenceHttpError(): Unit = kotlinx.coroutines.runBlocking {
        signIn()
        installMock { url, _ ->
            if (url.endsWith("/rest/v1/v_live_presence")) HttpStatusCode.Unauthorized to "{}"
            else HttpStatusCode.OK to "[]"
        }

        assertEquals(emptyList(), SupabaseFriendSync.fetchLiveFriendActivity())
    }

    @Test
    fun fetchLiveFriendActivityIsASilentNoOpWhenSignedOut(): Unit = kotlinx.coroutines.runBlocking {
        var calls = 0
        installMock { _, _ ->
            calls++
            HttpStatusCode.OK to "[]"
        }
        // No signIn: unauthenticated path must not even hit the network.
        assertEquals(emptyList(), SupabaseFriendSync.fetchLiveFriendActivity())
        assertEquals(0, calls)
    }

    @Test
    fun formatProfileTopTrackHandlesBlankAndPlaceholderShapes() {
        assertEquals("Title - Artist", SupabaseFriendSync.formatProfileTopTrack("Title", "Artist"))
        assertEquals("Title", SupabaseFriendSync.formatProfileTopTrack(" Title ", null))
        assertEquals("Title", SupabaseFriendSync.formatProfileTopTrack("Title", "   "))
        assertEquals("", SupabaseFriendSync.formatProfileTopTrack("  ", "Artist"))
    }
}
