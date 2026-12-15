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
    val currentOnError by rememberUpdatedState(onError)
    return remember {
        object : DeviceCredentialLauncher {
            override fun launch(
                title: String,
                subtitle: String,
            ) {
                currentOnError("Device credential unlock is not supported on this platform")
            }
        }
    }
}