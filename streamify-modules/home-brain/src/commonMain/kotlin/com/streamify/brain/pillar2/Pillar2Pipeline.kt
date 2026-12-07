package com.streamify.brain.pillar2

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.config.Pillar2Config
import kotlinx.serialization.Serializable

@Serializable
data class Pillar2PersistedState(
    val schemaVersion: Int = 1,
    val traitProfile: TraitTendencyProfile = TraitTendencyProfile(),
    val lifecycleLedger: TrackLifecycleLedger = TrackLifecycleLedger(),
    val repeatGapTracker: RepeatGapTracker = RepeatGapTracker(),
    val modeCentroids: ModeAcousticCentroids = ModeAcousticCentroids(),
    val diversityHealth: DiversityHealthTracker = DiversityHealthTracker(),
    val lastProcessedSignalEpochMs: Long = 0L,
)

@Serializable
data class Pillar2DiagnosticSnapshot(
    val traitEstimates: Map<String, Float> = emptyMap(),
    val traitConfidences: Map<String, Float> = emptyMap(),
    val modeProbabilities: Map<String, Float> = emptyMap(),
    val dominantMode: String = "",
    val cognitiveBandwidth: Float = 0.5f,
    val policyVector: SessionPolicyVector = SessionPolicyVector(),
    val ledgerSize: Int = 0,
    val eudaimonicAnchorCount: Int = 0,
    val satiatingEarwormCount: Int = 0,
    val filterBubbleGap: Float = 0f,
    val activeLoopTrackId: String? = null,
)

/**
 * Coordinates Pillar 2 state updates, boot backfill, live session mode inference,
 * bilinear policy resolution, and clean read-only decision context export.
 */
