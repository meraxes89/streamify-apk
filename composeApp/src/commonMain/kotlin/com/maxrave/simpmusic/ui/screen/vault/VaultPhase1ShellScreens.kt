package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.viewModel.vault.VaultGateViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultPreviewViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceViewModel
import com.streamify.vault.api.VaultUnlockState
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultGateScreen(
    navController: NavController,
    targetFolderId: String? = null,
    viewModel: VaultGateViewModel = koinViewModel(),
) {
    val unlockState by viewModel.unlockState.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current

    LaunchedEffect(Unit) {
        viewModel.refresh()
        recordVaultScreenBreadcrumb("VaultGate", windowClass, unlockState)
    }

    LaunchedEffect(unlockState) {
        if (unlockState == VaultUnlockState.UNLOCKED) {
            navController.navigate(VaultWorkspaceDestination(folderId = targetFolderId)) {
                popUpTo(navController.currentDestination?.id ?: return@navigate) { inclusive = true }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Streamify Vault") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text =
                    if (unlockState == VaultUnlockState.UNSUPPORTED) {
                        "Vault V3 is not available on this platform yet."
                    } else {
                        "Vault Gate (${unlockState.name}) — Phase 2 UI pending"
                    },
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultWorkspaceScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    initialFolderId: String? = null,
    viewModel: VaultWorkspaceViewModel = koinViewModel(),
) {
    val unlockState by viewModel.unlockState.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current

    LaunchedEffect(initialFolderId) {
        if (initialFolderId != null) {
            viewModel.navigateToBreadcrumb(initialFolderId)
        }
        recordVaultScreenBreadcrumb("VaultWorkspace", windowClass, unlockState)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Streamify Vault") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(innerPadding)
                    .padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Vault Workspace (${items.size} items) — Phase 3 UI pending",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultPreviewScreen(
    navController: NavController,
    fileId: String,
    viewModel: VaultPreviewViewModel = koinViewModel(),
) {
    val previewHandle by viewModel.previewHandle.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current

    LaunchedEffect(fileId) {
        viewModel.openPreview(fileId)
        recordVaultScreenBreadcrumb("VaultPreview", windowClass, VaultUnlockState.UNLOCKED, previewLeaseActive = true)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Inline Preview") },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            viewModel.closePreview(fileId)
                            navController.popBackStack()
                        },
                    ) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Close preview")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = previewHandle?.mimeType ?: "Loading preview...",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultStorageSettingsScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    gateViewModel: VaultGateViewModel = koinViewModel(),
) {
    val policy by gateViewModel.autoLockPolicy.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current

    LaunchedEffect(Unit) {
        gateViewModel.refresh()
        recordVaultScreenBreadcrumb("VaultStorageSettings", windowClass, gateViewModel.unlockState.value)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Vault Storage & Security") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).padding(innerPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Auto-lock policy: ${policy.name} — Phase 4 UI pending",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}