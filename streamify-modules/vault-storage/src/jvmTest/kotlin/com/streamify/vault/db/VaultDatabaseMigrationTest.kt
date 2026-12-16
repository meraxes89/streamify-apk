package com.streamify.vault.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression test for the shipped-v1 crash `no such column:
 * local_transfers.wrapped_dek_b64`: v1 databases (#637/#640 era) have the
 * 17-column `local_transfers` below, while the current schema selects the
 * six V3.1 columns added to the CREATE TABLE without a migration. The
 * `1.sqm` migration (schema 1 -> 2) must upgrade those databases in place —
 * rows preserved, V3.1 defaults applied — on both driver paths that call
 * `Schema.migrate` (AndroidSqliteDriver onUpgrade, Desktop PRAGMA check).
 */
class VaultDatabaseMigrationTest {
    private fun SqlDriver.exec(sql: String) {
        execute(null, sql, 0)
    }

    private fun createV1Database(): Pair<JdbcSqliteDriver, VaultDatabase> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        // local_files: unchanged since v1 (verbatim from VaultDatabase.sq).
        driver.exec(
            """
            CREATE TABLE local_files (
                file_id TEXT NOT NULL PRIMARY KEY,
                user_id TEXT NOT NULL,
                folder_id TEXT,
                name TEXT NOT NULL,
                version INTEGER NOT NULL DEFAULT 1,
                size_bytes INTEGER NOT NULL,
                mime_type TEXT NOT NULL,
                media_category TEXT NOT NULL,
                crypto_version INTEGER NOT NULL DEFAULT 1,
                chunk_size INTEGER NOT NULL DEFAULT 67108864,
                chunk_count INTEGER NOT NULL,
                frame_size INTEGER NOT NULL DEFAULT 1048576,
                wrapped_dek_b64 TEXT NOT NULL,
                thumb_asset_id TEXT,
                thumb_pack_offset INTEGER,
                thumb_stored_size INTEGER,
                blake3_hex TEXT NOT NULL,
                is_starred INTEGER NOT NULL DEFAULT 0,
                state TEXT NOT NULL DEFAULT 'ACTIVE',
                trash_root_id TEXT,
                local_thumb_path TEXT,
                local_offline_path TEXT,
                is_offline_cached INTEGER NOT NULL DEFAULT 0,
                last_opened_at_ms INTEGER,
                trashed_at_ms INTEGER,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        driver.exec(
            """
            CREATE VIRTUAL TABLE local_files_fts USING fts4(
                file_id,
                user_id,
                name,
                mime_type
            )
            """.trimIndent(),
        )
        // local_transfers as shipped in v1: mime_type present, none of the
        // six V3.1 columns, no local_upload_chunks table.
        driver.exec(
            """
            CREATE TABLE local_transfers (
                transfer_id TEXT NOT NULL PRIMARY KEY,
                user_id TEXT NOT NULL,
                file_id TEXT NOT NULL,
                file_name TEXT NOT NULL,
                local_path TEXT,
                mime_type TEXT,
                target_folder_id TEXT,
                direction TEXT NOT NULL,
                status TEXT NOT NULL,
                bytes_transferred INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER NOT NULL,
                completed_chunks INTEGER NOT NULL DEFAULT 0,
                total_chunks INTEGER NOT NULL,
                error_message TEXT,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        driver.exec(
            """
            INSERT INTO local_files(file_id, user_id, name, size_bytes, mime_type,
                media_category, chunk_count, wrapped_dek_b64, blake3_hex,
                created_at_ms, updated_at_ms)
            VALUES ('file-1', 'user-1', 'song.mp3', 1234, 'audio/mpeg', 'AUDIO', 1,
                'dek', 'blake', 1000, 1000)
            """.trimIndent(),
        )
        driver.exec(
            """
            INSERT INTO local_transfers(transfer_id, user_id, file_id, file_name,
                local_path, mime_type, target_folder_id, direction, status,
                bytes_transferred, total_bytes, completed_chunks, total_chunks,
                error_message, created_at_ms, updated_at_ms)
            VALUES ('transfer-1', 'user-1', 'file-1', 'song.mp3', '/tmp/song.mp3',
                'audio/mpeg', NULL, 'UPLOAD', 'QUEUED', 0, 1234, 0, 1, NULL, 1000, 1000)
            """.trimIndent(),
        )
        return driver to VaultDatabase(driver)
    }

    @Test
    fun migrateV1ToV2PreservesTransfersAndEnablesV31Queries() {
        val (driver, db) = createV1Database()
        val queries = db.vaultDatabaseQueries

        // The reported failure, reproduced against the v1 shape.
        val failure =
            assertFailsWith<SQLException> {
                queries.observeTransfersForUser("user-1").executeAsList()
            }
        assertTrue(
            failure.message.orEmpty().contains("wrapped_dek_b64"),
            "expected missing-column error, was: ${failure.message}",
        )

        VaultDatabase.Schema.migrate(driver, 1L, VaultDatabase.Schema.version)
        assertEquals(2L, VaultDatabase.Schema.version)

        // Pre-existing row survives with V3.1 defaults.
        val migrated = queries.observeTransfersForUser("user-1").executeAsList()
        assertEquals(1, migrated.size)
        val row = migrated.single()
        assertEquals("transfer-1", row.transfer_id)
        assertEquals("song.mp3", row.file_name)
        assertEquals("audio/mpeg", row.mime_type)
        assertEquals(1234L, row.total_bytes)
        assertEquals("", row.wrapped_dek_b64)
        assertEquals(0L, row.is_packfile_eligible)
        assertEquals("QUEUED", row.upload_stage)
        assertEquals(0L, row.retry_count)
        assertNull(row.first_error_stage)
        assertNull(row.first_error_msg)

        // V3.1 write + poll queries (the class of query that crashed) work.
        queries.upsertTransferV31(
            transfer_id = "transfer-2",
            user_id = "user-1",
            file_id = "file-2",
            file_name = "small.wav",
            local_path = "/tmp/small.wav",
            mime_type = "audio/wav",
            target_folder_id = null,
            direction = "UPLOAD",
            status = "QUEUED",
            bytes_transferred = 0L,
            total_bytes = 10L,
            completed_chunks = 0L,
            total_chunks = 1L,
            error_message = null,
            created_at_ms = 2000L,
            updated_at_ms = 2000L,
            wrapped_dek_b64 = "dek-b64",
            is_packfile_eligible = 1L,
            upload_stage = "QUEUED",
            retry_count = 0L,
            first_error_stage = null,
            first_error_msg = null,
        )
        val queued = queries.pollQueuedSmallUploads("user-1").executeAsList()
        assertEquals(listOf("transfer-2"), queued.map { it.transfer_id })

        // Upload-checkpoint table created by the migration is writable.
        queries.upsertLocalUploadChunk(
            file_id = "file-2",
            chunk_idx = 0L,
            size_bytes = 10L,
            subtree_cv = byteArrayOf(1, 2, 3),
            release_pk = 7L,
            remote_asset_id = "asset-7",
            uploaded_at_ms = 2000L,
        )
        assertEquals(
            listOf(0L),
            queries.getCompletedUploadChunkIndices("file-2").executeAsList(),
        )

        // FTS index rebuilt by the migration still finds the v1 catalog row.
        val hits = queries.searchActiveFilesFts("song*", "user-1", 10L).executeAsList()
        assertEquals(listOf("file-1"), hits.map { it.file_id })
    }
}