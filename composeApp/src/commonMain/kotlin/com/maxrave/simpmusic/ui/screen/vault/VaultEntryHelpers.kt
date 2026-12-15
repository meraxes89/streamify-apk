package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.maxrave.simpmusic.di.VaultDiagnosticBreadcrumbs
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.vault.api.VaultUnlockState

@Composable
internal fun VaultLibraryEntryCard(
    unlockState: VaultUnlockState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = SimpIcons.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Streamify Vault",
                    style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        when (unlockState) {
                            VaultUnlockState.UNLOCKED -> "Zero-knowledge drive unlocked"
                            VaultUnlockState.NOT_INITIALIZED -> "Set up private encrypted drive"
                            else -> "Locked · Tap to unlock"
                        },
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = SimpIcons.ArrowForwardIos,
                contentDescription = "Open Vault",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal fun navigateToVaultEntry(
    navController: NavController,
    unlockState: VaultUnlockState,
    targetFolderId: String? = null,
) {
    if (unlockState == VaultUnlockState.UNLOCKED) {
        navController.navigate(VaultWorkspaceDestination(folderId = targetFolderId))
    } else {
        navController.navigate(VaultGateDestination(targetFolderId = targetFolderId))
    }
}

internal fun recordVaultScreenBreadcrumb(
    screenRoute: String,
    windowSizeClass: AppWindowSizeClass,
    unlockState: VaultUnlockState,
    activeUploadCount: Int = 0,
    activeDownloadCount: Int = 0,
    hydratedThumbBatchSize: Int = 0,
    previewLeaseActive: Boolean = false,
) {
    VaultDiagnosticBreadcrumbs.record(
        VaultDiagnosticBreadcrumbs.Entry(
            screenRoute = screenRoute,
            windowSizeClass = windowSizeClass.name,
            vaultLockState = unlockState.name,
            activeUploadCount = activeUploadCount,
            activeDownloadCount = activeDownloadCount,
            hydratedThumbBatchSize = hydratedThumbBatchSize,
            previewLeaseActive = previewLeaseActive,
            telemetryQuarantineAsserted = true,
        ),
    )
}