package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Semantic haptic beats used by context menus and interactive chrome.
 *
 * Pattern durations stay brief (under 50 ms) so feedback reads as a physical
 * response to the gesture rather than a notification buzz.
 */
enum class AppHaptic {
    /** Lightest single beat for repeating ticks. */
    Tick,

    /** Plain button/popover open with no state flip (e.g. 3-dots menu). */
    Tap,

    /** Discrete choice landing (e.g. menu row selected). */
    Select,

    /** Switching a toggle on (rising two-beat). */
    ToggleOn,

    /** Switching a toggle off (soft single fall). */
    ToggleOff,

    /** Held item lifting off the page into its frosted plate. */
    Expand,
}

/**
 * App-level switch for [AppHaptics]. Platform implementations also respect
 * the OS touch-feedback setting.
 */
object AppHapticsSettings {
    @Volatile
    var enabled: Boolean = true
}

/**
 * Per-beat monotonic cooldown gate that prevents duplicate bursts when a
 * gesture and its resulting state callback fire within [cooldownMs].
 */
internal class HapticCooldownGate(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val lastPlayed = mutableMapOf<AppHaptic, TimeMark>()

    fun shouldPlay(haptic: AppHaptic): Boolean {
        val previous = lastPlayed[haptic]
        if (previous != null && previous.elapsedNow() < cooldownMs.milliseconds) {
            return false
        }
        lastPlayed[haptic] = timeSource.markNow()
        return true
    }

    fun reset() {
        lastPlayed.clear()
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 600L
    }
}

expect class AppHaptics {
    fun play(haptic: AppHaptic)
}

@Composable
expect fun rememberAppHaptics(): AppHaptics
