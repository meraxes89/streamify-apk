package com.maxrave.data.repository

import LocalPlaylistArtworkMetaRow
import PlaylistPreviewSlotRow
import SongThumbnailRow
import com.maxrave.domain.data.model.playlist.PlaylistArtworkProjection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistArtworkRepositoryImplTest {
    private class FakePlaylistArtworkSource(
        meta: List<LocalPlaylistArtworkMetaRow> = emptyList(),
        slots: List<PlaylistPreviewSlotRow> = emptyList(),
        private val songsById: MutableMap<String, String?> = mutableMapOf(),
    ) : PlaylistArtworkSource {
        val metaFlow = MutableStateFlow(meta)
        val slotsFlow = MutableStateFlow(slots)
        val songUpdates = MutableSharedFlow<List<SongThumbnailRow>>(extraBufferCapacity = 8)
        var oneShotChunkSizes = mutableListOf<Int>()
        var activeSongObservers = 0
        var totalSongSubscriptions = 0

        override fun observeLocalPlaylistArtworkMeta(): Flow<List<LocalPlaylistArtworkMetaRow>> = metaFlow

        override fun observePlaylistPreviewSlots(limitPerPlaylist: Int): Flow<List<PlaylistPreviewSlotRow>> = slotsFlow

        override suspend fun getSongThumbnailsByIds(videoIds: List<String>): List<SongThumbnailRow> {
            oneShotChunkSizes.add(videoIds.size)
            return videoIds.map { id -> SongThumbnailRow(videoId = id, thumbnails = songsById[id]) }
        }

        override fun observeSongThumbnailsByIds(videoIds: List<String>): Flow<List<SongThumbnailRow>> =
            songUpdates
                .onStart {
                    activeSongObservers++
                    totalSongSubscriptions++
                }.onCompletion {
                    activeSongObservers--
                }
    }

    @Test
    fun syncedPlaylistDeduplicatesAlbumArtAcrossPreviewSlots() =
        runTest {
            val source =
                FakePlaylistArtworkSource(
                    meta = listOf(LocalPlaylistArtworkMetaRow(id = 1L, thumbnail = null, tracks = null)),
                    slots =
                        listOf(
                            PlaylistPreviewSlotRow(1L, "vid00000001"),
                            PlaylistPreviewSlotRow(1L, "vid00000002"),
                            PlaylistPreviewSlotRow(1L, "vid00000003"),
                            PlaylistPreviewSlotRow(1L, "vid00000004"),
                            PlaylistPreviewSlotRow(1L, "vid00000005"),
                            PlaylistPreviewSlotRow(1L, "vid00000006"),
                        ),
                    songsById =
                        mutableMapOf(
                            "vid00000001" to "https://img.example/A.jpg",
                            "vid00000002" to "https://img.example/A.jpg",
                            "vid00000003" to "https://img.example/A.jpg",
                            "vid00000004" to "https://img.example/B.jpg",
                            "vid00000005" to "https://img.example/C.jpg",
                            "vid00000006" to "https://img.example/D.jpg",
                        ),
                )
            val repo = PlaylistArtworkRepositoryImpl(source = source, hydrationDebounceMs = 0L)

            val emissions = repo.observeAllPlaylistArt().take(1).toList()

            assertEquals(
                PlaylistArtworkProjection(
                    customThumbnail = null,
                    resolvedThumbnails =
                        listOf(
                            "https://img.example/A.jpg",
                            "https://img.example/B.jpg",
                            "https://img.example/C.jpg",
                            "https://img.example/D.jpg",
                        ),
                ),
                emissions.single()[1L],
            )
            // All IDs were already hydrated: zero subscriptions to the hot `song` table.
            assertEquals(0, source.totalSongSubscriptions)
            assertEquals(0, source.activeSongObservers)
        }

    @Test
    fun placeholderYoutubeIdsEmitFallbackUpgradeAndDetachObserver() =
        runTest {
            val ids = listOf("dQw4w9WgXcQ", "9bZkp7q19f0", "3JZ_D3ELwOQ", "kJQP7kiw5Fk")
            val source =
                FakePlaylistArtworkSource(
                    meta = listOf(LocalPlaylistArtworkMetaRow(id = 7L, thumbnail = null, tracks = null)),
                    slots = ids.map { PlaylistPreviewSlotRow(7L, it) },
                    songsById = ids.associateWith { null }.toMutableMap(),
                )
            val repo = PlaylistArtworkRepositoryImpl(source = source, hydrationDebounceMs = 0L)
            val emissions = mutableListOf<Map<Long, PlaylistArtworkProjection>>()

            val job = launch { repo.observeAllPlaylistArt().collect { emissions.add(it) } }
            advanceUntilIdle()

            // Emission 1: immediate YouTube thumbnail fallbacks while waiting for hydration.
            assertEquals(1, emissions.size)
            assertEquals(
                ids.map { "https://i.ytimg.com/vi/$it/mqdefault.jpg" },
                emissions[0][7L]?.resolvedThumbnails,
            )
            assertEquals(1, source.activeSongObservers)

            // Hydrate all 4 rows.
            val hydrated = ids.mapIndexed { idx, id -> SongThumbnailRow(id, "https://hydrated.example/$idx.jpg") }
            source.songUpdates.emit(hydrated)
            advanceUntilIdle()

            assertEquals(2, emissions.size)
            assertEquals(
                listOf(
                    "https://hydrated.example/0.jpg",
                    "https://hydrated.example/1.jpg",
                    "https://hydrated.example/2.jpg",
                    "https://hydrated.example/3.jpg",
                ),
                emissions[1][7L]?.resolvedThumbnails,
            )
            // Self-detached from `song` table once every pending ID hydrated.
            assertEquals(0, source.activeSongObservers)

            // Subsequent unrelated `song` updates emit nothing.
            source.songUpdates.emit(listOf(SongThumbnailRow("other_track", "https://ignored.example/x.jpg")))
            advanceUntilIdle()
            assertEquals(2, emissions.size)

            job.cancel()
        }

    @Test
    fun nonYoutubePlaceholderSkipsSyntheticYtUrlUntilHydrated() =
        runTest {
            val source =
                FakePlaylistArtworkSource(
                    meta = listOf(LocalPlaylistArtworkMetaRow(id = 9L, thumbnail = null, tracks = null)),
                    slots = listOf(PlaylistPreviewSlotRow(9L, "jiosaavn_abc")),
                    songsById = mutableMapOf("jiosaavn_abc" to null),
                )
            val repo = PlaylistArtworkRepositoryImpl(source = source, hydrationDebounceMs = 0L)
            val emissions = mutableListOf<Map<Long, PlaylistArtworkProjection>>()

            val job = launch { repo.observeAllPlaylistArt().collect { emissions.add(it) } }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            assertEquals(emptyList(), emissions[0][9L]?.resolvedThumbnails)
            assertTrue(emissions[0][9L]?.resolvedThumbnails.orEmpty().none { it.contains("i.ytimg.com") })

            source.songUpdates.emit(listOf(SongThumbnailRow("jiosaavn_abc", "https://saavn.example/cover.jpg")))
            advanceUntilIdle()

            assertEquals(2, emissions.size)
            assertEquals(listOf("https://saavn.example/cover.jpg"), emissions[1][9L]?.resolvedThumbnails)
            assertEquals(0, source.activeSongObservers)

            job.cancel()
        }

    @Test
    fun legacyTracksUsedOnlyWhenPairTableHasNoRows() =
        runTest {
            val source =
                FakePlaylistArtworkSource(
                    meta =
                        listOf(
                            LocalPlaylistArtworkMetaRow(
                                id = 1L,
                                thumbnail = null,
                                tracks = listOf("dQw4w9WgXcQ"),
                            ),
                            LocalPlaylistArtworkMetaRow(
                                id = 2L,
                                thumbnail = null,
                                tracks = listOf("dQw4w9WgXcQ"),
                            ),
                        ),
                    slots = listOf(PlaylistPreviewSlotRow(2L, "9bZkp7q19f0")),
                    songsById =
                        mutableMapOf(
                            "dQw4w9WgXcQ" to "https://legacy.example/1.jpg",
                            "9bZkp7q19f0" to "https://pairs.example/2.jpg",
                        ),
                )
            val repo = PlaylistArtworkRepositoryImpl(source = source, hydrationDebounceMs = 0L)

            val map =
                repo
                    .observeAllPlaylistArt()
                    .take(1)
                    .toList()
                    .single()

            assertEquals(listOf("https://legacy.example/1.jpg"), map[1L]?.resolvedThumbnails)
            assertEquals(listOf("https://pairs.example/2.jpg"), map[2L]?.resolvedThumbnails)
        }

    @Test
    fun uncachedQueriesAreChunkedAtFiveHundredIds() =
        runTest {
            val ids = (1..1_100).map { "track_$it" }
            val source =
                FakePlaylistArtworkSource(
                    meta = listOf(LocalPlaylistArtworkMetaRow(id = 1L, thumbnail = null, tracks = ids)),
                    slots = emptyList(),
                    songsById = ids.associateWith { "https://img.example/$it.jpg" }.toMutableMap(),
                )
            val repo = PlaylistArtworkRepositoryImpl(source = source, hydrationDebounceMs = 0L)

            val map =
                repo
                    .observeAllPlaylistArt()
                    .take(1)
                    .toList()
                    .single()

            assertEquals(listOf(500, 500, 100), source.oneShotChunkSizes)
            assertEquals(4, map[1L]?.resolvedThumbnails?.size)
            assertFalse(source.activeSongObservers > 0)
        }
}