package com.streamify.vault.spi

/**
 * Copies a decrypted local vault file to a user-chosen destination ("Save a
 * copy" / download outside Streamify). Destination semantics are platform
 * specific: a SAF `content://` URI on Android, a plain path (optionally
 * `file://`) on Desktop. Implementations must stream (never load the whole
 * file into memory) — exports can be arbitrarily large.
 */
interface VaultExportPort {
    suspend fun copyToDestination(
        sourcePath: String,
        destination: String,
    ): Result<Unit>
}