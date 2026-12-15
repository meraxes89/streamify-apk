package com.streamify.vault.ui.seam

import androidx.compose.ui.Modifier

/**
 * OS drag-and-drop file import (desktop actual via AWT flavor; Android/iOS/wasm
 * are no-ops — SAF pickers are the import path there). Dropped paths (files and
 * directories) are handed to the host, which feeds the import seam.
 */
expect fun Modifier.vaultDragDropImport(onFiles: (List<String>) -> Unit): Modifier