/**
 * Local trigger frequency caps and cooldowns: event matching, predicate gating, cooldown,
 * session gap and a rolling 24h daily cap, with per-trigger bookkeeping persisted under
 * DEVICE_PERSISTED storage.
 */
package com.streamify.sdui.core.trigger

import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiTriggerSpec
import com.streamify.sdui.core.expr.SduiEvalScope
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStoragePort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Eligibility verdict for one trigger check. [Suppressed] carries the [Reason] and a numeric
 * [detail] where meaningful (remaining cooldown/gap milliseconds, or the current window count
 * for DAILY_CAP).
 */
sealed interface SduiTriggerDecision {
    /** All checks passed; the caller may fire and [SduiTriggerEngine.recordImpression]. */
    object Eligible : SduiTriggerDecision

    /** Suppressed; see [Reason]. */
    data class Suppressed(val reason: Reason, val detail: Long? = null) : SduiTriggerDecision

    /** Why a trigger was suppressed. */
    enum class Reason {
        /** The checked event does not equal the trigger's event. */
        EVENT_MISMATCH,

        /** The trigger's conditions evaluated false. */
        CONDITIONS_FALSE,

        /** The last firing is still within cooldownMs. */
        COOLDOWN,

        /** The rolling-24h window is at maxPerDay. */
        DAILY_CAP,

        /** The last firing is still within minSessionGapMs. */
        SESSION_GAP,

        /** Trigger cascade exceeded MAX_CASCADE_DEPTH hops. */
        CASCADE_LIMIT,
    }
}

/**
 * Trigger eligibility and bookkeeping engine.
 *
 * Per-trigger state (`lastFiredAt`, `windowStart`, `count`) is cached in memory under [mutex]
 * and mirrored to DEVICE_PERSISTED storage keys `"sdui.trigger.<triggerId>.<field>"`; storage
 * IO always runs outside the mutex. [minSessionGapMs] compares against `lastFiredAt` with the
 * same mechanic as the cooldown (single persisted timestamp — documented simplification).
 */
