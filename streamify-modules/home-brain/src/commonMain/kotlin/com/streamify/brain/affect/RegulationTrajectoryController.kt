package com.streamify.brain.affect

import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass

/**
 * Four-trajectory adaptive regulation controller honoring Lowe-Brown et al. (2024/2026) and
 * Sharman & Dingle (2015). Never prematurely forces cheerfulness; honors user rejections with a
 * `>= 20 min` hold cooldown and zero global penalty on skipped probe tracks.
 */
internal class RegulationTrajectoryController(
    private val priorAlpha: Double = 1.5,
) {
    private val dirichletCounts = LinkedHashMap<RegulationTrajectory, Double>().apply {
        RegulationTrajectory.entries.forEach { put(it, priorAlpha) }
    }

    var trajectory: RegulationTrajectory = RegulationTrajectory.HOLD_SPACE
        private set
    var phase: TrajectoryPhase = TrajectoryPhase.OBSERVING
        private set

    private var holdingStartedAtMs: Long = 0L
    private var tracksHeld: Int = 0
    private var suppressBridgesUntilMs: Long = 0L
    private var offeredProbeTrackIds: Set<String> = emptySet()

    fun load(persistedDirichlet: Map<String, Double>) {
        if (persistedDirichlet.isEmpty()) return
        RegulationTrajectory.entries.forEach { t ->
            dirichletCounts[t] = (persistedDirichlet[t.name] ?: priorAlpha).coerceAtLeast(priorAlpha)
        }
    }

    fun toPersistedDirichlet(): Map<String, Double> =
        dirichletCounts.entries.associate { (k, v) -> k.name to v }

    fun markProbeOffered(trackIds: Set<String>) {
        offeredProbeTrackIds = trackIds
    }

    fun onSessionReset() {
        phase = TrajectoryPhase.OBSERVING
        holdingStartedAtMs = 0L
        tracksHeld = 0
        offeredProbeTrackIds = emptySet()
    }

    fun onSignal(
        signal: Signal,
        goal: RegulationGoal,
        situationalModes: SituationalModeDistribution?,
        energy: Double?,
        skipClass: SkipSemanticClass?,
        ruminationRisk: Float,
    ) {
        val nowMs = signal.atEpochMs
        val solaceWeight = situationalModes?.weightOf(SituationalMode.EMOTIONAL_SOLACE) ?: 0f
        val isSolaceContext = solaceWeight >= 0.40f ||
            goal == RegulationGoal.SOLACE_CALM ||
            goal == RegulationGoal.CATHARSIS

        // Immediate compensatory user agency via deliberate SEARCH
        val trackId = when (signal) {
            is Signal.Played -> signal.trackKey.value
            is Signal.Skipped -> signal.trackKey.value
            else -> null
        }
        val initiation = when (signal) {
            is Signal.Played -> signal.initiationSource
            is Signal.Skipped -> signal.initiationSource
            else -> InitiationSource.UNKNOWN
        }
        if (initiation == InitiationSource.SEARCH && trackId != null && trackId !in offeredProbeTrackIds &&
            phase != TrajectoryPhase.OBSERVING
        ) {
            phase = TrajectoryPhase.USER_PIVOTED_COMPENSATORY
            dirichletCounts[RegulationTrajectory.DIRECT_COMPENSATORY] =
                (dirichletCounts[RegulationTrajectory.DIRECT_COMPENSATORY] ?: priorAlpha) + 1.0
            return
        }

        if (phase == TrajectoryPhase.OBSERVING && isSolaceContext) {
            trajectory = if ((energy ?: 0.0) >= 0.68) {
                RegulationTrajectory.AROUSAL_RELEASE
            } else {
                dominantTrajectory()
            }
            phase = TrajectoryPhase.HOLDING_SPACE
            holdingStartedAtMs = nowMs
            tracksHeld = 1
            return
        }

        if (phase == TrajectoryPhase.HOLDING_SPACE || phase == TrajectoryPhase.USER_PREFERS_HOLD) {
            tracksHeld++
            if (nowMs < suppressBridgesUntilMs) {
                phase = TrajectoryPhase.USER_PREFERS_HOLD
                return
            }
            val elapsedMs = nowMs - holdingStartedAtMs
            val minHoldMs = if (trajectory == RegulationTrajectory.AROUSAL_RELEASE) {
                TEN_MINUTES_MS
            } else {
                FIFTEEN_MINUTES_MS
            }
            val holdSatisfied = elapsedMs >= minHoldMs || tracksHeld >= 4
            if ((holdSatisfied && isSolaceContext) || ruminationRisk >= 0.45f) {
                if (trajectory == RegulationTrajectory.HOLD_SPACE && ruminationRisk < 0.45f) {
                    // Stay in HOLD_SPACE until bridge is preferred or risk rises
                    val best = dominantTrajectory()
                    if (best != RegulationTrajectory.HOLD_SPACE || ruminationRisk >= 0.45f) {
                        phase = TrajectoryPhase.OFFERING_LATERAL_PATH
                    }
                } else {
                    phase = TrajectoryPhase.OFFERING_LATERAL_PATH
                }
            }
            return
        }

        if (phase == TrajectoryPhase.OFFERING_LATERAL_PATH && trackId != null && trackId in offeredProbeTrackIds) {
            val isSkip = signal is Signal.Skipped ||
                skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE ||
                skipClass == SkipSemanticClass.GENUINE_AVERSION
            if (isSkip) {
                phase = TrajectoryPhase.USER_PREFERS_HOLD
                suppressBridgesUntilMs = nowMs + TWENTY_MINUTES_MS
                dirichletCounts[RegulationTrajectory.HOLD_SPACE] =
                    (dirichletCounts[RegulationTrajectory.HOLD_SPACE] ?: priorAlpha) + 1.0
            } else if (signal is Signal.Played) {
                val ratio = if (signal.durationMs > 0L) signal.playedMs.toDouble() / signal.durationMs.toDouble() else 1.0
                if (ratio >= 0.65) {
                    phase = TrajectoryPhase.USER_ACCEPTED_BRIDGE
                    val acceptedTraj = if (trajectory == RegulationTrajectory.DIRECT_COMPENSATORY) {
                        RegulationTrajectory.DIRECT_COMPENSATORY
                    } else {
                        RegulationTrajectory.GENTLE_ISO_BRIDGE
                    }
                    dirichletCounts[acceptedTraj] = (dirichletCounts[acceptedTraj] ?: priorAlpha) + 1.0
                }
            }
        }
    }

    fun isLateralBridgeAllowed(nowEpochMs: Long): Boolean =
        nowEpochMs >= suppressBridgesUntilMs &&
            phase != TrajectoryPhase.USER_PREFERS_HOLD &&
            (phase == TrajectoryPhase.OFFERING_LATERAL_PATH || phase == TrajectoryPhase.USER_ACCEPTED_BRIDGE)

    private fun dominantTrajectory(): RegulationTrajectory =
        dirichletCounts.maxByOrNull { it.value }?.key ?: RegulationTrajectory.HOLD_SPACE

    companion object {
        private const val TEN_MINUTES_MS = 10L * 60_000L
        private const val FIFTEEN_MINUTES_MS = 15L * 60_000L
        private const val TWENTY_MINUTES_MS = 20L * 60_000L
    }
}
