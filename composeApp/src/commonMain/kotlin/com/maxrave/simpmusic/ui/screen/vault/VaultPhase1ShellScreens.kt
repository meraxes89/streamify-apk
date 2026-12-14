package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.layout.Box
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.viewModel.vault.VaultGateViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultPreviewViewModel
import com.streamify.vault.api.VaultUnlockState
import org.koin.compose.viewmodel.koinViewModel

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