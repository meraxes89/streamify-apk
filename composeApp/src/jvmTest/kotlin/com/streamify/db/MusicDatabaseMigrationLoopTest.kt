package com.streamify.db

import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.maxrave.data.db.Converters
import com.maxrave.data.db.MusicDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.io.path.absolutePathString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Data-driven Room migration loop (Trap 6): every exported schema version
 * with a complete AutoMigration path to v29 is seeded from its own
 * `core/data/schemas/.../N.json` DDL, opened at v29, and must validate
 * (Room's TableInfo check runs on open — the exact "Migration didn't
 * properly handle" crash class) with a probe playlist row preserved.
 *
 * Versions 1–12 are NOT looped on JVM: the 5→6, 10→11 and 12→13 steps use
 * KMP `SQLiteConnection` `Migration` objects, but they are registered only in
 * `androidMain` (`MusicDatabase.android.kt`), so the JVM builder cannot apply
 * them and no complete migration path 1..12 → 29 exists on this lane. Those
 * steps are covered by the Tier 1 instrumented lane, not here — this test
 * pins that gap explicitly so extending coverage is a one-line change.
 *
 * When the DB version next bumps: add the new version to [loopVersions]
 * (it has an automigration path by construction) — this test then fails
 * until the loop covers it.
 */
class MusicDatabaseMigrationLoopTest {
    @Test
    fun schemaFilesExistForEveryVersionAndGapManifestIsComplete() {
        val dir = schemaDir()
        for (version in 1..28) {
            assertTrue(File(dir, "$version.json").isFile, "missing exported schema for v$version")
        }
        assertEquals(13..28, loopVersions)
        assertEquals((1..12).toSet(), gapVersions)
        assertEquals((1..28).toSet(), loopVersions.toSet() + gapVersions)
    }

    @Test
    fun everyLoopedVersionMigratesTo29AndPreservesProbeRow() =
        runBlocking {
            for (version in loopVersions) {
                migrateOne(version)
            }
        }

    private fun migrateOne(version: Int) =
        runBlocking {
            val schema = MigratedSchema.from(File(schemaDir(), "$version.json"))
            val tempDir = Files.createTempDirectory("streamify-room-loop-$version")
            val dbFile = tempDir.resolve("music-v$version.db")
            var probeInserted = false
            try {
                val seedConn = BundledSQLiteDriver().open(dbFile.absolutePathString())
                try {
                    schema.ddl.forEach { sql -> seedConn.execSQL(sql) }
                    schema.localPlaylistProbeSql?.let { insert ->
                        seedConn.execSQL(insert)
                        probeInserted = true
                    }
                    // Simulate production installs upgrading from v28: DatabaseModule's
                    // onOpen callback creates these 10 runtime indexes, which are absent
                    // from the schema bundle and must be dropped by AutoMigration28_29
                    // before Room's exact-match TableInfo validation runs.
                    if (version == 28) {
                        productionCallbackIndexes.forEach { sql -> seedConn.execSQL(sql) }
                    }
                    seedConn.execSQL("PRAGMA user_version = $version")
                } finally {
                    seedConn.close()
                }

                val db =
                    Room
                        .databaseBuilder<MusicDatabase>(name = dbFile.absolutePathString())
                        .setDriver(BundledSQLiteDriver())
                        .addTypeConverter(Converters())
                        .addCallback(
                            object : androidx.room.RoomDatabase.Callback() {
                                override fun onOpen(connection: androidx.sqlite.SQLiteConnection) {
                                    super.onOpen(connection)
                                    productionCallbackIndexes.forEach { sql -> connection.execSQL(sql) }
                                }
                            },
                        ).build()
                try {
                    var userVersion = 0
                    var probeCount = 0
                    db.useReaderConnection { conn ->
                        conn.usePrepared("PRAGMA user_version") { stmt ->
                            if (stmt.step()) userVersion = stmt.getInt(0)
                        }
                        if (probeInserted) {
                            conn.usePrepared("SELECT COUNT(*) FROM local_playlist WHERE title = 'Seed$version'") { stmt ->
                                if (stmt.step()) probeCount = stmt.getInt(0)
                            }
                        }
                    }
                    assertEquals(29, userVersion, "v$version must migrate to 29")
                    if (probeInserted) {
                        assertEquals(1, probeCount, "v$version probe playlist must survive migration to 29")
                    }
                    // DAO surface must answer on the migrated DB (compiled against v29 entities).
                    db.getDatabaseDao().getAllLocalPlaylists(limit = 50, offset = 0)
                } finally {
                    db.close()
                }
            } finally {
                tempDir.toFile().deleteRecursively()
            }
        }

    private fun schemaDir(): File {
        val candidates =
            listOf(
                File("../core/data/schemas/com.maxrave.data.db.MusicDatabase"),
                File("core/data/schemas/com.maxrave.data.db.MusicDatabase"),
            )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("MusicDatabase schema dir not found (looked in $candidates); jvmTest working dir=${File("").absolutePath}")
    }

    private data class MigratedSchema(
        val tables: Set<String>,
        val ddl: List<String>,
        /** INSERT covering every NOT NULL local_playlist column of this version, or null if absent. */
        val localPlaylistProbeSql: String? = null,
    ) {
        companion object {
            fun from(file: File): MigratedSchema {
                val root = Json.parseToJsonElement(file.readText()).jsonObject
                val database = root.getValue("database").jsonObject
                val ddl = mutableListOf<String>()
                val tables = mutableSetOf<String>()

                database.getValue("entities").jsonArray.forEach { entityElement ->
                    val entity = entityElement.jsonObject
                    val tableName = entity.getValue("tableName").jsonPrimitive.content
                    tables += tableName
                    entity["createSql"]?.jsonPrimitive?.content?.let { sql ->
                        ddl += sql.replace("\${TABLE_NAME}", tableName)
                    }
                    entity["indices"]?.jsonArray?.forEach { indexElement ->
                        indexElement.jsonObject["createSql"]?.jsonPrimitive?.content?.let { sql ->
                            ddl += sql.replace("\${TABLE_NAME}", tableName)
                        }
                    }
                }
                database["views"]?.jsonArray?.forEach { viewElement ->
                    viewElement.jsonObject["createSql"]
                        ?.jsonPrimitive
                        ?.content
                        ?.let { sql -> ddl += sql }
                }
                database["setupQueries"]?.jsonArray?.forEach { query ->
                    ddl += query.jsonPrimitive.content
                }

                // Probe INSERT built from this version's own field metadata:
                // every NOT NULL column without a DB default (autogenerated
                // `id` excluded) gets a type-appropriate literal.
                val probeSql =
                    database
                        .getValue("entities")
                        .jsonArray
                        .map { it.jsonObject }
                        .firstOrNull { it.getValue("tableName").jsonPrimitive.content == "local_playlist" }
                        ?.get("fields")
                        ?.jsonArray
                        ?.filter { field ->
                            val f = field.jsonObject
                            f["notNull"]?.jsonPrimitive?.content == "true" &&
                                f["defaultValue"] == null &&
                                f.getValue("columnName").jsonPrimitive.content != "id"
                        }?.joinToString(prefix = "INSERT INTO local_playlist (", postfix = ")") { field ->
                            field.jsonObject
                                .getValue("columnName")
                                .jsonPrimitive.content
                        }?.let { columns ->
                            val values =
                                database
                                    .getValue("entities")
                                    .jsonArray
                                    .map { it.jsonObject }
                                    .first { it.getValue("tableName").jsonPrimitive.content == "local_playlist" }
                                    .getValue("fields")
                                    .jsonArray
                                    .filter { field ->
                                        val f = field.jsonObject
                                        f["notNull"]?.jsonPrimitive?.content == "true" &&
                                            f["defaultValue"] == null &&
                                            f.getValue("columnName").jsonPrimitive.content != "id"
                                    }.joinToString(prefix = " VALUES (", postfix = ")") { field ->
                                        when (
                                            field.jsonObject
                                                .getValue("affinity")
                                                .jsonPrimitive.content
                                        ) {
                                            "INTEGER" -> "0"
                                            "REAL" -> "0.0"
                                            "BLOB" -> "X''"
                                            else -> "'Seed${database.getValue("version").jsonPrimitive.content}'"
                                        }
                                    }
                            columns + values
                        }
                return MigratedSchema(tables, ddl, probeSql)
            }
        }
    }

    private companion object {
        /** Versions with a complete AutoMigration path to 29 on the JVM builder. */
        val loopVersions: IntRange = 13..28

        /** Versions blocked by androidMain-only manual migrations (5→6, 10→11, 12→13). */
        val gapVersions: Set<Int> = (1..12).toSet()

        /** Mirrors the runtime indexes created by `DatabaseModule`'s `onOpen` callback. */
        val productionCallbackIndexes: List<String> =
            listOf(
                "CREATE INDEX IF NOT EXISTS idx_song_albumId ON song(albumId)",
                "CREATE INDEX IF NOT EXISTS idx_song_liked ON song(liked)",
                "CREATE INDEX IF NOT EXISTS idx_song_inLibrary ON song(inLibrary)",
                "CREATE INDEX IF NOT EXISTS idx_song_downloadState ON song(downloadState)",
                "CREATE INDEX IF NOT EXISTS idx_song_totalPlayTime ON song(totalPlayTime)",
                "CREATE INDEX IF NOT EXISTS idx_playback_event_videoId ON playback_event(videoId)",
                "CREATE INDEX IF NOT EXISTS idx_playback_event_timestamp ON playback_event(timestamp)",
                "CREATE INDEX IF NOT EXISTS idx_album_inLibrary ON album(inLibrary)",
                "CREATE INDEX IF NOT EXISTS idx_playlist_inLibrary ON playlist(inLibrary)",
                "CREATE INDEX IF NOT EXISTS idx_artist_inLibrary ON artist(inLibrary)",
            )
    }
}