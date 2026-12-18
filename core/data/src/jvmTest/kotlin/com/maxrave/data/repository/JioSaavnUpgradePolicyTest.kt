package com.maxrave.data.repository

import com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION
import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.SaavnCacheKeys
import com.maxrave.domain.repository.SaavnResolution
import com.maxrave.domain.repository.SaavnVerdict
import com.maxrave.domain.repository.UpgradeOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JioSaavnUpgradePolicyTest {
    private val nowMs = 1_000_000_000_000L

    private fun warmYouTubeRow(bitrateBps: Int? = 160_000) =
        FormatSnapshot(itag = 251, bitrateBps = bitrateBps, mimeType = "audio/webm")

    private fun gate(
        saavnEnabled: Boolean = true,
        upgradeEnabled: Boolean = true,
        isOnline: Boolean = true,
        circuitOpen: Boolean = false,
        row: FormatSnapshot? = warmYouTubeRow(),
        hasLocalSongMeta: Boolean = true,
        lastAttempt: SaavnAttemptRecord? = null,
        atMs: Long = nowMs,
    ): UpgradeGate =
        JioSaavnUpgradePolicy.evaluateGate(
            saavnEnabled = saavnEnabled,
            upgradeEnabled = upgradeEnabled,
            isOnline = isOnline,
            circuitOpen = circuitOpen,
            nowMs = atMs,
            existingRow = row,
            hasLocalSongMeta = hasLocalSongMeta,
            lastAttempt = lastAttempt,
        )

    @Test
    fun warmYouTubeRowWithMetadataRunsSaavnOnly() {
        assertEquals(UpgradeGate.RunSaavnOnly, gate())
    }

    @Test
    fun missingOrUnusableRowFallsBackToParallelRace() {
        // 0006-purged row, never-resolved track, unknown bitrate, blank mime, or no
        // local metadata: the gate cannot prove the swap bar without player().
        assertEquals(UpgradeGate.RunParallelRace, gate(row = null))
        assertEquals(UpgradeGate.RunParallelRace, gate(row = warmYouTubeRow(bitrateBps = null)))
        assertEquals(
            UpgradeGate.RunParallelRace,
            gate(row = FormatSnapshot(itag = 251, bitrateBps = 160_000, mimeType = null)),
        )
        assertEquals(UpgradeGate.RunParallelRace, gate(hasLocalSongMeta = false))
        // A cached Saavn row (itag 0) is not a YouTube row to upgrade from.
        assertEquals(
            UpgradeGate.RunParallelRace,
            gate(row = FormatSnapshot(itag = 0, bitrateBps = 160_000, mimeType = "audio/mp4")),
        )
    }

    @Test
    fun disabledAndOfflineAndCircuitOpenSkip() {
        assertEquals(UpgradeGate.Skip("disabled"), gate(saavnEnabled = false))
        assertEquals(UpgradeGate.Skip("disabled"), gate(upgradeEnabled = false))
        assertEquals(UpgradeGate.Skip("offline"), gate(isOnline = false))
        assertEquals(UpgradeGate.Skip("circuit_open"), gate(circuitOpen = true))
    }

    @Test
    fun premiumBitrateRowSkipsStatically() {
        val premium = FormatSnapshot(itag = 251, bitrateBps = 256_000, mimeType = "audio/webm")

        assertEquals(UpgradeGate.Skip("premium_bitrate"), gate(row = premium))
        // A Saavn row's own 320 kbps must never suppress its URL refresh (#557 phase 2):
        // the premium skip applies only to YouTube rows that could be displaced.
        val saavnRow = FormatSnapshot(itag = 0, bitrateBps = 320_000, mimeType = "audio/mp4")
        assertEquals(UpgradeGate.RunParallelRace, gate(row = saavnRow))
    }

    @Test
    fun attemptTtlSuppressesUntilDuePerOutcome() {
        val noMatch =
            SaavnAttemptRecord("video-a", nowMs - 1_000L, SaavnAttemptOutcome.NO_MATCH)
        assertEquals(UpgradeGate.Skip("ttl:NO_MATCH"), gate(lastAttempt = noMatch))
        assertEquals(
            UpgradeGate.RunSaavnOnly,
            gate(lastAttempt = noMatch, atMs = nowMs - 1_000L + SaavnAttemptOutcome.NO_MATCH.ttlMs),
        )

        val bitrateRejected =
            SaavnAttemptRecord("video-a", nowMs - 1_000L, SaavnAttemptOutcome.BITRATE_REJECTED)
        assertEquals(
            UpgradeGate.Skip("ttl:BITRATE_REJECTED"),
            gate(lastAttempt = bitrateRejected, atMs = nowMs - 1_000L + SaavnAttemptOutcome.NO_MATCH.ttlMs),
        )
        assertEquals(
            UpgradeGate.RunSaavnOnly,
            gate(lastAttempt = bitrateRejected, atMs = nowMs - 1_000L + SaavnAttemptOutcome.BITRATE_REJECTED.ttlMs),
        )

        val transient =
            SaavnAttemptRecord("video-a", nowMs - 1_000L, SaavnAttemptOutcome.TRANSIENT_ERROR)
        assertEquals(
            UpgradeGate.RunSaavnOnly,
            gate(lastAttempt = transient, atMs = nowMs - 1_000L + SaavnAttemptOutcome.TRANSIENT_ERROR.ttlMs),
        )
    }

    @Test
    fun saavnWonNeverSuppressesReattempt() {
        val won = SaavnAttemptRecord("video-a", nowMs - 1_000L, SaavnAttemptOutcome.SAAVN_WON)

        assertEquals(UpgradeGate.RunSaavnOnly, gate(lastAttempt = won))
        assertTrue(JioSaavnUpgradePolicy.isAttemptDue(won, nowMs))
    }

    @Test
    fun isAttemptDueWithoutRecord() {
        assertTrue(JioSaavnUpgradePolicy.isAttemptDue(null, nowMs))
    }

    @Test
    fun bitrateVerdictStandsOnlyWhileRowBitrateUnchanged() {
        val rejected = currentVerdict()
        assertTrue(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, 256_000, nowMs))
        // A re-resolved row at a different bitrate must be re-judged.
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, 160_000, nowMs))
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, null, nowMs))
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(null, 256_000, nowMs))
        val won = rejected.copy(verdict = SaavnVerdict.WON)
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(won, 256_000, nowMs))
    }

    private fun currentVerdict() =
        SaavnResolution(
            videoId = "video-a",
            saavnId = "saavn-1",
            kbps = 320,
            verdict = SaavnVerdict.BITRATE_REJECTED,
            judgedAgainstBitrateBps = 256_000,
            ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION,
            expiresAtMs = nowMs + 1_000L,
        )

    @Test
    fun legacyUnversionedVerdictNeverCurrent() {
        // Pre-v3 rows (ruleVersion defaults to the legacy class, expiresAtMs 0)
        // must never suppress a fresh attempt — the v2->v3 migration purges
        // them on Android; this pins the same rule for in-memory stores.
        val legacy = currentVerdict().copy(ruleVersion = 1, expiresAtMs = nowMs + 1_000L)
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(legacy, 256_000, nowMs))
        val unexpired = currentVerdict().copy(expiresAtMs = 0L)
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(unexpired, 256_000, nowMs))
    }

    @Test
    fun expiredVerdictRejudgesAtExpiry() {
        val rejected = currentVerdict()
        assertTrue(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, 256_000, nowMs + 999L))
        // expiresAtMs is exclusive: at the expiry instant the verdict is stale.
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, 256_000, nowMs + 1_000L))
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(rejected, 256_000, nowMs + 86_400_000L))
    }

    @Test
    fun bitrateVerdictNeverPersistedAgainstSaavnOwnRow() {
        // Self-rejection guard (ADR-026): itag 0 is Saavn's own row.
        assertFalse(JioSaavnUpgradePolicy.shouldPersistBitrateVerdict(rowItag = 0))
        assertTrue(JioSaavnUpgradePolicy.shouldPersistBitrateVerdict(rowItag = 251))
        assertTrue(JioSaavnUpgradePolicy.shouldPersistBitrateVerdict(rowItag = null))
    }

    @Test
    fun stampTargetIsolatesBackgroundMisses() {
        // Only a foreground NO_MATCH earns the persistent 4h stamp.
        assertEquals(
            StampTarget.ATTEMPT_STORE,
            JioSaavnUpgradePolicy.stampTarget(UpgradeOrigin.FOREGROUND_PLAY, SaavnAttemptOutcome.NO_MATCH),
        )
        assertEquals(
            StampTarget.BACKGROUND_MISS_CACHE,
            JioSaavnUpgradePolicy.stampTarget(UpgradeOrigin.NEXT_PREFETCH, SaavnAttemptOutcome.NO_MATCH),
        )
        assertEquals(
            StampTarget.BACKGROUND_MISS_CACHE,
            JioSaavnUpgradePolicy.stampTarget(UpgradeOrigin.LIBRARY_SCAN, SaavnAttemptOutcome.NO_MATCH),
        )
        // Every other outcome stamps authoritatively from any origin.
        for (origin in UpgradeOrigin.entries) {
            assertEquals(
                StampTarget.ATTEMPT_STORE,
                JioSaavnUpgradePolicy.stampTarget(origin, SaavnAttemptOutcome.TRANSIENT_ERROR),
            )
            assertEquals(
                StampTarget.ATTEMPT_STORE,
                JioSaavnUpgradePolicy.stampTarget(origin, SaavnAttemptOutcome.BITRATE_REJECTED),
            )
            assertEquals(
                StampTarget.ATTEMPT_STORE,
                JioSaavnUpgradePolicy.stampTarget(origin, SaavnAttemptOutcome.SAAVN_WON),
            )
        }
    }

    @Test
    fun backgroundMissCacheExpiresAfterTtl() =
        kotlinx.coroutines.runBlocking {
            val cache = BackgroundMissCache()
            assertFalse(cache.isFresh("video-a", nowMs))
            cache.record("video-a", nowMs)
            assertTrue(cache.isFresh("video-a", nowMs))
            assertTrue(cache.isFresh("video-a", nowMs + BackgroundMissCache.BACKGROUND_MISS_TTL_MS - 1L))
            assertFalse(cache.isFresh("video-a", nowMs + BackgroundMissCache.BACKGROUND_MISS_TTL_MS))
            // Other tracks are unaffected by one track's miss.
            cache.record("video-b", nowMs)
            assertFalse(cache.isFresh("video-a", nowMs))
            assertTrue(cache.isFresh("video-b", nowMs))
        }

    @Test
    fun futureDatedRecordsNeverReadAsFresh() {
        // ADR-030 review #14: a wall clock moved backwards must not un-expire
        // verdicts, attempts or background misses.
        val futureVerdict = currentVerdict().copy(matchedAtMs = nowMs + 86_400_000L)
        assertFalse(JioSaavnUpgradePolicy.isBitrateVerdictCurrent(futureVerdict, 256_000, nowMs))

        val futureAttempt =
            SaavnAttemptRecord("video-a", nowMs + 86_400_000L, SaavnAttemptOutcome.NO_MATCH)
        assertTrue(JioSaavnUpgradePolicy.isAttemptDue(futureAttempt, nowMs))
    }

    @Test
    fun backgroundMissCacheReRecordMovesToTail() =
        kotlinx.coroutines.runBlocking {
            val cache = BackgroundMissCache()
            cache.record("video-a", nowMs)
            repeat(511) { i -> cache.record("filler-$i", nowMs) }
            // Re-recording the eldest refreshes its eviction position.
            cache.record("video-a", nowMs)
            cache.record("video-new", nowMs)
            assertTrue(cache.isFresh("video-a", nowMs))
            assertFalse(cache.isFresh("filler-0", nowMs))
            assertTrue(cache.isFresh("video-new", nowMs))
        }

    @Test
    fun cacheKeyNamespacesAreDisjoint() {
        assertEquals("saavn:video-a", SaavnCacheKeys.of("video-a"))
        assertFalse(SaavnCacheKeys.isSaavnKey("video-a"))
        assertTrue(SaavnCacheKeys.isSaavnKey("saavn:video-a"))
    }
}
