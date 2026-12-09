package com.maxrave.simpmusic.data.bestpart

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Asks youtube.com (the plain WEB client, not YouTube Music) for a video's
 * `next` answer — the only place the "Most replayed" heat markers are served.
 *
 * Anonymous on purpose: no cookie, no visitor id, no account. Which part of a
 * song the world replays is not something the listener's account has any say
 * in, and asking under it would put a watch-page visit on their history for
 * every song opened in the player. The answer is around half a megabyte, so
 * callers fetch it once per track and cache the parsed curve.
 *
 * Kept in `composeApp` like `UnfilteredYtMusicSearchSource`: zero `core/`
 * edits, Ktor `HttpClient` directly.
 */
class WebNextHeatmapSource(
    private val httpClient: HttpClient = HttpClient(),
) {
    suspend fun fetchNext(videoId: String): JsonObject? =
        runCatching {
            val payload =
                buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "WEB")
                            put("clientVersion", WEB_CLIENT_VERSION)
                            put("hl", "en")
                            put("gl", "US")
                        }
                    }
                    put("videoId", videoId)
                }
            val rawText =
                httpClient
                    .post("$YOUTUBE_ORIGIN/youtubei/v1/next?prettyPrint=false") {
                        contentType(ContentType.Application.Json)
                        header("User-Agent", WEB_USER_AGENT)
                        header("Origin", YOUTUBE_ORIGIN)
                        header("Referer", "$YOUTUBE_ORIGIN/")
                        header("X-YouTube-Client-Name", WEB_CLIENT_ID)
                        header("X-YouTube-Client-Version", WEB_CLIENT_VERSION)
                        setBody(payload.toString())
                    }.bodyAsText()
            json.parseToJsonElement(rawText).jsonObject
        }.getOrNull()

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        const val WEB_CLIENT_ID = "1"
        const val WEB_CLIENT_VERSION = "2.20260708.00.00"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    }
}