package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnAttemptOutcome
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Persistent per-track record of the last JioSaavn upgrade attempt (#557), kept in a
 * standalone `saavn_attempt.db` (Android) so the upgrade throttle never touches the
 * upstream Room schema — no version bump, no migration collision under ADR-023.
 * `record` also drives the process-wide circuit breaker: [JioSaavnUpgradePolicy.CIRCUIT_FAILURE_THRESHOLD]
 * consecutive [SaavnAttemptOutcome.TRANSIENT_ERROR]s open it for
 * [JioSaavnUpgradePolicy.CIRCUIT_OPEN_MS]; any settled non-transient outcome resets it.
 * Offline skips are never recorded (the caller simply does not call [record]).
 */
internal interface SaavnAttemptStore {
    suspend fun get(videoId: String): SaavnAttemptRecord?

    suspend fun record(record: SaavnAttemptRecord)

    suspend fun isCircuitOpen(nowMs: Long): Boolean
}

/** Process-wide transient-failure circuit breaker; state is shared by every store impl. */
internal class SaavnCircuitBreaker {
    private val mutex = Mutex()
    private var consecutiveTransientFailures: Int = 0
    private var openUntilMs: Long = 0L

    suspend fun onOutcome(
        outcome: SaavnAttemptOutcome,
        nowMs: Long,
    ) {
        mutex.withLock {
            if (outcome == SaavnAttemptOutcome.TRANSIENT_ERROR) {
                consecutiveTransientFailures++
                if (consecutiveTransientFailures >= JioSaavnUpgradePolicy.CIRCUIT_FAILURE_THRESHOLD) {
                    openUntilMs = nowMs + JioSaavnUpgradePolicy.CIRCUIT_OPEN_MS
                }
            } else {
                consecutiveTransientFailures = 0
                openUntilMs = 0L
            }
        }
    }

    suspend fun isOpen(nowMs: Long): Boolean = mutex.withLock { openUntilMs > nowMs }
}

/**
 * In-memory store for non-Android targets (desktop/iOS), where the Media3 resolver —
 * the only upgrade caller — does not exist; attempt throttling is session-scoped there.
 */
internal class InMemorySaavnAttemptStore : SaavnAttemptStore {
    private val mutex = Mutex()
    private val records = mutableMapOf<String, SaavnAttemptRecord>()
    private val breaker = SaavnCircuitBreaker()

    override suspend fun get(videoId: String): SaavnAttemptRecord? = mutex.withLock { records[videoId] }

    override suspend fun record(record: SaavnAttemptRecord) {
        mutex.withLock { records[record.videoId] = record }
        breaker.onOutcome(record.outcome, record.checkedAtMs)
    }

    override suspend fun isCircuitOpen(nowMs: Long): Boolean = breaker.isOpen(nowMs)
}

internal expect fun createSaavnAttemptStore(): SaavnAttemptStore

/**
 * Pure SQL for the `saavn_attempt.db` schema steps (ADR-030 review #12):
 * extracted from the Android `SQLiteOpenHelper` so the v1→v3/v2→v3 purge
 * statements are pinned by unit tests instead of only by on-device runs.
 * The Android actual executes [upgradeSql] verbatim in `onUpgrade`.
 */
internal object SaavnStoreMigrations {
    const val ATTEMPT_TABLE = "saavn_attempt"
    const val RESOLUTION_TABLE = "saavn_resolution"

    const val CREATE_ATTEMPT_SQL =
        "CREATE TABLE IF NOT EXISTS saavn_attempt (" +
            "video_id TEXT PRIMARY KEY NOT NULL, " +
            "checked_at_ms INTEGER NOT NULL, " +
            "outcome INTEGER NOT NULL)"

    const val CREATE_RESOLUTION_SQL =
        "CREATE TABLE IF NOT EXISTS saavn_resolution (" +
            "video_id TEXT PRIMARY KEY NOT NULL, " +
            "saavn_id TEXT NOT NULL, " +
            "kbps INTEGER, " +
            "verdict INTEGER NOT NULL, " +
            "judged_against_bps INTEGER, " +
            "matched_at_ms INTEGER NOT NULL, " +
            "rule_version INTEGER NOT NULL DEFAULT 1, " +
            "expires_at_ms INTEGER NOT NULL DEFAULT 0)"

    /** Ordered statements migrating a DB at [oldVersion] to the current v3. */
    fun upgradeSql(oldVersion: Int): List<String> =
        buildList {
            // v1 -> v2: add the resolution table (already at the v3 shape).
            if (oldVersion < 2) {
                add(CREATE_RESOLUTION_SQL)
            }
            // v2 -> v3 (ADR-026): version the verdict rules, then purge.
            if (oldVersion == 2) {
                add("ALTER TABLE $RESOLUTION_TABLE ADD COLUMN rule_version INTEGER NOT NULL DEFAULT 1")
                add("ALTER TABLE $RESOLUTION_TABLE ADD COLUMN expires_at_ms INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 3) {
                add(
                    "DELETE FROM $RESOLUTION_TABLE WHERE verdict = " +
                        "${com.maxrave.domain.repository.SaavnVerdict.BITRATE_REJECTED.ordinal} AND rule_version < " +
                        com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION,
                )
                add(
                    "DELETE FROM $ATTEMPT_TABLE WHERE outcome = " +
                        com.maxrave.domain.repository.SaavnAttemptOutcome.NO_MATCH.code,
                )
            }
        }
}
