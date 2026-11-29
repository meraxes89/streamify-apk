package com.maxrave.simpmusic.expect.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.ThermalStatus

/**
 * Android actual of [BindSovereignGraphicsEnvironment]:
 *  - Isolates `PowerManager.OnThermalStatusChangedListener` (API 29+) behind
 *    [Android29ThermalBridge] (`@RequiresApi(29)`) and explicit `SDK_INT >= 29`,
 *    keeping API 26–28 / Vivo 1712 (API 27) processes free of any unlinked symbols.
 *  - Observes `PowerManager.isPowerSaveMode` + `ACTION_POWER_SAVE_MODE_CHANGED`
 *    and `DisplayManager` refresh rate changes while [enabled] is `true`.
 *  - Registers nothing when [enabled] is `false`.
 */
@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    val appContext = LocalContext.current.applicationContext

    DisposableEffect(appContext) {
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val mainHandler = Handler(Looper.getMainLooper())

        fun syncDisplayRate() {
            val hz = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.toDouble()
            if (hz != null) {
                SovereignGraphicsRuntime.reportDisplayRefreshRate(hz)
            }
        }

        // Sync initial Low Power Mode & display cadence immediately on opt-in.
        runCatching {
            if (powerManager != null) {
                SovereignGraphicsRuntime.reportLowPowerMode(powerManager.isPowerSaveMode)
            }
            syncDisplayRate()
        }

        val powerSaveReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val pm = powerManager ?: return
                runCatching { SovereignGraphicsRuntime.reportLowPowerMode(pm.isPowerSaveMode) }
            }
        }
        val powerSaveFilter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                powerSaveReceiver,
                powerSaveFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    runCatching { syncDisplayRate() }
                }
            }
        }
        runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }

        val thermalCleanup: (() -> Unit)? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
                Android29ThermalBridge.attach(appContext, powerManager)
            } else {
                null
            }

        onDispose {
            runCatching { appContext.unregisterReceiver(powerSaveReceiver) }
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            runCatching { thermalCleanup?.invoke() }
        }
    }
}

@RequiresApi(29)
private object Android29ThermalBridge {

    fun attach(context: Context, powerManager: PowerManager): () -> Unit {
        SovereignGraphicsRuntime.reportThermalStatus(mapPowerManagerThermal(powerManager.currentThermalStatus))
        val listener = PowerManager.OnThermalStatusChangedListener { rawStatus ->
            SovereignGraphicsRuntime.reportThermalStatus(mapPowerManagerThermal(rawStatus))
        }
        runCatching {
            powerManager.addThermalStatusListener(ContextCompat.getMainExecutor(context), listener)
        }
        return {
            runCatching { powerManager.removeThermalStatusListener(listener) }
        }
    }

    fun mapPowerManagerThermal(raw: Int): ThermalStatus =
        when (raw) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalStatus.NOMINAL
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalStatus.LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalStatus.MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalStatus.SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL -> ThermalStatus.CRITICAL
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN,
            -> ThermalStatus.EMERGENCY
            else -> ThermalStatus.NOMINAL
        }
}
