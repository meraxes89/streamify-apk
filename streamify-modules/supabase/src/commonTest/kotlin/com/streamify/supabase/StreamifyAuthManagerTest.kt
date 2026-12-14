package com.streamify.supabase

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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * Phase 8 (#626): end-to-end state-machine coverage for the [StreamifyAuthManager] orchestrator —
 * anonymous → authenticated → expired-token refresh → refresh-failure degradation → explicit
 * sign-out — plus concurrent refresh/sign-out races. All network I/O is faked with [MockEngine]
 * and every time-dependent boundary (PKCE session age, token-expiry buffer) is driven by an
 * injected clock rather than wall time.
 */
class StreamifyAuthManagerTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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
        handler: suspend (url: String, bodyText: String) -> Pair<HttpStatusCode, String>,
    ) {
        val engine = MockEngine { req ->
            val rawBody = when (val b = req.body) {
                is TextContent -> b.text
                else -> b.toByteArray().decodeToString()
            }
            val (status, payload) = handler(req.url.toString(), rawBody)
            respond(
                content = payload,
                status = status,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                ),
            )
        }
        val client = HttpClient(engine) {
            install(ContentNegotiation) { json(json) }
        }
        SupabaseClient.setTestingEnvironment(client)
    }

    private val testUser = UserProfile(
        id = "62662626-0626-4626-8626-626626262626",
        email = "phase8@streamify.app",
        displayName = "Phase 8 Listener",
        isAdmin = false,
    )

    @Test
    fun initWithoutPersistedSessionLandsUnauthenticated() = runTest {
        installMockClient { _, _ -> HttpStatusCode.OK to "{}" }

        StreamifyAuthManager.init(null)

        // A machine with no persisted session must boot straight into the signed-out state.
        assertTrue(StreamifyAuthManager.authState.value is AuthState.Unauthenticated)
        assertFalse(SupabaseClient.hasValidUserSession())
        assertNull(SupabaseClient.currentUser.value)
    }

    @Test
    fun guestSignInTransitionsToAuthenticatedAndExplicitSignOutEndsUnauthenticated() = runTest {
        var logoutCalls = 0
        installMockClient { url, _ ->
            if (url.endsWith("/auth/v1/logout")) {
                logoutCalls++
                HttpStatusCode.NoContent to "{}"
            } else {
                HttpStatusCode.OK to "{}"
            }
        }

        // anonymous → authenticated (guest)
        val guest = StreamifyAuthManager.signInAsGuest()
        assertTrue(guest.isSuccess)
        val authenticated = StreamifyAuthManager.authState.value
        assertTrue(authenticated is AuthState.Authenticated, "Guest sign-in must move the state machine to Authenticated")
        assertEquals("guest@streamify.app", (authenticated as AuthState.Authenticated).user.email)

        // Guest sessions carry no bearer token, so no remote logout must be attempted on sign-out.
        StreamifyAuthManager.signOut()
        assertTrue(StreamifyAuthManager.authState.value is AuthState.Unauthenticated)
        assertNull(SupabaseClient.accessToken.value)
        assertNull(SupabaseClient.refreshToken.value)
        assertNull(SupabaseClient.currentUser.value)
        assertFalse(SupabaseClient.hasValidUserSession())
        assertEquals(0, logoutCalls)

        // A real bearer session, by contrast, is revoked remotely on the sign-out cleanup path.
        SupabaseClient.setSession(token = "revoke_me_jwt", profile = testUser, refreshToken = "rt_revoke")
        SupabaseClient.signOutRemote("revoke_me_jwt")
        assertEquals(1, logoutCalls)
        SupabaseClient.clearSession()
    }

    @Test
    fun spoofedAndMalformedCallbacksFailClosedWithoutNetworkOrStateLeak() = runTest {
        var networkCalls = 0
        installMockClient { _, _ ->
            networkCalls++
            HttpStatusCode.OK to "{}"
        }
        StreamifyAuthManager.signInAsGuest()

        // IdP error redirect (user cancelled), CSRF-spoofed code, disabled implicit flow, and
        // an empty callback must ALL fail closed without a single network call and without
        // tearing down the already-authenticated session.
        val errorCb = StreamifyAuthManager.handleAuthCallback(
            "streamify://callback?error=access_denied&error_description=User%20cancelled",
        )
        assertTrue(errorCb.isFailure)

        val spoofed = StreamifyAuthManager.handleAuthCallback(
            "streamify://callback?code=evil_code&state=attacker_state",
        )
        assertTrue(spoofed.isFailure, "A code callback with no pending PKCE session must fail closed")

        val implicit = StreamifyAuthManager.handleAuthCallback("streamify://callback?access_token=evil_jwt")
        assertTrue(implicit.isFailure, "Implicit access_token flow must stay disabled (PKCE only)")

        val empty = StreamifyAuthManager.handleAuthCallback("streamify://callback")
        assertTrue(empty.isFailure)

        assertEquals(0, networkCalls, "Rejected callbacks must fail before issuing any network request")
        assertTrue(StreamifyAuthManager.authState.value is AuthState.Authenticated)
        assertFalse(StreamifyAuthManager.isAuthenticating.value)
    }

    @Test
    fun expiredTokenProactivelyRefreshesExactlyOnceUnderConcurrentCallers() = runTest {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        var refreshCalls = 0
        installMockClient { url, _ ->
            if (url.endsWith("/auth/v1/token?grant_type=refresh_token")) {
                refreshCalls++
                kotlinx.coroutines.delay(100)
                HttpStatusCode.OK to """{"access_token":"rotated_access","refresh_token":"rotated_refresh","expires_in":3600}"""
            } else {
                HttpStatusCode.OK to "{}"
            }
        }
        SupabaseClient.setSession(
            token = "stale_access",
            profile = testUser,
            refreshToken = "stale_refresh",
            // Expired one hour ago: far past the 5-minute proactive buffer.
            expiresAtEpochMs = nowMs - 3_600_000L,
        )

        val tokens = (1..5).map { async { SupabaseClient.ensureValidAccessToken() } }.awaitAll()

        // Single-flight refresh: exactly one POST, every concurrent caller gets the same token.
        assertEquals(1, refreshCalls, "Concurrent refresh callers must share a single-flight request")
        assertTrue(tokens.all { it == "rotated_access" })
        assertEquals("rotated_access", SupabaseClient.accessToken.value)
        assertEquals("rotated_refresh", SupabaseClient.refreshToken.value)
        assertTrue(SupabaseClient.expiresAtEpochMs.value > nowMs, "Rotated expiry must be applied")
    }

    @Test
    fun failedRefreshDegradesGracefullyUntilExplicitSignOut() = runTest {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        installMockClient { url, _ ->
            if (url.endsWith("/auth/v1/token?grant_type=refresh_token")) {
                HttpStatusCode.BadRequest to """{"error":"invalid_grant","error_description":"refresh_token not found"}"""
            } else {
                HttpStatusCode.OK to "{}"
            }
        }
        SupabaseClient.setSession(
            token = "stale_access",
            profile = testUser,
            refreshToken = "revoked_refresh",
            expiresAtEpochMs = nowMs - 3_600_000L,
        )

        // A failed rotation must degrade gracefully: the stale token is still served and the
        // session survives — the app decides when to force the sign-out state machine.
        val servedToken = SupabaseClient.ensureValidAccessToken()
        assertEquals("stale_access", servedToken)
        assertTrue(SupabaseClient.refreshSession().isFailure)

        StreamifyAuthManager.signOut()
        assertTrue(StreamifyAuthManager.authState.value is AuthState.Unauthenticated)
        assertNull(SupabaseClient.accessToken.value)
        assertNull(SupabaseClient.refreshToken.value)
    }

    @Test
    fun concurrentRefreshAndSignOutRaceEndsSignedOutWhileRotationSurvives() = runTest {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val refreshEntered = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        installMockClient { url, _ ->
            if (url.endsWith("/auth/v1/token?grant_type=refresh_token")) {
                refreshEntered.complete(Unit)
                releaseRefresh.await()
                HttpStatusCode.OK to """{"access_token":"rotated_access","refresh_token":"rotated_refresh","expires_in":3600}"""
            } else {
                HttpStatusCode.OK to "{}"
            }
        }
        SupabaseClient.setSession(
            token = "stale_access",
            profile = testUser,
            refreshToken = "stale_refresh",
            expiresAtEpochMs = nowMs - 3_600_000L,
        )

        val refresh = async { SupabaseClient.refreshSession() }
        refreshEntered.await()

        // Sign out WHILE the rotation is still in flight: the visible state machine must land
        // signed-out immediately, yet the in-flight refresh (application authScope) completes —
        // cancelling it mid-rotation would trip Supabase RTR reuse detection.
        StreamifyAuthManager.signOut()
        assertTrue(StreamifyAuthManager.authState.value is AuthState.Unauthenticated)
        assertNull(SupabaseClient.currentUser.value)

        releaseRefresh.complete(Unit)
        val rotated = refresh.await() // must not throw despite the concurrent sign-out
        assertTrue(rotated.isSuccess)
        assertEquals("rotated_access", rotated.getOrNull())

        SupabaseClient.clearSession()
    }

    @Test
    fun pkceAgeAndTokenExpiryBoundariesAreDrivenByInjectedClocks() {
        // PKCE 10-minute session age boundary — currentTimeMs is the injected TestClock.
        val session = OAuthPkceSession.createSession()
        val callback = AuthCallbackData(code = "auth_code", state = session.state)
        val justInside = OAuthPkceSession.validateCallback(
            callbackData = callback,
            storedState = session.state,
            storedVerifier = session.verifier,
            storedTimestampMs = session.timestampMs,
            currentTimeMs = session.timestampMs + OAuthPkceSession.DEFAULT_MAX_AGE_MS - 1L,
        )
        assertTrue(justInside.isSuccess, "A PKCE session one millisecond under the max age must still validate")
        val justExpired = OAuthPkceSession.validateCallback(
            callbackData = callback,
            storedState = session.state,
            storedVerifier = session.verifier,
            storedTimestampMs = session.timestampMs,
            currentTimeMs = session.timestampMs + OAuthPkceSession.DEFAULT_MAX_AGE_MS + 1L,
        )
        assertTrue(justExpired.isFailure, "A PKCE session one millisecond past the max age must be rejected")

        // Token-expiry proactive buffer boundary — nowMs is the injected TestClock.
        var fakeNowMs = 2_000_000_000_000L
        val coordinator = AuthRefreshMutex(nowMs = { fakeNowMs })
        val expiresAtMs = fakeNowMs + 300_000L
        assertTrue(coordinator.isTokenExpired(expiresAtMs, bufferSeconds = 300), "Exactly at the buffer edge is expired")
        fakeNowMs -= 1L
        assertFalse(coordinator.isTokenExpired(expiresAtMs, bufferSeconds = 300), "One millisecond before the buffer edge is fresh")
    }
}
