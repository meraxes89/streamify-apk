package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsInteractionFact
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.RouteTransitionKind
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.config.WeightPolicy
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class LyricsViewObservation(
    val playIndex: Long,
    val dwellMs: Long,
    val atEpochMs: Long,
)

@Serializable
data class LyricsViewRingBuffer(
    val byTrack: Map<String, List<LyricsViewObservation>> = emptyMap(),
) {
    fun recentFor(
        trackId: String,
        nowEpochMs: Long,
    ): List<LyricsViewObservation> {
        val cutoff = nowEpochMs - FOURTEEN_DAYS_MS
        return byTrack[trackId].orEmpty().filter { it.atEpochMs >= cutoff }
    }

    fun record(
        trackId: String,
        playIndex: Long,
        dwellMs: Long,
        nowEpochMs: Long,
    ): LyricsViewRingBuffer {
        val cutoff = nowEpochMs - FOURTEEN_DAYS_MS
        val existing = byTrack[trackId].orEmpty().filter { it.atEpochMs >= cutoff }
        val updated = (existing + LyricsViewObservation(playIndex, dwellMs, nowEpochMs)).takeLast(4)
        val next = LinkedHashMap<String, List<LyricsViewObservation>>(byTrack.size + 1)
        next.putAll(byTrack)
        next.remove(trackId)
        next[trackId] = updated
        while (next.size > MAX_TRACKS) {
            val oldest = next.keys.firstOrNull() ?: break
            next.remove(oldest)
        }
        return LyricsViewRingBuffer(next)
    }

    companion object {
        const val FOURTEEN_DAYS_MS = 14L * 86_400_000L
        const val MAX_TRACKS = 256
    }
}

data class DisambiguationResult(
    val skipClass: SkipSemanticClass?,
    val lyricsClass: LyricsSemanticClass,
    val baseTasteDelta: Float,
    val lyricsBonus: Float,
    val withinPersonSkipZ: Float?,
    val boredomHint: Boolean = false,
    val satiationExpansionHint: Boolean = false,
)

