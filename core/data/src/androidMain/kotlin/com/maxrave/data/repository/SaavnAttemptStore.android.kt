package com.maxrave.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.SaavnResolution
import com.maxrave.domain.repository.SaavnVerdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatform.getKoin

/**
 * Android stores for Saavn upgrade state (#557/ADR-024): a standalone
 * `saavn_attempt.db` (WAL) beside the app Room database, holding both the
 * disposable attempt throttle and the durable proven-resolution identities.
 * One shared instance backs both factories: two helpers on one file at
 * different schema versions would fight over migrations, and the circuit
 * breaker must be the same object the attempt factory always returned.
 *
 * Schema v2 adds `saavn_resolution`; the migration preserves both tables
 * (resolutions are catalogue facts worth keeping, attempts are cheap to
 * keep too). Schema v3 (ADR-026) versions verdict rules: it adds
 * `rule_version`/`expires_at_ms` to `saavn_resolution` and atomically purges
 * every pre-v2-rule `BITRATE_REJECTED` verdict (including rows the pre-0019
 * self-judging bug poisoned) plus every stale `NO_MATCH` attempt stamp —
 * unversioned verdicts froze cached tracks forever, so v3 keeps none of
 * them. Corruption recovery is drop-and-recreate in `onDowngrade`.
 */
private class AndroidSaavnAttemptStore(
    context: Context,
) : SaavnAttemptStore,
    SaavnResolutionStore {
    private val breaker = SaavnCircuitBreaker()

    private val helper =
        object : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
            override fun onCreate(db: SQLiteDatabase) {
                createAll(db)
            }

            override fun onUpgrade(
                db: SQLiteDatabase,
                oldVersion: Int,
                newVersion: Int,
            ) {
                // Pure SQL in SaavnStoreMigrations (ADR-030 review #12) so the
                // purge statements are unit-tested; executed verbatim here.
                SaavnStoreMigrations.upgradeSql(oldVersion).forEach { db.execSQL(it) }
            }

            override fun onDowngrade(
                db: SQLiteDatabase,
                oldVersion: Int,
                newVersion: Int,
            ) {
                db.execSQL("DROP TABLE IF EXISTS $TABLE")
                db.execSQL("DROP TABLE IF EXISTS $RESOLUTION_TABLE")
                onCreate(db)
            }
        }

    init {
        // Must precede the first database access (the helper opens lazily).
        helper.setWriteAheadLoggingEnabled(true)
    }

    // --- Attempt throttle (unchanged from v1) ---

    override suspend fun get(videoId: String): SaavnAttemptRecord? =
        withContext(Dispatchers.IO) {
            helper.readableDatabase.query(
                TABLE,
                arrayOf("checked_at_ms", "outcome"),
                "video_id = ?",
                arrayOf(videoId),
                null,
                null,
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) {
                    null
                } else {
                    SaavnAttemptRecord(
                        videoId = videoId,
                        checkedAtMs = cursor.getLong(0),
                        outcome = SaavnAttemptOutcome.fromCode(cursor.getInt(1)),
                    )
                }
            }
        }

    override suspend fun record(record: SaavnAttemptRecord) {
        withContext(Dispatchers.IO) {
            helper.writableDatabase.insertWithOnConflict(
                TABLE,
                null,
                ContentValues().apply {
                    put("video_id", record.videoId)
                    put("checked_at_ms", record.checkedAtMs)
                    put("outcome", record.outcome.code)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        breaker.onOutcome(record.outcome, record.checkedAtMs)
    }

    override suspend fun isCircuitOpen(nowMs: Long): Boolean = breaker.isOpen(nowMs)

    // --- Proven resolutions (ADR-024) ---

    override suspend fun getResolution(videoId: String): SaavnResolution? =
        withContext(Dispatchers.IO) {
            helper.readableDatabase.query(
                RESOLUTION_TABLE,
                arrayOf(
                    "saavn_id",
                    "kbps",
                    "verdict",
                    "judged_against_bps",
                    "matched_at_ms",
                    "rule_version",
                    "expires_at_ms",
                ),
                "video_id = ?",
                arrayOf(videoId),
                null,
                null,
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) {
                    null
                } else {
                    SaavnResolution(
                        videoId = videoId,
                        saavnId = cursor.getString(0).orEmpty(),
                        kbps = if (cursor.isNull(1)) null else cursor.getInt(1),
                        verdict = SaavnVerdict.entries.getOrNull(cursor.getInt(2)) ?: SaavnVerdict.WON,
                        judgedAgainstBitrateBps = if (cursor.isNull(3)) null else cursor.getInt(3),
                        matchedAtMs = cursor.getLong(4),
                        ruleVersion = cursor.getInt(5),
                        expiresAtMs = cursor.getLong(6),
                    )
                }
            }
        }

    override suspend fun putResolution(resolution: SaavnResolution) {
        withContext(Dispatchers.IO) {
            helper.writableDatabase.insertWithOnConflict(
                RESOLUTION_TABLE,
                null,
                ContentValues().apply {
                    put("video_id", resolution.videoId)
                    put("saavn_id", resolution.saavnId)
                    if (resolution.kbps == null) {
                        putNull("kbps")
                    } else {
                        put("kbps", resolution.kbps)
                    }
                    put("verdict", resolution.verdict.ordinal)
                    if (resolution.judgedAgainstBitrateBps == null) {
                        putNull("judged_against_bps")
                    } else {
                        put("judged_against_bps", resolution.judgedAgainstBitrateBps)
                    }
                    put("matched_at_ms", resolution.matchedAtMs)
                    put("rule_version", resolution.ruleVersion)
                    put("expires_at_ms", resolution.expiresAtMs)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    override suspend fun deleteResolution(videoId: String) {
        withContext(Dispatchers.IO) {
            helper.writableDatabase.delete(RESOLUTION_TABLE, "video_id = ?", arrayOf(videoId))
        }
    }

    companion object {
        private const val DB_NAME = "saavn_attempt.db"
        private const val DB_VERSION = 3
        private const val TABLE = "saavn_attempt"
        private const val RESOLUTION_TABLE = "saavn_resolution"

        private const val CREATE_ATTEMPT = SaavnStoreMigrations.CREATE_ATTEMPT_SQL

        private const val CREATE_RESOLUTION = SaavnStoreMigrations.CREATE_RESOLUTION_SQL

        private fun createAll(db: SQLiteDatabase) {
            db.execSQL(CREATE_ATTEMPT)
            db.execSQL(CREATE_RESOLUTION)
        }

        @Volatile private var sharedInstance: AndroidSaavnAttemptStore? = null

        fun shared(context: Context): AndroidSaavnAttemptStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: AndroidSaavnAttemptStore(context.applicationContext).also { sharedInstance = it }
            }
    }
}

internal actual fun createSaavnAttemptStore(): SaavnAttemptStore = AndroidSaavnAttemptStore.shared(getKoin().get())

internal actual fun createSaavnResolutionStore(): SaavnResolutionStore = AndroidSaavnAttemptStore.shared(getKoin().get())
