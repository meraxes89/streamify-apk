package com.maxrave.simpmusic.viewModel

internal val SQLITE_MAGIC_HEADER: ByteArray = "SQLite format 3\u0000".encodeToByteArray()

internal const val SQLITE_MIN_VALID_BYTES: Int = 100

internal val SQLITE_SIDECAR_SUFFIXES: List<String> = listOf("-wal", "-shm", "-journal")

/**
 * Validates that [headerBytes] begins with the 16-byte SQLite 3 file magic header.
 */
internal fun isValidSqliteHeader(
    headerBytes: ByteArray,
    bytesRead: Int = headerBytes.size,
): Boolean {
    if (bytesRead < SQLITE_MAGIC_HEADER.size || headerBytes.size < SQLITE_MAGIC_HEADER.size) {
        return false
    }
    for (i in SQLITE_MAGIC_HEADER.indices) {
        if (headerBytes[i] != SQLITE_MAGIC_HEADER[i]) return false
    }
    return true
}