object SignalDisambiguator {
    fun disambiguateSkip(
        signal: Signal.Skipped,
        baseline: UserBaselineSnapshot,
        isCognitiveShieldActive: Boolean,
        trackPriorAffinity: Float,
        trackLifetimeCompletions: Int,
        isExplicitlySaved: Boolean,
        recentBurstCount72h: Int,
        trackLinguistic: TrackLinguisticDescriptor,
        userLinguistic: UserLinguisticProfile,
        acousticSpace: AcousticSpace,
        weights: WeightPolicy,
    ): DisambiguationResult {
        val ctx = signal.playbackContext
        val lyricsRes = disambiguateLyrics(
            lyricsInteraction = signal.lyricsInteraction,
            legacyEngagedLyrics = signal.engagedLyrics,
            completionRatio = completionRatio(signal.playedMs, signal.durationMs),
            baseline = baseline,
            trackLinguistic = trackLinguistic,
            userLinguistic = userLinguistic,
            acousticSpace = acousticSpace,
            priorLyricsViews = emptyList(),
            currentPlayIndex = 0L,
        )

        val exit = signal.exitReason
        val skipZ = baseline.skipZ(isSkip = true)

        // Priority 1: OFFLINE_INTERRUPTION (App exit / playback error / system interrupt)
        if (exit == ExitReason.PLAYBACK_ERROR || exit == ExitReason.REPLACED_FROM_PAUSE) {
            return DisambiguationResult(
                skipClass = SkipSemanticClass.OFFLINE_INTERRUPTION,
                lyricsClass = lyricsRes.lyricsClass,
                baseTasteDelta = 0.0f,
                lyricsBonus = 0.0f,
                withinPersonSkipZ = skipZ,
            )
        }

        // Priority 2: SOCIAL_MISMATCH
        val routeTransition = ctx?.routeTransitionKind ?: RouteTransitionKind.NONE
        val msSinceRoute = ctx?.msSinceLastRouteChange
        val isSocialWindow = (routeTransition == RouteTransitionKind.PRIVATE_TO_SHARED ||
            signal.wasAutoResumedOnRouteConnect) &&
            (msSinceRoute == null || msSinceRoute <= 12_000L) &&
            signal.playedMs <= max(4_500L, baseline.skipLatencyP15Ms)
        if (isSocialWindow) {
            return DisambiguationResult(
                skipClass = SkipSemanticClass.SOCIAL_MISMATCH,
                lyricsClass = lyricsRes.lyricsClass,
                baseTasteDelta = 0.0f,
                lyricsBonus = 0.0f,
                withinPersonSkipZ = skipZ,
            )
        }

        // Priority 3: OUTRO_IMPATIENCE
        val ratio = completionRatio(signal.playedMs, signal.durationMs)
        val remainingMs = if (signal.durationMs > 0L) max(0L, signal.durationMs - signal.playedMs) else Long.MAX_VALUE
        val outroThreshold = max(0.78f, baseline.outroSkipRatio - 0.04f)
        val isOutro = ratio >= outroThreshold ||
            (signal.durationMs >= 60_000L && remainingMs <= 20_000L)
        if (isOutro) {
            val agency = initiationMultiplier(signal.initiationSource, weights)
            val baseOut = if (ratio >= 0.85f) 0.85f else 0.72f
            return DisambiguationResult(
                skipClass = SkipSemanticClass.OUTRO_IMPATIENCE,
                lyricsClass = lyricsRes.lyricsClass,
                baseTasteDelta = baseOut * agency + lyricsRes.bonus,
                lyricsBonus = lyricsRes.bonus,
                withinPersonSkipZ = skipZ,
            )
        }

        // Priority 4: VOCAL_ENTRY_SHIELD
        val comprehendedVocal = trackLinguistic.vocalMode.name != "INSTRUMENTAL" &&
            userLinguistic.comprehensionOf(trackLinguistic.domain) >= 0.55f
        val inVocalWindow = inVocalEntryWindow(signal.playedMs, signal.surfaceFacts)
        if (isCognitiveShieldActive && comprehendedVocal && inVocalWindow) {
            return DisambiguationResult(
                skipClass = SkipSemanticClass.VOCAL_ENTRY_SHIELD,
                lyricsClass = lyricsRes.lyricsClass,
                baseTasteDelta = 0.0f,
                lyricsBonus = 0.0f,
                withinPersonSkipZ = skipZ,
            )
        }

        // Priority 5: WRONG_MOMENT_FAVORITE
        val isBeloved = trackPriorAffinity >= 0.45f ||
            trackLifetimeCompletions >= 3 ||
            isExplicitlySaved
        if (isBeloved && signal.playedMs <= baseline.skipLatencyP35Ms && recentBurstCount72h < 6) {
            val raw = calibratedAversionWeight(signal, baseline, weights)
            return DisambiguationResult(
                skipClass = SkipSemanticClass.WRONG_MOMENT_FAVORITE,
                lyricsClass = lyricsRes.lyricsClass,
                baseTasteDelta = raw * 0.10f,
                lyricsBonus = 0.0f,
                withinPersonSkipZ = skipZ,
            )
        }

        // Priority 6: GENUINE_AVERSION
        return DisambiguationResult(
            skipClass = SkipSemanticClass.GENUINE_AVERSION,
            lyricsClass = lyricsRes.lyricsClass,
            baseTasteDelta = calibratedAversionWeight(signal, baseline, weights),
            lyricsBonus = 0.0f,
            withinPersonSkipZ = skipZ,
        )
    }

