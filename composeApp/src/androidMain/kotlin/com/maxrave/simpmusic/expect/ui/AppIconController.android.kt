package com.maxrave.simpmusic.expect.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

private const val MANIFEST_NAMESPACE = "com.maxrave.simpmusic"

actual object AppIconController {
    actual val isSupported: Boolean = true

    private fun componentFor(
        context: Context,
        alias: String,
    ): ComponentName = ComponentName(context.packageName, "$MANIFEST_NAMESPACE.$alias")

    actual fun current(platformContext: Any?): AppIconVariant {
        val context = platformContext as? Context ?: return AppIconVariant.Default
        val pm = context.packageManager
        return AppIconVariant.entries.firstOrNull { variant ->
            pm.getComponentEnabledSetting(componentFor(context, variant.alias)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: AppIconVariant.Default
    }

    actual fun apply(
        platformContext: Any?,
        variant: AppIconVariant,
    ) {
        val context = platformContext as? Context ?: return
        val pm = context.packageManager
        planAppIconUpdates(variant).forEach { update ->
            val state =
                if (update.enable) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            pm.setComponentEnabledSetting(
                componentFor(context, update.alias),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
