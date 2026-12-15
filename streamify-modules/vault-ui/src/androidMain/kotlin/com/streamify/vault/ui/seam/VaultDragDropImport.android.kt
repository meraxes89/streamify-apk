package com.streamify.vault.ui.seam

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.streamify.vault.api.VaultInputSource

/** No OS file drag-and-drop on Android; SAF pickers are the import path. */
@Composable
actual fun Modifier.vaultDragDropImport(onDrop: (List<VaultInputSource>) -> Unit): Modifier = this