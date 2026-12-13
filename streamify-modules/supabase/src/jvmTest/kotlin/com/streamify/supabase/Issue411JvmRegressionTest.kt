package com.streamify.supabase

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Issue411JvmRegressionTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var tempDir: File? = null

    @BeforeTest
    fun setUp() {
        SupabaseClient.setTestingEnvironment(null)
        SupabaseClient.clearSession()
        StreamifyAuthManager.browserLauncherOverride = null
        StreamifyAuthManager.setPendingPkceForTesting(null, null, 0L, null)
    }

    @AfterTest
    fun tearDown() {
        StreamifyAuthManager.browserLauncherOverride = null
        StreamifyAuthManager.setPendingPkceForTesting(null, null, 0L, null)
        PlatformTokenStore.clear()
        PlatformTokenStore.setBaseDirForTesting(null)
        tempDir?.deleteRecursively()
        tempDir = null
        SupabaseClient.clearSession()
        SupabaseClient.setTestingEnvironment(null)
    }

    // ── Finding 9: Desktop signInWithGoogle toggles isAuthenticating ──

    @Test
    fun jvmSignInWithGoogleSetsIsAuthenticatingAndResetsOnCompletion() = runTest {
        val mockEngine = MockEngine { req ->
            val url = req.url.toString()
            when {
                url.contains("/auth/v1/token") -> respond(
                    content = """
                        {
                          "access_token": "jvm_access",
                          "refresh_token": "jvm_refresh",
                          "expires_in": 3600,
                          "user": {
                            "id": "11111111-1111-4111-8111-111111111111",
                            "email": "desktop@streamify.app",
                            "user_metadata": { "full_name": "Desktop User" }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                url.contains("/rpc/get_my_admin_status") -> respond(
                    content = "false",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                url.contains("/rest/v1/profiles") -> respond(
                    content = "{}",
                    status = HttpStatusCode.Created,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                else -> respond(content = "{}", status = HttpStatusCode.NotFound)
            }
        }
        SupabaseClient.setTestingEnvironment(HttpClient(mockEngine) { install(ContentNegotiation) { json(json) } })

        var observedAuthenticatingWhileBrowserOpen = false
        StreamifyAuthManager.browserLauncherOverride = { authUrl ->
            observedAuthenticatingWhileBrowserOpen = StreamifyAuthManager.isAuthenticating.value
            val port = Regex("127\\.0\\.0\\.1(?:%3A|:)(\\d+)").find(authUrl)?.groupValues?.get(1)?.toIntOrNull()
                ?: error("No loopback port in $authUrl")
            val state = Regex("state(?:=|%3D)([0-9a-f]+)").find(authUrl)?.groupValues?.get(1)
            Thread {
                Socket("127.0.0.1", port).use { sock ->
                    val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                    val q = if (state != null) "code=auth_code_1&state=$state" else "code=auth_code_1"
                    writer.write("GET /callback?$q HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    writer.flush()
                    sock.getInputStream().readBytes()
                }
            }.start()
        }

        val res = StreamifyAuthManager.signInWithGoogle()
        assertTrue(observedAuthenticatingWhileBrowserOpen, "isAuthenticating must be true while browser flow is active")
        assertTrue(res.isSuccess)
        assertFalse(StreamifyAuthManager.isAuthenticating.value, "isAuthenticating must reset after completion")
    }

    // ── Finding 10: JVM deep-link handleAuthCallback enforces PKCE 10-minute age check ──

    @Test
    fun jvmDeepLinkCallbackRejectsExpiredPkceSession() = runTest {
        val expiredTimestamp = System.currentTimeMillis() - (11L * 60_000L)
        StreamifyAuthManager.setPendingPkceForTesting(
            verifier = PkceCrypto.generateCodeVerifier(),
            state = "state_1234567890abcdef",
            timestampMs = expiredTimestamp,
            redirectUri = "streamify://callback",
        )

        val res = StreamifyAuthManager.handleAuthCallback("streamify://callback?code=stale_code&state=state_1234567890abcdef")
        assertTrue(res.isFailure, "Deep-link callback older than 10 minutes must be rejected")
        assertTrue(res.exceptionOrNull()?.message?.contains("expired", ignoreCase = true) == true)
    }

    // ── Finding 11: JVM PlatformTokenStore encrypts tokens at rest with 0600 atomic creation ──

    @Test
    fun jvmPlatformTokenStoreEncryptsSessionAndUsesRestrictedPermissions() {
        val dir = Files.createTempDirectory("streamify-token-store-test-").toFile()
        tempDir = dir
        PlatformTokenStore.setBaseDirForTesting(dir)

        val session = StoredAuthSession(
            user = UserProfile(
                id = "u-jvm",
                email = "jvm@streamify.app",
                displayName = "JVM Tester",
                isAdmin = false,
            ),
            accessToken = "jwt_secret_access_123",
            refreshToken = "rt_secret_refresh_456",
            expiresAtEpochMs = 1_900_000_000_000L,
        )

        PlatformTokenStore.save(session)
        val sessionFile = File(dir, "auth_session.json")
        val keyFile = File(dir, ".session_key")
        assertTrue(sessionFile.isFile)
        assertTrue(keyFile.isFile)

        val rawOnDisk = sessionFile.readText(Charsets.UTF_8)
        assertTrue(rawOnDisk.startsWith("enc_v1:"))
        assertFalse(rawOnDisk.contains("rt_secret_refresh_456"), "Refresh token must not be stored in plaintext")
        assertFalse(rawOnDisk.contains("jwt_secret_access_123"), "Access token must not be stored in plaintext")

        runCatching {
            val perms = Files.getPosixFilePermissions(sessionFile.toPath())
            assertEquals(PosixFilePermissions.fromString("rw-------"), perms)
            val keyPerms = Files.getPosixFilePermissions(keyFile.toPath())
            assertEquals(PosixFilePermissions.fromString("rw-------"), keyPerms)
        }

        val loaded = PlatformTokenStore.load()
        assertEquals(session, loaded)

        PlatformTokenStore.clear()
        assertFalse(sessionFile.exists())
        assertFalse(keyFile.exists())
        assertNull(PlatformTokenStore.load())
    }

    // ── Finding 17: LoopbackAuthServer HTML-escapes errors and matches /callback exactly ──

    @Test
    fun loopbackAuthServerEscapesHtmlAndMatchesCallbackExactPath(): Unit = runBlocking {
        assertTrue(LoopbackAuthServer.isCallbackPath("/callback"))
        assertFalse(LoopbackAuthServer.isCallbackPath("/callback-evil"))
        assertFalse(LoopbackAuthServer.isCallbackPath("/callback/extra"))

        val rendered = LoopbackAuthServer.buildCallbackHtmlResponse(
            AuthCallbackData(
                error = "access_denied",
                errorDescription = "<script>alert('xss')</script>",
            )
        )
        assertFalse(rendered.contains("<script>"))
        assertTrue(rendered.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;"))

        val server = LoopbackAuthServer()
        try {
            val port = server.start()
            assertTrue(port > 0)
            val callbackDeferred = async(Dispatchers.IO) { server.awaitCallback(timeoutSeconds = 5) }

            // 1. Over-broad /callback-evil path must get 404 and NOT complete the callback
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 5_000
                val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                writer.write("GET /callback-evil?code=hijack HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                writer.flush()
                val statusLine = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()
                assertNotNull(statusLine)
                assertTrue(statusLine.contains("404"), "Expected 404 for /callback-evil, got $statusLine")
            }

            // 2. Exact /callback with XSS payload must return escaped HTML and finish awaitCallback
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 5_000
                val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                writer.write("GET /callback?error=access_denied&error_description=%3Cscript%3Ealert(1)%3C%2Fscript%3E HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                writer.flush()
                val responseText = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue(responseText.contains("200 OK"))
                assertFalse(responseText.contains("<script>alert(1)</script>"))
                assertTrue(responseText.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
            }

            val cbResult = callbackDeferred.await().getOrThrow()
            assertEquals("access_denied", cbResult.error)
        } finally {
            server.stop()
        }
    }
}
