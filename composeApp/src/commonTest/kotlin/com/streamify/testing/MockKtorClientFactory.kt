package com.streamify.testing

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.Headers
import io.ktor.http.headersOf
import io.ktor.http.HttpHeaders
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reusable `io.ktor.client.engine.mock.MockEngine` harness (#615): route
 * matching, request capture and JSON fixture helpers over the same
 * dependency the suite already ships, replacing per-test ad-hoc handlers.
 *
 * Determinism contract: the engine never opens sockets — unmatched requests
 * fail loudly with a 501-style assertion error naming the URL, so a
 * regression (extra request / changed route) surfaces as a test failure,
 * not a silent hang.
 */
class MockKtorClientFactory(
    private val json: Json = defaultJson,
) {
    /**
     * One captured outbound request — everything a route assertion needs:
     * method, full URL, headers and the decoded UTF-8 body.
     */
    data class CapturedRequest(
        val method: HttpMethod,
        val url: Url,
        val headers: Headers,
        val bodyText: String,
    )

    /** A route entry: predicate over the request, response builder on match. */
    private data class Route(
        val method: HttpMethod?,
        val host: String?,
        val pathPrefix: String?,
        val handler: suspend MockRequestHandleScope.(CapturedRequest) -> HttpResponseData,
    )

    private val routes = mutableListOf<Route>()
    private val captured = mutableListOf<CapturedRequest>()

    /** Requests seen so far, in order — assert on URL/body after the call. */
    val requests: List<CapturedRequest> get() = captured

    /**
     * Registers a fixed response for every request matching [method] /
     * [host] / [pathPrefix] (all optional; null = wildcard). Matching is
     * first-registered-wins; later duplicates never fire.
     */
    fun route(
        method: HttpMethod? = null,
        host: String? = null,
        pathPrefix: String? = null,
        status: HttpStatusCode = HttpStatusCode.OK,
        body: String = "",
        headers: Headers = headersOf(HttpHeaders.ContentType, "application/json"),
    ): MockKtorClientFactory {
        routes += Route(method, host, pathPrefix) { respondRaw(status, body, headers) }
        return this
    }

    /**
     * Registers a JSON response route — [element] is encoded with the
     * factory's [Json] (lenient, ignore-unknown-keys, matching the app's
     * service mappers).
     */
    fun routeJson(
        method: HttpMethod? = null,
        host: String? = null,
        pathPrefix: String? = null,
        status: HttpStatusCode = HttpStatusCode.OK,
        element: JsonElement,
    ): MockKtorClientFactory = route(method, host, pathPrefix, status, json.encodeToString(element))

    /**
     * Registers a per-request dynamic route; the handler receives the
     * captured request (with decoded body) and returns a response.
     */
    fun handle(
        method: HttpMethod? = null,
        host: String? = null,
        pathPrefix: String? = null,
        handler: suspend MockRequestHandleScope.(CapturedRequest) -> HttpResponseData,
    ): MockKtorClientFactory {
        routes += Route(method, host, pathPrefix, handler)
        return this
    }

    /** Builds the [HttpClient] over the accumulated routes; capture list is shared. */
    fun buildClient(): HttpClient = buildClient { }

    /**
     * Builds the [HttpClient] over the accumulated routes with extra engine-level
     * configuration — e.g. `followRedirects = false` for clients that probe
     * redirects themselves instead of auto-following them (#618: the update
     * resolver's tag probe). Capture list is shared across all clients of
     * this factory.
     */
    fun buildClient(configure: HttpClientConfig<out HttpClientEngineConfig>.() -> Unit): HttpClient =
        HttpClient(
            MockEngine { request ->
                val capturedRequest = request.capture()
                captured += capturedRequest
                val route =
                    routes.firstOrNull { it.matches(capturedRequest) }
                        ?: error(
                            "MockKtorClientFactory: no route for " +
                                "${capturedRequest.method.value} ${capturedRequest.url}",
                        )
                route.handler(this, capturedRequest)
            },
        ) {
            // Match the production client defaults the Ktor services rely on
            // (LyricsHttp et al.); no content- or default-transform change is
            // needed for plain JSON GET/POST routes.
            configure()
        }

    /** Convenience: single fixed-JSON route + client in one call. */
    fun jsonClient(
        host: String? = null,
        pathPrefix: String? = null,
        status: HttpStatusCode = HttpStatusCode.OK,
        element: JsonElement,
    ): HttpClient {
        routeJson(host = host, pathPrefix = pathPrefix, status = status, element = element)
        return buildClient()
    }

    /** Clears routes and captured requests (between tests sharing one factory). */
    fun reset() {
        routes.clear()
        captured.clear()
    }

    private fun Route.matches(request: CapturedRequest): Boolean =
        (method == null || method == request.method) &&
            (host == null || host == request.url.host) &&
            (pathPrefix == null || request.url.encodedPath.startsWith(pathPrefix))

    private suspend fun HttpRequestData.capture(): CapturedRequest =
        CapturedRequest(
            method = method,
            url = url,
            headers = headers,
            bodyText = body.toByteArray().decodeToString(),
        )

    private suspend fun MockRequestHandleScope.respondRaw(
        status: HttpStatusCode,
        body: String,
        headers: Headers,
    ): HttpResponseData = respond(body.encodeToByteArray(), status, headers)

    companion object {
        /** Shared lenient Json — mirrors the codecs used by the Ktor service layer. */
        val defaultJson: Json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                encodeDefaults = true
                explicitNulls = false
            }

        /** Parses a fixture string with the shared lenient codec. */
        fun fixtureJson(text: String): JsonObject = defaultJson.parseToJsonElement(text).jsonObject
    }
}
