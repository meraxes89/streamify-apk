package com.streamify.notifications

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@OptIn(ExperimentalEncodingApi::class)
class SignedManifestClientTest {
    private val pubHex = "a".repeat(64)
    private val sigHex = "b".repeat(128)
    private val keyRing = KeyRing(mapOf("notif-2026-primary" to pubHex))

    private val acceptVerifier = object : SignatureVerifier {
        override fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean =
            signatureHex == sigHex && publicKeyHex == pubHex
    }

    private fun encodeEnvelope(payloadJson: String, keyId: String = "notif-2026-primary", sig: String = sigHex): String {
        val b64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode(payloadJson.encodeToByteArray())
        return Json.encodeToString(TufEnvelope(schema = 1, keyId = keyId, sigHex = sig, payloadBase64 = b64))
    }

    @Test
    fun fallsBackToSecondOriginAndIgnoresUnknownFields() = runTest {
        val payloadWithExtra = """
            {
              "seq": 10,
              "issuedAtEpochMs": 1000,
              "manifestExpiresAtEpochMs": 50000,
              "notificationsEnabled": true,
              "futureUnknownField": "forward-compat",
              "notifications": []
            }
        """.trimIndent()
        val body = encodeEnvelope(payloadWithExtra)

        val engine = MockEngine { req ->
            if (req.url.host == "edge.example.com") {
                respond("rate limited", HttpStatusCode.TooManyRequests)
            } else {
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ETag, "\"etag-10\""))
            }
        }
        val client = SignedManifestClient(
            httpClient = HttpClient(engine),
            origins = listOf("https://edge.example.com/v1.json", "https://raw.example.com/v1.json"),
            keyRing = keyRing,
            verifier = acceptVerifier,
        )

        val result = client.fetch(cachedEtags = emptyMap(), lastAcceptedSeq = 5L, nowEpochMs = 2000L)
        val ok = assertIs<ManifestFetchResult.Success>(result)
        assertEquals(10L, ok.payload.seq)
        assertEquals("https://raw.example.com/v1.json", ok.origin)
        assertEquals("\"etag-10\"", ok.etag)
    }

    @Test
    fun returnsNotModifiedOn304AndIsolatesEtagsPerOrigin() = runTest {
        val seenIfNoneMatch = mutableMapOf<String, String?>()
        val engine = MockEngine { req ->
            seenIfNoneMatch[req.url.host] = req.headers[HttpHeaders.IfNoneMatch]
            if (req.url.host == "edge.example.com") {
                respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.ETag, "\"edge-etag-1\""))
            } else {
                respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.ETag, "\"raw-etag-2\""))
            }
        }
        val client = SignedManifestClient(
            httpClient = HttpClient(engine),
            origins = listOf("https://edge.example.com/v1.json", "https://raw.example.com/v1.json"),
            keyRing = keyRing,
            verifier = acceptVerifier,
        )
        val result = client.fetch(
            cachedEtags = mapOf("https://raw.example.com/v1.json" to "\"raw-etag-1\""),
            lastAcceptedSeq = 1L,
            nowEpochMs = 2000L,
        )
        assertIs<ManifestFetchResult.NotModified>(result)
        assertEquals(null, seenIfNoneMatch["edge.example.com"])
    }

    @Test
    fun rejectsRollbackEqualSequenceFutureIssuedAndExpiredManifest() = runTest {
        val rollbackBody = encodeEnvelope("""{"seq":4,"issuedAtEpochMs":1000,"manifestExpiresAtEpochMs":50000,"notificationsEnabled":true,"notifications":[]}""")
        val engine1 = MockEngine { respond(rollbackBody, HttpStatusCode.OK) }
        val client1 = SignedManifestClient(HttpClient(engine1), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertIs<ManifestFetchResult.Error>(client1.fetch(emptyMap(), lastAcceptedSeq = 5L, nowEpochMs = 2000L))

        val sameSeqBody = encodeEnvelope("""{"seq":5,"issuedAtEpochMs":1000,"manifestExpiresAtEpochMs":50000,"notificationsEnabled":true,"notifications":[]}""")
        val engineSame = MockEngine { respond(sameSeqBody, HttpStatusCode.OK) }
        val clientSame = SignedManifestClient(HttpClient(engineSame), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertIs<ManifestFetchResult.Error>(clientSame.fetch(emptyMap(), lastAcceptedSeq = 5L, nowEpochMs = 2000L))

        val futureBody = encodeEnvelope("""{"seq":6,"issuedAtEpochMs":9000,"manifestExpiresAtEpochMs":50000,"notificationsEnabled":true,"notifications":[]}""")
        val engineFuture = MockEngine { respond(futureBody, HttpStatusCode.OK) }
        val clientFuture = SignedManifestClient(HttpClient(engineFuture), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertIs<ManifestFetchResult.Error>(clientFuture.fetch(emptyMap(), lastAcceptedSeq = 5L, nowEpochMs = 2000L))

        val expiredBody = encodeEnvelope("""{"seq":6,"issuedAtEpochMs":1000,"manifestExpiresAtEpochMs":1500,"notificationsEnabled":true,"notifications":[]}""")
        val engine2 = MockEngine { respond(expiredBody, HttpStatusCode.OK) }
        val client2 = SignedManifestClient(HttpClient(engine2), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertIs<ManifestFetchResult.Error>(client2.fetch(emptyMap(), lastAcceptedSeq = 5L, nowEpochMs = 2000L))
    }

    @Test
    fun rejectsUnknownKeyAndOversizedResponse() = runTest {
        val unknownKeyBody = encodeEnvelope("""{"seq":6,"issuedAtEpochMs":1000,"manifestExpiresAtEpochMs":50000,"notificationsEnabled":true,"notifications":[]}""", keyId = "rogue-key")
        val engine1 = MockEngine { respond(unknownKeyBody, HttpStatusCode.OK) }
        val client1 = SignedManifestClient(HttpClient(engine1), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertIs<ManifestFetchResult.Error>(client1.fetch(emptyMap(), lastAcceptedSeq = 1L, nowEpochMs = 2000L))

        val engine2 = MockEngine { respond("x".repeat(200), HttpStatusCode.OK) }
        val client2 = SignedManifestClient(HttpClient(engine2), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier, maxEnvelopeBytes = 100)
        assertIs<ManifestFetchResult.Error>(client2.fetch(emptyMap(), lastAcceptedSeq = 1L, nowEpochMs = 2000L))
    }

    @Test
    fun rejectsBadSignatureAndHandlesTimeoutAndCancellation() = runTest {
        val validBody = encodeEnvelope("""{"seq":6,"issuedAtEpochMs":1000,"manifestExpiresAtEpochMs":50000,"notificationsEnabled":true,"notifications":[]}""")
        val rejectVerifier = object : SignatureVerifier {
            override fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean = false
        }
        val engineBadSig = MockEngine { respond(validBody, HttpStatusCode.OK) }
        val clientBadSig = SignedManifestClient(HttpClient(engineBadSig), listOf("https://edge.example.com/v1.json"), keyRing, rejectVerifier)
        assertIs<ManifestFetchResult.Error>(clientBadSig.fetch(emptyMap(), lastAcceptedSeq = 1L, nowEpochMs = 2000L))

        val engineTimeout = MockEngine { req ->
            if (req.url.host == "edge.example.com") {
                delay(500L)
                respond(validBody, HttpStatusCode.OK)
            } else {
                respond(validBody, HttpStatusCode.OK)
            }
        }
        val clientTimeout = SignedManifestClient(
            HttpClient(engineTimeout),
            listOf("https://edge.example.com/v1.json", "https://raw.example.com/v1.json"),
            keyRing,
            acceptVerifier,
            requestTimeoutMs = 50L,
        )
        val fallback = assertIs<ManifestFetchResult.Success>(clientTimeout.fetch(emptyMap(), lastAcceptedSeq = 1L, nowEpochMs = 2000L))
        assertEquals("https://raw.example.com/v1.json", fallback.origin)

        val engineCancel = MockEngine { throw CancellationException("cancelled by caller") }
        val clientCancel = SignedManifestClient(HttpClient(engineCancel), listOf("https://edge.example.com/v1.json"), keyRing, acceptVerifier)
        assertFailsWith<CancellationException> {
            clientCancel.fetch(emptyMap(), lastAcceptedSeq = 1L, nowEpochMs = 2000L)
        }
    }
}
