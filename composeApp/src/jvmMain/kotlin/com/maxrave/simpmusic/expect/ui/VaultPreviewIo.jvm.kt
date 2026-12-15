package com.maxrave.simpmusic.expect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

actual suspend fun readVaultPreviewText(
    path: String,
    maxBytes: Int,
): String? =
    withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            if (!file.exists()) return@withContext null
            file.inputStream().use { input ->
                val buf = ByteArray(maxBytes)
                val read = input.read(buf)
                if (read <= 0) "" else buf.decodeToString(0, read)
            }
        }.getOrNull()
    }

actual suspend fun exportVaultPreviewToUri(
    sourcePath: String,
    destinationUri: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            File(sourcePath).copyTo(File(destinationUri), overwrite = true)
            Unit
        }
    }

actual suspend fun writeTextToExportUri(
    destinationUri: String,
    text: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            File(destinationUri).writeText(text)
            Unit
        }
    }

@Composable
actual fun VaultPdfPreviewContent(
    localPath: String,
    onExportRequested: () -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "PDF decrypted into ephemeral memory/cache.",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = "Export a copy to disk to view in your system PDF reader.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onExportRequested) {
            Text("Save As / Export PDF")
        }
    }
}