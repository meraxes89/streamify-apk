package com.streamify.vault.spi

import okio.BufferedSink
import okio.BufferedSource
import okio.Closeable

data class VaultStorageDirectories(
    val thumbsDir: String,
    val offlineDir: String,
    val previewsDir: String,
    val stagingDir: String,
    val uploadSpoolDir: String,
)

/**
 * Multiplatform local filesystem abstraction for Vault V3 chunk streaming,
 * thumbnail disk cache, ephemeral preview decryption, and atomic offline placement.
 */
interface VaultLocalFileStore {
    val isSupported: Boolean

    fun directories(): VaultStorageDirectories

    fun exists(path: String): Boolean

    fun fileSize(path: String): Long

    fun fileName(path: String): String

    fun usableSpaceBytes(dirPath: String): Long = Long.MAX_VALUE

    fun readAllBytes(path: String): ByteArray

    fun writeBytes(
        path: String,
        bytes: ByteArray,
    )

    fun openRangeSource(
        path: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource

    fun openSink(path: String): BufferedSink

    fun atomicMove(
        sourcePath: String,
        targetPath: String,
    )

    fun deleteIfExists(path: String)

    fun purgeDirectory(dirPath: String) = Unit

    fun ensureDir(dirPath: String)

    fun joinPath(
        parent: String,
        child: String,
    ): String
}

internal inline fun <T : Closeable, R> T.useStream(block: (T) -> R): R {
    try {
        return block(this)
    } finally {
        runCatching { close() }
    }
}