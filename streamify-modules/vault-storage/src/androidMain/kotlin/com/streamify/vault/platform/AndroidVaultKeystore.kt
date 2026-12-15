package com.streamify.vault.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.streamify.vault.spi.PlatformVaultKeystore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Caches the unwrapped 32-byte UMK locally on Android using a non-exportable
 * AES-256-GCM key stored in AndroidKeyStore so subsequent unlocks do not require
 * re-entering the passphrase.
 */
class AndroidVaultKeystore(
    private val context: Context,
) : PlatformVaultKeystore {
    override val isHardwareBacked: Boolean = true

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override suspend fun cacheUmk(
        userId: String,
        umk: ByteArray,
    ) {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(umk)
        val combined = ByteArray(1 + iv.size + encrypted.size)
        combined[0] = iv.size.toByte()
        iv.copyInto(combined, 1)
        encrypted.copyInto(combined, 1 + iv.size)
        prefs.edit().putString(keyForUser(userId), Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
    }

    override suspend fun loadCachedUmk(userId: String): ByteArray? {
        val rawB64 = prefs.getString(keyForUser(userId), null) ?: return null
        return runCatching {
            val combined = Base64.decode(rawB64, Base64.NO_WRAP)
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val encrypted = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(encrypted)
        }.getOrNull()
    }

    override suspend fun clearCachedUmk(userId: String) {
        prefs.edit().remove(keyForUser(userId)).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec
                .Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun keyForUser(userId: String): String = "umk_v1_$userId"

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "streamify_vault_umk_wrap_v1"
        const val PREFS_NAME = "streamify_vault_keystore_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}