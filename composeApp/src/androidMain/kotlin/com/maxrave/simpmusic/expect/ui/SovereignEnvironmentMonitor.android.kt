package com.maxrave.simpmusic.expect.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.view.Choreographer
import android.view.Display
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.maxrave.simpmusic.extension.getActivityOrNull
import com.maxrave.simpmusic.ui.theme.buildPlatformFrameMetricsSample
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.telemetry.SovereignGpuLog

/**
 * Android actual of [BindSovereignGraphicsEnvironment]:
 *  - Isolates `PowerManager.OnThermalStatusChangedListener` (API 29+) behind
 *    [Android29ThermalBridge] (`@RequiresApi(29)`) and explicit `SDK_INT >= 29`,
 *    keeping API 26–28 / Vivo 1712 (API 27) processes free of any unlinked symbols.
 *  - Isolates `Window.OnFrameMetricsAvailableListener` (API 24+) behind
 *    [Android24FrameMetricsBridge] (plus `FrameMetrics.GPU_DURATION` behind
 *    [Android31GpuMetricReader] at API 31+) so the governor receives actual
 *    frame-delivery / GPU metrics instead of synchronous CPU draw duration.
 *  - Observes `PowerManager.isPowerSaveMode` + `ACTION_POWER_SAVE_MODE_CHANGED`
 *    and `DisplayManager` refresh rate changes while [enabled] is `true`.
 *  - Registers nothing when [enabled] is `false`.
 */
internal actual fun isSovereignPyramidSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual fun scheduleSovereignVsyncFlush(onVsync: () -> Unit) {
    runCatching {
        Choreographer.getInstance().postFrameCallback { onVsync() }
    }
}

@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    val context = LocalContext.current
    val appContext = context.applicationContext
    val window = context.getActivityOrNull()?.window

    DisposableEffect(appContext, window) {
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val mainHandler = Handler(Looper.getMainLooper())

        fun syncDisplayRate() {
            val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val peakHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                display.mode.refreshRate.toDouble()
            } else {
                display.refreshRate.toDouble()
            }
            val pixelCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                display.mode.physicalWidth.toLong() * display.mode.physicalHeight.toLong()
            } else {
                val dm = appContext.resources.displayMetrics
                dm.widthPixels.toLong() * dm.heightPixels.toLong()
            }
            SovereignGraphicsRuntime.reportDisplayMetrics(pixelCount, peakHz)
        }

        // Fast-boot GL_RENDERER cache keyed by Build.FINGERPRINT (~0.05 ms) so
        // bandwidth-constrained GPUs clamp before the first scroll frame.
        runCatching {
            val prefs = appContext.getSharedPreferences("sovereign_gpu_probe", Context.MODE_PRIVATE)
            if (prefs.getString("fingerprint", null) == Build.FINGERPRINT) {
                val cachedRenderer = prefs.getString("renderer", null)
                if (!cachedRenderer.isNullOrBlank()) {
                    SovereignGraphicsRuntime.reportRendererDescription(cachedRenderer)
                }
            } else {
                val liveRenderer = SovereignGraphicsRuntime.diagnostics()?.rendererDescription
                if (!liveRenderer.isNullOrBlank()) {
                    prefs.edit()
                        .putString("fingerprint", Build.FINGERPRINT)
                        .putString("renderer", liveRenderer)
                        .apply()
                }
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

        val frameMetricsCleanup: (() -> Unit)? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && window != null) {
                Android24FrameMetricsBridge.attach(window)
            } else {
                null
            }

        onDispose {
            runCatching { appContext.unregisterReceiver(powerSaveReceiver) }
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            runCatching { thermalCleanup?.invoke() }
            runCatching { frameMetricsCleanup?.invoke() }
        }
    }
}

@RequiresApi(24)
private object Android24FrameMetricsBridge {

    fun attach(window: Window): () -> Unit {
        val thread = HandlerThread("SovereignFrameMetrics").apply { start() }
        val handler = Handler(thread.looper)
        var consecutiveGpuSpikes = 0
        var lastHeartbeatMs = 0L
        val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
            if (frameMetrics == null) return@OnFrameMetricsAvailableListener
            val isFirstDraw = frameMetrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L
            val totalNanos = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val drawNanos = frameMetrics.getMetric(FrameMetrics.DRAW_DURATION).coerceAtLeast(0L)
            val syncNanos = frameMetrics.getMetric(FrameMetrics.SYNC_DURATION).coerceAtLeast(0L)
            val commandIssueNanos = frameMetrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION).coerceAtLeast(0L)
            val rawGpuNanos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Android31GpuMetricReader.gpuDurationNanos(frameMetrics)
            } else {
                null
            }
            val effectiveGpuNanos = if (rawGpuNanos != null && rawGpuNanos > 0L) rawGpuNanos else commandIssueNanos
            val cpuDrawPlusSyncNanos = drawNanos + syncNanos

            // AGSL runtime fault latch: 3 consecutive >35ms GPU spikes on Tier 1/2
            if (!isFirstDraw && effectiveGpuNanos > 35_000_000L) {
                consecutiveGpuSpikes++
                if (consecutiveGpuSpikes >= 3) {
                    val tier = SovereignGraphicsRuntime.currentTier()
                    if (tier == RenderTier.Tier1_Ultra || tier == RenderTier.Tier2_Balanced) {
                        SovereignGraphicsRuntime.reportAgslFault("3 consecutive GPU spikes >35ms")
                    }
                    consecutiveGpuSpikes = 0
                }
            } else {
                consecutiveGpuSpikes = 0
            }

            buildPlatformFrameMetricsSample(
                totalDurationNanos = totalNanos,
                cpuDrawDurationNanos = cpuDrawPlusSyncNanos,
                gpuDurationNanos = effectiveGpuNanos,
                isFirstDrawFrame = isFirstDraw,
            )?.let(SovereignGraphicsRuntime::recordFramePacing)

            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs - lastHeartbeatMs >= 5_000L) {
                lastHeartbeatMs = nowMs
                val diag = SovereignGraphicsRuntime.diagnostics()
                if (diag != null) {
                    SovereignGpuLog.d(
                        "heartbeat tier=${diag.tierLabel} cadence=${diag.cadenceClass} " +
                            "cap=${diag.shaderCapability.name} " +
                            "p99=${formatTenth(diag.p99FrameTimeMs)}ms gpuP99=${formatTenth(diag.gpuP99Ms)}ms " +
                            "cpuP99=${formatTenth(diag.cpuDrawP99Ms)}ms budget=${formatTenth(diag.p95FrameBudgetMs)}ms " +
                            "thermal=${diag.thermalStatus.name} renderer=\"${diag.rendererDescription.ifBlank { "pending" }}\"",
                    )
                }
            }
        }
        val attached = runCatching {
            window.addOnFrameMetricsAvailableListener(listener, handler)
            true
        }.getOrDefault(false)
        if (!attached) {
            runCatching { thread.quitSafely() }
            return {}
        }
        SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge = true
        return {
            SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge = false
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            runCatching { thread.quitSafely() }
        }
    }

    private fun formatTenth(ms: Double): Double = (ms * 10.0).toInt() / 10.0
}

@RequiresApi(31)
private object Android31GpuMetricReader {
    fun gpuDurationNanos(frameMetrics: FrameMetrics): Long =
        frameMetrics.getMetric(FrameMetrics.GPU_DURATION)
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
