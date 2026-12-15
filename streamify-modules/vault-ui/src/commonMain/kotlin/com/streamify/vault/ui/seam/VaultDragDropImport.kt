package com.streamify.vault.ui.seam

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.streamify.vault.api.VaultInputSource

/**
 * OS drag-and-drop file import (desktop actual via AWT flavor, expanding
 * directories recursively with relative paths; Android/iOS/wasm are no-ops —
 * SAF pickers are the import path there). `@Composable` so actuals can
 * `remember` a stable target instead of recreating it per recomposition.
 */
@Composable
expect fun Modifier.vaultDragDropImport(onDrop: (List<VaultInputSource>) -> Unit): Modifier