package com.maxrave.simpmusic.data.scraper.spotify

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotifyPlaylistClientTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun parsesPathfinderPageAndSkipsNonTracks() {
        val page = parseSpotifyPlaylistPage(json.parseToJsonElement(PAGE_FIXTURE).jsonObject)

        assertEquals("Road Trip", page.name)
        assertEquals(150, page.totalCount)
        assertEquals(3, page.rawItemCount)
        assertEquals(2, page.items.size)
        assertEquals("Song A", page.items[0].title)
        assertEquals("Artist A, Artist B", page.items[0].artist)
        assertEquals(201, page.items[0].durationSec)
        assertEquals("Song B", page.items[1].title)
        assertEquals("Unknown Artist", page.items[1].artist)
        assertEquals(0, page.items[1].durationSec)
    }

    @Test
    fun pagesPastTheEmbedCap() = runTest {
        val all = (1..250).map(::item)
        val offsets = mutableListOf<Int>()

        val result =
            collectSpotifyPlaylist(pageSize = 100) { offset, limit ->
                offsets += offset
                val page = all.drop(offset).take(limit)
                SpotifyPlaylistPage("Big Playlist", 250, page, page.size)
            }

        assertEquals(listOf(0, 100, 200), offsets)
        assertEquals(250, result.items.size)
        assertFalse(result.isPartial)
    }

    @Test
    fun advancesOffsetByRawItemCountAndPreservesRepeatedTracks() = runTest {
        val offsets = mutableListOf<Int>()

        val result =
            collectSpotifyPlaylist(pageSize = 100) { offset, _ ->
                offsets += offset
                when (offset) {
                    0 -> SpotifyPlaylistPage("P", 150, listOf(item(1), item(2)), rawItemCount = 100)
                    100 -> SpotifyPlaylistPage(null, 150, listOf(item(2), item(3)), rawItemCount = 50)
                    else -> SpotifyPlaylistPage(null, 150, emptyList(), rawItemCount = 0)
                }
            }

        assertEquals(listOf(0, 100), offsets)
        assertEquals(listOf("uri:1", "uri:2", "uri:2", "uri:3"), result.items.map { it.uri })
        assertFalse(result.isPartial)
    }

    @Test
    fun keepsCollectedTracksWhenALaterPageFails() = runTest {
        val result =
            collectSpotifyPlaylist(pageSize = 100) { offset, _ ->
                if (offset == 0) {
                    SpotifyPlaylistPage("P", 250, (1..100).map(::item), rawItemCount = 100)
                } else {
                    error("boom")
                }
            }

        assertEquals(100, result.items.size)
        assertTrue(result.isPartial)
        assertEquals("boom", result.error)
    }

    @Test
    fun capsRunawayPlaylists() = runTest {
        val result =
            collectSpotifyPlaylist(pageSize = 100, maxTracks = 150) { offset, _ ->
                SpotifyPlaylistPage("P", 10_000, (offset until offset + 100).map(::item), rawItemCount = 100)
            }

        assertEquals(150, result.items.size)
        assertTrue(result.isPartial)
    }

    @Test
    fun parsesEmbedHtmlPayloadAndAccessToken() {
        val payload = parseSpotifyEmbedPage(EMBED_HTML_FIXTURE)

        assertTrue(payload != null)
        assertEquals("Chill Mix", payload.name)
        assertEquals("anon_embed_token_123", payload.accessToken)
        assertEquals(2, payload.items.size)
        assertEquals("First Track", payload.items[0].title)
        assertEquals("Artist One, Artist Two", payload.items[0].artist)
        assertEquals(195, payload.items[0].durationSec)
        assertEquals("Second Track", payload.items[1].title)
        assertEquals("Unknown Artist", payload.items[1].artist)
    }

    @Test
    fun parsesPathfinderV2FetchPlaylistContentsShape() {
        val page = parseSpotifyPlaylistPage(json.parseToJsonElement(PATHFINDER_V2_FIXTURE).jsonObject)

        assertEquals("V2 Mix", page.name)
        assertEquals(180, page.totalCount)
        assertEquals(2, page.rawItemCount)
        assertEquals(1, page.items.size)
        assertEquals("V2 Track", page.items[0].title)
        assertEquals("V2 Artist", page.items[0].artist)
        assertEquals(240, page.items[0].durationSec)
    }

    @Test
    fun collectsSeededEmbedTracksAndPagesFromOffset100() = runTest {
        val embedTracks = (1..100).map(::item)
        val remaining = (101..250).map(::item)
        val offsets = mutableListOf<Int>()

        val result =
            collectSpotifyPlaylist(
                pageSize = 50,
                initialOffset = embedTracks.size,
                initialName = "Seeded Mix",
                initialItems = embedTracks,
            ) { offset, limit ->
                offsets += offset
                val slice = remaining.drop(offset - 100).take(limit)
                SpotifyPlaylistPage(name = null, totalCount = 250, items = slice, rawItemCount = slice.size)
            }

        assertEquals(listOf(100, 150, 200), offsets)
        assertEquals("Seeded Mix", result.name)
        assertEquals(250, result.items.size)
        assertEquals("uri:1", result.items.first().uri)
        assertEquals("uri:250", result.items.last().uri)
        assertFalse(result.isPartial)
    }

    private fun item(index: Int) = SpotifyPlaylistItem("uri:$index", "Track $index", "Artist", 180)

    private companion object {
        const val PAGE_FIXTURE = """
            {
              "data": {
                "playlistV2": {
                  "name": "Road Trip",
                  "content": {
                    "totalCount": 150,
                    "items": [
                      {
                        "itemV2": {
                          "data": {
                            "__typename": "Track",
                            "uri": "spotify:track:a",
                            "name": "Song A",
                            "trackDuration": { "totalMilliseconds": 201000 },
                            "artists": {
                              "items": [
                                { "profile": { "name": "Artist A" } },
                                { "profile": { "name": "Artist B" } }
                              ]
                            }
                          }
                        }
                      },
                      {
                        "itemV2": {
                          "data": {
                            "__typename": "Episode",
                            "uri": "spotify:episode:x",
                            "name": "Podcast"
                          }
                        }
                      },
                      {
                        "itemV2": {
                          "data": {
                            "__typename": "Track",
                            "uri": "spotify:track:b",
                            "name": "Song B"
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """

        const val EMBED_HTML_FIXTURE = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {
              "props": {
                "pageProps": {
                  "state": {
                    "settings": {
                      "session": {
                        "accessToken": "anon_embed_token_123"
                      }
                    },
                    "data": {
                      "entity": {
                        "name": "Chill Mix",
                        "trackList": [
                          {
                            "uri": "spotify:track:e1",
                            "title": "First Track",
                            "subtitle": "Artist\u00A0One, Artist Two",
                            "duration": 195000
                          },
                          {
                            "uri": "spotify:track:e2",
                            "title": "Second Track",
                            "subtitle": "   "
                          },
                          {
                            "title": "   ",
                            "subtitle": "Ignored"
                          }
                        ]
                      }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """

        const val PATHFINDER_V2_FIXTURE = """
            {
              "data": {
                "playlistV2": {
                  "name": "V2 Mix",
                  "content": {
                    "totalCount": 180,
                    "items": [
                      {
                        "itemV2": {
                          "data": {
                            "__typename": "Track",
                            "uri": "spotify:track:v2a",
                            "name": "V2 Track",
                            "duration": { "totalMilliseconds": 240000 },
                            "artists": {
                              "items": [
                                { "profile": { "name": "V2 Artist" } }
                              ]
                            }
                          }
                        }
                      },
                      {
                        "track": {
                          "uri": "spotify:local:localfile",
                          "name": "Local File"
                        }
                      }
                    ]
                  }
                }
              }
            }
        """
    }
}
