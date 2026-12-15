package com.maxrave.simpmusic.expect.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberDeviceCredentialPrompt(
    onAuthenticated: () -> Unit,
    onError: (String) -> Unit,
): DeviceCredentialLauncher {
    val context = LocalContext.current
    val currentOnAuth by rememberUpdatedState(onAuthenticated)
    val currentOnError by rememberUpdatedState(onError)

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                currentOnAuth()
            } else {
                currentOnError("Authentication cancelled")
            }
        }

    return remember(context, launcher) {
        object : DeviceCredentialLauncher {
            @Suppress("DEPRECATION")
            override fun launch(
                title: String,
                subtitle: String,
            ) {
                val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (keyguard == null || !keyguard.isDeviceSecure) {
                    currentOnAuth()
                    return
                }
                val intent = keyguard.createConfirmDeviceCredentialIntent(title, subtitle)
                if (intent == null) {
                    currentOnAuth()
                } else {
                    launcher.launch(intent)
                }
            }
        }
    }
}