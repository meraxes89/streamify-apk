package com.streamify.brain.pillar2

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TraitDimensionState
import com.streamify.brain.api.TraitTendencyProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.api.VocalMode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/**
 * Evidence summary extracted at a committed session boundary to update [TraitTendencyProfile]
 * without any surveys, genre stereotypes, or clinical labels.
 */
data class SessionTraitEvidence(
    val isPrivateSession: Boolean = false,
    val signalCount: Int = 0,
    val absorptionEvidence: Float? = null,
    val structuralEvidence: Float? = null,
    val noveltyEvidence: Float? = null,
    val predictabilityEvidence: Float? = null,
    val arousalDivergenceEvidence: Float? = null,
    val functionalUtilityEvidence: Float? = null,
    val hasDiscoveryOpportunity: Boolean = false,
)

/**
 * Updates enduring 6D behavioral trait tendencies at session-commit boundaries using clamped
 * slow EWMA (`alpha = 0.035`, `+-0.04` step cap) and Empirical-Bayes shrinkage.
 */
class TraitTendencyTracker {
    fun updateAtSessionCommit(
        profile: TraitTendencyProfile,
        evidence: SessionTraitEvidence,
    ): TraitTendencyProfile {
        if (evidence.isPrivateSession || evidence.signalCount <= 0) return profile

        val allowNoveltyAndPredictability = evidence.hasDiscoveryOpportunity
        return profile.copy(
            absorptionDepth = evidence.absorptionEvidence?.let {
                updateDimension(profile.absorptionDepth, it)
            } ?: profile.absorptionDepth,
            structuralAffinity = evidence.structuralEvidence?.let {
                updateDimension(profile.structuralAffinity, it)
            } ?: profile.structuralAffinity,
            noveltyAppetite = if (allowNoveltyAndPredictability) {
                evidence.noveltyEvidence?.let { updateDimension(profile.noveltyAppetite, it) }
                    ?: profile.noveltyAppetite
            } else {
                profile.noveltyAppetite
            },
            predictabilityNeed = if (allowNoveltyAndPredictability) {
                evidence.predictabilityEvidence?.let { updateDimension(profile.predictabilityNeed, it) }
                    ?: profile.predictabilityNeed
            } else {
                profile.predictabilityNeed
            },
            arousalDivergence = evidence.arousalDivergenceEvidence?.let {
                updateDimension(profile.arousalDivergence, it)
            } ?: profile.arousalDivergence,
            functionalUtility = evidence.functionalUtilityEvidence?.let {
                updateDimension(profile.functionalUtility, it)
            } ?: profile.functionalUtility,
        )
    }

