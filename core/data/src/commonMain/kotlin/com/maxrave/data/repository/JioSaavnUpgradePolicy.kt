package com.maxrave.data.repository

import com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION
import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.SaavnResolution
import com.maxrave.domain.repository.SaavnUpgradeBudgets
import com.maxrave.domain.repository.SaavnVerdict
import com.maxrave.domain.repository.UpgradeOrigin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One persisted upgrade-attempt outcome for a track (#557), as read from the attempt store. */
internal data class SaavnAttemptRecord(
    val videoId: String,
    val checkedAtMs: Long,
    val outcome: SaavnAttemptOutcome,
)

/**
 * The cached-format facts the upgrade gate decides from. Deliberately a snapshot, not
 * the Room entity: the gate must also work when the row's URL has long expired (its
 * bitrate/mimeType still prove what the cached bytes are and what Saavn must beat).
 */
internal data class FormatSnapshot(
    val itag: Int,
    val bitrateBps: Int?,
    val mimeType: String?,
)

/**
 * Pure upgrade policy for cached tracks (#557), separated from `StreamRepositoryImpl`
 * like [JioSaavnPolicy] so every rule is unit-testable without a player, a database
 * or a network. The gate picks how an upgrade attempt may run:
 *
 * - [UpgradeGate.RunSaavnOnly]: a warm YouTube row already proves the served bitrate
 *   and the local song row carries the matcher metadata, so asking Saavn alone
 *   (~180–450 ms p50) replaces a YouTube `player()` call that would only re-learn
 *   facts already on disk.
 * - [UpgradeGate.RunParallelRace]: no usable row (0006-purged, never resolved, or
 *   bitrate unknown) — fall through to the shared `getStream` race.
 * - [UpgradeGate.Skip]: an attempt is not due; the caller serves the warm cache
 *   with zero added latency. Offline skips are never stamped.
 */
internal object JioSaavnUpgradePolicy {

    /** Caller-visible wait on a cold-jump upgrade attempt before falling back to warm cache. */
    const val BLOCKING_UPGRADE_TIMEOUT_MS: Long = SaavnUpgradeBudgets.BLOCKING_MS

    /** Detached cap for the same attempt once the caller has stopped waiting. */
    const val FULL_RACE_TIMEOUT_MS: Long = SaavnUpgradeBudgets.FULL_MS

    /** Consecutive transient failures that open the process-wide circuit breaker. */
    const val CIRCUIT_FAILURE_THRESHOLD = 3

    /** How long the circuit breaker stays open once tripped. */
    const val CIRCUIT_OPEN_MS = 5L * 60_000

    /** YouTube rows at or above this bitrate are never worth displacing (Premium Opus). */
    const val PREMIUM_BITRATE_BPS = 256_000

    fun evaluateGate(
        saavnEnabled: Boolean,
        upgradeEnabled: Boolean,
        isOnline: Boolean,
        circuitOpen: Boolean,
        nowMs: Long,
        existingRow: FormatSnapshot?,
        hasLocalSongMeta: Boolean,
        lastAttempt: SaavnAttemptRecord?,
    ): UpgradeGate {
        if (!saavnEnabled || !upgradeEnabled) return UpgradeGate.Skip("disabled")
        if (!isOnline) return UpgradeGate.Skip("offline")
        if (circuitOpen) return UpgradeGate.Skip("circuit_open")
        if (!isAttemptDue(lastAttempt, nowMs)) return UpgradeGate.Skip("ttl:${lastAttempt?.outcome}")
        val bitrateBps = existingRow?.bitrateBps
        // Only a YouTube row can be premium-displaced; a Saavn row's own bitrate
        // must never suppress its URL refresh (#557 phase 2 mid-track path).
        if (existingRow != null && existingRow.itag > 0 && bitrateBps != null && bitrateBps >= PREMIUM_BITRATE_BPS) {
            return UpgradeGate.Skip("premium_bitrate")
        }
        return if (
            existingRow != null &&
            existingRow.itag > 0 &&
            bitrateBps != null &&
            !existingRow.mimeType.isNullOrBlank() &&
            hasLocalSongMeta
        ) {
            UpgradeGate.RunSaavnOnly
        } else {
            UpgradeGate.RunParallelRace
        }
    }

    /**
     * Whether a stored bitrate verdict still describes the warm row (ADR-026):
     * all three must hold — the verdict was written under the current rule
     * version, it has not expired (14-day TTL), and the row it was judged
     * against is unchanged, so re-asking Saavn would only reproduce the same
     * rejection. A legacy/unversioned, expired, or differently-judged verdict
     * is re-judged by a fresh attempt.
     */
    fun isBitrateVerdictCurrent(
        resolution: SaavnResolution?,
        rowBitrateBps: Int?,
        nowMs: Long,
    ): Boolean =
        resolution?.verdict == SaavnVerdict.BITRATE_REJECTED &&
            resolution.ruleVersion == CURRENT_SAAVN_VERDICT_RULE_VERSION &&
            resolution.judgedAgainstBitrateBps != null &&
            rowBitrateBps == resolution.judgedAgainstBitrateBps &&
            resolution.matchedAtMs <= nowMs &&
            resolution.expiresAtMs > nowMs

    /**
     * Self-rejection guard (ADR-026): a `BITRATE_REJECTED` verdict may only be
     * persisted against a YouTube row (`itag > 0`). Judging Saavn against its
     * own itag-0 row is how pre-0019 rows poisoned the store; a null itag
     * (no row snapshot) may persist — the verdict then re-judges on any row.
     */
    fun shouldPersistBitrateVerdict(rowItag: Int?): Boolean = rowItag == null || rowItag > 0

    /**
     * Where an attempt outcome is stamped (ADR-026 origin isolation): only a
     * foreground miss earns the persistent 4-hour `NO_MATCH` stamp; a
     * background miss (prefetch/scan speculation) goes to the short-lived
     * in-memory cache instead, so it can never freeze the user's actual play.
     * Every other outcome stamps the attempt store regardless of origin.
     */
    fun stampTarget(
        origin: UpgradeOrigin,
        outcome: SaavnAttemptOutcome,
    ): StampTarget =
        if (outcome == SaavnAttemptOutcome.NO_MATCH && origin != UpgradeOrigin.FOREGROUND_PLAY) {
            StampTarget.BACKGROUND_MISS_CACHE
        } else {
            StampTarget.ATTEMPT_STORE
        }

    /** Whether a new attempt may run given the last stamped outcome. `SAAVN_WON` never suppresses. */
    fun isAttemptDue(
        lastAttempt: SaavnAttemptRecord?,
        nowMs: Long,
    ): Boolean {
        if (lastAttempt == null) return true
        // Future-dated stamps (wall clock moved backwards) are due now —
        // a rollback must not extend a freeze (ADR-030 review #14).
        if (lastAttempt.checkedAtMs > nowMs) return true
        val ttlMs = lastAttempt.outcome.ttlMs
        return ttlMs <= 0L || nowMs - lastAttempt.checkedAtMs >= ttlMs
    }
}

/** Where an attempt outcome is recorded; see [JioSaavnUpgradePolicy.stampTarget]. */
internal enum class StampTarget {
    /** The persistent attempt store (survives process death). */
    ATTEMPT_STORE,

    /** The in-memory [BackgroundMissCache] consulted only by background origins. */
    BACKGROUND_MISS_CACHE,
}

/**
 * In-memory 30-minute miss cache for background upgrade origins (ADR-026):
 * prefetch/scan misses land here instead of the persistent attempt store, so a
 * speculative failure cannot suppress the foreground play that follows — while
 * repeated background sweeps still avoid re-asking about the same track for
 * half an hour. Foreground plays never consult it. Process-scoped by design:
 * entries die with the process, exactly like the circuit breaker.
 */
internal class BackgroundMissCache {
    private val mutex = Mutex()
    private val misses = LinkedHashMap<String, Long>()

    /** True when [videoId] missed within [BACKGROUND_MISS_TTL_MS] of [nowMs]. */
    suspend fun isFresh(
        videoId: String,
        nowMs: Long,
    ): Boolean =
        mutex.withLock {
            val atMs = misses[videoId] ?: return@withLock false
            // Future-dated (wall clock moved backwards): never fresh — a
            // rollback must not un-expire entries (ADR-030 review #14).
            if (atMs > nowMs || nowMs - atMs >= BACKGROUND_MISS_TTL_MS) {
                misses.remove(videoId)
                return@withLock false
            }
            true
        }

    suspend fun record(
        videoId: String,
        nowMs: Long,
    ) {
        mutex.withLock {
            // Re-insert at the tail: a refreshed entry must not keep its
            // original FIFO position and self-evict at the cap (ADR-030 #14).
            misses.remove(videoId)
            misses[videoId] = nowMs
            // Bound the cache: evict expired entries on write, then eldest-first.
            val expired = misses.entries.filter { nowMs - it.value >= BACKGROUND_MISS_TTL_MS }.map { it.key }
            misses.keys.removeAll(expired.toSet())
            while (misses.size > MAX_ENTRIES) {
                misses.remove(misses.keys.first())
            }
        }
    }

    companion object {
        const val BACKGROUND_MISS_TTL_MS = 30L * 60_000
        private const val MAX_ENTRIES = 512
    }
}

/** How an upgrade attempt is allowed to run; see [JioSaavnUpgradePolicy.evaluateGate]. */
internal sealed interface UpgradeGate {
    /** Ask Saavn alone against the warm row's bitrate; no YouTube `player()` call. */
    data object RunSaavnOnly : UpgradeGate

    /** No usable row/metadata: run the shared `getStream` YouTube∥Saavn race. */
    data object RunParallelRace : UpgradeGate

    /** Do not attempt now; [reason] is a stable telemetry token. */
    data class Skip(
        val reason: String,
    ) : UpgradeGate
}
