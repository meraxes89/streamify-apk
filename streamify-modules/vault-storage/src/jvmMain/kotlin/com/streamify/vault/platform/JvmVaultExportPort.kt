package com.streamify.vault.platform

import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.VaultExportPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class JvmVaultExportPort : VaultExportPort {
    override suspend fun copyToDestination(
        sourcePath: String,
        destination: String,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val source = File(sourcePath)
                if (!source.exists()) {
                    return@withContext Result.failure(VaultError.Network("Export source missing: $sourcePath"))
                }
                val target = File(destination.removePrefix("file://"))
                target.parentFile?.mkdirs()
                FileInputStream(source).use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output)
                    }
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(VaultError.Network(e.message ?: "Export failed", e))
            }
        }
}