package com.streamify.brain.pillar2

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.api.VocalMode
import kotlin.math.exp
import kotlin.math.sqrt

data class SessionInferenceInput(
    val recentSignals: List<InterpretedSignal>,
    val familiarTracks: Set<TrackKey>,
    val eudaimonicAnchorIds: Set<String>,
    val trackFeatures: Map<String, AudioFeatures>,
    val contextContract: ContextReadContract,
    val linguisticProfile: UserLinguisticProfile,
    val circadianMeanBpm: Float?,
    val circadianMeanLoudnessDb: Float?,
    val localHourOfDay: Int,
    val isWeekend: Boolean,
    val sleepTimerActive: Boolean,
    val fastSnapTransition: Boolean = false,
    val previous: SituationalModeDistribution? = null,
    val traitProfile: TraitTendencyProfile = TraitTendencyProfile(),
)

/**
 * Infers the 7-mode probabilistic simplex [SituationalModeDistribution] from Pillar 1
 * disambiguated signals, [ContextReadContract], circadian arousal deltas, and route/timer shifts.
 */
class SessionModeInferencer {
    fun infer(input: SessionInferenceInput): SituationalModeDistribution {
        val signals = input.recentSignals
        val nEff = signals.size.toFloat()

        // Cold start / empty signals: seed weak contextual priors from Pillar 1
        var cognitiveLogit = 0.0
        var solaceLogit = 0.0
        var arousalLogit = 0.0
        var recoveryLogit = 0.0
        var nostalgiaLogit = 0.0
        var explorationLogit = 0.0
        var socialLogit = 0.0

        val contract = input.contextContract
        val hour = input.localHourOfDay.coerceIn(0, 23)
        val isDaytime = hour in 8..18
        val isMorningRamp = hour in 6..10
        val isLateNight = hour >= 21 || hour <= 5
        val isAfternoonOrEvening = hour >= 13 || hour <= 2

        if (contract.preferredVocalShield) cognitiveLogit += 2.2
        if (input.sleepTimerActive) recoveryLogit += 2.6

        when (contract.activeSpace) {
            AcousticSpace.SHARED_ROOM -> socialLogit += 3.0
            AcousticSpace.VEHICLE -> {
                val hasSocialMismatch = signals.any { it.skipClass == SkipSemanticClass.SOCIAL_MISMATCH }
                socialLogit += if (hasSocialMismatch || signals.isEmpty()) 2.6 else 1.4
            }
            AcousticSpace.PRIVATE_BUBBLE -> solaceLogit += 0.25
            AcousticSpace.SEMI_PRIVATE,
            AcousticSpace.UNKNOWN,
            -> Unit
        }

        if (signals.isEmpty()) {
            if (isLateNight) recoveryLogit += 1.2
            else if (isDaytime && !input.isWeekend) cognitiveLogit += 0.6
            else if (input.isWeekend && hour in 9..16) explorationLogit += 0.5
        }

        var unfamiliarCount = 0
        var unfamiliarCompletedCount = 0
        var familiarCount = 0
        var discoverySkipCount = 0
        var fastSkipCount = 0
        var vocalEntryShieldCount = 0
        var deepResonanceCount = 0
        var searchBrowseCount = 0
        var maxLoopIdx = 0
        var totalVerbalLoad = 0.0
        var verbalLoadCount = 0
        var legacyDeliberateCount = 0
        var heritageEveningMatches = 0
        var workoutUtilityCount = 0
        var focusWallpaperCount = 0
        var sleepUtilityCount = 0
        var householdUtilityCount = 0
        var socialMismatchCount = 0
        var totalPlayedMs = 0L
        var saveOrResonanceCount = 0
        var languageLearningCount = 0
        var eudaimonicSeekBacks = 0
        var wrongMomentPivots = 0

        val bpms = ArrayList<Float>()
        val louds = ArrayList<Float>()

        for (sig in signals) {
            val trackId = sig.trackIdOrNull() ?: continue
            totalPlayedMs += sig.activePlayedMs
            val isFamiliar = TrackKey(trackId) in input.familiarTracks
            if (isFamiliar) familiarCount++ else {
                unfamiliarCount++
                if (sig.activePlayedMs >= 30_000L && sig.skipClass != SkipSemanticClass.GENUINE_AVERSION) {
                    unfamiliarCompletedCount++
                }
            }

            if (sig.isFastSkipSignal) fastSkipCount++
            if (sig.skipClass == SkipSemanticClass.GENUINE_AVERSION && !isFamiliar) discoverySkipCount++
            if (sig.skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD) vocalEntryShieldCount++
            if (sig.skipClass == SkipSemanticClass.SOCIAL_MISMATCH) socialMismatchCount++
            if (sig.skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE) wrongMomentPivots++

            if (sig.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE) {
                deepResonanceCount++
                saveOrResonanceCount++
            }
            if (sig.lyricsClass == LyricsSemanticClass.LANGUAGE_LEARNING) {
                languageLearningCount++
            }
            if (sig.seekBackCount >= 1 && (trackId in input.eudaimonicAnchorIds || isFamiliar)) {
                eudaimonicSeekBacks++
            }

            when (sig.utilityScope) {
                UtilityScope.FOCUS_WALLPAPER -> focusWallpaperCount++
                UtilityScope.SLEEP -> sleepUtilityCount++
                UtilityScope.WORKOUT -> workoutUtilityCount++
                UtilityScope.HOUSEHOLD_SHARED -> householdUtilityCount++
                UtilityScope.SOCIAL_BLEND, UtilityScope.NONE -> Unit
            }

            if (sig.initiationSource == InitiationSource.SEARCH || sig.initiationSource == InitiationSource.LIBRARY) {
                searchBrowseCount++
                val relYear = input.trackFeatures[trackId]?.releaseYear
                if (relYear != null && relYear <= 2019 && isAfternoonOrEvening) {
                    legacyDeliberateCount++
                }
            }

            if (sig.loopIndex > maxLoopIdx) {
                maxLoopIdx = sig.loopIndex
            }

            if (sig.trackLinguistic.vocalMode != VocalMode.UNKNOWN) {
                val vl = when (sig.trackLinguistic.vocalMode) {
                    VocalMode.INSTRUMENTAL -> 0.05
                    VocalMode.SPARSE_VOCAL -> 0.35
                    VocalMode.FULL_VOCAL -> 0.85
                    VocalMode.UNKNOWN -> 0.45
                }
                totalVerbalLoad += vl
                verbalLoadCount++
            }

            if (isAfternoonOrEvening &&
                input.linguisticProfile.eveningHeritageShareOf(sig.trackLinguistic.domain) > 0.55f &&
                sig.trackLinguistic.domain == contract.activeLinguisticCoherence
            ) {
                heritageEveningMatches++
            }

            input.trackFeatures[trackId]?.bpm?.let { bpms.add(it.toFloat()) }
            input.trackFeatures[trackId]?.loudnessDb?.let { louds.add(it) }
        }

        val totalSignals = signals.size.coerceAtLeast(1)
        val familiarRatio = familiarCount.toFloat() / totalSignals.toFloat()
        val discoverySkipTemp = if (unfamiliarCount > 0) discoverySkipCount.toFloat() / unfamiliarCount.toFloat() else 0f
        val meanVerbalLoad = if (verbalLoadCount > 0) (totalVerbalLoad / verbalLoadCount).toFloat() else 0.5f

        // 1. COGNITIVE_SHIELD
        if (focusWallpaperCount > 0) cognitiveLogit += 2.2
        if (vocalEntryShieldCount > 0) cognitiveLogit += 1.4
        if (verbalLoadCount > 0 && meanVerbalLoad < 0.35f && isDaytime && !input.isWeekend) cognitiveLogit += 1.1
        if (maxLoopIdx >= 3 && meanVerbalLoad < 0.20f) cognitiveLogit += 0.9

        // 2. EMOTIONAL_SOLACE
        if (contract.activeSpace == AcousticSpace.PRIVATE_BUBBLE && (deepResonanceCount > 0 || eudaimonicSeekBacks > 0)) {
            solaceLogit += 1.4
        }
        if (wrongMomentPivots > 0 && searchBrowseCount > 0 && (isLateNight || hour >= 18)) {
            solaceLogit += 1.0
        }
        if (eudaimonicSeekBacks > 0 && signals.any { it.trackIdOrNull() in input.eudaimonicAnchorIds }) {
            solaceLogit += 0.8
        }

        // 3. AROUSAL_ACTIVATION
        val meanBpm = if (bpms.isNotEmpty()) bpms.average().toFloat() else null
        val meanLoud = if (louds.isNotEmpty()) louds.average().toFloat() else null
        val stdBpm = if (bpms.size >= 2 && meanBpm != null) {
            sqrt(bpms.sumOf { ((it - meanBpm) * (it - meanBpm)).toDouble() } / bpms.size).toFloat()
        } else {
            99f
        }
        if ((meanBpm != null && input.circadianMeanBpm != null && meanBpm > input.circadianMeanBpm + 14f) ||
            (meanLoud != null && input.circadianMeanLoudnessDb != null && meanLoud > input.circadianMeanLoudnessDb + 2.2f)
        ) {
            arousalLogit += 1.5
        }
        if (meanBpm != null && meanBpm >= 112f && stdBpm < 16f) arousalLogit += 1.1
        if (workoutUtilityCount > 0 || (isMorningRamp && meanBpm != null && meanBpm >= 110f)) arousalLogit += 0.8

        // 4. BANDWIDTH_RECOVERY
        if (sleepUtilityCount > 0) recoveryLogit += 2.6
        if (isLateNight && familiarRatio >= 0.80f && discoverySkipTemp >= 0.35f) recoveryLogit += 1.4
        if (totalPlayedMs >= 20L * 60_000L && searchBrowseCount == 0 && familiarRatio >= 0.75f) recoveryLogit += 1.0

        // 5. AUTOBIOGRAPHICAL_TIME_TRAVEL
        if (legacyDeliberateCount > 0 && contract.activeSpace == AcousticSpace.PRIVATE_BUBBLE) nostalgiaLogit += 1.6
        if (heritageEveningMatches > 0 && contract.activeLinguisticCoherence != null) nostalgiaLogit += 1.3
        if (isLateNight && deepResonanceCount > 0 && eudaimonicSeekBacks > 0) nostalgiaLogit += 0.9

        // 6. ACTIVE_EXPLORATION
        if (unfamiliarCompletedCount >= 1 && discoverySkipTemp < 0.25f) explorationLogit += 1.6
        if (languageLearningCount > 0 || (searchBrowseCount > 0 && unfamiliarCount > 0)) explorationLogit += 1.2
        if ((input.isWeekend || hour in 9..14) && saveOrResonanceCount > 0 && unfamiliarCount > 0) explorationLogit += 0.8

        // 7. SHARED_SOCIAL_HOSTING
        if (householdUtilityCount > 0) socialLogit += 1.5
        if (socialMismatchCount > 0) socialLogit += 1.5

        val rawLogits = doubleArrayOf(
            cognitiveLogit,
            solaceLogit,
            arousalLogit,
            recoveryLogit,
            nostalgiaLogit,
            explorationLogit,
            socialLogit,
        )
        val probs = softmax(rawLogits, TEMPERATURE)

        val prev = input.previous
        val smoothed = if (prev != null && prev.confidence > 0.01f) {
            val beta = if (input.fastSnapTransition) FAST_SNAP_BETA else STANDARD_EMA_BETA
            val blended = FloatArray(7) { idx ->
                val mode = SituationalMode.entries[idx]
                beta * probs[idx] + (1f - beta) * prev.weightOf(mode)
            }
            normalize(blended)
        } else {
            probs
        }

        val weightMap = LinkedHashMap<SituationalMode, Float>(7)
        var dominant = SituationalMode.BANDWIDTH_RECOVERY
        var bestWeight = -1f
        for (idx in SituationalMode.entries.indices) {
            val mode = SituationalMode.entries[idx]
            val w = smoothed[idx]
            weightMap[mode] = w
            if (w > bestWeight) {
                bestWeight = w
                dominant = mode
            }
        }

        val confidence = if (input.fastSnapTransition && signals.isEmpty()) {
            0.35f
        } else {
            SituationalModeDistribution.confidenceFromEffectiveEvents(nEff)
        }
        val u = input.traitProfile.centeredVector()
        val uNovelty = u[2]
        val uPredictability = u[3]

        val bandwidth = (
            0.15f +
                0.75f * (weightMap[SituationalMode.ACTIVE_EXPLORATION] ?: 0f) +
                0.30f * (weightMap[SituationalMode.AROUSAL_ACTIVATION] ?: 0f) -
                0.55f * (weightMap[SituationalMode.BANDWIDTH_RECOVERY] ?: 0f) -
                0.35f * (weightMap[SituationalMode.COGNITIVE_SHIELD] ?: 0f) -
                0.25f * uPredictability +
                0.20f * uNovelty
            ).coerceIn(0.05f, 1.00f)

        val skipTurbulence = (fastSkipCount.toFloat() / totalSignals.toFloat()).coerceIn(0f, 1f)
        return SituationalModeDistribution(
            weights = weightMap,
            dominantMode = dominant,
            confidence = confidence,
            cognitiveBandwidth = bandwidth,
            effectiveHorizonMinutes = prev?.effectiveHorizonMinutes ?: 45,
            skipTurbulence = skipTurbulence,
        )
    }

    private fun softmax(logits: DoubleArray, tau: Double): FloatArray {
        val maxL = logits.maxOrNull() ?: 0.0
        val exps = DoubleArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp((logits[i] - maxL) / tau)
            exps[i] = e
            sum += e
        }
        val denom = sum.coerceAtLeast(1e-9)
        return FloatArray(logits.size) { i -> (exps[i] / denom).toFloat() }
    }

    private fun normalize(values: FloatArray): FloatArray {
        var sum = 0f
        for (v in values) sum += v.coerceAtLeast(0f)
        val denom = if (sum > 1e-6f) sum else 1f
        return FloatArray(values.size) { i -> values[i].coerceAtLeast(0f) / denom }
    }

    companion object {
        private const val TEMPERATURE = 0.85
        private const val STANDARD_EMA_BETA = 0.35f
        private const val FAST_SNAP_BETA = 0.75f
    }
}
