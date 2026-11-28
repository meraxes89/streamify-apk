package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmazonCatalogAndYtAtvTest {

    @Test
    fun ytAtvLyricsResolvesNestedBrowseIdAndFormatsLrc() = runTest {
        val engine = MockEngine { req ->
            val url = req.url.toString()
            val jsonBody = when {
                url.contains("/youtubei/v1/search") -> """
                    {
                      "contents": {
                        "tabbedSearchResultsRenderer": {
                          "tabs": [{
                            "tabRenderer": {
                              "content": {
                                "musicShelfRenderer": {
                                  "contents": [{
                                    "musicResponsiveListItemRenderer": {
                                      "playlistItemData": { "videoId": "fHI8X4OXluQ" },
                                      "title": { "runs": [{ "text": "Blinding Lights" }] },
                                      "subtitle": { "runs": [{ "text": "The Weeknd • 3:20" }] }
                                    }
                                  }]
                                }
                              }
                            }
                          }]
                        }
                      }
                    }
                """.trimIndent()
                url.contains("/youtubei/v1/next") -> """
                    {
                      "contents": {
                        "singleColumnMusicWatchNextResultsRenderer": {
                          "tabbedRenderer": {
                            "watchNextTabbedResultsRenderer": {
                              "tabs": [{
                                "tabRenderer": {
                                  "title": "Lyrics",
                                  "endpoint": { "browseEndpoint": { "browseId": "MPLYt_12345" } }
                                }
                              }]
                            }
                          }
                        }
                      }
                    }
                """.trimIndent()
                url.contains("/youtubei/v1/browse") -> """
                    {
                      "contents": {
                        "timedLyricsContent": {
                          "timedLyricsData": [
                            { "lyricLine": "♪", "cueRange": { "startTimeMilliseconds": "500" } },
                            { "lyricLine": "Yeah", "cueRange": { "startTimeMilliseconds": "13800" } },
                            { "lyricLine": "I've been tryna call", "cueRange": { "startTimeMilliseconds": "27270" } }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                else -> "{}"
            }
            respond(
                content = jsonBody,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val provider = YouTubeMusicAtvLyricsProvider(HttpClient(engine))
        val service = AmazonLyricsService(provider)
        val result = service.getLyrics("Blinding Lights", "The Weeknd", 200)

        assertEquals("ytm-atv", result.source)
        assertEquals(2, result.cues.size)
        assertEquals(13800L, result.cues[0].startMs)
        assertEquals("Yeah", result.cues[0].text)
        assertTrue(result.syncedLyrics?.contains("[00:13.80]Yeah") == true)
    }

    @Test
    fun clientSearchBrowseThumbAndScraperWorkEndToEnd() = runTest {
        val engine = MockEngine { req ->
            val url = req.url.toString()
            when {
                url.contains("/config.json") -> respond(
                    content = """{"sessionId":"s1","deviceId":"d1","deviceType":"t1","musicTerritory":"US","csrf":{"token":"c1"}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("/api/textsearch/search/v1_1/") -> respond(
                    content = """
                        {
                          "results": [
                            {
                              "label": "Tracks",
                              "hits": [
                                { "document": { "asin": "BT01", "title": "Song One", "artistName": "Artist A" } }
                              ]
                            }
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("gql.music.amazon.com") -> respond(
                    content = """
                        {
                          "data": {
                            "album": {
                              "id": "B08ALBUM01",
                              "title": "After Hours",
                              "releaseDate": "2020-03-20",
                              "trackCount": 1,
                              "images": [{ "url": "https://m.media-amazon.com/images/I/cover._SX500_.jpg", "width": 500, "height": 500 }],
                              "contributingArtists": { "edges": [{ "node": { "id": "ART1", "name": "The Weeknd" } }] },
                              "tracks": [{ "id": "TRK1", "title": "Blinding Lights", "duration": 200 }]
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }

        val client = AmazonCatalogClient(HttpClient(engine))
        val search = client.search("Song One")
        assertEquals(1, search.tracks.size)
        assertEquals("amzn:track:BT01", search.tracks.first().id)

        val browse = client.getBrowse("amzn:album:B08ALBUM01") as? AmazonBrowseResult.Album
        assertNotNull(browse)
        assertEquals("After Hours", browse.value.title)
        assertEquals(2020, browse.value.releaseYear)

        assertEquals(
            "https://m.media-amazon.com/images/I/x._SX600_.jpg",
            client.getThumb("https://m.media-amazon.com/images/I/x._SX300_.jpg", 600)
        )

        val scraped = client.scraper.parseHtml(
            """<script type="application/ld+json">{"@type":"MusicRecording","name":"Track X","duration":"PT3M20S"}</script>""",
            "https://music.amazon.com/tracks/B012345678"
        ) as? AmazonScrapedEntity.Track
        assertNotNull(scraped)
        assertEquals(200, scraped.value.durationSeconds)
        assertNull(client.scraper.parseHtml("<html></html>", "https://music.amazon.com/tracks/B012345678")?.let {
            (it as? AmazonScrapedEntity.Album)?.value
        })
    }
}
