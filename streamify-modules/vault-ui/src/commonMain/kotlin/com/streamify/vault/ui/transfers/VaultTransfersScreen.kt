package com.streamify.vault.ui.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.model.VaultUiTransferStatus
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.util.formatVaultUiBytes

/**
 * Transfers list (phase 2.7): active/completed upload+download rows with
 * pause/resume/cancel wired through the VM to the engine transfer manager.
 * Stateless — state and callbacks come from the host.
 */
@Composable
fun VaultTransfersScreen(
    transfers: List<VaultUiTransfer>,
    onBack: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = VaultDimens.lg, vertical = VaultDimens.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.semantics { contentDescription = "Back" },
                ) {
                    Text(text = "‹")
                }
                Text(
                    text = "Transfers",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        if (transfers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "No transfers yet",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Spacer(Modifier.height(VaultDimens.xs))
                    Text(
                        text = "Uploads and downloads will show up here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(VaultDimens.lg),
                verticalArrangement = Arrangement.spacedBy(VaultDimens.md),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(transfers, key = { it.transferId }) { transfer ->
                    VaultTransferRow(
                        transfer = transfer,
                        onPause = { onPause(transfer.transferId) },
                        onResume = { onResume(transfer.transferId) },
                        onCancel = { onCancel(transfer.transferId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultTransferRow(
    transfer: VaultUiTransfer,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val fraction =
        if (transfer.totalBytes > 0L) {
            (transfer.bytesTransferred.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(VaultDimens.md),
            verticalArrangement = Arrangement.spacedBy(VaultDimens.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (transfer.isUpload) "↑" else "↓",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = transfer.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = VaultDimens.sm),
                )
                Text(
                    text = transferStatusLabel(transfer.status),
                    style = MaterialTheme.typography.labelMedium,
                    color =
                        if (transfer.status == VaultUiTransferStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${formatVaultUiBytes(transfer.bytesTransferred)} of ${formatVaultUiBytes(transfer.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                when (transfer.status) {
                    VaultUiTransferStatus.RUNNING -> {
                        TextButton(onClick = onPause) { Text(text = "Pause") }
                        TextButton(onClick = onCancel) { Text(text = "Cancel") }
                    }
                    VaultUiTransferStatus.PAUSED,
                    VaultUiTransferStatus.QUEUED,
                    -> {
                        TextButton(onClick = onResume) { Text(text = "Resume") }
                        TextButton(onClick = onCancel) { Text(text = "Cancel") }
                    }
                    VaultUiTransferStatus.FAILED -> {
                        TextButton(onClick = onResume) { Text(text = "Retry") }
                        TextButton(onClick = onCancel) { Text(text = "Dismiss") }
                    }
                    VaultUiTransferStatus.COMPLETED,
                    VaultUiTransferStatus.CANCELLED,
                    -> {
                        Unit
                    }
                }
            }
            if (transfer.errorMessage != null) {
                Text(
                    text = transfer.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun transferStatusLabel(status: VaultUiTransferStatus): String =
    when (status) {
        VaultUiTransferStatus.QUEUED -> "Queued"
        VaultUiTransferStatus.RUNNING -> "Uploading"
        VaultUiTransferStatus.PAUSED -> "Paused"
        VaultUiTransferStatus.COMPLETED -> "Completed"
        VaultUiTransferStatus.FAILED -> "Failed"
        VaultUiTransferStatus.CANCELLED -> "Cancelled"
    }