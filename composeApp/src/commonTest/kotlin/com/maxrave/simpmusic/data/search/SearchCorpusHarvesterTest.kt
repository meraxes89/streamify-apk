package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.streamify.search.CorpusSource
import com.streamify.search.InMemoryLocalSearchEngine
import com.streamify.search.SearchDocument
import com.streamify.search.SearchEntityType
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchCorpusHarvesterTest {
    @Test
    fun unlikingLibraryTrackDowngradesToHarvestedWithoutLeavingLibraryGhost() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            val harvester = SearchCorpusHarvester(engine = engine)

            val harvested =
                SearchDocument(
                    canonicalId = "v_shared",
                    type = SearchEntityType.SONG,
                    title = "Midnight City",
                    subtitle = "M83",
                    source = CorpusSource.HARVESTED_CATALOG,
                )
            val libShared =
                SearchDocument(
                    canonicalId = "v_shared",
                    type = SearchEntityType.SONG,
                    title = "Midnight City",
                    subtitle = "M83",
                    source = CorpusSource.LIBRARY,
                )
            val libOnly =
                SearchDocument(
                    canonicalId = "v_lib_only",
                    type = SearchEntityType.SONG,
                    title = "Midnight Train",
                    subtitle = "Sam Smith",
                    source = CorpusSource.LIBRARY,
                )

            harvester.replaceSource(CorpusSource.HARVESTED_CATALOG, listOf(harvested))
            harvester.replaceSource(CorpusSource.LIBRARY, listOf(libShared, libOnly))

            val initialHits = engine.search("midnight")
            assertEquals(2, initialHits.size)
            assertEquals(
                CorpusSource.LIBRARY,
                initialHits.first { it.doc.canonicalId == "v_shared" }.doc.source,
            )

            // User clears/un-likes both library tracks
            harvester.replaceSource(CorpusSource.LIBRARY, emptyList())

            val afterUnlike = engine.search("midnight")
            assertEquals(1, afterUnlike.size)
            assertEquals("v_shared", afterUnlike.first().doc.canonicalId)
            assertEquals(CorpusSource.HARVESTED_CATALOG, afterUnlike.first().doc.source)
        }

    @Test
    fun harvestRemoteResultsIndexesSongsArtistsAndAlbums() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            val harvester = SearchCorpusHarvester(engine = engine)

            harvester.harvestRemoteResultsAsync(
                listOf(
                    ArtistsResult(
                        artist = "Daft Punk",
                        browseId = "UC_daft",
                        category = "Artist",
                        radioId = "",
                        resultType = "Artist",
                        shuffleId = "",
                        thumbnails = emptyList(),
                    ),
                    AlbumsResult(
                        artists = listOf(Artist(id = "UC_daft", name = "Daft Punk")),
                        browseId = "MPRE_discovery",
                        category = "Album",
                        duration = "",
                        isExplicit = false,
                        resultType = "Album",
                        thumbnails = emptyList(),
                        title = "Discovery",
                        type = "Album",
                        year = "2001",
                    ),
                    SongsResult(
                        album = null,
                        artists = listOf(Artist(id = "UC_daft", name = "Daft Punk")),
                        category = "Song",
                        duration = "03:45",
                        durationSeconds = 225,
                        feedbackTokens = null,
                        isExplicit = false,
                        resultType = "Song",
                        thumbnails = emptyList(),
                        title = "Harder Better Faster Stronger",
                        videoId = "vid_hbfs",
                        videoType = null,
                        year = "2001",
                    ),
                ),
            )

            // Wait briefly for Dispatchers.Default write-through
            var attempts = 0
            while (engine.stats.value.documentCount < 3 && attempts < 50) {
                delay(20)
                attempts++
            }

            assertEquals(3, engine.stats.value.documentCount)
            assertTrue(engine.search("daft pnk").isNotEmpty())
            assertTrue(engine.search("discovry", filter = SearchEntityType.ALBUM).isNotEmpty())
        }
}
