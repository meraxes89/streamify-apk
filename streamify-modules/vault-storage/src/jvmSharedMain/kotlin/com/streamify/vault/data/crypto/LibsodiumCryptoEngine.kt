@file:OptIn(ExperimentalUnsignedTypes::class)

package com.streamify.vault.data.crypto

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.ionspin.kotlin.crypto.aead.AeadCorrupedOrTamperedDataException
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.pwhash.PasswordHash
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_argon2id_ALG_ARGON2ID13
import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.CryptoEnginePort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom

/**
 * Production KMP crypto engine shared by `androidMain` and `jvmMain`, backed
 * by native libsodium (Argon2id + XChaCha20-Poly1305) and pure-Kotlin BLAKE3.
 */
class LibsodiumCryptoEngine : CryptoEnginePort {
    override val isSupported: Boolean = true

    private val initMutex = Mutex()
    private val secureRandom = SecureRandom()

    override suspend fun ensureInitialized() {
        if (LibsodiumInitializer.isInitialized()) return
        initMutex.withLock {
            if (!LibsodiumInitializer.isInitialized()) {
                LibsodiumInitializer.initialize()
            }
        }
    }

    override fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "length must be >= 0" }
        val out = ByteArray(length)
        if (length > 0) secureRandom.nextBytes(out)
        return out
    }

    override fun deriveKekArgon2id(
        passphrase: String,
        salt: ByteArray,
        memLimitBytes: Int,
        opsLimit: ULong,
        outputLength: Int,
    ): ByteArray {
        require(salt.size == VaultCryptoConstants.SALT_BYTES) { "Argon2id salt must be 16 bytes" }
        return PasswordHash
            .pwhash(
                outputLength = outputLength,
                password = passphrase,
                salt = salt.asUByteArray(),
                opsLimit = opsLimit,
                memLimit = memLimitBytes,
                algorithm = crypto_pwhash_argon2id_ALG_ARGON2ID13,
            ).asByteArray()
    }

    override fun aeadEncrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray {
        require(nonce.size == VaultCryptoConstants.NONCE_BYTES) { "XChaCha20 nonce must be 24 bytes" }
        require(key.size == VaultCryptoConstants.KEY_BYTES) { "XChaCha20 key must be 32 bytes" }
        return AuthenticatedEncryptionWithAssociatedData
            .xChaCha20Poly1305IetfEncrypt(
                message = plaintext.asUByteArray(),
                associatedData = associatedData.asUByteArray(),
                nonce = nonce.asUByteArray(),
                key = key.asUByteArray(),
            ).asByteArray()
    }

    override fun aeadDecrypt(
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray {
        require(nonce.size == VaultCryptoConstants.NONCE_BYTES) { "XChaCha20 nonce must be 24 bytes" }
        require(key.size == VaultCryptoConstants.KEY_BYTES) { "XChaCha20 key must be 32 bytes" }
        return try {
            AuthenticatedEncryptionWithAssociatedData
                .xChaCha20Poly1305IetfDecrypt(
                    ciphertextAndTag = ciphertextAndTag.asUByteArray(),
                    associatedData = associatedData.asUByteArray(),
                    nonce = nonce.asUByteArray(),
                    key = key.asUByteArray(),
                ).asByteArray()
        } catch (e: AeadCorrupedOrTamperedDataException) {
            throw VaultError.CryptoTampered("AEAD tag verification failed", e)
        }
    }

    override fun blake3(data: ByteArray): ByteArray = Blake3.hash(data)
}