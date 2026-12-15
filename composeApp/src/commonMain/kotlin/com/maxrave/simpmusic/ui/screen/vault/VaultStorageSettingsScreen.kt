package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.vault.VaultGateViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceViewModel
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultUnlockState
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultStorageSettingsScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    gateViewModel: VaultGateViewModel = koinViewModel(),
    workspaceViewModel: VaultWorkspaceViewModel = koinViewModel(),
) {
    val policy by gateViewModel.autoLockPolicy.collectAsStateWithLifecycle()
    val unlockState by gateViewModel.unlockState.collectAsStateWithLifecycle()
    val quota by workspaceViewModel.quotaSnapshot.collectAsStateWithLifecycle()
    val syncStatus by workspaceViewModel.syncStatus.collectAsStateWithLifecycle()
    val lastStatusMessage by workspaceViewModel.lastStatusMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val windowClass = LocalAppWindowSizeClass.current
    var showEmptyTrashConfirm by rememberSaveable { mutableStateOf(false) }

    // This screen owns a second WorkspaceVM instance (#642): collect its persistent status
    // here or Empty-Trash/sync toasts fired from this screen are never shown.
    LaunchedEffect(lastStatusMessage) {
        val msg = lastStatusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            workspaceViewModel.clearStatusMessage()
        }
    }

    LaunchedEffect(Unit) {
        gateViewModel.refresh()
        recordVaultScreenBreadcrumb("VaultStorageSettings", windowClass, unlockState)
    }

    LaunchedEffect(unlockState) {
        if (unlockState == VaultUnlockState.LOCKED || unlockState == VaultUnlockState.NOT_INITIALIZED) {
            navController.navigate(VaultGateDestination()) {
                launchSingleTop = true
                popUpTo<VaultStorageSettingsDestination> { inclusive = true }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Vault Storage & Security", style = typo().titleMedium) },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .padding(bottom = innerPadding.calculateBottomPadding()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                VaultSegmentedQuotaCard(quota = quota)

                VaultSyncStatusRow(
                    syncStatus = syncStatus,
                    onRetry = workspaceViewModel::triggerSync,
                    modifier = Modifier.fillMaxWidth(),
                )

                val quotaData = quota
                if (quotaData != null) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Storage Breakdown",
                                style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            MediaCategory.entries.forEach { category ->
                                val bytes = quotaData.activeByCategoryBytes[category] ?: 0L
                                StorageBreakdownRow(categoryDisplayName(category), formatVaultBytes(bytes))
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            StorageBreakdownRow("In-Flight Uploads", formatVaultBytes(quotaData.inFlightBytes))
                            StorageBreakdownRow("Trash", formatVaultBytes(quotaData.trashedBytes))
                            StorageBreakdownRow("Cached Offline (This Device)", formatVaultBytes(quotaData.offlineCachedBytes))
                            StorageBreakdownRow("Available Free", formatVaultBytes(quotaData.freeBytes))
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Background Auto-Lock Policy",
                            style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = "Zeroes in-memory keys, wipes inline previews, and stops private playback when backgrounded.",
                            style = typo().bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        VaultAutoLockPolicy.entries.forEach { option ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { gateViewModel.setAutoLockPolicy(option) }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = policy == option,
                                    onClick = { gateViewModel.setAutoLockPolicy(option) },
                                )
                                Column {
                                    Text(autoLockTitle(option), style = typo().bodyMedium)
                                    Text(
                                        autoLockSubtitle(option),
                                        style = typo().labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = workspaceViewModel::triggerSync,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Sync Now")
                    }
                    OutlinedButton(
                        onClick = gateViewModel::lockVault,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Lock Vault")
                    }
                }

                if ((quota?.trashedBytes ?: 0L) > 0L) {
                    Button(
                        onClick = { showEmptyTrashConfirm = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Empty Trash (${formatVaultBytes(quota?.trashedBytes ?: 0L)})")
                    }
                }
            }
        }
    }

    if (showEmptyTrashConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyTrashConfirm = false },
            title = { Text("Empty Trash Permanently?") },
            text = {
                Text(
                    "All trashed files and folders will be cryptographically erased by destroying their wrapped DEKs and purging local offline copies.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEmptyTrashConfirm = false
                        workspaceViewModel.emptyTrash()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Empty Trash")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun StorageBreakdownRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = typo().bodySmall.copy(fontWeight = FontWeight.Medium))
    }
}

private fun autoLockTitle(policy: VaultAutoLockPolicy): String =
    when (policy) {
        VaultAutoLockPolicy.IMMEDIATE -> "Immediate on background"
        VaultAutoLockPolicy.FIVE_MINUTES -> "After 5 minutes (Default)"
        VaultAutoLockPolicy.FIFTEEN_MINUTES -> "After 15 minutes"
        VaultAutoLockPolicy.UNTIL_APP_EXIT -> "Until app exit"
    }

private fun autoLockSubtitle(policy: VaultAutoLockPolicy): String =
    when (policy) {
        VaultAutoLockPolicy.IMMEDIATE -> "Locks as soon as Streamify leaves the screen"
        VaultAutoLockPolicy.FIVE_MINUTES -> "Balances convenience with zero-knowledge protection"
        VaultAutoLockPolicy.FIFTEEN_MINUTES -> "Extended grace period for background transfers"
        VaultAutoLockPolicy.UNTIL_APP_EXIT -> "Stays unlocked until manually locked or process exits"
    }