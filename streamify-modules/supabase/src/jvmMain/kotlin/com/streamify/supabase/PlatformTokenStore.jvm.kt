package com.streamify.supabase

import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.EnumSet
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal actual object PlatformTokenStore {
    private const val ENC_PREFIX = "enc_v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val secureRandom = SecureRandom()
    private var baseDirOverride: File? = null

    internal fun setBaseDirForTesting(dir: File?) {
        baseDirOverride = dir
    }

    private fun storeDir(): File {
        baseDirOverride?.let { return it }
        val home = System.getProperty("user.home").orEmpty().ifBlank { "." }
        return File(home, ".streamify")
    }

    private fun sessionFile(): File = File(storeDir(), "auth_session.json")
    private fun keyFile(): File = File(storeDir(), ".session_key")

    private fun ensureStoreDir(): File {
        val dir = storeDir()
        if (!dir.exists()) {
            try {
                val perms = PosixFilePermissions.fromString("rwx------")
                Files.createDirectories(dir.toPath(), PosixFilePermissions.asFileAttribute(perms))
            } catch (_: UnsupportedOperationException) {
                dir.mkdirs()
                dir.setReadable(false, false)
                dir.setWritable(false, false)
                dir.setExecutable(false, false)
                dir.setReadable(true, true)
                dir.setWritable(true, true)
                dir.setExecutable(true, true)
            }
        }
        return dir
    }

    private fun writeAtomicallyRestricted(target: File, bytes: ByteArray) {
        val dir = ensureStoreDir()
        val tmp = File(dir, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            try {
                val perms = PosixFilePermissions.fromString("rw-------")
                Files.newByteChannel(
                    tmp.toPath(),
                    EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                    PosixFilePermissions.asFileAttribute(perms),
                ).use { channel ->
                    channel.write(ByteBuffer.wrap(bytes))
                }
            } catch (_: UnsupportedOperationException) {
                tmp.writeBytes(bytes)
                tmp.setReadable(false, false)
                tmp.setWritable(false, false)
                tmp.setReadable(true, true)
                tmp.setWritable(true, true)
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) {
                tmp.delete()
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val kf = keyFile()
        if (kf.isFile) {
            val raw = runCatching { Base64.getDecoder().decode(kf.readText(Charsets.UTF_8).trim()) }.getOrNull()
            if (raw != null && raw.size == 32) {
                return SecretKeySpec(raw, "AES")
            }
        }
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256, secureRandom) }
        val key = keyGen.generateKey()
        val encoded = Base64.getEncoder().encodeToString(key.encoded).toByteArray(Charsets.UTF_8)
        writeAtomicallyRestricted(kf, encoded)
        return key
    }

    private fun encrypt(plaintext: String): String {
        val key = getOrCreateKey()
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return ENC_PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    private fun decrypt(stored: String): String? {
        val kf = keyFile()
        if (!kf.isFile) return null
        val keyBytes = runCatching { Base64.getDecoder().decode(kf.readText(Charsets.UTF_8).trim()) }.getOrNull()
            ?: return null
        if (keyBytes.size != 32) return null
        val combined = runCatching { Base64.getDecoder().decode(stored.removePrefix(ENC_PREFIX)) }.getOrNull()
            ?: return null
        if (combined.size <= GCM_IV_BYTES) return null
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    actual fun init(context: Any?) {
        // File-backed; no context required.
    }

    actual fun load(): StoredAuthSession? {
        val file = sessionFile()
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.startsWith(ENC_PREFIX)) {
                val decrypted = decrypt(raw) ?: return null
                json.decodeFromString<StoredAuthSession>(decrypted)
            } else {
                // Migrate legacy plaintext session on read
                val session = json.decodeFromString<StoredAuthSession>(raw)
                save(session)
                session
            }
        }.getOrNull()
    }

    actual fun save(session: StoredAuthSession) {
        runCatching {
            val encoded = json.encodeToString(StoredAuthSession.serializer(), session)
            val encrypted = encrypt(encoded)
            writeAtomicallyRestricted(sessionFile(), encrypted.toByteArray(Charsets.UTF_8))
        }
    }

    actual fun clear() {
        runCatching {
            sessionFile().let { if (it.exists()) it.delete() }
            keyFile().let { if (it.exists()) it.delete() }
        }
    }
}
