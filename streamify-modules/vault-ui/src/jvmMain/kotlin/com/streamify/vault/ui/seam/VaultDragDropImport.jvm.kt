package com.streamify.vault.ui.seam

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import com.streamify.vault.api.VaultInputSource
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.net.URLConnection
import java.nio.file.Files

private const val MAX_DROPPED_FILES = 10_000

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun Modifier.vaultDragDropImport(onDrop: (List<VaultInputSource>) -> Unit): Modifier {
    val currentOnDrop = rememberUpdatedState(onDrop)
    val target =
        remember {
            object : DragAndDropTarget {
                override fun onDrop(event: DragAndDropEvent): Boolean {
                    val sources = draggedFiles(event).flatMap { expandDropped(it) }
                    if (sources.isEmpty()) return false
                    currentOnDrop.value(sources)
                    return true
                }
            }
        }
    return dragAndDropTarget(
        shouldStartDragAndDrop = { event ->
            event.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
        },
        target = target,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
private fun draggedFiles(event: DragAndDropEvent): List<File> =
    runCatching {
        val transferable = event.awtTransferable
        if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
            return emptyList()
        }
        @Suppress("UNCHECKED_CAST")
        transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File>
    }.getOrNull().orEmpty()

/**
 * Expands one dropped file/directory into vault sources. Directories walk
 * recursively (dot-directories skipped, root always entered) with paths
 * relative to the dropped root, mirroring the SAF/desktop folder pickers;
 * the 10k cap bounds accidental mass-drops.
 */
private fun expandDropped(root: File): List<VaultInputSource> {
    if (root.isFile) {
        return listOf(
            VaultInputSource(
                platformHandle = root.absolutePath,
                displayName = root.name,
                mimeType = probeContentType(root),
                sizeBytes = root.length(),
                lastModifiedMs = root.lastModified(),
            ),
        )
    }
    if (!root.isDirectory) return emptyList()
    val out = mutableListOf<VaultInputSource>()
    root
        .walkTopDown()
        .onEnter { dir -> dir == root || !dir.name.startsWith(".") }
        .forEach { file ->
            if (out.size >= MAX_DROPPED_FILES) return@forEach
            if (file.isFile) {
                val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                out +=
                    VaultInputSource(
                        platformHandle = file.absolutePath,
                        displayName = file.name,
                        mimeType = probeContentType(file),
                        sizeBytes = file.length(),
                        lastModifiedMs = file.lastModified(),
                        relativePath = relative,
                    )
            }
        }
    return out
}

private fun probeContentType(file: File): String? =
    runCatching {
        Files.probeContentType(file.toPath()) ?: URLConnection.guessContentTypeFromName(file.name)
    }.getOrNull()