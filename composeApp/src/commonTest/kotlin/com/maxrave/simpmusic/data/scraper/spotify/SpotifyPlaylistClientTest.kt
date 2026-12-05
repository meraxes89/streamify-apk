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
    }
}
