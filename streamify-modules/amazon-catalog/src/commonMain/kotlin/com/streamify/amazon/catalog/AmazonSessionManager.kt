package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class AmazonCsrfTokens(
    val token: String = "",
    val rnd: String = "",
    val ts: String = ""
)

data class AmazonSession(
    val territory: String,
    val host: String,
    val region: String,
    val sessionId: String,
    val deviceId: String,
    val deviceType: String,
    val marketplaceId: String,
    val musicTerritory: String,
    val csrf: AmazonCsrfTokens?,
    val cookies: String,
    val createdAtMs: Long
)

/**
 * Manages anonymous Amazon Music guest sessions per marketplace
 * (1:1 port of `amazon-catalog-engine/src/session.mjs`).
 */
class AmazonSessionManager(
    private val httpClient: HttpClient,
    val protocol: AmazonProtocol = AmazonProtocol(),
    private val sessionTtlMs: Long = 12L * 60L * 60L * 1000L,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val mutex = Mutex()
    private val sessions = mutableMapOf<String, AmazonSession>()
    private val inflight = mutableMapOf<String, CompletableDeferred<AmazonSession>>()

    suspend fun getSession(territory: String = "US"): AmazonSession {
        val terr = territory.uppercase()
        val cacheKey = "$terr:guest"

        val (cached, existingFlight, newFlight) = mutex.withLock {
            val existing = sessions[cacheKey]
            if (existing != null && nowMs() - existing.createdAtMs < sessionTtlMs) {
                return@withLock Triple(existing, null, null)
            }
            val flight = inflight[cacheKey]
            if (flight != null) {
                return@withLock Triple(null, flight, null)
            }
            val created = CompletableDeferred<AmazonSession>()
            inflight[cacheKey] = created
            Triple(null, null, created)
        }

        if (cached != null) return cached
        if (existingFlight != null) return existingFlight.await()

        val flight = requireNotNull(newFlight)
        return try {
            val session = bootstrap(terr)
            mutex.withLock {
                sessions[cacheKey] = session
                inflight.remove(cacheKey)
            }
            flight.complete(session)
            session
        } catch (err: Throwable) {
            mutex.withLock {
                inflight.remove(cacheKey)
            }
            flight.completeExceptionally(err)
            throw err
        }
    }

    suspend fun invalidateSession(territory: String = "US") {
        val terr = territory.uppercase()
        mutex.withLock {
            sessions.remove(terr)
            sessions.remove("$terr:guest")
        }
    }

    private suspend fun bootstrap(territory: String): AmazonSession {
        val host = protocol.hostFor(territory)
        val url = "$host${protocol.configPath}"

        val response = httpClient.post(url) {
            header(HttpHeaders.UserAgent, protocol.userAgent)
            header(HttpHeaders.ContentType, "application/json")
            header(HttpHeaders.Origin, host)
            header(HttpHeaders.Referrer, "$host/")
            header(HttpHeaders.Accept, "application/json, text/plain, */*")
        }

        if (!response.status.isSuccess()) {
            throw HttpStatusException(
                response.status.value,
                "Amazon session bootstrap failed with HTTP ${response.status.value} on $url"
            )
        }

        val setCookies = response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
        val jar = linkedMapOf<String, String>()
        for (rawCookie in setCookies) {
            val pair = rawCookie.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                jar[pair.substring(0, eq)] = pair.substring(eq + 1)
            }
        }
        val cookieHeader = jar.entries.joinToString("; ") { (k, v) -> "$k=$v" }

        val data = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val csrfObj = data["csrf"] as? JsonObject
        val csrf = csrfObj?.let {
            AmazonCsrfTokens(
                token = it["token"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                rnd = it["rnd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                ts = it["ts"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }

        return AmazonSession(
            territory = territory,
            host = host,
            region = protocol.regionFor(territory),
            sessionId = data["sessionId"]?.jsonPrimitive?.contentOrNull ?: "111-1111111-1111111",
            deviceId = data["deviceId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            deviceType = data["deviceType"]?.jsonPrimitive?.contentOrNull ?: "A16ZV8BU3SN1N3",
            marketplaceId = data["marketplaceId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            musicTerritory = data["musicTerritory"]?.jsonPrimitive?.contentOrNull ?: territory,
            csrf = csrf,
            cookies = cookieHeader,
            createdAtMs = nowMs()
        )
    }

    fun buildHeaders(
        session: AmazonSession,
        targetAction: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val headers = linkedMapOf<String, String>(
            "User-Agent" to protocol.userAgent,
            "Content-Encoding" to (protocol.commonHeaders["Content-Encoding"] ?: "amz-1.0"),
            "Content-Type" to (protocol.commonHeaders["Content-Type"] ?: "application/json; charset=UTF-8"),
            "Accept" to (protocol.commonHeaders["Accept"] ?: "application/json"),
            "x-amzn-device-family" to "WebPlayer",
            "x-amzn-device-type" to session.deviceType,
            "x-amzn-device-id" to session.deviceId,
            "x-amzn-session-id" to session.sessionId,
            "Origin" to session.host,
            "Referer" to "${session.host}/"
        )

        if (session.cookies.isNotBlank()) {
            headers["Cookie"] = session.cookies
        }

        val csrf = session.csrf
        if (csrf != null && csrf.token.isNotBlank()) {
            headers["csrf"] = csrf.token
            headers["csrf-token"] = csrf.token
            if (csrf.rnd.isNotBlank()) headers["csrf-rnd"] = csrf.rnd
            if (csrf.ts.isNotBlank()) headers["csrf-ts"] = csrf.ts
        }

        if (!targetAction.isNullOrBlank()) {
            headers["X-Amz-Target"] = targetAction
        }

        headers.putAll(extraHeaders)
        return headers
    }
}
