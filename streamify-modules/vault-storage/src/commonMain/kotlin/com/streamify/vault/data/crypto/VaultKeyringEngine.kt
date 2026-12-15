package com.streamify.vault.data.crypto

import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.UserVaultKeysRecord
import kotlin.io.encoding.Base64

data class CreatedKeyringBundle(
    val record: UserVaultKeysRecord,
    val umk: ByteArray,
    val recoveryPhrase: String,
)

/**
 * Portable two-layer zero-knowledge keyring:
 *  - Random 32-byte User Master Key (UMK) wrapped twice:
 *      1. Argon2id(passphrase, salt) -> KEK -> XChaCha20-Poly1305(UMK)
 *      2. 256-bit Recovery Secret (24-word mnemonic) -> XChaCha20-Poly1305(UMK)
 *  - Per-file random 32-byte DEKs wrapped by UMK.
 */
class VaultKeyringEngine(
    private val crypto: CryptoEnginePort,
) {
    suspend fun createKeyring(
        userId: String,
        passphrase: String,
    ): CreatedKeyringBundle {
        require(passphrase.length >= 6) { "Vault passphrase must be at least 6 characters" }
        crypto.ensureInitialized()

        val salt = crypto.randomBytes(VaultCryptoConstants.SALT_BYTES)
        val umk = crypto.randomBytes(VaultCryptoConstants.KEY_BYTES)
        val recoverySecret = crypto.randomBytes(VaultCryptoConstants.KEY_BYTES)

        val kek =
            crypto.deriveKekArgon2id(
                passphrase = passphrase,
                salt = salt,
                memLimitBytes = VaultCryptoConstants.ARGON2ID_MEM_BYTES,
                opsLimit = VaultCryptoConstants.ARGON2ID_OPS_LIMIT,
            )

        val wrappedByPass = wrapKey(kek, umk, "vault-umk-pass-v1:$userId".encodeToByteArray())
        val wrappedByRecovery = wrapKey(recoverySecret, umk, "vault-umk-rec-v1:$userId".encodeToByteArray())
        val recoveryPhrase = RecoveryMnemonic.encode(recoverySecret)

        kek.fill(0)
        recoverySecret.fill(0)

        return CreatedKeyringBundle(
            record =
                UserVaultKeysRecord(
                    userId = userId,
                    kdfSaltB64 = Base64.Default.encode(salt),
                    kdfMemLimit = VaultCryptoConstants.ARGON2ID_MEM_BYTES,
                    kdfOpsLimit = VaultCryptoConstants.ARGON2ID_OPS_LIMIT.toInt(),
                    kdfParallelism = VaultCryptoConstants.ARGON2ID_PARALLELISM,
                    wrappedUmkPassphrase = wrappedByPass,
                    wrappedUmkRecovery = wrappedByRecovery,
                    keyVersion = 1,
                ),
            umk = umk,
            recoveryPhrase = recoveryPhrase,
        )
    }

    suspend fun unwrapUmkWithPassphrase(
        record: UserVaultKeysRecord,
        passphrase: String,
    ): ByteArray {
        crypto.ensureInitialized()
        val salt = Base64.Default.decode(record.kdfSaltB64)
        val kek =
            crypto.deriveKekArgon2id(
                passphrase = passphrase,
                salt = salt,
                memLimitBytes = record.kdfMemLimit,
                opsLimit = record.kdfOpsLimit.toULong(),
            )
        return try {
            unwrapKey(kek, record.wrappedUmkPassphrase, "vault-umk-pass-v1:${record.userId}".encodeToByteArray())
        } finally {
            kek.fill(0)
        }
    }

    suspend fun unwrapUmkWithRecoveryKey(
        record: UserVaultKeysRecord,
        recoveryPhrase: String,
    ): ByteArray {
        crypto.ensureInitialized()
        val recoverySecret =
            try {
                RecoveryMnemonic.decode(recoveryPhrase)
            } catch (e: IllegalArgumentException) {
                throw VaultError.CryptoTampered(e.message ?: "Invalid recovery key", e)
            }
        return try {
            unwrapKey(
                recoverySecret,
                record.wrappedUmkRecovery,
                "vault-umk-rec-v1:${record.userId}".encodeToByteArray(),
            )
        } finally {
            recoverySecret.fill(0)
        }
    }

    suspend fun generateAndWrapDek(
        umk: ByteArray,
        fileId: String,
    ): Pair<ByteArray, String> {
        crypto.ensureInitialized()
        val dek = crypto.randomBytes(VaultCryptoConstants.KEY_BYTES)
        val wrapped = wrapKey(umk, dek, "vault-dek-v1:$fileId".encodeToByteArray())
        return dek to wrapped
    }

    suspend fun unwrapDek(
        umk: ByteArray,
        wrappedDekB64: String,
        fileId: String,
    ): ByteArray {
        crypto.ensureInitialized()
        return unwrapKey(umk, wrappedDekB64, "vault-dek-v1:$fileId".encodeToByteArray())
    }

    private fun wrapKey(
        wrappingKey: ByteArray,
        targetKey: ByteArray,
        aad: ByteArray,
    ): String {
        val nonce = crypto.randomBytes(VaultCryptoConstants.NONCE_BYTES)
        val cipher = crypto.aeadEncrypt(targetKey, aad, nonce, wrappingKey)
        val out = ByteArray(1 + VaultCryptoConstants.NONCE_BYTES + cipher.size)
        out[0] = VaultCryptoConstants.WRAPPED_BLOB_VERSION_V1
        nonce.copyInto(out, 1)
        cipher.copyInto(out, 1 + VaultCryptoConstants.NONCE_BYTES)
        return Base64.Default.encode(out)
    }

    private fun unwrapKey(
        wrappingKey: ByteArray,
        wrappedB64: String,
        aad: ByteArray,
    ): ByteArray {
        val raw =
            try {
                Base64.Default.decode(wrappedB64)
            } catch (e: IllegalArgumentException) {
                throw VaultError.CryptoTampered("Malformed wrapped key encoding", e)
            }
        val minLen = 1 + VaultCryptoConstants.NONCE_BYTES + VaultCryptoConstants.AEAD_TAG_BYTES
        if (raw.size < minLen || raw[0] != VaultCryptoConstants.WRAPPED_BLOB_VERSION_V1) {
            throw VaultError.CryptoTampered("Unsupported wrapped key format")
        }
        val nonce = raw.copyOfRange(1, 1 + VaultCryptoConstants.NONCE_BYTES)
        val cipher = raw.copyOfRange(1 + VaultCryptoConstants.NONCE_BYTES, raw.size)
        return try {
            crypto.aeadDecrypt(cipher, aad, nonce, wrappingKey)
        } catch (e: VaultError) {
            throw e
        } catch (e: Throwable) {
            throw VaultError.CryptoTampered("Key unwrap authentication failed", e)
        }
    }
}