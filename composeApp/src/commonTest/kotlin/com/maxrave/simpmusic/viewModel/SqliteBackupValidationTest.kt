package com.maxrave.simpmusic.viewModel

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteBackupValidationTest {
    @Test
    fun acceptsValidSqlite3Header() {
        val valid = "SQLite format 3\u0000".encodeToByteArray() + ByteArray(84)
        assertTrue(isValidSqliteHeader(valid))
    }

    @Test
    fun rejectsTruncatedOrCorruptHeader() {
        assertFalse(isValidSqliteHeader(ByteArray(0)))
        assertFalse(isValidSqliteHeader("SQLite format 3".encodeToByteArray()))
        assertFalse(isValidSqliteHeader("SQLite format 3\u0000".encodeToByteArray(), bytesRead = 10))
        assertFalse(isValidSqliteHeader("not a sqlite file!!".encodeToByteArray()))
    }
}
