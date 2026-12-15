package com.maxrave.simpmusic.expect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

actual suspend fun readVaultPreviewText(
    path: String,
    maxBytes: Int,
): String? = null

actual suspend fun exportVaultPreviewToUri(
    sourcePath: String,
    destinationUri: String,
): Result<Unit> = Result.failure(UnsupportedOperationException("Unsupported platform"))

actual suspend fun writeTextToExportUri(
    destinationUri: String,
    text: String,
): Result<Unit> = Result.failure(UnsupportedOperationException("Unsupported platform"))

@Composable
actual fun VaultPdfPreviewContent(
    localPath: String,
    onExportRequested: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("PDF preview is not supported on this platform")
    }
}