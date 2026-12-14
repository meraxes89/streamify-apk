package com.streamify.vault.spi

import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultInputSource
import okio.BufferedSource

/**
 * Default [PlatformRandomAccessSource] delegating directly to [VaultLocalFileStore]
 * via Okio `FileHandle` range slices (used on Desktop JVM and common tests).
 */
class LocalFileStoreRandomAccessSource(
    private val fileStore: VaultLocalFileStore,
) : PlatformRandomAccessSource {
    override val isSupported: Boolean
        get() = fileStore.isSupported

    override suspend fun resolveAndPrepare(source: VaultInputSource): Result<ResolvedVaultInput> {
        if (!fileStore.isSupported) return Result.failure(VaultError.UnsupportedPlatform())
        val path = source.platformHandle
        if (!fileStore.exists(path)) {
            return Result.failure(VaultError.Network("Source file not found: $path"))
        }
        val size = source.sizeBytes?.takeIf { it >= 0L } ?: fileStore.fileSize(path)
        val name = source.displayName?.takeIf { it.isNotBlank() } ?: fileStore.fileName(path)
        return Result.success(
            ResolvedVaultInput(
                platformHandle = path,
                displayName = name,
                mimeType = source.mimeType,
                sizeBytes = size,
                isSpooled = false,
            ),
        )
    }

    override fun exists(platformHandle: String): Boolean = fileStore.exists(platformHandle)

    override fun fileSize(platformHandle: String): Long = fileStore.fileSize(platformHandle)

    override fun openRangeSource(
        platformHandle: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource = fileStore.openRangeSource(platformHandle, offset, byteCount)

    override fun cleanupIfSpooled(platformHandle: String) {
        if (!fileStore.isSupported) return
        val spoolDir = fileStore.directories().uploadSpoolDir
        if (platformHandle.startsWith(spoolDir)) {
            fileStore.deleteIfExists(platformHandle)
        }
    }
}