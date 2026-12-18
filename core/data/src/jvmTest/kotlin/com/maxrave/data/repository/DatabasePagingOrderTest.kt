package com.maxrave.data.repository

import DatabaseDao
import androidx.room.Room
import com.maxrave.data.db.Converters
import com.maxrave.data.db.MusicDatabase
import com.maxrave.domain.data.entities.SongEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #567: every paged/limited song query orders by its display key plus a
 * `videoId ASC` tie-break, so tied rows resolve deterministically instead of
 * by physical row order, and offset paging walks one stable sequence. Runs
 * against a real Room database; all timestamps are whole seconds so the
 * epoch-millis converter round-trips them exactly.
 */
class DatabasePagingOrderTest {
    private fun song(
        videoId: String,
        downloadState: Int = 3,
        downloadedAt: LocalDateTime? = LocalDateTime(2026, 1, 1, 0, 0, 0),
        totalPlayTime: Long = 0,
        liked: Boolean = false,
        favoriteAt: LocalDateTime? = LocalDateTime(2026, 1, 1, 0, 0, 0),
        inLibrary: LocalDateTime = LocalDateTime(2026, 1, 1, 0, 0, 0),
        artistId: List<String>? = null,
    ) = SongEntity(
        videoId = videoId,
        artistId = artistId,
        duration = "3:00",
        durationSeconds = 180,
        isAvailable = true,
        isExplicit = false,
        likeStatus = "",
        title = videoId,
        category = null,
        resultType = null,
        liked = liked,
        totalPlayTime = totalPlayTime,
        downloadState = downloadState,
        favoriteAt = favoriteAt,
        downloadedAt = downloadedAt,
        inLibrary = inLibrary,
    )

    @Test
    fun downloadedPagingIsDeterministicWithTiedDates() =
        runBlocking {
            withDatabase { dao ->
                val newest = LocalDateTime(2026, 1, 3, 0, 0, 0)
                // Physical insertion order deliberately disagrees with videoId order.
                dao.insertSong(song("b-video", downloadedAt = newest))
                dao.insertSong(song("e-video", downloadedAt = LocalDateTime(2026, 1, 1, 0, 0, 0)))
                dao.insertSong(song("a-video", downloadedAt = newest))
                dao.insertSong(song("c-video", downloadedAt = LocalDateTime(2026, 1, 2, 0, 0, 0)))
                dao.insertSong(
                    song("not-downloaded", downloadState = 0, downloadedAt = LocalDateTime(2026, 2, 1, 0, 0, 0)),
                )

                val paged = mutableListOf<String>()
                var offset = 0
                while (true) {
                    val page = dao.getDownloadedSongs(limit = 2, offset = offset)
                    paged += page.map { it.videoId }
                    if (page.size < 2) break
                    offset += 2
                }

                // downloadedAt DESC, then videoId ASC for the tied pair; each row once.
                assertEquals(listOf("a-video", "b-video", "c-video", "e-video"), paged)
                assertEquals(paged.size, paged.toSet().size)
            }
        }

    @Test
    fun mostPlayedBoundaryTieBreaksByVideoId() =
        runBlocking {
            withDatabase { dao ->
                for (i in 0..48) {
                    dao.insertSong(song("p" + i.toString().padStart(2, '0'), totalPlayTime = 100))
                }
                // Six songs tie for the final top-50 slot, inserted out of order.
                listOf("t-3", "t-0", "t-5", "t-1", "t-4", "t-2").forEach {
                    dao.insertSong(song(it, totalPlayTime = 50))
                }

                val mostPlayed = dao.getMostPlayedSongs().first()

                assertEquals(50, mostPlayed.size)
                assertEquals("t-0", mostPlayed.last().videoId)
                assertTrue(mostPlayed.none { it.videoId in setOf("t-1", "t-2", "t-3", "t-4", "t-5") })
            }
        }

    @Test
    fun likedByArtistOrdersByFavoriteAtThenVideoId() =
        runBlocking {
            withDatabase { dao ->
                val newest = LocalDateTime(2026, 1, 3, 0, 0, 0)
                dao.insertSong(
                    song("b-liked", liked = true, favoriteAt = newest, artistId = listOf("UCtest")),
                )
                dao.insertSong(
                    song("c-liked", liked = true, artistId = listOf("UCtest")),
                )
                dao.insertSong(
                    song("a-liked", liked = true, favoriteAt = newest, artistId = listOf("UCtest")),
                )
                dao.insertSong(
                    song("unliked", liked = false, favoriteAt = LocalDateTime(2026, 2, 1, 0, 0, 0), artistId = listOf("UCtest")),
                )

                val liked = dao.getLikedSongsByArtist("UCtest").first()

                assertEquals(listOf("a-liked", "b-liked", "c-liked"), liked.map { it.videoId })
            }
        }

    @Test
    fun getAllSongsTieBreaksByVideoIdWhenInLibraryDatesTie() =
        runBlocking {
            withDatabase { dao ->
                dao.insertSong(song("b-song"))
                dao.insertSong(song("c-song"))
                dao.insertSong(song("a-song"))

                assertEquals(listOf("a-song", "b-song"), dao.getAllSongs(limit = 2).map { it.videoId })
            }
        }

    private fun withDatabase(block: suspend (DatabaseDao) -> Unit) =
        runBlocking {
            val dir = Files.createTempDirectory("database-paging-order-test").toFile()
            val db =
                Room
                    .databaseBuilder<MusicDatabase>(name = File(dir, "test.db").absolutePath)
                    .addTypeConverter(Converters())
                    .build()
            try {
                block(db.getDatabaseDao())
            } finally {
                db.close()
                dir.deleteRecursively()
            }
        }
}