    fun disambiguatePlay(
        signal: Signal.Played,
        baseline: UserBaselineSnapshot,
        trackLinguistic: TrackLinguisticDescriptor,
        userLinguistic: UserLinguisticProfile,
        acousticSpace: AcousticSpace,
        priorLyricsViews: List<LyricsViewObservation>,
        currentPlayIndex: Long,
        weights: WeightPolicy,
    ): DisambiguationResult {
        val ratio = completionRatio(signal.playedMs, signal.durationMs)
        val agency = initiationMultiplier(signal.initiationSource, weights)
        val basePlay = when {
            ratio >= weights.fullPlayThresholdRatio.toFloat() -> {
                val raw = if (signal.isExplicitReplay) weights.repeatPlayWeight else weights.fullPlayWeight
                raw.toFloat()
            }
            ratio >= weights.satisfiedOutroMinRatio.toFloat() -> weights.satisfiedOutroWeight.toFloat()
            ratio >= weights.partialPlayMinRatio.toFloat() -> weights.partialPlayWeight.toFloat()
            else -> weights.minPlaybackWeight.toFloat()
        } * agency

        val lyricsRes = disambiguateLyrics(
            lyricsInteraction = signal.lyricsInteraction,
            legacyEngagedLyrics = signal.engagedLyrics,
            completionRatio = ratio,
            baseline = baseline,
            trackLinguistic = trackLinguistic,
            userLinguistic = userLinguistic,
            acousticSpace = acousticSpace,
            priorLyricsViews = priorLyricsViews,
            currentPlayIndex = currentPlayIndex,
        )

        val seekBonus = (signal.seekBackCount * weights.seekBackBonusPerSeek.toFloat())
            .coerceAtMost(weights.maxSeekBackBonus.toFloat())
        val savedBonus = if (signal.savedOrQueued) 0.35f else 0.0f
        return DisambiguationResult(
            skipClass = null,
            lyricsClass = lyricsRes.lyricsClass,
            baseTasteDelta = basePlay + lyricsRes.bonus + seekBonus + savedBonus,
            lyricsBonus = lyricsRes.bonus,
            withinPersonSkipZ = baseline.skipZ(isSkip = false),
            boredomHint = lyricsRes.boredomHint,
            satiationExpansionHint = lyricsRes.satiationExpansionHint,
        )
    }

    private data class LyricsRes(
        val lyricsClass: LyricsSemanticClass,
        val bonus: Float,
        val boredomHint: Boolean = false,
        val satiationExpansionHint: Boolean = false,
    )

