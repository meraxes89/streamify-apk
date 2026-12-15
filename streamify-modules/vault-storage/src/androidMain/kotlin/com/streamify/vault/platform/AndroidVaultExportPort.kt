package com.streamify.vault.platform

import android.content.Context
import android.net.Uri
import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.VaultExportPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

class AndroidVaultExportPort(
    private val context: Context,
) : VaultExportPort {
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
                val out =
                    if (destination.startsWith("content://")) {
                        context.contentResolver.openOutputStream(Uri.parse(destination), "wt")
                            ?: return@withContext Result.failure(
                                VaultError.Network("Cannot open export destination"),
                            )
                    } else {
                        val target = File(destination.removePrefix("file://"))
                        target.parentFile?.mkdirs()
                        target.outputStream()
                    }
                out.use { sink ->
                    FileInputStream(source).use { input ->
                        input.copyTo(sink)
                    }
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(VaultError.Network(e.message ?: "Export failed", e))
            }
        }
}