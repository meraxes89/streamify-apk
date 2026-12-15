package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.streamify.vault.api.VaultInputSource
import java.awt.KeyboardFocusManager
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File

@Composable
actual fun VaultDropTargetEffect(onDropSources: (List<VaultInputSource>) -> Unit) {
    val currentOnDrop by rememberUpdatedState(onDropSources)
    DisposableEffect(Unit) {
        val window = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        val previousDropTarget = window?.dropTarget
        if (window != null) {
            window.dropTarget =
                DropTarget(
                    window,
                    DnDConstants.ACTION_COPY,
                    object : DropTargetAdapter() {
                        @Suppress("UNCHECKED_CAST")
                        override fun drop(dtde: DropTargetDropEvent) {
                            runCatching {
                                dtde.acceptDrop(DnDConstants.ACTION_COPY)
                                val files =
                                    dtde.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                        ?: emptyList()
                                val validFiles = files.filter { (it.isFile || it.isDirectory) && it.canRead() }
                                if (validFiles.isNotEmpty()) {
                                    val sources = mutableListOf<VaultInputSource>()
                                    for (file in validFiles) {
                                        if (file.isDirectory) {
                                            sources += expandDirectoryToVaultSources(file)
                                        } else {
                                            sources +=
                                                VaultInputSource(
                                                    platformHandle = file.absolutePath,
                                                    displayName = file.name,
                                                    mimeType = probeContentType(file),
                                                    sizeBytes = file.length(),
                                                    lastModifiedMs = file.lastModified(),
                                                )
                                        }
                                    }
                                    if (sources.isNotEmpty()) {
                                        currentOnDrop(sources)
                                    }
                                }
                                dtde.dropComplete(true)
                            }.onFailure {
                                runCatching { dtde.dropComplete(false) }
                            }
                        }
                    },
                    true,
                )
        }
        onDispose {
            if (window != null) {
                window.dropTarget = previousDropTarget
            }
        }
    }
}