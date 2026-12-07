package com.streamify.brain.pillar2

import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackLifecycleEntry
import com.streamify.brain.api.TraitTendencyProfile
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Bounded per-track exposure lifecycle state machine (max 600 tracks) governing
 * slow-burn patience, graduated discovery, eudaimonic anchors, and rested revivals.
 */
@Serializable
data class TrackLifecycleLedger(
    val entries: Map<String, TrackLifecycleEntry> = emptyMap(),
) {
    fun entryFor(trackId: String): TrackLifecycleEntry? = entries[trackId]

    fun recordSignal(
        signal: InterpretedSignal,
        complexityH: Float,
        baselineSkipP25Ms: Long,
        baselineSkipP55Ms: Long,
        traits: TraitTendencyProfile,
        maxTracks: Int = MAX_LEDGER_TRACKS,
    ): TrackLifecycleLedger {
        val trackId = signal.trackIdOrNull() ?: return this
        val nowMs = signal.atEpochMs
        val dayEpoch = (nowMs / MS_PER_DAY).toInt()
        val prev = entries[trackId]
        val isVoluntary = signal.initiationSource != com.streamify.brain.api.InitiationSource.AUTOPLAY

        val prevDays = prev?.distinctActiveDays ?: 0
        val distinctDays = if (prev == null) 1 else if (dayEpoch > prev.lastActiveDayEpoch) prevDays + 1 else prevDays
        val firstDay = prev?.firstActiveDayEpoch?.takeIf { it > 0 } ?: dayEpoch
        val totalPlays = (prev?.totalPlayCount ?: 0) + 1
        val voluntaryPlays = (prev?.voluntaryPlayCount ?: 0) + if (isVoluntary) 1 else 0
        val recentSkips = if (signal.skipClass == SkipSemanticClass.GENUINE_AVERSION) {
            (prev?.recentSkipCount ?: 0) + 1
        } else {
            max(0, (prev?.recentSkipCount ?: 0) - 1)
        }
        val dwellRatio = if (signal.durationMs > 0L) {
            (signal.activePlayedMs.toFloat() / signal.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val maxDwell = max(prev?.maxPartialDwellRatio ?: 0f, dwellRatio)
        val eudaimonicMarker = (prev?.hasEudaimonicMarkers == true) ||
            signal.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE ||
            signal.seekBackCount >= 1 ||
            signal.eudaimonicImmunityApplied

        val currentState = prev?.state ?: ExposureLifecycleState.UNSEEN
        val nextExpCount = (prev?.exposureCount ?: 0) + 1
        val maxIncubation = maxIncubationExposures(traits)

        var nextState = currentState
        var rejectedUntil = prev?.rejectedUntilEpochMs ?: 0L

        val isEarlyAversion = signal.skipClass == SkipSemanticClass.GENUINE_AVERSION &&
            signal.activePlayedMs < baselineSkipP25Ms
        val isFastAversion = signal.skipClass == SkipSemanticClass.GENUINE_AVERSION &&
            signal.activePlayedMs < max(15_000L, baselineSkipP25Ms)
        val isTentativeSlowBurn = (signal.activePlayedMs >= max(25_000L, baselineSkipP55Ms) &&
            signal.skipClass != SkipSemanticClass.GENUINE_AVERSION) ||
            signal.skipClass == SkipSemanticClass.OFFLINE_INTERRUPTION ||
            signal.skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE
        val isGraduation = signal.isCompletedPlay ||
            signal.skipClass == SkipSemanticClass.OUTRO_IMPATIENCE ||
            signal.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE

        when (currentState) {
            ExposureLifecycleState.UNSEEN -> {
                nextState = when {
                    isEarlyAversion -> {
                        rejectedUntil = nowMs + REJECTED_BLOCK_MS
                        ExposureLifecycleState.REJECTED_AVERSION
                    }
                    isGraduation -> ExposureLifecycleState.ACTIVE_ASCENDING
                    complexityH >= 0.50f && isTentativeSlowBurn -> ExposureLifecycleState.SLOW_BURN_INCUBATING
                    else -> ExposureLifecycleState.ACTIVE_ASCENDING
                }
            }
            ExposureLifecycleState.SLOW_BURN_INCUBATING -> {
                nextState = when {
                    isFastAversion || nextExpCount > maxIncubation -> {
                        rejectedUntil = nowMs + REJECTED_BLOCK_MS
                        ExposureLifecycleState.REJECTED_AVERSION
                    }
                    isGraduation -> ExposureLifecycleState.ACTIVE_ASCENDING
                    else -> ExposureLifecycleState.SLOW_BURN_INCUBATING
                }
            }
            ExposureLifecycleState.REJECTED_AVERSION -> {
                if (nowMs >= rejectedUntil && isGraduation) {
                    nextState = ExposureLifecycleState.ACTIVE_ASCENDING
                }
            }
            ExposureLifecycleState.ACTIVE_ASCENDING,
            ExposureLifecycleState.SENSITIZATION_BURST,
            ExposureLifecycleState.SATIATING_EARWORM,
            ExposureLifecycleState.EUDAIMONIC_ANCHOR,
            ExposureLifecycleState.RESTED_REVIVAL,
            -> {
                val spanDays = (dayEpoch - firstDay).coerceAtLeast(0)
                val volRatio = voluntaryPlays.toFloat() / totalPlays.coerceAtLeast(1).toFloat()
                val recentSkipRate = recentSkips.toFloat() / totalPlays.coerceAtLeast(1).toFloat()
                if (distinctDays >= 4 && spanDays >= 14 && volRatio >= 0.60f && eudaimonicMarker && recentSkipRate < 0.15f) {
                    nextState = ExposureLifecycleState.EUDAIMONIC_ANCHOR
                } else if (currentState == ExposureLifecycleState.RESTED_REVIVAL && isGraduation) {
                    nextState = ExposureLifecycleState.ACTIVE_ASCENDING
                }
            }
        }

        val updated = (prev ?: TrackLifecycleEntry(trackId = trackId)).copy(
            state = nextState,
            exposureCount = nextExpCount,
            distinctActiveDays = distinctDays,
            lastActiveDayEpoch = max(prev?.lastActiveDayEpoch ?: 0, dayEpoch),
            firstActiveDayEpoch = firstDay,
            lastExposureEpochMs = max(prev?.lastExposureEpochMs ?: 0L, nowMs),
            maxPartialDwellRatio = maxDwell,
            complexityProxy = complexityH.coerceIn(0f, 1f),
            hasEudaimonicMarkers = eudaimonicMarker,
            voluntaryPlayCount = voluntaryPlays,
            totalPlayCount = totalPlays,
            recentSkipCount = recentSkips,
            rejectedUntilEpochMs = rejectedUntil,
        )
        return putWithEviction(updated, nowMs, maxTracks)
    }

    fun markState(
        trackId: String,
        newState: ExposureLifecycleState,
        nowEpochMs: Long,
        burnoutCooldownUntilEpochMs: Long? = null,
        loopCooldownUntilEpochMs: Long? = null,
        maxTracks: Int = MAX_LEDGER_TRACKS,
    ): TrackLifecycleLedger {
        val prev = entries[trackId] ?: TrackLifecycleEntry(trackId = trackId)
        val updated = prev.copy(
            state = newState,
            burnoutCooldownUntilEpochMs = burnoutCooldownUntilEpochMs ?: prev.burnoutCooldownUntilEpochMs,
            loopCooldownUntilEpochMs = loopCooldownUntilEpochMs ?: prev.loopCooldownUntilEpochMs,
        )
        return putWithEviction(updated, nowEpochMs, maxTracks)
    }

    /**
     * Records a passive scroll-past impression. Non-exploratory impressions never count against
     * `SLOW_BURN_INCUBATING`; spaced exploratory impressions retire after `6` ignores over `21d`.
     */
    fun recordImpression(
        trackId: String,
        nowEpochMs: Long,
        modes: SituationalModeDistribution,
        maxTracks: Int = MAX_LEDGER_TRACKS,
    ): TrackLifecycleLedger {
        val entry = entries[trackId] ?: return this
        if (entry.state != ExposureLifecycleState.SLOW_BURN_INCUBATING) return this
        if (modes.weightOf(SituationalMode.ACTIVE_EXPLORATION) < 0.30f) {
            return this
        }
        val spacingMs = (minSpacingHours(entry.exposureCount) * MS_PER_HOUR).toLong()
        if (entry.lastReintroImpressionEpochMs > 0L && nowEpochMs - entry.lastReintroImpressionEpochMs < spacingMs) {
            return this
        }
        val dayEpoch = (nowEpochMs / MS_PER_DAY).toInt()
        val prevWindowDay = entry.lastExploratoryIgnoreWindowDayEpoch
        val resetWindow = prevWindowDay <= 0 || (dayEpoch - prevWindowDay) > 21
        val nextIgnores = if (resetWindow) 1 else entry.exploratoryIgnoredImpressions + 1
        val firstIgnoreDay = if (resetWindow) dayEpoch else prevWindowDay
        val retired = nextIgnores >= 6
        val updated = entry.copy(
            lastReintroImpressionEpochMs = nowEpochMs,
            exploratoryIgnoredImpressions = nextIgnores,
            lastExploratoryIgnoreWindowDayEpoch = firstIgnoreDay,
            state = if (retired) ExposureLifecycleState.REJECTED_AVERSION else entry.state,
            rejectedUntilEpochMs = if (retired) nowEpochMs + REJECTED_BLOCK_MS else entry.rejectedUntilEpochMs,
        )
        return putWithEviction(updated, nowEpochMs, maxTracks)
    }

    /** Computes Feature #25 `slowBurnReintroBoost` in `[0f, +0.65f]`. */
    fun slowBurnReintroBoost(
        trackId: String,
        nowEpochMs: Long,
        modes: SituationalModeDistribution,
        policy: SessionPolicyVector,
        traits: TraitTendencyProfile,
    ): Float {
        if (modes.weightOf(SituationalMode.ACTIVE_EXPLORATION) < 0.30f || policy.noveltyBudget < 0.25f) {
            return 0f
        }
        val entry = entries[trackId] ?: return 0f
        if (entry.state != ExposureLifecycleState.SLOW_BURN_INCUBATING) return 0f
        val maxInc = maxIncubationExposures(traits)
        if (entry.exposureCount > maxInc) return 0f

        val minGapMs = (minSpacingHours(entry.exposureCount) * MS_PER_HOUR).toLong()
        val lastTouch = max(entry.lastExposureEpochMs, entry.lastReintroImpressionEpochMs)
        if (nowEpochMs - lastTouch < minGapMs) return 0f

        val progress = (0.35f + 0.30f * entry.maxPartialDwellRatio).coerceIn(0.35f, 0.65f)
        return progress
    }

    fun minSpacingHours(exposureCount: Int): Double {
        val e = exposureCount.coerceAtLeast(1)
        return min(168.0, 48.0 * 1.6.pow((e - 1).toDouble()))
    }

    fun maxIncubationExposures(traits: TraitTendencyProfile): Int {
        val u = traits.centeredVector()
        val uStruct = u[1]
        val uNov = u[2]
        return (6.0f + 4.0f * uStruct - 3.0f * uNov).roundToInt().coerceIn(4, 10)
    }

    fun eudaimonicAnchorIds(): Set<String> =
        entries.values.asSequence()
            .filter { it.state == ExposureLifecycleState.EUDAIMONIC_ANCHOR }
            .mapTo(HashSet()) { it.trackId }

    fun satiatingTrackIds(): Set<String> =
        entries.values.asSequence()
            .filter { it.state == ExposureLifecycleState.SATIATING_EARWORM }
            .mapTo(HashSet()) { it.trackId }

    private fun putWithEviction(
        entry: TrackLifecycleEntry,
        nowEpochMs: Long,
        maxTracks: Int,
    ): TrackLifecycleLedger {
        val map = LinkedHashMap(entries)
        map.remove(entry.trackId)
        map[entry.trackId] = entry
        if (map.size <= maxTracks) return TrackLifecycleLedger(map)

        // Evict REJECTED_AVERSION and stale SLOW_BURN_INCUBATING (> 45d) first; protect EUDAIMONIC_ANCHOR
        val staleCutoffMs = nowEpochMs - 45L * MS_PER_DAY
        val firstWave = map.entries
            .filter { (_, v) ->
                v.state == ExposureLifecycleState.REJECTED_AVERSION ||
                    (v.state == ExposureLifecycleState.SLOW_BURN_INCUBATING && v.lastExposureEpochMs < staleCutoffMs)
            }
            .sortedBy { it.value.lastExposureEpochMs }
            .map { it.key }
        for (k in firstWave) {
            if (map.size <= maxTracks) break
            map.remove(k)
        }
        if (map.size > maxTracks) {
            val secondWave = map.entries
                .filter { (_, v) -> v.state != ExposureLifecycleState.EUDAIMONIC_ANCHOR }
                .sortedBy { it.value.lastExposureEpochMs }
                .map { it.key }
            for (k in secondWave) {
                if (map.size <= maxTracks) break
                map.remove(k)
            }
        }
        while (map.size > maxTracks) {
            val eldest = map.keys.firstOrNull() ?: break
            map.remove(eldest)
        }
        return TrackLifecycleLedger(map)
    }

    companion object {
        const val MAX_LEDGER_TRACKS = 600
        private const val MS_PER_HOUR = 3_600_000L
        private const val MS_PER_DAY = 86_400_000L
        private const val REJECTED_BLOCK_MS = 90L * MS_PER_DAY
    }
}
