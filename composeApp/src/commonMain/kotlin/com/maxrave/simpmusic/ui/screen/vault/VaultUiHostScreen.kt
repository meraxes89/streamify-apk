package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.streamify.vault.ui.VaultUiHost
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.fake.FakeVaultUiRepository

/**
 * Flag-gated host for the RFC-008 TeleDrive-based vault UI (phase 1 skeleton).
 * Owns the plain-class ViewModel's lifecycle (constructed here, cleared on dispose);
 * phase 2 replaces the fake repository with the VaultApi adapter via Koin.
 */
@Composable
fun VaultUiHostScreen(modifier: Modifier = Modifier) {
    val viewModel = remember { VaultUiViewModel(FakeVaultUiRepository()) }
    DisposableEffect(viewModel) {
        onDispose { viewModel.onCleared() }
    }
    VaultUiHost(
        viewModel = viewModel,
        modifier = modifier,
    )
}