    private fun disambiguateLyrics(
        lyricsInteraction: LyricsInteractionFact?,
        legacyEngagedLyrics: Boolean,
        completionRatio: Float,
        baseline: UserBaselineSnapshot,
        trackLinguistic: TrackLinguisticDescriptor,
        userLinguistic: UserLinguisticProfile,
        acousticSpace: AcousticSpace,
        priorLyricsViews: List<LyricsViewObservation>,
        currentPlayIndex: Long,
    ): LyricsRes {
        if (lyricsInteraction == null) {
            return if (legacyEngagedLyrics) {
                LyricsRes(LyricsSemanticClass.DEEP_RESONANCE, 0.25f)
            } else {
                LyricsRes(LyricsSemanticClass.NONE, 0.0f)
            }
        }
        if (lyricsInteraction.openCount <= 0) {
            return LyricsRes(LyricsSemanticClass.NONE, 0.0f)
        }

        val comprehension = userLinguistic.comprehensionOf(trackLinguistic.domain)
        val isForeignStudy = trackLinguistic.domain != LinguisticDomain.UNKNOWN &&
            trackLinguistic.domain != LinguisticDomain.INSTRUMENTAL &&
            comprehension < 0.55f &&
            trackLinguistic.vocalMode.name != "INSTRUMENTAL" &&
            (
                lyricsInteraction.seekBackWhileOpenCount >= 1 ||
                    lyricsInteraction.pauseWhileOpenCount >= 1 ||
                    lyricsInteraction.openCount >= 2 ||
                    lyricsInteraction.totalDwellMs >= baseline.lyricsDwellP65Ms
                )
        if (isForeignStudy) {
            return LyricsRes(LyricsSemanticClass.LANGUAGE_LEARNING, 0.35f)
        }

        val isBoredomGlance = lyricsInteraction.openCount == 1 &&
            lyricsInteraction.totalDwellMs < max(6_000L, baseline.lyricsDwellP25Ms) &&
            lyricsInteraction.closedBeforeTrackEnd &&
            lyricsInteraction.seekBackWhileOpenCount == 0 &&
            lyricsInteraction.pauseWhileOpenCount == 0 &&
            lyricsInteraction.scrollGestureCount <= 1
        if (isBoredomGlance) {
            return LyricsRes(LyricsSemanticClass.BOREDOM_GLANCE, 0.0f, boredomHint = true)
        }

        if (priorLyricsViews.size >= 2) {
            val prev2 = priorLyricsViews[priorLyricsViews.size - 2]
            val prev1 = priorLyricsViews[priorLyricsViews.size - 1]
            val gapPrev = max(1L, prev1.playIndex - prev2.playIndex).toFloat()
            val gapNow = max(1L, currentPlayIndex - prev1.playIndex).toFloat()
            if (gapNow > 1.5f * gapPrev &&
                lyricsInteraction.totalDwellMs < (0.70f * prev1.dwellMs).toLong()
            ) {
                return LyricsRes(LyricsSemanticClass.SATIATION_DECAY, 0.10f, satiationExpansionHint = true)
            }
        }

        val isDeepResonance = lyricsInteraction.totalDwellMs >= max(15_000L, baseline.lyricsDwellP50Ms) &&
            (
                !lyricsInteraction.closedBeforeTrackEnd ||
                    lyricsInteraction.scrollGestureCount >= 2 ||
                    acousticSpace == AcousticSpace.PRIVATE_BUBBLE
                )
        if (isDeepResonance) {
            val bonus = (0.45f + 0.20f * completionRatio.coerceIn(0f, 1f)).coerceIn(0.45f, 0.65f)
            return LyricsRes(LyricsSemanticClass.DEEP_RESONANCE, bonus)
        }

        return LyricsRes(LyricsSemanticClass.NONE, 0.12f)
    }

    private fun inVocalEntryWindow(
        playedMs: Long,
        surfaceFacts: TrackSurfaceFacts?,
    ): Boolean {
        val cue = surfaceFacts?.firstLyricCueMs
        return if (cue != null) {
            playedMs in (cue - 1_500L)..(cue + 10_000L)
        } else {
            playedMs in 6_000L..38_000L
        }
    }

    private fun calibratedAversionWeight(
        signal: Signal.Skipped,
        baseline: UserBaselineSnapshot,
        weights: WeightPolicy,
    ): Float {
        val latencyPct = baseline.skipLatencyPercentile(signal.playedMs)
        val speedFactor = (1.0f - 0.55f * latencyPct).coerceIn(0.45f, 1.0f)
        val skipCalibration = (0.42f / max(0.15f, baseline.skipRate)).coerceIn(0.55f, 1.45f)
        val agencyMult = when (signal.initiationSource) {
            InitiationSource.AUTOPLAY -> 0.55f
            InitiationSource.SEARCH,
            InitiationSource.LIBRARY,
            InitiationSource.QUEUE_MANUAL,
            -> 1.15f
            else -> 1.0f
        }
        return (-0.65f * speedFactor * skipCalibration * agencyMult).coerceIn(-1.05f, -0.20f)
    }

    private fun initiationMultiplier(
        source: InitiationSource,
        weights: WeightPolicy,
    ): Float = when (source) {
        InitiationSource.SEARCH -> weights.searchInitiationMultiplier.toFloat()
        InitiationSource.USER_TAP_SHELF,
        InitiationSource.LIBRARY,
        InitiationSource.QUEUE_MANUAL,
        InitiationSource.REPEAT,
        -> weights.deliberateInitiationMultiplier.toFloat()
        InitiationSource.AUTOPLAY -> weights.autoplayInitiationMultiplier.toFloat()
        InitiationSource.UNKNOWN -> 1.0f
    }

    private fun completionRatio(
        playedMs: Long,
        durationMs: Long,
    ): Float = if (durationMs > 0L) {
        (playedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0.5f
    }
}
