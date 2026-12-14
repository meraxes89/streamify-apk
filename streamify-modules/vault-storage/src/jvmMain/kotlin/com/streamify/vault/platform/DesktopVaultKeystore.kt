package com.streamify.vault.platform

import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.spi.PlatformVaultKeystore
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop JVM UMK cache: stores unlocked UMK in memory and optionally in an
 * owner-only (`0600`) session file under `~/.streamify/vault/`.
 */
class DesktopVaultKeystore(
    private val baseDir: File = File(System.getProperty("user.home", "."), ".streamify/vault"),
) : PlatformVaultKeystore {
    override val isHardwareBacked: Boolean = false

    private val memoryCache = ConcurrentHashMap<String, ByteArray>()

    override suspend fun cacheUmk(
        userId: String,
        umk: ByteArray,
    ) {
        memoryCache[userId] = umk.copyOf()
        runCatching {
            if (!baseDir.exists()) baseDir.mkdirs()
            val file = umkFile(userId)
            file.writeBytes(umk)
            restrictOwnerOnly(file)
        }
    }

    override suspend fun loadCachedUmk(userId: String): ByteArray? {
        memoryCache[userId]?.let { return it.copyOf() }
        val file = umkFile(userId)
        if (!file.exists()) return null
        return runCatching {
            file.readBytes().takeIf { it.size == 32 }?.also { memoryCache[userId] = it.copyOf() }
        }.getOrNull()
    }

    override suspend fun clearCachedUmk(userId: String) {
        memoryCache.remove(userId)?.fill(0)
        runCatching { umkFile(userId).delete() }
    }

    private fun umkFile(userId: String): File {
        val hash = Blake3.hashHex(userId.encodeToByteArray()).take(24)
        return File(baseDir, "$hash.umk")
    }

    private fun restrictOwnerOnly(file: File) {
        runCatching {
            val perms = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            Files.setPosixFilePermissions(file.toPath(), perms)
        }
    }
}