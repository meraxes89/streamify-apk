package com.streamify.notifications

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

sealed interface ManifestFetchResult {
    data class NotModified(
        val origin: String,
        val etag: String?,
    ) : ManifestFetchResult

    data class Success(
        val payload: NotificationPayload,
        val keyId: String,
        val etag: String?,
        val origin: String,
    ) : ManifestFetchResult

    data class Error(
        val reason: String,
        val origin: String? = null,
    ) : ManifestFetchResult
}

/**
 * Multi-origin TUF-Lite manifest client with ETag/304 support, 128 KB response cap,
 * multi-key Ed25519 verification before JSON parsing, and anti-rollback / expiry checks.
 */
class SignedManifestClient(
    private val httpClient: HttpClient,
    private val origins: List<String>,
    private val keyRing: KeyRing,
    private val verifier: SignatureVerifier = PlatformEd25519Verifier(),
    private val maxEnvelopeBytes: Int = 128 * 1024,
    private val requestTimeoutMs: Long = 15_000L,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetch(
        cachedEtags: Map<String, String>,
        lastAcceptedSeq: Long,
        nowEpochMs: Long,
    ): ManifestFetchResult {
        if (origins.isEmpty()) return ManifestFetchResult.Error("No notification origins configured")

        var lastError = "Unknown error"
        for (origin in origins) {
            val result = fetchFromOrigin(origin, cachedEtags[origin], lastAcceptedSeq, nowEpochMs)
            when (result) {
                is ManifestFetchResult.Success,
                is ManifestFetchResult.NotModified -> return result
                is ManifestFetchResult.Error -> lastError = result.reason
            }
        }
        return ManifestFetchResult.Error(lastError, origins.lastOrNull())
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun fetchFromOrigin(
        origin: String,
        cachedEtag: String?,
        lastAcceptedSeq: Long,
        nowEpochMs: Long,
    ): ManifestFetchResult {
        return try {
            val rawOutcome = withTimeoutOrNull(requestTimeoutMs) {
                val response = httpClient.get(origin) {
                    if (!cachedEtag.isNullOrBlank()) {
                        header(HttpHeaders.IfNoneMatch, cachedEtag)
                    }
                }
                val etag = response.headers[HttpHeaders.ETag]
                if (response.status == HttpStatusCode.NotModified) {
                    return@withTimeoutOrNull ManifestFetchResult.NotModified(origin, etag ?: cachedEtag)
                }
                if (response.status != HttpStatusCode.OK) {
                    return@withTimeoutOrNull ManifestFetchResult.Error("HTTP ${response.status.value} from $origin", origin)
                }
                val rawBytes = response.readBoundedBytes(maxEnvelopeBytes)
                    ?: return@withTimeoutOrNull ManifestFetchResult.Error("Envelope exceeds $maxEnvelopeBytes bytes", origin)
                etag to rawBytes
            } ?: return ManifestFetchResult.Error("Request timed out after ${requestTimeoutMs}ms", origin)

            if (rawOutcome is ManifestFetchResult) return rawOutcome
            @Suppress("UNCHECKED_CAST")
            val (etag, rawBytes) = rawOutcome as Pair<String?, ByteArray>

            val envelope = json.decodeFromString<TufEnvelope>(rawBytes.decodeToString())
            if (envelope.schema != 1) {
                return ManifestFetchResult.Error("Unsupported envelope schema=${envelope.schema}", origin)
            }

            val pubKeyHex = keyRing.resolve(envelope.keyId)
                ?: return ManifestFetchResult.Error("Unknown keyId=${envelope.keyId}", origin)

            // Verify raw UTF-8 bytes of payloadBase64 BEFORE decoding or parsing JSON
            val verified = verifier.verify(
                payloadBytes = envelope.payloadBase64.encodeToByteArray(),
                signatureHex = envelope.sigHex,
                publicKeyHex = pubKeyHex,
            )
            if (!verified) {
                return ManifestFetchResult.Error("Signature verification failed for keyId=${envelope.keyId}", origin)
            }

            val decodedBytes = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                .decode(envelope.payloadBase64)
            val payload = json.decodeFromString<NotificationPayload>(decodedBytes.decodeToString())

            if (payload.seq <= 0L || payload.seq <= lastAcceptedSeq) {
                return ManifestFetchResult.Error("Rollback rejected: seq=${payload.seq} <= $lastAcceptedSeq", origin)
            }
            if (nowEpochMs < payload.issuedAtEpochMs) {
                return ManifestFetchResult.Error("Manifest not yet valid: issuedAt=${payload.issuedAtEpochMs}", origin)
            }
            if (nowEpochMs > payload.manifestExpiresAtEpochMs) {
                return ManifestFetchResult.Error("Manifest expired at ${payload.manifestExpiresAtEpochMs}", origin)
            }

            ManifestFetchResult.Success(payload, envelope.keyId, etag, origin)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ManifestFetchResult.Error(t.message ?: "Fetch failed", origin)
        }
    }
}
