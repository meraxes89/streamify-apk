package com.streamify.vault.platform

import app.cash.sqldelight.db.SqlDriver
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.VaultSqlDriverFactory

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

internal val iosVaultCapabilities: VaultCapabilities = VaultCapabilities.UNSUPPORTED