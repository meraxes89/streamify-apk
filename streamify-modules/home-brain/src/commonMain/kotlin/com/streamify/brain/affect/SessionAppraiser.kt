package com.streamify.brain.affect

import com.streamify.brain.api.Signal
import kotlin.math.min

/**
 * Kahneman's Peak-End rule at the boundary where memory actually consolidates: the session.
 * Tracks the running peak and the final two tracks, penalizes a skip-storm exit, and exposes the
 * previous session's appraisal so the next launch can repair trust instead of taking risks.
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
        val recentRewards: ArrayDeque<Double> = ArrayDeque(),
        var skipStorm: Int = 0,
        var dominantGoal: RegulationGoal = RegulationGoal.COMFORT,
    )

    private var current: Current? = null
    private val history = ArrayDeque<SessionAppraisal>()

    fun load(persisted: List<SessionAppraisal>) {
        history.clear()
        persisted.takeLast(maxHistory).forEach { history.addLast(it) }
        current = null
    }

    fun toPersisted(): List<SessionAppraisal> = history.toList()

    /**
     * Feeds one played/skipped signal. [reward] is the post-update hedonic value in `0..1`.
     * Returns the appraisal of a session that just closed, if any.
     */
    fun ingest(
        signal: Signal,
        goal: RegulationGoal,
        reward: Double,
        nowEpochMs: Long,
    ): SessionAppraisal? {
        val active = current
        var closedAppraisal: SessionAppraisal? = null
        val closed = if (active == null || nowEpochMs - active.lastAtMs > idleGapMs) {
            closedAppraisal = close(active)
            Current(
                sessionKey = nowEpochMs,
                startedAtMs = nowEpochMs,
                lastAtMs = nowEpochMs,
            ).also { current = it }
        } else {
            active
        }

        closed.lastAtMs = nowEpochMs
        closed.dominantGoal = goal
        when (signal) {
            is Signal.Played -> {
                closed.trackCount++
                closed.peakReward = maxOf(closed.peakReward, reward)
                closed.recentRewards.addLast(reward)
                while (closed.recentRewards.size > 2) closed.recentRewards.removeFirst()
                if (ratio(signal.playedMs, signal.durationMs) >= 0.85) closed.skipStorm = 0
            }
            is Signal.Skipped -> {
                closed.trackCount++
                if (ratio(signal.playedMs, signal.durationMs) < 0.20) {
                    closed.skipStorm++
                    closed.recentRewards.addLast(0.0)
                    while (closed.recentRewards.size > 2) closed.recentRewards.removeFirst()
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

    fun lastAppraisal(): SessionAppraisal? = history.lastOrNull()

    /**
     * Trust-repair boost for the next launch after a poor ending. Zero for a good session.
     */
    fun openingSafeHarborBoost(): Double {
        val last = history.lastOrNull() ?: return 0.0
        if (last.peakEndScore >= 0.35) return 0.0
        return ((0.35 - last.peakEndScore) * 2.0).coerceIn(0.0, 0.7)
    }

    private fun close(active: Current?): SessionAppraisal? {
        if (active == null || active.trackCount == 0) return null
        val endReward = if (active.recentRewards.isEmpty()) 0.0 else active.recentRewards.average()
        val penalizedEnd = endReward * (1.0 - 0.5 * min(1.0, active.skipStorm / 3.0))
        val peakEnd = (0.7 * active.peakReward + 0.3 * penalizedEnd).coerceIn(0.0, 1.0)
        val appraisal = SessionAppraisal(
            sessionKey = active.sessionKey,
            startedAtMs = active.startedAtMs,
            endedAtMs = active.lastAtMs,
            trackCount = active.trackCount,
            peakReward = active.peakReward,
            endReward = penalizedEnd,
            peakEndScore = peakEnd,
            endedInSkipStorm = active.skipStorm >= 3,
            dominantGoal = active.dominantGoal,
        )
        history.addLast(appraisal)
        while (history.size > maxHistory) history.removeFirst()
        return appraisal
    }

    private fun ratio(playedMs: Long, durationMs: Long): Double =
        if (durationMs > 0L) (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5) else 0.0
}
