package com.maxrave.simpmusic.viewModel

import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteRestoreHelperTest {
    private fun makeFakeSqliteBytes(fillByte: Byte = 0x42): ByteArray {
        val header = "SQLite format 3\u0000".encodeToByteArray()
        val body = ByteArray(128) { fillByte }
        return header + body
    }

    @Test
    fun restoreSqliteDatabaseFileRemovesStaleSidecarsAndReplacesDb() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "sqlite_restore_test_${System.nanoTime()}")
        tempDir.mkdirs()
        try {
            val dbFile = File(tempDir, "Streamify")
            dbFile.writeBytes(makeFakeSqliteBytes(0x11))
            val walFile = File("${dbFile.absolutePath}-wal").apply { writeText("stale-wal") }
            val shmFile = File("${dbFile.absolutePath}-shm").apply { writeText("stale-shm") }
            val journalFile = File("${dbFile.absolutePath}-journal").apply { writeText("stale-journal") }

            val restoredBytes = makeFakeSqliteBytes(0x7F)
            restoreSqliteDatabaseFile(
                inputStream = ByteArrayInputStream(restoredBytes),
                targetDbFile = dbFile,
            )

            assertTrue(dbFile.exists())
            assertContentEquals(restoredBytes, dbFile.readBytes())
            assertFalse(walFile.exists(), "-wal sidecar must be deleted during restore")
            assertFalse(shmFile.exists(), "-shm sidecar must be deleted during restore")
            assertFalse(journalFile.exists(), "-journal sidecar must be deleted during restore")
            assertFalse(File(tempDir, "Streamify.restore.tmp").exists(), "temp file must be cleaned up")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun restoreSqliteDatabaseFileRejectsCorruptPayloadWithoutOverwritingExistingDb() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "sqlite_restore_corrupt_${System.nanoTime()}")
        tempDir.mkdirs()
        try {
            val dbFile = File(tempDir, "Streamify")
            val originalBytes = makeFakeSqliteBytes(0x22)
            dbFile.writeBytes(originalBytes)
            val walFile = File("${dbFile.absolutePath}-wal").apply { writeText("keep-wal") }

            assertFailsWith<IllegalStateException> {
                restoreSqliteDatabaseFile(
                    inputStream = ByteArrayInputStream("corrupt-or-html-error".encodeToByteArray()),
                    targetDbFile = dbFile,
                )
            }

            assertContentEquals(originalBytes, dbFile.readBytes())
            assertTrue(walFile.exists(), "existing sidecar must remain untouched when restore aborts")
            assertFalse(File(tempDir, "Streamify.restore.tmp").exists(), "temp file must be cleaned up on failure")
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
