package com.maxrave.simpmusic.viewModel

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Stages a SQLite database entry from [inputStream] into a temporary sibling file, verifies its
 * SQLite 3 header and minimum size, deletes any stale WAL/SHM/journal sidecar files belonging to
 * [targetDbFile], and replaces [targetDbFile].
 *
 * Leaving pre-restore `-wal` / `-shm` files alongside a newly restored database causes SQLite
 * `Error code: 11 (database disk image is malformed)` on next open.
 */
internal fun restoreSqliteDatabaseFile(
    inputStream: InputStream,
    targetDbFile: File,
) {
    val parent = targetDbFile.parentFile
    if (parent != null && !parent.exists()) {
        parent.mkdirs()
    }
    val tempFile = File(parent, "${targetDbFile.name}.restore.tmp")
    try {
        FileOutputStream(tempFile).use { outputStream ->
            inputStream.copyTo(outputStream)
            outputStream.fd.sync()
        }

        if (tempFile.length() < SQLITE_MIN_VALID_BYTES) {
            throw IllegalStateException(
                "Backup SQLite entry for ${targetDbFile.name} is truncated (${tempFile.length()} bytes)",
            )
        }

        val header = ByteArray(SQLITE_MAGIC_HEADER.size)
        val bytesRead = FileInputStream(tempFile).use { it.read(header) }
        if (!isValidSqliteHeader(header, bytesRead)) {
            throw IllegalStateException(
                "Backup SQLite entry for ${targetDbFile.name} has invalid SQLite header",
            )
        }

        deleteSqliteSidecars(targetDbFile)

        if (!tempFile.renameTo(targetDbFile)) {
            if (targetDbFile.exists() && !targetDbFile.delete()) {
                throw IllegalStateException("Failed to delete existing database ${targetDbFile.name}")
            }
            if (!tempFile.renameTo(targetDbFile)) {
                tempFile.copyTo(targetDbFile, overwrite = true)
            }
        }
    } finally {
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }
}

internal fun deleteSqliteSidecars(targetDbFile: File) {
    for (suffix in SQLITE_SIDECAR_SUFFIXES) {
        val sidecar = File("${targetDbFile.absolutePath}$suffix")
        if (sidecar.exists()) {
            sidecar.delete()
        }
    }
}
