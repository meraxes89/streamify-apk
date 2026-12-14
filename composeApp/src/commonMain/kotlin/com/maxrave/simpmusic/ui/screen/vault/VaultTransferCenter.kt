package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.maxrave.simpmusic.expect.ui.isTier4SoftwareRasterizer
import com.maxrave.simpmusic.extension.ultraThinBarStyle
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Download
import com.maxrave.simpmusic.ui.icon.Downloading
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Replay
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.TransferStatus
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur

internal data class VaultTransferSummary(
    val activeCount: Int,
    val failedCount: Int,
    val overallProgress: Float,
    val headline: String,
)

internal fun summarizeTransfers(transfers: List<TransferState>): VaultTransferSummary? {
    if (transfers.isEmpty()) return null
    val active =
        transfers.filter {
            it.status == TransferStatus.RUNNING ||
                it.status == TransferStatus.QUEUED ||
                it.status == TransferStatus.PAUSED
        }
    val failed = transfers.count { it.status == TransferStatus.FAILED }
    if (active.isEmpty() && failed == 0) return null

    val totalBytes = active.sumOf { it.totalBytes }.coerceAtLeast(1L)
    val doneBytes = active.sumOf { it.bytesTransferred }.coerceAtLeast(0L)
    val progress = if (active.isEmpty()) 0f else (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    val running = active.firstOrNull { it.status == TransferStatus.RUNNING }
    val headline =
        when {
            running != null && running.totalChunks > 1 -> {
                "${if (running.direction == TransferDirection.UPLOAD) "Uploading" else "Downloading"} · Chunk ${running.completedChunks}/${running.totalChunks}"
            }
            running != null -> {
                "${if (running.direction == TransferDirection.UPLOAD) "Uploading" else "Downloading"} ${active.size} item(s)"
            }
            active.isNotEmpty() -> {
                "${active.size} transfer(s) queued/paused"
            }
            else -> {
                "$failed transfer(s) failed"
            }
        }
    return VaultTransferSummary(
        activeCount = active.size,
        failedCount = failed,
        overallProgress = progress,
        headline = headline,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun VaultFloatingTransferPill(
    hazeState: HazeState,
    transfers: List<TransferState>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = remember(transfers) { summarizeTransfers(transfers) } ?: return
    val glassFlag by VaultUiFeatureFlags.vaultGlassChromeEnabled.collectAsStateWithLifecycle()
    val useGlass = glassFlag && LocalLiquidGlassEnabled.current && !isTier4SoftwareRasterizer()

    val pillShape = RoundedCornerShape(24.dp)
    Surface(
        modifier =
            modifier
                .clip(pillShape)
                .then(
                    if (useGlass) {
                        Modifier.hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle())
                    } else {
                        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    },
                ).clickable(onClick = onClick),
        shape = pillShape,
        color = if (useGlass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = if (useGlass) 0.dp else 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = SimpIcons.Downloading,
                contentDescription = "Transfers",
                tint =
                    if (summary.failedCount > 0 &&
                        summary.activeCount == 0
                    ) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = summary.headline,
                    style = typo().labelLarge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.activeCount > 0) {
                    LinearWavyProgressIndicator(
                        progress = { summary.overallProgress },
                        modifier = Modifier.height(6.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun VaultTransferListContent(
    transfers: List<TransferState>,
    onClose: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Transfer Queue (${transfers.size})",
                style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose) {
                Icon(SimpIcons.Close, contentDescription = "Close transfers")
            }
        }

        if (transfers.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No recent uploads or downloads",
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(transfers, key = { it.transferId }) { state ->
                    VaultTransferCard(
                        state = state,
                        onPause = { onPause(state.transferId) },
                        onResume = { onResume(state.transferId) },
                        onCancel = { onCancel(state.transferId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultTransferCard(
    state: TransferState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val progress =
        if (state.totalBytes > 0L) {
            (state.bytesTransferred.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            if (state.status == TransferStatus.COMPLETED) 1f else 0f
        }
    val modeLabel =
        if (state.direction == TransferDirection.UPLOAD && state.totalBytes < 4_194_304L) {
            "Packfile Arena"
        } else {
            "Chunk ${state.completedChunks}/${state.totalChunks.coerceAtLeast(1)}"
        }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector =
                        if (state.direction == TransferDirection.DOWNLOAD) SimpIcons.Download else SimpIcons.Downloading,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = state.fileName,
                    style = typo().bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = state.status.name,
                    style = typo().labelSmall,
                    color =
                        if (state.status == TransferStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color =
                    if (state.status == TransferStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${formatVaultBytes(state.bytesTransferred)} / ${formatVaultBytes(state.totalBytes)} · $modeLabel",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                when (state.status) {
                    TransferStatus.RUNNING, TransferStatus.QUEUED -> {
                        IconButton(onClick = onPause, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.Pause, contentDescription = "Pause transfer", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.Close, contentDescription = "Cancel transfer", modifier = Modifier.size(16.dp))
                        }
                    }
                    TransferStatus.PAUSED -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.PlayArrow, contentDescription = "Resume transfer", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.Close, contentDescription = "Cancel transfer", modifier = Modifier.size(16.dp))
                        }
                    }
                    TransferStatus.FAILED -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.Replay, contentDescription = "Retry transfer", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
                            Icon(SimpIcons.Close, contentDescription = "Cancel transfer", modifier = Modifier.size(16.dp))
                        }
                    }
                    TransferStatus.COMPLETED, TransferStatus.CANCELLED -> {
                        Spacer(Modifier.size(1.dp))
                    }
                }
            }

            state.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}