    fun extractEvidence(
        sessionSignals: List<InterpretedSignal>,
        familiarTracks: Set<TrackKey>,
        trackFeatures: Map<String, AudioFeatures>,
        eudaimonicAnchorIds: Set<String>,
        organicArtistEntropy30d: Float,
    ): SessionTraitEvidence {
        if (sessionSignals.isEmpty()) return SessionTraitEvidence()
        if (sessionSignals.any { it.isPrivateSession }) {
            return SessionTraitEvidence(isPrivateSession = true, signalCount = sessionSignals.size)
        }

        var privateLeisureSignals = 0
        var deepResonanceCount = 0
        var seekBackInPrivate = 0
        var eudaimonicPrivateHits = 0
        var activeLeisureMs = 0L
        var utilityMs = 0L

        var structuralSignals = 0
        var longOrInstrumentalCompletions = 0
        var seekBackOnSparse = 0

        var unfamiliarExposures = 0
        var unfamiliarDwellCount = 0
        var discoverySkips = 0
        var familiarSkips = 0
        var largeTransitionSkips = 0
        var largeTransitions = 0
        var organicSearchCount = 0
        var autoplayAccepted = 0
        var autoplayTotal = 0
        var curationActions = 0

        var focusTrackCount = 0
        var focusHighArousalCount = 0
        var maxLoopIndex = 0

        var prevBpm: Int? = null
        var prevLoudness: Float? = null

        val distinctArtists = HashSet<String>()

        for (sig in sessionSignals) {
            val trackId = sig.trackIdOrNull() ?: continue
            val isPrivateBubble = sig.acousticSpace == AcousticSpace.PRIVATE_BUBBLE
            val isUtility = sig.utilityScope != UtilityScope.NONE
            val playedMs = sig.activePlayedMs
            val feat = trackFeatures[trackId]

            if (sig.initiationSource == InitiationSource.SEARCH ||
                sig.initiationSource == InitiationSource.LIBRARY
            ) {
                organicSearchCount++
            }
            if (sig.isCompletedPlay && sig.seekBackCount > 0) curationActions++
            if (sig.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE) curationActions++

            if (isUtility) {
                utilityMs += playedMs
            } else {
                activeLeisureMs += playedMs
            }

            if (sig.initiationSource == InitiationSource.AUTOPLAY) {
                autoplayTotal++
                if (!sig.isFastSkipSignal && sig.skipClass == null) {
                    autoplayAccepted++
                }
            }

            if (isPrivateBubble && sig.utilityScope == UtilityScope.NONE) {
                privateLeisureSignals++
                if (sig.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE) deepResonanceCount++
                if (sig.seekBackCount > 0) seekBackInPrivate++
                if (trackId in eudaimonicAnchorIds) eudaimonicPrivateHits++
            }

            val isInstrumentalOrSparse = sig.trackLinguistic.vocalMode == VocalMode.INSTRUMENTAL ||
                sig.trackLinguistic.vocalMode == VocalMode.SPARSE_VOCAL
            if (sig.isCompletedPlay || sig.seekBackCount > 0) {
                structuralSignals++
                val isLong = sig.durationMs >= 260_000L
                if (isLong || isInstrumentalOrSparse) longOrInstrumentalCompletions++
                if (sig.seekBackCount > 0 && isInstrumentalOrSparse) seekBackOnSparse++
            }

            val isFamiliar = TrackKey(trackId) in familiarTracks
            if (!isFamiliar) {
                unfamiliarExposures++
                if (playedMs >= 30_000L && sig.skipClass != SkipSemanticClass.GENUINE_AVERSION) {
                    unfamiliarDwellCount++
                }
            }
            if (sig.skipClass == SkipSemanticClass.GENUINE_AVERSION || sig.isFastSkipSignal) {
                if (isFamiliar) familiarSkips++ else discoverySkips++
            }

            val bpm = feat?.bpm
            val loudness = feat?.loudnessDb
            if (bpm != null && prevBpm != null && loudness != null && prevLoudness != null) {
                val bigJump = abs(bpm - prevBpm) >= 28 || abs(loudness - prevLoudness) >= 5.5f
                if (bigJump) {
                    largeTransitions++
                    if (sig.isFastSkipSignal || sig.skipClass == SkipSemanticClass.GENUINE_AVERSION) {
                        largeTransitionSkips++
                    }
                }
            }
            if (bpm != null) prevBpm = bpm
            if (loudness != null) prevLoudness = loudness

            if (sig.utilityScope == UtilityScope.FOCUS_WALLPAPER) {
                focusTrackCount++
                if ((bpm != null && bpm >= 115) || (loudness != null && loudness >= -9.0f)) {
                    focusHighArousalCount++
                }
            }
            if (sig.loopIndex > maxLoopIndex) {
                maxLoopIndex = sig.loopIndex
            }
            sig.artistIdStrings().forEach { distinctArtists.add(it) }
        }

        val sessionMin = (activeLeisureMs + utilityMs).toFloat() / 60_000f
        val absorption = if (privateLeisureSignals > 0) {
            val resonanceRate = (deepResonanceCount + seekBackInPrivate + eudaimonicPrivateHits).toFloat() /
                (privateLeisureSignals * 1.5f).coerceAtLeast(1f)
            val durationBonus = (sessionMin / 35f).coerceIn(0f, 1f) * 0.35f
            (resonanceRate * 0.70f + durationBonus).coerceIn(0f, 1f)
        } else {
            null
        }

        val structural = if (structuralSignals > 0) {
            val complexRate = (longOrInstrumentalCompletions + seekBackOnSparse).toFloat() /
                structuralSignals.toFloat()
            complexRate.coerceIn(0f, 1f)
        } else {
            null
        }

        val hasOpportunity = unfamiliarExposures > 0 || organicSearchCount > 0
        val novelty = if (hasOpportunity) {
            val dwellRate = if (unfamiliarExposures > 0) {
                unfamiliarDwellCount.toFloat() / unfamiliarExposures.toFloat()
            } else {
                0.5f
            }
            val discRatio = (discoverySkips.toFloat() / unfamiliarExposures.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            (0.45f * organicArtistEntropy30d.coerceIn(0f, 1f) +
                0.35f * dwellRate +
                0.20f * (1f - discRatio)).coerceIn(0f, 1f)
        } else {
            null
        }

        val predictability = if (hasOpportunity) {
            val discRate = discoverySkips.toFloat() / unfamiliarExposures.coerceAtLeast(1).toFloat()
            val famRate = familiarSkips.toFloat() / (sessionSignals.size - unfamiliarExposures).coerceAtLeast(1).toFloat()
            val asym = (discRate - famRate).coerceIn(0f, 1f)
            val shockRate = if (largeTransitions > 0) {
                (largeTransitionSkips.toFloat() / largeTransitions.toFloat()).coerceIn(0f, 1f)
            } else {
                asym * 0.5f
            }
            val concentration = (1f - ln(1.0 + distinctArtists.size.toDouble()).toFloat() / 3.5f).coerceIn(0f, 1f)
            (0.45f * asym + 0.35f * shockRate + 0.20f * concentration).coerceIn(0f, 1f)
        } else {
            null
        }

        val arousalDiv = if (focusTrackCount > 0 || maxLoopIndex >= 3) {
            val focusRatio = if (focusTrackCount > 0) {
                focusHighArousalCount.toFloat() / focusTrackCount.toFloat()
            } else {
                0.5f
            }
            val loopFactor = ((maxLoopIndex - 2).coerceAtLeast(0).toFloat() / 4f).coerceIn(0f, 1f)
            (0.70f * focusRatio + 0.30f * loopFactor).coerceIn(0f, 1f)
        } else {
            null
        }

        val totalTime = (activeLeisureMs + utilityMs).coerceAtLeast(1L).toFloat()
        val utilShare = utilityMs.toFloat() / totalTime
        val autoplayAccRate = if (autoplayTotal > 0) autoplayAccepted.toFloat() / autoplayTotal.toFloat() else 0.5f
        val lowCuration = 1f - (curationActions.toFloat() / sessionSignals.size.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val funcUtil = (0.50f * utilShare + 0.25f * autoplayAccRate + 0.25f * lowCuration).coerceIn(0f, 1f)

        return SessionTraitEvidence(
            isPrivateSession = false,
            signalCount = sessionSignals.size,
            absorptionEvidence = absorption,
            structuralEvidence = structural,
            noveltyEvidence = novelty,
            predictabilityEvidence = predictability,
            arousalDivergenceEvidence = arousalDiv,
            functionalUtilityEvidence = funcUtil,
            hasDiscoveryOpportunity = hasOpportunity,
        )
    }

    private fun updateDimension(
        current: TraitDimensionState,
        observationY: Float,
    ): TraitDimensionState {
        val y = observationY.coerceIn(0f, 1f)
        val rawDelta = ALPHA_TRAIT * (y - current.observedMean)
        val clampedDelta = rawDelta.coerceIn(-MAX_STEP_PER_SESSION, MAX_STEP_PER_SESSION)
        val nextMean = (current.observedMean + clampedDelta).coerceIn(0f, 1f)
        val nextSessions = min(MAX_EFFECTIVE_SESSIONS, SESSION_DECAY * current.effectiveSessions + 1.0f)
        return TraitDimensionState(
            observedMean = nextMean,
            effectiveSessions = nextSessions,
        )
    }

    companion object {
        const val ALPHA_TRAIT = 0.035f
        const val MAX_STEP_PER_SESSION = 0.04f
        const val SESSION_DECAY = 0.992f
        const val MAX_EFFECTIVE_SESSIONS = 120.0f
    }
}
