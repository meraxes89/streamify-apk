package com.streamify.db

import androidx.room.Room
import androidx.room.execSQL
import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.maxrave.data.db.Converters
import com.maxrave.data.db.MusicDatabase
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.io.path.absolutePathString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 0 Room migration test harness for [MusicDatabase].
 *
 * Seeds a real v27 SQLite database from Room's exported v27 DDL via [BundledSQLiteDriver],
 * opens [MusicDatabase] (v28) to trigger `AutoMigration(27, 28)` + Room's schema validator,
 * and verifies that existing playlist/track rows survive and v28 additions are queryable.
 */
class MusicDatabaseMigrationTest {
    @Test
    fun migrate27To28PreservesPlaylistsAndAddsSyncColumns() =
        runBlocking {
            val tempDir = Files.createTempDirectory("streamify-room-mig-test")
            val dbFile = tempDir.resolve("music-v27.db")
            try {
                createV27Database(dbFile.absolutePathString())

                val db =
                    Room
                        .databaseBuilder<MusicDatabase>(name = dbFile.absolutePathString())
                        .setDriver(BundledSQLiteDriver())
                        .addTypeConverter(Converters())
                        .build()

                try {
                    val playlists = db.getDatabaseDao().getAllLocalPlaylists(limit = 50, offset = 0)
                    assertEquals(1, playlists.size)
                    val playlist = playlists.single()
                    assertEquals(1L, playlist.id)
                    assertEquals("Roadtrip", playlist.title)
                    assertNull(playlist.syncId)

                    val pairs = db.getDatabaseDao().getPlaylistPairSong(playlistId = 1L, limit = 50, offset = 0)
                    assertEquals(2, pairs.size)
                    assertEquals(listOf("vid-a", "vid-b"), pairs.map { it.songId })
                    assertEquals(listOf(0, 1), pairs.map { it.position })

                    var userVersion = 0
                    var hasSyncChangeTable = false
                    db.useReaderConnection { conn ->
                        conn.usePrepared("PRAGMA user_version") { stmt ->
                            if (stmt.step()) userVersion = stmt.getInt(0)
                        }
                        conn.usePrepared(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name='sync_change'",
                        ) { stmt ->
                            hasSyncChangeTable = stmt.step()
                        }
                    }
                    assertEquals(29, userVersion)
                    assertTrue(hasSyncChangeTable, "v28 migration must create sync_change table")
                } finally {
                    db.close()
                }
            } finally {
                tempDir.toFile().deleteRecursively()
            }
        }

    @Test
    fun freshV28DatabaseInitializesCleanly() =
        runBlocking {
            val tempDir = Files.createTempDirectory("streamify-room-fresh-test")
            val dbFile = tempDir.resolve("music-v28.db")
            try {
                val db =
                    Room
                        .databaseBuilder<MusicDatabase>(name = dbFile.absolutePathString())
                        .setDriver(BundledSQLiteDriver())
                        .addTypeConverter(Converters())
                        .build()
                try {
                    assertNotNull(db.getDatabaseDao())
                    assertNotNull(db.getSyncDao())
                    assertEquals(0, db.getDatabaseDao().getAllLocalPlaylists(limit = 50, offset = 0).size)
                } finally {
                    db.close()
                }
            } finally {
                tempDir.toFile().deleteRecursively()
            }
        }

