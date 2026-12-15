package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

interface DeviceCredentialLauncher {
    fun launch(
        title: String,
        subtitle: String,
    )
}

/**
 * Prompts the user for OS biometric / device PIN / credential authentication before
 * unwrapping the cached Vault UMK via `VaultApi.unlockWithDeviceCredential()`.
 */
@Composable
expect fun rememberDeviceCredentialPrompt(
    onAuthenticated: () -> Unit,
    onError: (String) -> Unit,
): DeviceCredentialLauncher