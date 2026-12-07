package com.streamify.brain.affect

import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SkipSemanticClass
import kotlin.math.min

/**
 * Recalibrated session appraiser grounded in Schäfer et al. (2014): continuous
 * duration-weighted session average (`0.60`) dominates over secondary peak (`0.20`) and
 * storm-penalized end (`0.20`), plus `+0.08` autonomic settling credit after `>= 20 min`
 * uninterrupted calm. Utility/offline/social-mismatch skips are excluded from storm penalties.
 */
internal class SessionAppraiser(
    private val idleGapMs: Long,
    private val maxHistory: Int,
) {
    private data class Current(
        val sessionKey: Long,
        val startedAtMs: Long,
        var lastAtMs: Long,
        var trackCount: Int = 0,
        var peakReward: Double = 0.0,
        var weightedRewardSum: Double = 0.0,
        var weightSum: Double = 0.0,
        val recentRewards: ArrayDeque<Double> = ArrayDeque(),
        val stormWindow: ArrayDeque<Boolean> = ArrayDeque(),
        var consecutiveCalmMs: Long = 0L,
        var calmTailCount: Int = 0,
        var dominantGoal: RegulationGoal = RegulationGoal.COMFORT,
    )

    private var current: Current? = null
    private val history = ArrayDeque<SessionAppraisal>()
    private var lastProtectiveCeilingAtMs: Long = Long.MIN_VALUE

    fun load(persisted: List<SessionAppraisal>) {
        history.clear()
        persisted.takeLast(maxHistory).forEach { history.addLast(it) }
        current = null
    }

    fun toPersisted(): List<SessionAppraisal> = history.toList()

    fun markProtectiveCeiling(nowEpochMs: Long) {
        lastProtectiveCeilingAtMs = nowEpochMs
    }

    fun currentStormCount(): Int = current?.stormWindow?.count { it } ?: 0

    /**
     * Feeds one played/skipped signal. [reward] is the post-update hedonic value in `0..1`.
     * Returns the appraisal of a session that just closed, if any.
     */
    fun ingest(
        signal: Signal,
        goal: RegulationGoal,
        reward: Double,
        nowEpochMs: Long,
        skipClass: SkipSemanticClass? = null,
        quarantineTier: QuarantineTier = QuarantineTier.NONE,
    ): SessionAppraisal? {
        val active = current
        var closedAppraisal: SessionAppraisal? = null
        val session = if (active == null || nowEpochMs - active.lastAtMs > idleGapMs) {
            closedAppraisal = close(active)
            Current(
                sessionKey = nowEpochMs,
                startedAtMs = nowEpochMs,
                lastAtMs = nowEpochMs,
            ).also { current = it }
        } else {
            active
        }

        session.lastAtMs = nowEpochMs
        session.dominantGoal = goal

        if (quarantineTier == QuarantineTier.HARD_QUARANTINE) {
            return closedAppraisal
        }

        val excludedSkip = skipClass == SkipSemanticClass.OFFLINE_INTERRUPTION ||
            skipClass == SkipSemanticClass.SOCIAL_MISMATCH ||
            skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD

        when (signal) {
            is Signal.Played -> {
                val durWeight = (signal.playedMs.toDouble() / 180_000.0).coerceIn(0.20, 1.50)
                val r = reward.coerceIn(0.0, 1.0)
                session.trackCount++
                session.peakReward = maxOf(session.peakReward, r)
                session.weightedRewardSum += durWeight * r
                session.weightSum += durWeight
                session.recentRewards.addLast(r)
                while (session.recentRewards.size > 2) session.recentRewards.removeFirst()

                session.stormWindow.addLast(false)
                while (session.stormWindow.size > 5) session.stormWindow.removeFirst()

                session.consecutiveCalmMs += signal.playedMs.coerceAtLeast(0L)
                session.calmTailCount++
            }
            is Signal.Skipped -> {
                if (excludedSkip) return closedAppraisal
                val ratio = ratio(signal.playedMs, signal.durationMs)
                val isStormSkip = skipClass == SkipSemanticClass.GENUINE_AVERSION ||
                    skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE ||
                    (skipClass == null && ratio < 0.20)
                val durWeight = (signal.playedMs.toDouble() / 180_000.0).coerceIn(0.20, 1.50)

                session.trackCount++
                session.weightedRewardSum += durWeight * reward.coerceIn(0.0, 1.0)
                session.weightSum += durWeight

                if (isStormSkip) {
                    session.stormWindow.addLast(true)
                    while (session.stormWindow.size > 5) session.stormWindow.removeFirst()
                    session.recentRewards.addLast(0.0)
                    while (session.recentRewards.size > 2) session.recentRewards.removeFirst()
                    if (skipClass != SkipSemanticClass.WRONG_MOMENT_FAVORITE) {
                        session.consecutiveCalmMs = 0L
                        session.calmTailCount = 0
                    }
                } else {
                    session.stormWindow.addLast(false)
                    while (session.stormWindow.size > 5) session.stormWindow.removeFirst()
                }
            }
            else -> Unit
        }
        return closedAppraisal
    }

    /** Closes the active session when it has gone idle (e.g. at refresh time). */
    fun flush(nowEpochMs: Long): SessionAppraisal? {
        val active = current ?: return null
        if (nowEpochMs - active.lastAtMs <= idleGapMs) return null
        val appraisal = close(active)
        current = null
        return appraisal
    }

    /** Closes the active session immediately (useful for tests or explicit session boundary hints). */
    fun closeActive(): SessionAppraisal? {
        val active = current ?: return null
        val appraisal = close(active)
        current = null
        return appraisal
    }

    fun lastAppraisal(): SessionAppraisal? = history.lastOrNull()

    /**
     * Trust-repair boost for the next launch after a poor session (`< 0.38`), unresolved skip storm,
     * or `PROTECTIVE_CEILING` within `18h`. Zero for calm/positive sessions.
     */
    fun openingSafeHarborBoost(nowEpochMs: Long = Long.MAX_VALUE): Double {
        val last = history.lastOrNull()
        val within18hFromLast = last != null &&
            (nowEpochMs == Long.MAX_VALUE || (nowEpochMs - last.endedAtMs) <= EIGHTEEN_HOURS_MS)
        val within18hFromCeiling = lastProtectiveCeilingAtMs != Long.MIN_VALUE &&
            (nowEpochMs == Long.MAX_VALUE || (nowEpochMs - lastProtectiveCeilingAtMs) <= EIGHTEEN_HOURS_MS)

        if (within18hFromCeiling) return 0.65
        if (last == null || !within18hFromLast) return 0.0
        if (last.peakEndScore >= 0.38 && !last.endedInSkipStorm) return 0.0
        val deficit = (0.38 - last.peakEndScore).coerceAtLeast(0.10)
        return (deficit * 2.0).coerceIn(0.20, 0.70)
    }

    private fun close(active: Current?): SessionAppraisal? {
        if (active == null || active.trackCount == 0) return null
        val rCont = if (active.weightSum > 0.0) {
            (active.weightedRewardSum / active.weightSum).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val rEnd = if (active.recentRewards.isEmpty()) 0.0 else active.recentRewards.average()
        val stormCount = active.stormWindow.count { it }
        val pStorm = if (stormCount >= 3) min(0.45, 0.15 * (stormCount - 2)) else 0.0
        val bSettle = if (active.consecutiveCalmMs >= TWENTY_MINUTES_MS && active.calmTailCount >= 4 && stormCount == 0) {
            0.08
        } else {
            0.0
        }
        val endAfterStorm = (rEnd - pStorm).coerceAtLeast(0.0)
        val appraised = (0.60 * rCont + 0.20 * active.peakReward + 0.20 * endAfterStorm + bSettle)
            .coerceIn(0.0, 1.0)

        val appraisal = SessionAppraisal(
            sessionKey = active.sessionKey,
            startedAtMs = active.startedAtMs,
            endedAtMs = active.lastAtMs,
            trackCount = active.trackCount,
            peakReward = active.peakReward,
            endReward = endAfterStorm,
            peakEndScore = appraised,
            endedInSkipStorm = stormCount >= 3,
            dominantGoal = active.dominantGoal,
        )
        history.addLast(appraisal)
        while (history.size > maxHistory) history.removeFirst()
        return appraisal
    }

    private fun ratio(playedMs: Long, durationMs: Long): Double =
        if (durationMs > 0L) (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5) else 0.0

    companion object {
        private const val TWENTY_MINUTES_MS = 20L * 60_000L
        private const val EIGHTEEN_HOURS_MS = 18L * 3_600_000L
    }
}