    private fun createV27Database(path: String) {
        val conn = BundledSQLiteDriver().open(path)
        try {
            V27_DDL.forEach { sql -> conn.execSQL(sql) }
            conn.execSQL(
                """
                INSERT INTO local_playlist (id, title, thumbnail, inLibrary, downloadedAt, downloadState, youtubePlaylistId, youtube_sync_state, tracks)
                VALUES (1, 'Roadtrip', NULL, 1700000000000, NULL, 0, NULL, 0, NULL)
                """.trimIndent(),
            )
            conn.execSQL(
                """
                INSERT INTO song (videoId, albumId, albumName, artistId, artistName, duration, durationSeconds, isAvailable, isExplicit, likeStatus, thumbnails, title, videoType, category, resultType, liked, totalPlayTime, downloadState, favoriteAt, downloadedAt, inLibrary, canvasUrl, canvasThumbUrl)
                VALUES
                  ('vid-a', NULL, NULL, NULL, 'Artist A', '3:00', 180, 1, 0, 'INDIFFERENT', NULL, 'Track A', 'SONG', NULL, NULL, 0, 0, 0, NULL, NULL, 1700000000000, NULL, NULL),
                  ('vid-b', NULL, NULL, NULL, 'Artist B', '3:20', 200, 1, 0, 'INDIFFERENT', NULL, 'Track B', 'SONG', NULL, NULL, 0, 0, 0, NULL, NULL, 1700000000000, NULL, NULL)
                """.trimIndent(),
            )
            conn.execSQL(
                """
                INSERT INTO pair_song_local_playlist (id, playlistId, songId, position, inPlaylist)
                VALUES
                  (1, 1, 'vid-a', 0, 1700000000000),
                  (2, 1, 'vid-b', 1, 1700000000000)
                """.trimIndent(),
            )
            conn.execSQL("PRAGMA user_version = 27")
        } finally {
            conn.close()
        }
    }

