package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Reads up to [maxBytes] of UTF-8 text from an ephemeral decrypted inline preview file.
 */
expect suspend fun readVaultPreviewText(
    path: String,
    maxBytes: Int = 512 * 1024,
): String?

/**
 * Exports an ephemeral decrypted preview file to a user-chosen destination URI/path.
 */
expect suspend fun exportVaultPreviewToUri(
    sourcePath: String,
    destinationUri: String,
): Result<Unit>

/**
 * Writes [text] to a user-chosen destination URI/path (e.g. the Vault recovery-kit save flow,
 * which must never round-trip the recovery phrase through the clipboard first).
 */
expect suspend fun writeTextToExportUri(
    destinationUri: String,
    text: String,
): Result<Unit>

/**
 * Renders paginated PDF preview when platform supports native PDF rasterization (`PdfRenderer`
 * on Android), or a clean Export-to-open card on Desktop/other targets.
 */
@Composable
expect fun VaultPdfPreviewContent(
    localPath: String,
    onExportRequested: () -> Unit,
    modifier: Modifier = Modifier,
)