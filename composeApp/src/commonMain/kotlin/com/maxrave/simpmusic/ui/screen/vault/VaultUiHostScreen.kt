package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.maxrave.simpmusic.di.VaultUiRepositoryAdapter
import com.streamify.vault.api.VaultApi
import com.streamify.vault.ui.VaultUiHost
import com.streamify.vault.ui.VaultUiViewModel
import org.koin.compose.koinInject

/**
 * Flag-gated host for the RFC-008 TeleDrive-based vault UI. Owns the plain-class
 * ViewModel's lifecycle (constructed here over the real VaultApi adapter, cleared
 * on dispose). Replaces the phase-1 fake repository (phase 2.1).
 */
@Composable
fun VaultUiHostScreen(modifier: Modifier = Modifier) {
    val vaultApi: VaultApi = koinInject()
    val viewModel =
        remember(vaultApi) {
            VaultUiViewModel(VaultUiRepositoryAdapter(vaultApi))
        }
    DisposableEffect(viewModel) {
        onDispose { viewModel.onCleared() }
    }
    VaultUiHost(
        viewModel = viewModel,
        modifier = modifier,
    )
}