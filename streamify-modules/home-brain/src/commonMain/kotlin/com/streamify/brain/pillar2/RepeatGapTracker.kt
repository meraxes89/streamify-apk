package com.streamify.brain.pillar2

import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackLifecycleEntry
import com.streamify.brain.api.TraitTendencyProfile
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

@Serializable
data class RepeatGapEntry(
    val trackId: String,
    val playEpochsMs: List<Long> = emptyList(),
    val gapHours: List<Float> = emptyList(),
    val consecutiveLoopCount: Int = 0,
    val hasMidSkipDuringBurst: Boolean = false,
    val hasSatiationDecaySignal: Boolean = false,
    val lastUpdatedEpochMs: Long = 0L,
)

data class RepeatGapEvaluation(
    val tracker: RepeatGapTracker,
    val burnoutDetected: Boolean = false,
    val burnoutCooldownMs: Long = 0L,
    val sensitizationBurst: Boolean = false,
    val activeLoopTrackId: String? = null,
    val loopExitedTrackId: String? = null,
)

/**
 * Tracks inter-play gaps for high-frequency repeats (`<= 80` tracks) to separate
 * Kapoor/Benson earworm burnout from neurodivergent hyperfocus loops and eudaimonic anchors.
 */
@Serializable
data class RepeatGapTracker(
    val entries: Map<String, RepeatGapEntry> = emptyMap(),
    val activeLoopTrackId: String? = null,
    val activeLoopCount: Int = 0,
) {
    fun recordSignal(
        signal: InterpretedSignal,
        lifecycleEntry: TrackLifecycleEntry?,
        modes: SituationalModeDistribution,
        traits: TraitTendencyProfile,
        maxTracks: Int = MAX_REPEAT_GAP_TRACKS,
    ): RepeatGapEvaluation {
        val trackId = signal.trackIdOrNull() ?: return RepeatGapEvaluation(tracker = this)
        val nowMs = signal.atEpochMs
        var exitedLoopTrack: String? = null
        var nextLoopTrack = activeLoopTrackId
        var nextLoopCount = activeLoopCount

        // Detect clean exit when user manually switches to a different track after >= 5 loop plays
        val isManualSwitch = signal.initiationSource != InitiationSource.AUTOPLAY &&
            activeLoopTrackId != null &&
            activeLoopTrackId != trackId
        if (isManualSwitch && activeLoopCount >= 5) {
            exitedLoopTrack = activeLoopTrackId
            nextLoopTrack = null
            nextLoopCount = 0
        } else if (activeLoopTrackId == trackId) {
            nextLoopCount = max(activeLoopCount + 1, signal.loopIndex)
        } else if (signal.loopIndex >= 2) {
            nextLoopTrack = trackId
            nextLoopCount = signal.loopIndex
        } else if (signal.initiationSource != InitiationSource.AUTOPLAY) {
            nextLoopTrack = null
            nextLoopCount = 0
        }

        val prev = entries[trackId]
        val isSkip = signal.skipClass == SkipSemanticClass.GENUINE_AVERSION || signal.isFastSkipSignal
        val isMidSkip = isSkip && signal.activePlayedMs >= 20_000L
        val isSatiationLyrics = signal.lyricsClass == LyricsSemanticClass.SATIATION_DECAY ||
            signal.lyricsClass == LyricsSemanticClass.BOREDOM_GLANCE

        val nextPlayTimes = if (!signal.isFastSkipSignal) {
            ((prev?.playEpochsMs ?: emptyList()) + nowMs).takeLast(12)
        } else {
            prev?.playEpochsMs ?: emptyList()
        }

        val nextGaps = if (!signal.isFastSkipSignal && prev != null && prev.playEpochsMs.isNotEmpty()) {
            val lastPlay = prev.playEpochsMs.last()
            val gapH = ((nowMs - lastPlay).coerceAtLeast(0L).toFloat() / MS_PER_HOUR.toFloat())
            (prev.gapHours + gapH).takeLast(6)
        } else {
            prev?.gapHours ?: emptyList()
        }

        val updatedEntry = RepeatGapEntry(
            trackId = trackId,
            playEpochsMs = nextPlayTimes,
            gapHours = nextGaps,
            consecutiveLoopCount = if (nextLoopTrack == trackId) nextLoopCount else 0,
            hasMidSkipDuringBurst = (prev?.hasMidSkipDuringBurst == true) || isMidSkip,
            hasSatiationDecaySignal = (prev?.hasSatiationDecaySignal == true) || isSatiationLyrics,
            lastUpdatedEpochMs = nowMs,
        )

        val plays72h = nextPlayTimes.count { nowMs - it <= 72L * MS_PER_HOUR }
        val plays24h = nextPlayTimes.count { nowMs - it <= 24L * MS_PER_HOUR }
        val minGap = nextGaps.minOrNull() ?: Float.MAX_VALUE
        val rGap = gapExpansionRatio(nextGaps)
        val isEudaimonic = lifecycleEntry?.state == ExposureLifecycleState.EUDAIMONIC_ANCHOR ||
            lifecycleEntry?.hasEudaimonicMarkers == true
        val distinctDays = lifecycleEntry?.distinctActiveDays ?: 1

        val u = traits.centeredVector()
        val uNovelty = u[2]
        val uPredictability = u[3]
        val uArousal = u[4]

        val isBurst = plays72h >= 5 && minGap <= 6.0f
        val burnoutSignal = (rGap >= 2.2f && distinctDays <= 3 && !isEudaimonic) ||
            (plays72h >= 6 && (updatedEntry.hasMidSkipDuringBurst || isMidSkip) && !isEudaimonic) ||
            (updatedEntry.hasSatiationDecaySignal || isSatiationLyrics) ||
            (uNovelty > 0.15f && !isEudaimonic && distinctDays <= 3 && plays72h >= 10)

        val burnoutDetected = isBurst && burnoutSignal
        val burnoutCooldown = if (burnoutDetected) {
            if (plays72h >= 8) 14L * MS_PER_DAY else 7L * MS_PER_DAY
        } else {
            0L
        }

        // Check hyperfocus loop protection activation
        val loopEligibleModeOrTrait = modes.weightOf(SituationalMode.COGNITIVE_SHIELD) >= 0.30f ||
            uArousal > 0.05f ||
            uPredictability > 0.05f
        val loopActive = if (signal.skipClass == SkipSemanticClass.GENUINE_AVERSION) {
            false
        } else if (loopEligibleModeOrTrait && (nextLoopCount >= 2 || plays24h >= 3)) {
            true
        } else {
            false
        }
        val resolvedLoopTrack = if (loopActive) (nextLoopTrack ?: trackId) else null

        val nextMap = LinkedHashMap(entries)
        nextMap.remove(trackId)
        nextMap[trackId] = updatedEntry
        while (nextMap.size > maxTracks) {
            val eldest = nextMap.keys.firstOrNull() ?: break
            nextMap.remove(eldest)
        }

        return RepeatGapEvaluation(
            tracker = RepeatGapTracker(
                entries = nextMap,
                activeLoopTrackId = resolvedLoopTrack,
                activeLoopCount = if (resolvedLoopTrack != null) max(nextLoopCount, plays24h) else 0,
            ),
            burnoutDetected = burnoutDetected,
            burnoutCooldownMs = burnoutCooldown,
            sensitizationBurst = isBurst && !burnoutDetected,
            activeLoopTrackId = resolvedLoopTrack,
            loopExitedTrackId = exitedLoopTrack,
        )
    }

    fun gapExpansionRatio(gaps: List<Float>): Float {
        if (gaps.size < 4) return 1.0f
        val recent = median2(gaps[gaps.size - 1], gaps[gaps.size - 2])
        val baselineList = gaps.subList(0, gaps.size - 2).takeLast(3)
        val base = max(0.25f, medianList(baselineList))
        return recent / base
    }

    private fun median2(a: Float, b: Float): Float = (a + b) * 0.5f

    private fun medianList(values: List<Float>): Float {
        if (values.isEmpty()) return 0.25f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
    }

    companion object {
        const val MAX_REPEAT_GAP_TRACKS = 80
        private const val MS_PER_HOUR = 3_600_000L
        private const val MS_PER_DAY = 86_400_000L
    }
}