class SduiTriggerEngine(
    private val clock: SduiClockPort,
    private val storage: SduiStoragePort,
) {

    private val mutex = Mutex()
    private val ioMutex = Mutex()
    private val evaluator = SduiExprEvaluator()
    private val registered = LinkedHashSet<String>()
    private val stats = HashMap<String, TriggerStats>()
    private val triggerGen = HashMap<String, Long>()
    private var nextGen = 0L

    /**
     * Registers [triggerId] so [reset] can clear its persisted bookkeeping; called by the
     * runtime while hydrating a document.
     */
    suspend fun register(triggerId: String) {
        if (triggerId.isBlank()) return
        mutex.withLock { registered.add(triggerId) }
    }

    /**
     * Checks [trigger] against [event] (exact string match) and the state snapshot [state]:
     * conditions first (if declared), then cooldown (lastFiredAt 0 = never fired), then the
     * session gap with the same mechanic, then the daily cap over the rolling 24h window
     * (the window anchor resets when older than 24h; `windowStart <= 0` starts a fresh window).
     * Checks run in that order and the first failure wins.
     */
    suspend fun isEligible(
        trigger: SduiTriggerSpec,
        event: String,
        state: Map<String, SduiValue>,
        cascadeDepth: Int = 0,
    ): SduiTriggerDecision {
        if (cascadeDepth >= MAX_CASCADE_DEPTH) {
            return SduiTriggerDecision.Suppressed(
                SduiTriggerDecision.Reason.CASCADE_LIMIT,
                cascadeDepth.toLong(),
            )
        }
        if (trigger.event != event) {
            return SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.EVENT_MISMATCH, null)
        }
        val conditions = trigger.conditions
        if (conditions != null) {
            val conditionsHold = evaluator.evaluate(conditions, MapEvalScope(state))
            if (!conditionsHold) {
                return SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.CONDITIONS_FALSE, null)
            }
        }
        val snapshot = snapshotStats(trigger.triggerId)
        val now = clock.nowMs()
        val lastFiredAt = snapshot.lastFiredAt
        if (trigger.cooldownMs > 0 && lastFiredAt > 0) {
            val elapsed = now - lastFiredAt
            if (elapsed < trigger.cooldownMs) {
                return SduiTriggerDecision.Suppressed(
                    SduiTriggerDecision.Reason.COOLDOWN,
                    trigger.cooldownMs - elapsed,
                )
            }
        }
        if (trigger.minSessionGapMs > 0 && lastFiredAt > 0) {
            val elapsed = now - lastFiredAt
            if (elapsed < trigger.minSessionGapMs) {
                return SduiTriggerDecision.Suppressed(
                    SduiTriggerDecision.Reason.SESSION_GAP,
                    trigger.minSessionGapMs - elapsed,
                )
            }
        }
        if (trigger.maxPerDay > 0) {
            var windowStart = snapshot.windowStart
            var count = snapshot.count
            if (windowStart <= 0L || now - windowStart > WINDOW_MS) {
                windowStart = now
                count = 0
            }
            if (count >= trigger.maxPerDay) {
                return SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.DAILY_CAP, count.toLong())
            }
        }
        return SduiTriggerDecision.Eligible
    }

    /**
     * Records one firing: normalizes the rolling window (expired anchor -> fresh window at now,
     * count reset), sets `lastFiredAt = now`, increments the count, then persists all three
     * under DEVICE_PERSISTED (IO outside the mutex).
     */
    suspend fun recordImpression(trigger: SduiTriggerSpec) {
        val now = clock.nowMs()
        val id = trigger.triggerId
        val live = currentStats(id)
        var writeGen = 0L
        val committed = mutex.withLock {
            var windowStart = live.windowStart
            var count = live.count
            if (windowStart <= 0L || now - windowStart > WINDOW_MS) {
                windowStart = now
                count = 0
            }
            live.lastFiredAt = now
            live.windowStart = windowStart
            live.count = count + 1
            writeGen = ++nextGen
            triggerGen[id] = writeGen
            Triple(now, windowStart, count + 1)
        }
        ioMutex.withLock {
            val isLatest = mutex.withLock { triggerGen[id] == writeGen }
            if (isLatest) {
                storage.write(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "lastFiredAt"), committed.first.toString())
                storage.write(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "windowStart"), committed.second.toString())
                storage.write(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "count"), committed.third.toString())
            }
        }
    }

    /**
     * "Reset Promos & Nudges" support: deletes the persisted bookkeeping of every registered
     * or recorded trigger id and drops the in-memory mirror entirely.
     */
    suspend fun reset() {
        val idsWithGen = mutex.withLock {
            val allIds = LinkedHashSet<String>(registered.size + stats.size).apply {
                addAll(registered)
                addAll(stats.keys)
            }
            stats.clear()
            allIds.map { id ->
                val gen = ++nextGen
                triggerGen[id] = gen
                id to gen
            }
        }
        ioMutex.withLock {
            for ((id, gen) in idsWithGen) {
                val isLatest = mutex.withLock { triggerGen[id] == gen }
                if (isLatest) {
                    storage.delete(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "lastFiredAt"))
                    storage.delete(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "windowStart"))
                    storage.delete(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "count"))
                }
            }
        }
    }

    // ------------------------------------------------------------------ private helpers

    /** Map-backed scope for condition evaluation against a state snapshot. */
    private class MapEvalScope(private val values: Map<String, SduiValue>) : SduiEvalScope {
        override fun read(ref: String): SduiValue = values[ref] ?: SduiValue.Null
    }

    /** Mutable per-trigger bookkeeping; only touched while holding [mutex]. */
    private class TriggerStats(
        var lastFiredAt: Long,
        var windowStart: Long,
        var count: Int,
    )

    /** Returns the live cached stats instance, lazily loading from storage (IO outside lock). */
    private suspend fun currentStats(id: String): TriggerStats {
        mutex.withLock {
            stats[id]?.let { return it }
        }
        val loaded = readStatsFromStorage(id)
        return mutex.withLock { stats.getOrPut(id) { loaded } }
    }

    /** Returns a detached copy safe to read without the mutex. */
    private suspend fun snapshotStats(id: String): TriggerStats {
        val live = currentStats(id)
        return mutex.withLock { TriggerStats(live.lastFiredAt, live.windowStart, live.count) }
    }

    private suspend fun readStatsFromStorage(id: String): TriggerStats {
        val lastFiredAt = storage.read(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "lastFiredAt"))
            ?.toLongOrNull() ?: 0L
        val windowStart = storage.read(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "windowStart"))
            ?.toLongOrNull() ?: 0L
        val count = storage.read(SduiStateScope.DEVICE_PERSISTED, storageKey(id, "count"))
            ?.toIntOrNull() ?: 0
        return TriggerStats(lastFiredAt, windowStart, count)
    }

    private fun storageKey(id: String, field: String): String = "sdui.trigger.$id.$field"

    private companion object {
        const val WINDOW_MS: Long = 24L * 60L * 60L * 1000L
        const val MAX_CASCADE_DEPTH: Int = 8
    }
}
