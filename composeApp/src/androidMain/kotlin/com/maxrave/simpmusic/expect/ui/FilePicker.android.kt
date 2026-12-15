package com.maxrave.simpmusic.expect.ui

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.streamify.vault.api.VaultInputSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
actual fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            onResultUri(uri?.toString())
        }
    return object : FilePickerLauncher {
        override fun launch() {
            // Any type: a converted playlist .json arrives with whatever MIME its source assigned it.
            launcher.launch(arrayOf("*/*"))
        }
    }
}

@Composable
actual fun rememberVaultSourcePicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) {
                currentOnResult(emptyList())
                return@rememberLauncherForActivityResult
            }
            val resolver = context.contentResolver
            val sources =
                uris.map { uri ->
                    var displayName: String? = null
                    var sizeBytes: Long? = null
                    runCatching {
                        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                            }
                        }
                    }
                    VaultInputSource(
                        platformHandle = uri.toString(),
                        displayName = displayName,
                        mimeType = runCatching { resolver.getType(uri) }.getOrNull(),
                        sizeBytes = sizeBytes,
                    )
                }
            currentOnResult(sources)
        }
    return remember(launcher) {
        object : FilePickerLauncher {
            override fun launch() {
                launcher.launch(arrayOf("*/*"))
            }
        }
    }
}

@Composable
actual fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
            // Always call back (null on cancel): queue-driven callers (the vault
            // export queue) deadlock if a cancelled save never clears their head.
            onResultUri(uri?.toString())
        }
    return object : FilePickerLauncher {
        override fun launch() {
            launcher.launch(fileName)
        }
    }
}

@Composable
actual fun rememberVaultFolderPicker(onResult: (List<VaultInputSource>) -> Unit): FilePickerLauncher {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) {
                currentOnResult(emptyList())
                return@rememberLauncherForActivityResult
            }
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            scope.launch {
                val sources =
                    withContext(Dispatchers.IO) {
                        collectTreeUploadSources(context.contentResolver, treeUri)
                    }
                currentOnResult(sources)
            }
        }
    return remember(launcher) {
        object : FilePickerLauncher {
            override fun launch() {
                launcher.launch(null)
            }
        }
    }
}

private const val MAX_FOLDER_UPLOAD_FILES = 10_000
private const val MAX_FOLDER_UPLOAD_DEPTH = 16

/** Recursive SAF tree walk producing one source per file, relativePath from the picked root. */
private fun collectTreeUploadSources(
    resolver: ContentResolver,
    treeUri: Uri,
): List<VaultInputSource> {
    val out = mutableListOf<VaultInputSource>()
    collectTreeLevel(resolver, treeUri, DocumentsContract.getTreeDocumentId(treeUri), "", 0, out)
    return out
}

private fun collectTreeLevel(
    resolver: ContentResolver,
    treeUri: Uri,
    parentDocumentId: String,
    prefix: String,
    depth: Int,
    out: MutableList<VaultInputSource>,
) {
    if (depth > MAX_FOLDER_UPLOAD_DEPTH) return
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
    val projection =
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    val cursor =
        runCatching { resolver.query(childrenUri, projection, null, null, null) }.getOrNull() ?: return
    cursor.use {
        while (it.moveToNext() && out.size < MAX_FOLDER_UPLOAD_FILES) {
            val docId = it.getString(0) ?: continue
            val name = it.getString(1)?.takeIf { n -> n.isNotBlank() } ?: continue
            val mime = it.getString(2)
            val size = if (it.isNull(3)) null else it.getLong(3)
            val modified = if (it.isNull(4)) null else it.getLong(4)
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                collectTreeLevel(resolver, treeUri, docId, prefix + name + "/", depth + 1, out)
            } else {
                out +=
                    VaultInputSource(
                        platformHandle = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString(),
                        displayName = name,
                        mimeType = mime,
                        sizeBytes = size?.takeIf { s -> s >= 0L },
                        lastModifiedMs = modified?.takeIf { m -> m > 0L },
                        relativePath = prefix + name,
                    )
            }
        }
    }
}