class Pillar2Pipeline(
    private val traitTracker: TraitTendencyTracker = TraitTendencyTracker(),
    private val modeInferencer: SessionModeInferencer = SessionModeInferencer(),
) {
    private val pendingSessionSignals = ArrayList<InterpretedSignal>()
    private var currentModes = SituationalModeDistribution()

    fun currentModes(): SituationalModeDistribution = currentModes

    fun ingestSignal(
        state: Pillar2PersistedState,
        signal: InterpretedSignal,
        complexityH: Float,
        baselineSkipP25Ms: Long,
        baselineSkipP55Ms: Long,
        genres: List<String>,
        trackFeatures: AudioFeatures?,
        familiarTracks: Set<TrackKey>,
        contextContract: ContextReadContract,
        linguisticProfile: UserLinguisticProfile,
        allFeatures: Map<String, AudioFeatures>,
        circadianMeanBpm: Float?,
        circadianMeanLoudnessDb: Float?,
        localHourOfDay: Int,
        isWeekend: Boolean,
        sleepTimerActive: Boolean,
        config: Pillar2Config,
    ): Pillar2PersistedState {
        if (!config.enabled) return state

        pendingSessionSignals.add(signal)

        var nextLedger = if (config.enableSlowBurnPatience) {
            state.lifecycleLedger.recordSignal(
                signal = signal,
                complexityH = complexityH,
                baselineSkipP25Ms = baselineSkipP25Ms,
                baselineSkipP55Ms = baselineSkipP55Ms,
                traits = state.traitProfile,
                maxTracks = config.maxLedgerTracks,
            )
        } else {
            state.lifecycleLedger
        }

        if (config.enableSevenModes) {
            currentModes = modeInferencer.infer(
                SessionInferenceInput(
                    recentSignals = pendingSessionSignals.takeLast(16),
                    familiarTracks = familiarTracks,
                    eudaimonicAnchorIds = nextLedger.eudaimonicAnchorIds(),
                    trackFeatures = allFeatures,
                    contextContract = contextContract,
                    linguisticProfile = linguisticProfile,
                    circadianMeanBpm = circadianMeanBpm,
                    circadianMeanLoudnessDb = circadianMeanLoudnessDb,
                    localHourOfDay = localHourOfDay,
                    isWeekend = isWeekend,
                    sleepTimerActive = sleepTimerActive,
                    previous = currentModes,
                    traitProfile = state.traitProfile,
                ),
            )
        }

        val trackId = signal.trackIdOrNull()
        val repeatEval = if (config.enableEarwormBurnoutSplit && trackId != null) {
            state.repeatGapTracker.recordSignal(
                signal = signal,
                lifecycleEntry = nextLedger.entryFor(trackId),
                modes = currentModes,
                traits = state.traitProfile,
                maxTracks = config.maxRepeatGapTracks,
            )
        } else {
            RepeatGapEvaluation(tracker = state.repeatGapTracker)
        }

        if (repeatEval.burnoutDetected && trackId != null) {
            nextLedger = nextLedger.markState(
                trackId = trackId,
                newState = ExposureLifecycleState.SATIATING_EARWORM,
                nowEpochMs = signal.atEpochMs,
                burnoutCooldownUntilEpochMs = signal.atEpochMs + repeatEval.burnoutCooldownMs,
                maxTracks = config.maxLedgerTracks,
            )
        } else if (repeatEval.sensitizationBurst && trackId != null) {
            val cur = nextLedger.entryFor(trackId)?.state
            if (cur == ExposureLifecycleState.ACTIVE_ASCENDING) {
                nextLedger = nextLedger.markState(
                    trackId = trackId,
                    newState = ExposureLifecycleState.SENSITIZATION_BURST,
                    nowEpochMs = signal.atEpochMs,
                    maxTracks = config.maxLedgerTracks,
                )
            }
        }
        repeatEval.loopExitedTrackId?.let { exitedId ->
            val curState = nextLedger.entryFor(exitedId)?.state ?: ExposureLifecycleState.ACTIVE_ASCENDING
            nextLedger = nextLedger.markState(
                trackId = exitedId,
                newState = curState,
                nowEpochMs = signal.atEpochMs,
                loopCooldownUntilEpochMs = signal.atEpochMs + 24L * 3_600_000L,
                maxTracks = config.maxLedgerTracks,
            )
        }

        val nextCentroids = if (config.enableAcousticContinuity && !signal.isFastSkipSignal) {
            state.modeCentroids.recordObservation(
                mode = currentModes.dominantMode,
                features = trackFeatures,
                vocalMode = signal.trackLinguistic.vocalMode,
            )
        } else {
            state.modeCentroids
        }

        val nextDiversity = if (config.enableAntiFilterBubble) {
            state.diversityHealth.recordSignal(
                signal = signal,
                genres = genres,
                releaseYear = trackFeatures?.releaseYear,
            )
        } else {
            state.diversityHealth
        }

        return state.copy(
            lifecycleLedger = nextLedger,
            repeatGapTracker = repeatEval.tracker,
            modeCentroids = nextCentroids,
            diversityHealth = nextDiversity,
            lastProcessedSignalEpochMs = maxOf(state.lastProcessedSignalEpochMs, signal.atEpochMs),
        )
    }

    fun onFastContextTransition(
        state: Pillar2PersistedState,
        contextContract: ContextReadContract,
        linguisticProfile: UserLinguisticProfile,
        familiarTracks: Set<TrackKey>,
        allFeatures: Map<String, AudioFeatures>,
        circadianMeanBpm: Float?,
        circadianMeanLoudnessDb: Float?,
        localHourOfDay: Int,
        isWeekend: Boolean,
        sleepTimerActive: Boolean,
        config: Pillar2Config,
    ) {
        if (!config.enabled || !config.enableSevenModes) return
        currentModes = modeInferencer.infer(
            SessionInferenceInput(
                recentSignals = pendingSessionSignals.takeLast(16),
                familiarTracks = familiarTracks,
                eudaimonicAnchorIds = state.lifecycleLedger.eudaimonicAnchorIds(),
                trackFeatures = allFeatures,
                contextContract = contextContract,
                linguisticProfile = linguisticProfile,
                circadianMeanBpm = circadianMeanBpm,
                circadianMeanLoudnessDb = circadianMeanLoudnessDb,
                localHourOfDay = localHourOfDay,
                isWeekend = isWeekend,
                sleepTimerActive = sleepTimerActive,
                fastSnapTransition = true,
                previous = currentModes,
                traitProfile = state.traitProfile,
            ),
        )
    }

    fun flushSession(
        state: Pillar2PersistedState,
        familiarTracks: Set<TrackKey>,
        allFeatures: Map<String, AudioFeatures>,
        config: Pillar2Config,
    ): Pillar2PersistedState {
        if (!config.enabled || !config.enableTraitModulation || pendingSessionSignals.isEmpty()) {
            pendingSessionSignals.clear()
            return state
        }
        val evidence = traitTracker.extractEvidence(
            sessionSignals = pendingSessionSignals,
            familiarTracks = familiarTracks,
            trackFeatures = allFeatures,
            eudaimonicAnchorIds = state.lifecycleLedger.eudaimonicAnchorIds(),
            organicArtistEntropy30d = state.diversityHealth.organicEntropy30d,
        )
        pendingSessionSignals.clear()
        val updatedTraits = traitTracker.updateAtSessionCommit(state.traitProfile, evidence)
        return state.copy(traitProfile = updatedTraits)
    }

    fun buildDecisionContext(
        state: Pillar2PersistedState,
        config: Pillar2Config,
    ): Pillar2DecisionContext {
        val policy = SessionPolicyBilinearModel.resolve(
            modes = currentModes,
            traits = state.traitProfile,
            enableTraitModulation = config.enableTraitModulation,
        )
        return Pillar2DecisionContext(
            traitProfile = state.traitProfile,
            modeDistribution = currentModes,
            policyVector = policy,
            activeLoopTrackId = state.repeatGapTracker.activeLoopTrackId,
            satiatingTrackIds = state.lifecycleLedger.satiatingTrackIds(),
            eudaimonicAnchorIds = state.lifecycleLedger.eudaimonicAnchorIds(),
            filterBubbleGap = state.diversityHealth.filterBubbleGap,
        )
    }

    fun dumpDiagnostics(
        state: Pillar2PersistedState,
        config: Pillar2Config,
    ): Pillar2DiagnosticSnapshot {
        val ctx = buildDecisionContext(state, config)
        val t = state.traitProfile
        val estimates = mapOf(
            "absorptionDepth" to t.absorptionDepth.estimate(TraitTendencyProfile.KAPPA_ABSORPTION),
            "structuralAffinity" to t.structuralAffinity.estimate(TraitTendencyProfile.KAPPA_STRUCTURAL),
            "noveltyAppetite" to t.noveltyAppetite.estimate(TraitTendencyProfile.KAPPA_NOVELTY),
            "predictabilityNeed" to t.predictabilityNeed.estimate(TraitTendencyProfile.KAPPA_PREDICTABILITY),
            "arousalDivergence" to t.arousalDivergence.estimate(TraitTendencyProfile.KAPPA_AROUSAL),
            "functionalUtility" to t.functionalUtility.estimate(TraitTendencyProfile.KAPPA_UTILITY),
        )
        val confidences = mapOf(
            "absorptionDepth" to t.absorptionDepth.confidence(TraitTendencyProfile.KAPPA_ABSORPTION),
            "structuralAffinity" to t.structuralAffinity.confidence(TraitTendencyProfile.KAPPA_STRUCTURAL),
            "noveltyAppetite" to t.noveltyAppetite.confidence(TraitTendencyProfile.KAPPA_NOVELTY),
            "predictabilityNeed" to t.predictabilityNeed.confidence(TraitTendencyProfile.KAPPA_PREDICTABILITY),
            "arousalDivergence" to t.arousalDivergence.confidence(TraitTendencyProfile.KAPPA_AROUSAL),
            "functionalUtility" to t.functionalUtility.confidence(TraitTendencyProfile.KAPPA_UTILITY),
        )
        return Pillar2DiagnosticSnapshot(
            traitEstimates = estimates,
            traitConfidences = confidences,
            modeProbabilities = currentModes.weights.entries.associate { it.key.name to it.value },
            dominantMode = currentModes.dominantMode.name,
            cognitiveBandwidth = currentModes.cognitiveBandwidth,
            policyVector = ctx.policyVector,
            ledgerSize = state.lifecycleLedger.entries.size,
            eudaimonicAnchorCount = ctx.eudaimonicAnchorIds.size,
            satiatingEarwormCount = ctx.satiatingTrackIds.size,
            filterBubbleGap = ctx.filterBubbleGap,
            activeLoopTrackId = ctx.activeLoopTrackId,
        )
    }
}
