package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

@Composable
actual fun rememberDeviceCredentialPrompt(
    onAuthenticated: () -> Unit,
    onError: (String) -> Unit,
): DeviceCredentialLauncher {
    val currentOnAuth by rememberUpdatedState(onAuthenticated)
    return remember {
        object : DeviceCredentialLauncher {
            override fun launch(
                title: String,
                subtitle: String,
            ) {
                currentOnAuth()
            }
        }
    }
}