package com.streamify.vault.ui.seam

import androidx.compose.ui.Modifier

/** No OS file drag-and-drop on Android; SAF pickers are the import path. */
actual fun Modifier.vaultDragDropImport(onFiles: (List<String>) -> Unit): Modifier = this