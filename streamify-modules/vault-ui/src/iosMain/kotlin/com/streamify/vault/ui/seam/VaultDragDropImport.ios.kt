package com.streamify.vault.ui.seam

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.streamify.vault.api.VaultInputSource

@Composable
actual fun Modifier.vaultDragDropImport(onDrop: (List<VaultInputSource>) -> Unit): Modifier = this