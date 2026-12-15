package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import com.streamify.vault.api.VaultInputSource

/**
 * Registers a platform file drop listener while the Vault workspace is active
 * (AWT `DropTarget` on Desktop JVM; no-op on mobile/web).
 */
@Composable
expect fun VaultDropTargetEffect(onDropSources: (List<VaultInputSource>) -> Unit)