    private companion object {
        val V27_DDL =
            listOf(
                "CREATE TABLE IF NOT EXISTS `new_format` (`videoId` TEXT NOT NULL, `itag` INTEGER NOT NULL, `mimeType` TEXT, `codecs` TEXT, `bitrate` INTEGER, `sampleRate` INTEGER, `contentLength` INTEGER, `loudnessDb` REAL, `lengthSeconds` INTEGER, `playbackTrackingVideostatsPlaybackUrl` TEXT, `playbackTrackingAtrUrl` TEXT, `playbackTrackingVideostatsWatchtimeUrl` TEXT, `expired_time` INTEGER NOT NULL DEFAULT 0, `cpn` TEXT, `audioUrl` TEXT, `videoUrl` TEXT, `bpm` INTEGER DEFAULT NULL, `music_key` TEXT DEFAULT NULL, `keyScale` TEXT DEFAULT NULL, PRIMARY KEY(`videoId`))",
                "CREATE TABLE IF NOT EXISTS `song_info` (`videoId` TEXT NOT NULL, `author` TEXT, `authorId` TEXT, `authorThumbnail` TEXT, `description` TEXT, `subscribers` TEXT, `viewCount` INTEGER, `uploadDate` TEXT, `like` INTEGER, `dislike` INTEGER, PRIMARY KEY(`videoId`))",
                "CREATE TABLE IF NOT EXISTS `search_history` (`query` TEXT NOT NULL, PRIMARY KEY(`query`))",
                "CREATE TABLE IF NOT EXISTS `song` (`videoId` TEXT NOT NULL, `albumId` TEXT, `albumName` TEXT, `artistId` TEXT, `artistName` TEXT, `duration` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `isAvailable` INTEGER NOT NULL, `isExplicit` INTEGER NOT NULL, `likeStatus` TEXT NOT NULL, `thumbnails` TEXT, `title` TEXT NOT NULL, `videoType` TEXT NOT NULL, `category` TEXT, `resultType` TEXT, `liked` INTEGER NOT NULL, `totalPlayTime` INTEGER NOT NULL, `downloadState` INTEGER NOT NULL, `favoriteAt` INTEGER, `downloadedAt` INTEGER, `inLibrary` INTEGER NOT NULL, `canvasUrl` TEXT, `canvasThumbUrl` TEXT, PRIMARY KEY(`videoId`))",
                "CREATE TABLE IF NOT EXISTS `artist` (`channelId` TEXT NOT NULL, `name` TEXT NOT NULL, `thumbnails` TEXT, `followed` INTEGER NOT NULL, `followedAt` INTEGER, `inLibrary` INTEGER NOT NULL, `nameLogoUrl` TEXT, `nameLogoColor` TEXT, PRIMARY KEY(`channelId`))",
                "CREATE TABLE IF NOT EXISTS `album` (`browseId` TEXT NOT NULL, `artistId` TEXT, `artistName` TEXT, `audioPlaylistId` TEXT NOT NULL, `description` TEXT NOT NULL, `duration` TEXT, `durationSeconds` INTEGER NOT NULL, `thumbnails` TEXT, `title` TEXT NOT NULL, `trackCount` INTEGER NOT NULL, `tracks` TEXT, `type` TEXT NOT NULL, `year` TEXT, `liked` INTEGER NOT NULL, `inLibrary` INTEGER NOT NULL, `favoriteAt` INTEGER, `downloadedAt` INTEGER, `downloadState` INTEGER NOT NULL, PRIMARY KEY(`browseId`))",
                "CREATE TABLE IF NOT EXISTS `playlist` (`id` TEXT NOT NULL, `author` TEXT, `description` TEXT NOT NULL, `duration` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `privacy` TEXT NOT NULL, `thumbnails` TEXT NOT NULL, `title` TEXT NOT NULL, `trackCount` INTEGER NOT NULL, `tracks` TEXT, `year` TEXT, `liked` INTEGER NOT NULL, `inLibrary` INTEGER NOT NULL, `favoriteAt` INTEGER, `downloadedAt` INTEGER, `downloadState` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                "CREATE TABLE IF NOT EXISTS `local_playlist` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `thumbnail` TEXT, `inLibrary` INTEGER NOT NULL, `downloadedAt` INTEGER, `downloadState` INTEGER NOT NULL, `youtubePlaylistId` TEXT, `youtube_sync_state` INTEGER NOT NULL DEFAULT 0, `tracks` TEXT)",
                "CREATE TABLE IF NOT EXISTS `lyrics` (`videoId` TEXT NOT NULL, `error` INTEGER NOT NULL, `lines` TEXT, `syncType` TEXT, PRIMARY KEY(`videoId`))",
                "CREATE TABLE IF NOT EXISTS `queue` (`queueId` INTEGER NOT NULL, `listTrack` TEXT NOT NULL, PRIMARY KEY(`queueId`))",
                "CREATE TABLE IF NOT EXISTS `set_video_id` (`videoId` TEXT NOT NULL, `setVideoId` TEXT, `youtubePlaylistId` TEXT NOT NULL, PRIMARY KEY(`videoId`, `youtubePlaylistId`))",
                "CREATE TABLE IF NOT EXISTS `pair_song_local_playlist` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, `songId` TEXT NOT NULL, `position` INTEGER NOT NULL, `inPlaylist` INTEGER NOT NULL, FOREIGN KEY(`playlistId`) REFERENCES `local_playlist`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`songId`) REFERENCES `song`(`videoId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE INDEX IF NOT EXISTS `index_pair_song_local_playlist_playlistId` ON `pair_song_local_playlist` (`playlistId`)",
                "CREATE INDEX IF NOT EXISTS `index_pair_song_local_playlist_songId` ON `pair_song_local_playlist` (`songId`)",
                "CREATE TABLE IF NOT EXISTS `GoogleAccountEntity` (`email` TEXT NOT NULL, `name` TEXT NOT NULL, `thumbnailUrl` TEXT NOT NULL, `pageId` TEXT, `authUser` INTEGER NOT NULL DEFAULT 0, `cache` TEXT, `isUsed` INTEGER NOT NULL, `netscapeCookie` TEXT, PRIMARY KEY(`email`))",
                "CREATE TABLE IF NOT EXISTS `followed_artist_single_and_album` (`channelId` TEXT NOT NULL, `name` TEXT NOT NULL, `single` TEXT NOT NULL, `album` TEXT NOT NULL, PRIMARY KEY(`channelId`))",
                "CREATE TABLE IF NOT EXISTS `notification` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `channelId` TEXT NOT NULL, `thumbnail` TEXT, `name` TEXT NOT NULL, `single` TEXT NOT NULL, `album` TEXT NOT NULL, `time` INTEGER NOT NULL, `type` TEXT NOT NULL DEFAULT 'artist', `link` TEXT, `description` TEXT)",
                "CREATE TABLE IF NOT EXISTS `translated_lyrics` (`videoId` TEXT NOT NULL, `language` TEXT NOT NULL, `error` INTEGER NOT NULL, `lines` TEXT, `syncType` TEXT, PRIMARY KEY(`videoId`))",
                "CREATE TABLE IF NOT EXISTS `podcast_table` (`podcastId` TEXT NOT NULL, `title` TEXT NOT NULL, `authorId` TEXT NOT NULL, `authorName` TEXT NOT NULL, `authorThumbnail` TEXT, `description` TEXT, `thumbnail` TEXT, `isFavorite` INTEGER NOT NULL, `inLibrary` INTEGER NOT NULL, `favoriteTime` INTEGER, `listEpisodes` TEXT NOT NULL, PRIMARY KEY(`podcastId`))",
                "CREATE TABLE IF NOT EXISTS `podcast_episode_table` (`videoId` TEXT NOT NULL, `podcastId` TEXT NOT NULL, `title` TEXT NOT NULL, `authorName` TEXT NOT NULL, `authorId` TEXT NOT NULL, `description` TEXT, `createdDay` TEXT, `durationString` TEXT, `thumbnail` TEXT, PRIMARY KEY(`videoId`), FOREIGN KEY(`podcastId`) REFERENCES `podcast_table`(`podcastId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE INDEX IF NOT EXISTS `index_podcast_episode_table_podcastId` ON `podcast_episode_table` (`podcastId`)",
                "CREATE TABLE IF NOT EXISTS `your_youtube_playlist_list` (`emailPageId` TEXT NOT NULL, `listBrowseIds` TEXT NOT NULL, PRIMARY KEY(`emailPageId`))",
                "CREATE TABLE IF NOT EXISTS `playback_event` (`eventId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `videoId` TEXT NOT NULL, `albumBrowseId` TEXT, `durationSecond` INTEGER NOT NULL, `listenedSecond` INTEGER NOT NULL)",
                "CREATE TABLE IF NOT EXISTS `event_artist` (`eventId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`eventId`, `channelId`), FOREIGN KEY(`eventId`) REFERENCES `playback_event`(`eventId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE INDEX IF NOT EXISTS `index_event_artist_eventId` ON `event_artist` (`eventId`)",
                "CREATE INDEX IF NOT EXISTS `index_event_artist_channelId` ON `event_artist` (`channelId`)",
                "CREATE INDEX IF NOT EXISTS `index_event_artist_timestamp_channelId` ON `event_artist` (`timestamp`, `channelId`)",
                "CREATE TABLE IF NOT EXISTS `autoeq_entry` (`path` TEXT NOT NULL, `name` TEXT NOT NULL, `source` TEXT NOT NULL, `rig` TEXT, PRIMARY KEY(`path`))",
                "CREATE INDEX IF NOT EXISTS `index_autoeq_entry_name` ON `autoeq_entry` (`name`)",
                "CREATE TABLE IF NOT EXISTS `autoeq_index_meta` (`id` INTEGER NOT NULL, `etag` TEXT, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                "CREATE TABLE IF NOT EXISTS `autoeq_curve` (`path` TEXT NOT NULL, `bandsDb` TEXT NOT NULL, `preampDb` REAL NOT NULL, PRIMARY KEY(`path`))",
                "CREATE TABLE IF NOT EXISTS `artist_motion` (`channelId` TEXT NOT NULL, `squareVideoUrl` TEXT, `squareThumbUrl` TEXT, `wideVideoUrl` TEXT, `wideThumbUrl` TEXT, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`channelId`))",
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '8f954aee68daab15d3861dda14e089f3')",
            )
    }
}
