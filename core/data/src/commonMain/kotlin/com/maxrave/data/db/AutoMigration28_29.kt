package com.maxrave.data.db

import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Drops the runtime indexes created by the `DatabaseModule` `onOpen` callback before Room
 * validates the migrated schema. The callback indexes are invisible to Room's schema bundles
 * (no version declares them), and post-migration TableInfo validation is exact-match, so any
 * install that ever opened the database with the callback present fails validation with
 * "Migration didn't properly handle" on tables the migration does not touch. The generated
 * automigration invokes this callback after its DDL and before the open delegate validates,
 * and the callback recreates the indexes on the next open; this spec only clears them for the
 * duration of the migration. Keep this list in sync with the callback in `DatabaseModule`.
 */
@Suppress("ktlint:standard:class-naming")
internal class AutoMigration28_29 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        super.onPostMigrate(connection)
        connection.execSQL("DROP INDEX IF EXISTS idx_song_albumId")
        connection.execSQL("DROP INDEX IF EXISTS idx_song_liked")
        connection.execSQL("DROP INDEX IF EXISTS idx_song_inLibrary")
        connection.execSQL("DROP INDEX IF EXISTS idx_song_downloadState")
        connection.execSQL("DROP INDEX IF EXISTS idx_song_totalPlayTime")
        connection.execSQL("DROP INDEX IF EXISTS idx_playback_event_videoId")
        connection.execSQL("DROP INDEX IF EXISTS idx_playback_event_timestamp")
        connection.execSQL("DROP INDEX IF EXISTS idx_album_inLibrary")
        connection.execSQL("DROP INDEX IF EXISTS idx_playlist_inLibrary")
        connection.execSQL("DROP INDEX IF EXISTS idx_artist_inLibrary")
    }
}
