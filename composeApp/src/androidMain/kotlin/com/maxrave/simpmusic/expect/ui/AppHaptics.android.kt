package com.maxrave.simpmusic.expect.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

actual class AppHaptics internal constructor(
    context: Context,
    private val view: View?,
) {
    private val appContext = context.applicationContext
    private val gate = SharedHapticGate

    actual fun play(haptic: AppHaptic) {
        if (!AppHapticsSettings.enabled) return
        if (!isSystemHapticsEnabled(appContext)) return
        if (!gate.shouldPlay(haptic)) return

        val vibrator = resolveVibrator(appContext)
        if (vibrator != null && vibrator.hasVibrator() && playCompositionIfSupported(vibrator, haptic)) {
            return
        }
        playViewFallback(view, haptic)
    }
}

private val SharedHapticGate = HapticCooldownGate()

private fun isSystemHapticsEnabled(context: Context): Boolean =
    runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
    }.getOrDefault(true)

private fun resolveVibrator(context: Context): Vibrator? =
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

private fun playCompositionIfSupported(
    vibrator: Vibrator,
    haptic: AppHaptic,
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    val requiredPrimitives =
        when (haptic) {
            AppHaptic.Tick, AppHaptic.Tap -> intArrayOf(VibrationEffect.Composition.PRIMITIVE_TICK)
            AppHaptic.Select -> intArrayOf(VibrationEffect.Composition.PRIMITIVE_CLICK)
            AppHaptic.ToggleOn ->
                intArrayOf(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                )
            AppHaptic.ToggleOff -> intArrayOf(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            AppHaptic.Expand ->
                intArrayOf(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                )
        }
    val supported =
        runCatching {
            vibrator.areAllPrimitivesSupported(*requiredPrimitives)
        }.getOrDefault(false)
    if (!supported) return false

    val composition = VibrationEffect.startComposition()
    when (haptic) {
        AppHaptic.Tick -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f)
        }
        AppHaptic.Tap -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.55f)
        }
        AppHaptic.Select -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.65f)
        }
        AppHaptic.ToggleOn -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.50f)
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.75f, 20)
        }
        AppHaptic.ToggleOff -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f)
        }
        AppHaptic.Expand -> {
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.60f)
            composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 24)
        }
    }
    val effect = runCatching { composition.compose() }.getOrNull() ?: return false
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(
                effect,
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH),
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect)
        }
        true
    }.getOrDefault(false)
}

private fun playViewFallback(
    view: View?,
    haptic: AppHaptic,
) {
    if (view == null) return
    val constant = when (haptic) {
        AppHaptic.Expand -> HapticFeedbackConstants.LONG_PRESS
        AppHaptic.Tap, AppHaptic.Tick, AppHaptic.ToggleOff -> HapticFeedbackConstants.CLOCK_TICK
        AppHaptic.Select -> HapticFeedbackConstants.CONTEXT_CLICK
        AppHaptic.ToggleOn ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }
    }
    runCatching { view.performHapticFeedback(constant) }
}

@Composable
actual fun rememberAppHaptics(): AppHaptics {
    val context = LocalContext.current
    val view = LocalView.current
    return remember(context, view) { AppHaptics(context, view) }
}
