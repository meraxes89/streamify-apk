package com.streamify.brain.affect

import com.streamify.brain.api.Signal

enum class IsoPhase {
    MATCH,
    PROBE,
    RESOLVED,
}

/**
 * Music-therapy Iso-Principle as a bounded two-step state machine:
 *
 * 1. **Match** the listener's current affective anchor for one or two tracks.
 * 2. **Probe** a gentle uplift on track three or later, staying inside the same neighbourhood.
 *
 * A completed probe teaches mood repair; a rejected probe confirms catharsis choice and then
 * hands control to the anti-rumination ceiling. The controller never loops low-valence music
 * indefinitely.
 */
internal class IsoTrajectoryController {
    private var phase: IsoPhase = IsoPhase.MATCH
    private var trackCount: Int = 0
    private var lowValenceRun: Int = 0
    private var probeAccepted: Int = 0
    private var probeRejected: Int = 0
    private var catharsisChoiceConfirmed: Boolean = false

    fun load(accepted: Int, rejected: Int, catharsisConfirmed: Boolean) {
        probeAccepted = accepted
        probeRejected = rejected
        catharsisChoiceConfirmed = catharsisConfirmed
        resetSession()
    }

    fun toPersistedAccepted(): Int = probeAccepted

    fun toPersistedRejected(): Int = probeRejected

    fun toPersistedCatharsisChoice(): Boolean = catharsisChoiceConfirmed

    fun phase(): IsoPhase = phase

    fun catharsisChoiceConfirmed(): Boolean = catharsisChoiceConfirmed

    /**
     * Feeds one signal. [valence] is the track's valence when known and confident; [contextKey]
     * identifies the goal-posterior bucket the probe outcome is written to.
     */
    fun onSignal(
        signal: Signal,
        valence: Double?,
        valenceConfident: Boolean,
        contextKey: String,
        goals: GoalPosteriorEngine,
    ) {
        trackCount++
        val ratio = ratio(signal)
        val lowValence = valenceConfident && valence != null && valence <= 0.35

        when (signal) {
            is Signal.Played -> {
                if (lowValence) lowValenceRun++ else lowValenceRun = 0
                if (phase == IsoPhase.PROBE && ratio >= 0.60) {
                    phase = IsoPhase.RESOLVED
                    probeAccepted++
                    goals.applyIsoProbeOutcome(contextKey, accepted = true)
                }
            }
            is Signal.Skipped -> {
                if (phase == IsoPhase.PROBE && ratio < 0.20) {
                    phase = IsoPhase.RESOLVED
                    probeRejected++
                    catharsisChoiceConfirmed = true
                    goals.applyIsoProbeOutcome(contextKey, accepted = false)
                }
                if (ratio < 0.20) lowValenceRun = 0
            }
            else -> Unit
        }

        if (phase == IsoPhase.MATCH && trackCount >= 2 && lowValenceRun >= 2) {
            phase = IsoPhase.PROBE
        }
    }

    fun onSessionClosed() {
        resetSession()
    }

    /** Anti-rumination is active whenever a catharsis lead is possible. */
    fun antiRuminationActive(goal: RegulationGoal): Boolean =
        goal == RegulationGoal.CATHARSIS || catharsisChoiceConfirmed

    private fun resetSession() {
        phase = IsoPhase.MATCH
        trackCount = 0
        lowValenceRun = 0
    }

    private fun ratio(signal: Signal): Double {
        val played: Long
        val duration: Long
        when (signal) {
            is Signal.Played -> {
                played = signal.playedMs
                duration = signal.durationMs
            }
            is Signal.Skipped -> {
                played = signal.playedMs
                duration = signal.durationMs
            }
            else -> return 0.0
        }
        return if (duration > 0L) (played.toDouble() / duration.toDouble()).coerceIn(0.0, 1.5) else 0.0
    }
}
