package com.streamify.brain.affect

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.DayType
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.policy.SessionModeDistribution
import kotlin.math.exp

/**
 * Compact, calibrated posterior over regulation goals. Evidence is strictly observable:
 * completion, skips, replays, queue/save actions, session mode, tempo/energy band and
 * (only when confident) valence. Dirichlet smoothing plus a posterior floor prevents
 * cold-start collapse onto a single goal.
 */
internal class GoalPosteriorEngine(
    private val priorAlpha: Double = 2.0,
    private val minPosterior: Double = 0.05,
) {
    private val evidence = LinkedHashMap<String, MutableMap<RegulationGoal, Double>>()
    private var catharsisEvidenceConfidence = 0.0

    fun load(persisted: Map<String, Map<String, Double>>) {
        evidence.clear()
        for ((key, counts) in persisted) {
            val restored = LinkedHashMap<RegulationGoal, Double>()
            for ((goalName, value) in counts) {
                val goal = RegulationGoal.entries.firstOrNull { it.name == goalName } ?: continue
                restored[goal] = value
            }
            evidence[key] = restored
        }
    }

    fun toPersisted(): Map<String, Map<String, Double>> =
        evidence.mapValues { (_, counts) ->
            counts.entries.associate { (goal, value) -> goal.name to value }
        }

    fun contextKey(
        dayType: DayType,
        hourOfDay: Int,
        route: AudioRouteClass,
    ): String = "${dayType.name}|${(hourOfDay.coerceIn(0, 23)) / 4}|${route.name}"

    /**
     * Records one signal and returns the goal it evidences. Positive evidence raises a goal;
     * a skip lowers only the goal it contradicts, never every goal at once.
     */
    fun observe(
        signal: Signal,
        features: AudioFeatures?,
        familiarity: Double,
        sessionMode: SessionModeDistribution?,
        contextKey: String,
        situationalModes: SituationalModeDistribution? = null,
    ): RegulationGoal {
        val confidence = features?.affectiveConfidence
        if (confidence != null && confidence >= CATHARSIS_MIN_CONFIDENCE) {
            catharsisEvidenceConfidence = maxOf(catharsisEvidenceConfidence, confidence.toDouble())
        }
        val goal = inferGoal(features, familiarity, initiationOf(signal), sessionMode, situationalModes)
        val weight = when (signal) {
            is Signal.Played -> {
                val ratio = ratio(signal.playedMs, signal.durationMs)
                when {
                    ratio < 0.20 -> -0.6
                    ratio < 0.50 -> -0.2
                    ratio < 0.85 -> 0.4
                    else -> 1.0
                } + (if (signal.isExplicitReplay) 0.5 else 0.0) +
                    (if (signal.savedOrQueued) 0.4 else 0.0) +
                    (if (signal.engagedLyrics) 0.2 else 0.0)
            }
            is Signal.Skipped -> {
                val ratio = ratio(signal.playedMs, signal.durationMs)
                if (ratio < 0.20) -0.7 else -0.25
            }
            is Signal.QueuePromoted -> 0.5
            is Signal.Liked -> if (signal.isLiked) 0.4 else -0.4
            is Signal.PlaylistAdded -> 0.5
            is Signal.PlaylistRemoved -> -0.4
            else -> 0.0
        }
        if (weight != 0.0) {
            val counts = evidence.getOrPut(contextKey) { LinkedHashMap() }
            counts[goal] = ((counts[goal] ?: 0.0) + weight).coerceAtLeast(0.0)
        }
        return goal
    }

    fun posterior(contextKey: String, catharsisAllowed: Boolean): GoalPosterior {
        val counts = evidence[contextKey].orEmpty()
        val allowed = if (catharsisAllowed) RegulationGoal.entries else RegulationGoal.ALWAYS_OBSERVABLE
        val raw = allowed.associateWith { goal ->
            (counts[goal] ?: 0.0) + priorAlpha
        }
        val total = raw.values.sum().coerceAtLeast(1e-9)
        val floored = raw.mapValues { (_, value) ->
            (value / total).coerceAtLeast(minPosterior)
        }
        val floorTotal = floored.values.sum().coerceAtLeast(1e-9)
        val normalized = floored.mapValues { (_, value) -> value / floorTotal }
        val evidenceMass = counts.values.sum()
        return GoalPosterior(
            distribution = normalized,
            confidence = (1.0 - exp(-evidenceMass / 8.0)).coerceIn(0.0, 1.0),
        )
    }

    /** Sparse-valence safe: CATHARSIS & SOLACE_CALM remain observable via Pillar 2 & behavioral cues. */
    fun catharsisAllowed(): Boolean = true

    fun applyIsoProbeOutcome(contextKey: String, accepted: Boolean) {
        val counts = evidence.getOrPut(contextKey) { LinkedHashMap() }
        if (accepted) {
            counts[RegulationGoal.COMFORT] = (counts[RegulationGoal.COMFORT] ?: 0.0) + 0.6
            counts[RegulationGoal.ENERGIZE] = (counts[RegulationGoal.ENERGIZE] ?: 0.0) + 0.3
            counts[RegulationGoal.CATHARSIS] = ((counts[RegulationGoal.CATHARSIS] ?: 0.0) - 0.3).coerceAtLeast(0.0)
        } else {
            counts[RegulationGoal.CATHARSIS] = (counts[RegulationGoal.CATHARSIS] ?: 0.0) + 0.5
        }
    }

    /** Goal implied by a track's observable features, familiarity and the current session mode. */
    fun inferGoal(
        features: AudioFeatures?,
        familiarity: Double,
        initiation: InitiationSource,
        sessionMode: SessionModeDistribution?,
        situationalModes: SituationalModeDistribution? = null,
    ): RegulationGoal {
        val energy = features?.energy?.toDouble()
        val valence = features?.valence?.toDouble()
        val confident = (features?.affectiveConfidence ?: 0f) >= CATHARSIS_MIN_CONFIDENCE

        if (confident && valence != null && valence <= 0.35 && (energy ?: 0.5) <= 0.55) {
            return RegulationGoal.CATHARSIS
        }
        if (situationalModes != null && situationalModes.confidence >= 0.25f) {
            when (situationalModes.dominantMode) {
                SituationalMode.COGNITIVE_SHIELD -> return RegulationGoal.FOCUS
                SituationalMode.EMOTIONAL_SOLACE -> return if ((energy ?: 0.4) >= 0.65) {
                    RegulationGoal.CATHARSIS
                } else {
                    RegulationGoal.SOLACE_CALM
                }
                SituationalMode.AROUSAL_ACTIVATION -> return RegulationGoal.ENERGIZE
                SituationalMode.BANDWIDTH_RECOVERY -> return RegulationGoal.COMFORT
                SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL -> return RegulationGoal.HERITAGE_REFLECT
                SituationalMode.ACTIVE_EXPLORATION -> return RegulationGoal.EXPLORE
                SituationalMode.SHARED_SOCIAL_HOSTING -> return RegulationGoal.COMFORT
            }
        }
        if (sessionMode != null && sessionMode.confidence > 0.25) {
            val mode = listOf(
                sessionMode.focus to RegulationGoal.FOCUS,
                sessionMode.discovery to RegulationGoal.EXPLORE,
                sessionMode.leanBack to RegulationGoal.COMFORT,
                sessionMode.surfing to RegulationGoal.EXPLORE,
            ).maxByOrNull { it.first }
            if (mode != null && mode.first >= 0.3) return mode.second
        }
        if (energy != null && energy >= 0.7) return RegulationGoal.ENERGIZE
        if (initiation == InitiationSource.SEARCH || initiation == InitiationSource.REPEAT) {
            return RegulationGoal.EXPLORE
        }
        if (familiarity >= 0.7) return RegulationGoal.FOCUS
        if (familiarity < 0.35) return RegulationGoal.EXPLORE
        return RegulationGoal.COMFORT
    }

    /**
     * How well a candidate fits a goal, using only fields that are present. Missing affect
     * metadata returns a neutral `0.5`, never a penalty.
     */
    fun goalMatch(features: AudioFeatures?, goal: RegulationGoal): Double {
        val energy = features?.energy?.toDouble() ?: return 0.5
        val valence = features?.valence?.toDouble()
        return when (goal) {
            RegulationGoal.COMFORT -> 1.0 - kotlin.math.abs(energy - 0.45).coerceAtMost(1.0)
            RegulationGoal.ENERGIZE -> energy.coerceIn(0.0, 1.0)
            RegulationGoal.FOCUS -> 1.0 - kotlin.math.abs(energy - 0.35).coerceAtMost(1.0)
            RegulationGoal.EXPLORE -> 1.0 - kotlin.math.abs(energy - 0.6).coerceAtMost(1.0)
            RegulationGoal.CATHARSIS -> {
                val e = 1.0 - kotlin.math.abs(energy - 0.30).coerceAtMost(1.0)
                if (valence == null) e else (e + (1.0 - valence)).coerceAtMost(1.0) / 1.5
            }
            RegulationGoal.SOLACE_CALM -> 1.0 - kotlin.math.abs(energy - 0.38).coerceAtMost(1.0)
            RegulationGoal.HERITAGE_REFLECT -> 1.0 - kotlin.math.abs(energy - 0.48).coerceAtMost(1.0)
        }
    }

    private fun initiationOf(signal: Signal): InitiationSource = when (signal) {
        is Signal.Played -> signal.initiationSource
        is Signal.Skipped -> signal.initiationSource
        else -> InitiationSource.UNKNOWN
    }

    private fun ratio(playedMs: Long, durationMs: Long): Double =
        if (durationMs > 0L) (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5) else 0.0

    companion object {
        const val CATHARSIS_MIN_CONFIDENCE = 0.6f
    }
}
