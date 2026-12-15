package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.streamify.vault.api.VaultInputSource

@Composable
actual fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher =
    remember {
        object : FilePickerLauncher {
            override fun launch() {
                onResultUri(null)
            }
        }
    }

@Composable
actual fun rememberVaultSourcePicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher =
    remember {
        object : FilePickerLauncher {
            override fun launch() {
                onResult(emptyList())
            }
        }
    }

@Composable
actual fun rememberVaultFolderPicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher =
    remember {
        object : FilePickerLauncher {
            override fun launch() {
                onResult(emptyList())
            }
        }
    }

@Composable
actual fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher =
    remember {
        object : FilePickerLauncher {
            override fun launch() {
                onResultUri(null)
            }
        }
    }