package com.streamify.vault.platform

import app.cash.sqldelight.db.SqlDriver
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.ResolvedVaultInput
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultSqlDriverFactory
import com.streamify.vault.spi.VaultStorageDirectories
import okio.BufferedSink
import okio.BufferedSource

internal class UnsupportedIosCryptoEngine : CryptoEnginePort {
    override val isSupported: Boolean = false

    override suspend fun ensureInitialized() = throw VaultError.UnsupportedPlatform()

    override fun randomBytes(length: Int): ByteArray = throw VaultError.UnsupportedPlatform()

    override fun deriveKekArgon2id(
        passphrase: String,
        salt: ByteArray,
        memLimitBytes: Int,
        opsLimit: ULong,
        outputLength: Int,
    ): ByteArray = throw VaultError.UnsupportedPlatform()

    override fun aeadEncrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray = throw VaultError.UnsupportedPlatform()

    override fun aeadDecrypt(
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray = throw VaultError.UnsupportedPlatform()

    override fun blake3(data: ByteArray): ByteArray = Blake3.hash(data)
}

internal class UnsupportedIosVaultKeystore : PlatformVaultKeystore {
    override val isHardwareBacked: Boolean = false

    override suspend fun cacheUmk(
        userId: String,
        umk: ByteArray,
    ) = Unit

    override suspend fun loadCachedUmk(userId: String): ByteArray? = null

    override suspend fun clearCachedUmk(userId: String) = Unit
}

internal class UnsupportedIosVaultSqlDriverFactory : VaultSqlDriverFactory {
    override val isSupported: Boolean = false

    override fun createDriver(dbName: String): SqlDriver? = null
}

internal class UnsupportedIosVaultLocalFileStore : VaultLocalFileStore {
    override val isSupported: Boolean = false

    override fun directories(): VaultStorageDirectories = throw VaultError.UnsupportedPlatform()

    override fun exists(path: String): Boolean = false

    override fun fileSize(path: String): Long = 0L

    override fun fileName(path: String): String = ""

    override fun readAllBytes(path: String): ByteArray = throw VaultError.UnsupportedPlatform()

    override fun writeBytes(
        path: String,
        bytes: ByteArray,
    ) = throw VaultError.UnsupportedPlatform()

    override fun openRangeSource(
        path: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource = throw VaultError.UnsupportedPlatform()

    override fun openSink(path: String): BufferedSink = throw VaultError.UnsupportedPlatform()

    override fun atomicMove(
        sourcePath: String,
        targetPath: String,
    ) = throw VaultError.UnsupportedPlatform()

    override fun deleteIfExists(path: String) = Unit

    override fun ensureDir(dirPath: String) = Unit

    override fun joinPath(
        parent: String,
        child: String,
    ): String = "$parent/$child"
}

internal class UnsupportedIosThumbnailGenerator : PlatformThumbnailGenerator {
    override val isSupported: Boolean = false

    override suspend fun generateThumbnailBytes(
        localPath: String,
        mimeType: String,
    ): ByteArray? = null
}

internal class UnsupportedIosRandomAccessSource : PlatformRandomAccessSource {
    override val isSupported: Boolean = false

    override suspend fun resolveAndPrepare(source: VaultInputSource): Result<ResolvedVaultInput> = Result.failure(VaultError.UnsupportedPlatform())

    override fun exists(platformHandle: String): Boolean = false

    override fun fileSize(platformHandle: String): Long = 0L

    override fun openRangeSource(
        platformHandle: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource = throw VaultError.UnsupportedPlatform()

    override fun cleanupIfSpooled(platformHandle: String) = Unit
}

internal class UnsupportedIosVaultExportPort : VaultExportPort {
    override suspend fun copyToDestination(
        sourcePath: String,
        destination: String,
    ): Result<Unit> = Result.failure(VaultError.UnsupportedPlatform())
}

internal val iosVaultCapabilities: VaultCapabilities = VaultCapabilities.UNSUPPORTED