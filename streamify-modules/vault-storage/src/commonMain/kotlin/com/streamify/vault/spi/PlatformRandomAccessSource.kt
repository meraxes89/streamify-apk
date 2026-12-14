package com.streamify.vault.spi

import com.streamify.vault.api.VaultInputSource
import okio.BufferedSource

data class ResolvedVaultInput(
    val platformHandle: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val isSpooled: Boolean = false,
)

/**
 * Multiplatform random-access source resolver for [VaultInputSource].
 *
 * Streams 64 MiB windows directly from platform file descriptors (`ParcelFileDescriptor` +
 * `FileChannel` on Android `content://` URIs, or `FileHandle` / `FileChannel` on JVM Desktop)
 * so multi-gigabyte imports never copy plaintext into staging storage unless an OEM picker
 * rejects persistent URI grants (`vault_upload_spool/` bounded fallback).
 */
interface PlatformRandomAccessSource {
    val isSupported: Boolean

    suspend fun resolveAndPrepare(source: VaultInputSource): Result<ResolvedVaultInput>

    fun exists(platformHandle: String): Boolean

    fun fileSize(platformHandle: String): Long

    fun openRangeSource(
        platformHandle: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource

    fun cleanupIfSpooled(platformHandle: String)
}