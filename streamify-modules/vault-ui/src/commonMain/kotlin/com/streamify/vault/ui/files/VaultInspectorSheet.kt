package com.streamify.vault.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.util.formatVaultUiBytes
import com.streamify.vault.ui.util.formatVaultUiDate
import com.streamify.vault.ui.util.vaultCategoryLabel

/**
 * Single-item inspector (phase 2.8): details + actions mirroring the shipped UI's
 * gating — media plays only from the offline copy, preview only for
 * image/document (offline or ≤16 MiB), export for everything non-trashed.
 * Media playback/preview themselves stay in composeApp (host callbacks).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultInspectorSheet(
    item: VaultUiItem,
    onDismiss: () -> Unit,
    onPlay: () -> Unit = {},
    onOpenPreview: () -> Unit = {},
    onDownloadOffline: () -> Unit = {},
    onEvictOffline: () -> Unit = {},
    onExport: () -> Unit = {},
    onMove: () -> Unit = {},
    onRename: () -> Unit = {},
    onTrash: () -> Unit = {},
    onRestore: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = VaultDimens.lg, vertical = VaultDimens.md),
            verticalArrangement = Arrangement.spacedBy(VaultDimens.xs),
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(VaultDimens.sm))
            InspectorDetailRow(label = "Type", value = vaultCategoryLabel(item.category))
            if (!item.isFolder) {
                InspectorDetailRow(label = "Size", value = formatVaultUiBytes(item.sizeBytes))
                InspectorDetailRow(label = "Format", value = item.mimeType)
            }
            InspectorDetailRow(label = "Created", value = formatVaultUiDate(item.createdAtEpochMs))
            InspectorDetailRow(label = "Modified", value = formatVaultUiDate(item.updatedAtEpochMs))
            if (!item.isFolder) {
                InspectorDetailRow(
                    label = "Offline",
                    value = if (item.isOfflineCached) "Available offline" else "Cloud only",
                )
            }
            Spacer(Modifier.height(VaultDimens.md))

            if (item.isTrashed) {
                Button(onClick = onRestore, modifier = Modifier.fillMaxWidth()) {
                    Text(text = "Restore")
                }
            } else {
                val isMedia =
                    item.category == MediaCategory.AUDIO || item.category == MediaCategory.VIDEO
                val previewable =
                    (item.category == MediaCategory.IMAGE || item.category == MediaCategory.DOCUMENT) &&
                        (item.isOfflineCached || item.sizeBytes <= INLINE_PREVIEW_MAX_BYTES)
                when {
                    isMedia && item.isOfflineCached -> {
                        Button(onClick = onPlay, modifier = Modifier.fillMaxWidth()) {
                            Text(text = "Play in Streamify")
                        }
                        Text(
                            text = "Private playback — secure vault quarantine",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    isMedia -> {
                        Button(onClick = onDownloadOffline, modifier = Modifier.fillMaxWidth()) {
                            Text(text = "Download to Play")
                        }
                    }
                    previewable -> {
                        Button(onClick = onOpenPreview, modifier = Modifier.fillMaxWidth()) {
                            Text(text = "Open Inline Preview")
                        }
                    }
                }
                // Folders cannot download/export as files — offering those
                // actions only produced guaranteed engine failures.
                if (!item.isFolder && item.isOfflineCached) {
                    OutlinedButton(onClick = onEvictOffline, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "Remove Offline Download")
                    }
                } else if (!item.isFolder && !isMedia) {
                    OutlinedButton(onClick = onDownloadOffline, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "Download Offline")
                    }
                }
                if (!item.isFolder) {
                    OutlinedButton(onClick = onExport, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "Save a copy outside Streamify")
                    }
                }
                TextButton(onClick = onMove, modifier = Modifier.fillMaxWidth()) {
                    Text(text = "Move")
                }
                TextButton(onClick = onRename, modifier = Modifier.fillMaxWidth()) {
                    Text(text = "Rename")
                }
                TextButton(onClick = onTrash, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Move to Trash",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(VaultDimens.lg))
        }
    }
}

@Composable
private fun InspectorDetailRow(
    label: String,
    value: String,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val INLINE_PREVIEW_MAX_BYTES = 16L * 1024L * 1024L