package com.streamify.vault.ui.seam

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
actual fun Modifier.vaultDragDropImport(onFiles: (List<String>) -> Unit): Modifier =
    dragAndDropTarget(
        shouldStartDragAndDrop = { event ->
            event.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
        },
        target =
            object : DragAndDropTarget {
                override fun onDrop(event: DragAndDropEvent): Boolean {
                    val paths =
                        draggedFiles(event)
                            .filter { it.isFile || it.isDirectory }
                            .map { it.absolutePath }
                    if (paths.isEmpty()) return false
                    onFiles(paths)
                    return true
                }
            },
    )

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