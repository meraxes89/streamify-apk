package com.maxrave.data.repository

import com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION
import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.SaavnVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins the v1/v2 -> v3 upgrade SQL (ADR-026/030 review #12): deleting the
 * purge statements must fail here even though no Android SQLite harness
 * runs in this suite.
 */
class SaavnStoreMigrationTest {
    @Test
    fun v2ToV3AltersThenPurgesUnversionedVerdictsAndMisses() {
        val sql = SaavnStoreMigrations.upgradeSql(oldVersion = 2)

        assertEquals(4, sql.size)
        assertTrue(sql[0].contains("ALTER TABLE saavn_resolution ADD COLUMN rule_version"))
        assertTrue(sql[1].contains("ALTER TABLE saavn_resolution ADD COLUMN expires_at_ms"))
        assertEquals(
            "DELETE FROM saavn_resolution WHERE verdict = ${SaavnVerdict.BITRATE_REJECTED.ordinal} " +
                "AND rule_version < $CURRENT_SAAVN_VERDICT_RULE_VERSION",
            sql[2],
        )
        assertEquals(
            "DELETE FROM saavn_attempt WHERE outcome = ${SaavnAttemptOutcome.NO_MATCH.code}",
            sql[3],
        )
    }

    @Test
    fun v1ToV3CreatesVersionedTableWithoutAlters() {
        val sql = SaavnStoreMigrations.upgradeSql(oldVersion = 1)

        // Create (already v3-shaped) + the two purge DELETEs; never ALTER a
        // table that was just created with the columns present.
        assertEquals(3, sql.size)
        assertTrue(sql[0].contains("CREATE TABLE IF NOT EXISTS saavn_resolution"))
        assertTrue(sql[0].contains("rule_version INTEGER NOT NULL DEFAULT 1"))
        assertTrue(sql[0].contains("expires_at_ms INTEGER NOT NULL DEFAULT 0"))
        assertTrue(sql.none { it.contains("ALTER TABLE") })
        assertTrue(sql[1].contains("DELETE FROM saavn_resolution"))
        assertTrue(sql[2].contains("DELETE FROM saavn_attempt"))
    }

    @Test
    fun currentVersionIsNoOp() {
        assertTrue(SaavnStoreMigrations.upgradeSql(oldVersion = 3).isEmpty())
    }
}
