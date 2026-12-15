package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import com.streamify.vault.api.VaultInputSource

interface FilePickerLauncher {
    fun launch()
}

/**
 * Opens a chooser for one file of any type. [onResultUri] gets a content Uri on Android and a plain
 * file path on Desktop — what restoreNative and readPickedFile open on each — or null.
 */
@Composable
expect fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher

/**
 * Opens a multi-file chooser returning lightweight [VaultInputSource] descriptors for
 * zero-copy Vault V3 upload ingestion (Android SAF `OpenMultipleDocuments` / Desktop multi-select).
 */
@Composable
expect fun rememberVaultSourcePicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher

/**
 * Opens a directory chooser returning one [VaultInputSource] per contained file
 * (recursive), each carrying a [VaultInputSource.relativePath] from the chosen
 * root so the upload recreates the folder structure in the vault.
 */
@Composable
expect fun rememberVaultFolderPicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher

@Composable
expect fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher