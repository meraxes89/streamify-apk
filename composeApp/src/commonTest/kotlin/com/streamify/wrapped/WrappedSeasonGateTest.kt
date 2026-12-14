package com.streamify.wrapped

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WrappedSeasonGateTest {

    private class InMemorySegmentWriter : BrainSegmentWriter {
        val snapshots = linkedMapOf<String, String>()
        val quarantined = linkedMapOf<String, String>()

        override suspend fun appendLine(segment: String, line: String): Long = 0L
        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }
        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]
        override suspend fun readLines(segment: String): List<String> = emptyList()
        override suspend fun clearSegment(segment: String) {
            snapshots.remove(segment)
        }
        override suspend fun truncateLog(segment: String) = Unit
        override suspend fun quarantineCorruptSnapshot(segment: String, raw: String) {
            quarantined["${segment}_corrupt"] = raw
        }
    }

    @Test
    fun `G5 seasonal Home card is visible Dec 3 to Dec 31 and retires on dismiss or completion`() = runTest {
        val dec2 = LocalDate(2026, 12, 2)
        val dec3 = LocalDate(2026, 12, 3)
        val dec31 = LocalDate(2026, 12, 31)
        val jan1 = LocalDate(2027, 1, 1)
        val jan15 = LocalDate(2027, 1, 15)
        val jan16 = LocalDate(2027, 1, 16)

        assertFalse(WrappedSeasonGate.isHomeCardVisible(dec2, hasData = true, retiredYears = emptySet()))
        assertTrue(WrappedSeasonGate.isHomeCardVisible(dec3, hasData = true, retiredYears = emptySet()))
        assertTrue(WrappedSeasonGate.isHomeCardVisible(dec31, hasData = true, retiredYears = emptySet()))
        assertFalse(WrappedSeasonGate.isHomeCardVisible(jan1, hasData = true, retiredYears = emptySet()))
        assertFalse(WrappedSeasonGate.isHomeCardVisible(dec3, hasData = false, retiredYears = emptySet()))

        // Analytics CTA runs Dec 3 -> Jan 15 and resolves previous year in early Jan.
        assertTrue(WrappedSeasonGate.isAnalyticsCtaVisible(dec3))
        assertTrue(WrappedSeasonGate.isAnalyticsCtaVisible(jan15))
        assertFalse(WrappedSeasonGate.isAnalyticsCtaVisible(jan16))
        assertEquals(2026, WrappedSeasonGate.targetWrappedYear(jan15))
        assertEquals(2026, WrappedSeasonGate.targetWrappedYear(dec3))

        // Persist retirement & verify corrupt snapshot recovery.
        val writer = InMemorySegmentWriter()
        val store = WrappedSeasonStore(writer)
        store.retireYear(2026)
        val retired = store.readRetiredYears()
        assertTrue(2026 in retired)
        assertFalse(WrappedSeasonGate.isHomeCardVisible(dec31, hasData = true, retiredYears = retired))

        writer.writeSnapshot("wrapped-season-retired", "{corrupt")
        assertTrue(store.readRetiredYears().isEmpty())
        assertTrue("wrapped-season-retired_corrupt" in writer.quarantined)
    }

    // ── Phase 8 (#626): TestClock sweep of the full unlock/lock calendar ──

    @Test
    fun `G5 sweeps every local date from December through February against the season gate`() = runTest {
        // A deterministic "clock": step one local calendar day at a time from Dec 1 2026 to Feb 28 2027
        // and demand the gate's answers match the spec — Home Card Dec 3–31, Analytics CTA Dec 3–Jan 15.
        var homeCardDays = 0
        var ctaDays = 0
        var today = LocalDate(2026, 12, 1)
        val sweepEnd = LocalDate(2027, 2, 28)
        while (today <= sweepEnd) {
            val expectedHomeCard = today.year == 2026 && today.monthNumber == 12 && today.day >= 3
            val expectedCta = (today.year == 2026 && today.monthNumber == 12 && today.day >= 3) ||
                (today.year == 2027 && today.monthNumber == 1 && today.day <= 15)
            val expectedTargetYear = if (today.year == 2027 && today.monthNumber == 1 && today.day <= 15) 2026 else today.year

            assertEquals(expectedHomeCard, WrappedSeasonGate.isHomeCardInSeason(today), "Home card mismatch on $today")
            assertEquals(expectedHomeCard, WrappedSeasonGate.isHomeCardVisible(today, hasData = true, retiredYears = emptySet()))
            assertEquals(expectedCta, WrappedSeasonGate.isAnalyticsCtaVisible(today), "Analytics CTA mismatch on $today")
            assertEquals(expectedTargetYear, WrappedSeasonGate.targetWrappedYear(today), "Target year mismatch on $today")

            if (expectedHomeCard) homeCardDays++
            if (expectedCta) ctaDays++
            today = today.plus(DatePeriod(days = 1))
        }

        assertEquals(29, homeCardDays, "Dec 3–31 is exactly 29 days")
        assertEquals(44, ctaDays, "Dec 3–31 plus Jan 1–15 is exactly 44 days")
    }

    @Test
    fun `G5 retirement persists idempotently, blocks only its own year, and rejects future schemas`() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedSeasonStore(writer)

        store.retireYear(2026)
        store.retireYear(2026) // double-dismiss must not duplicate anything
        assertEquals(setOf(2026), store.readRetiredYears())

        // Retiring the 2026 reel must not suppress the 2027 card when its season comes.
        val dec2027 = LocalDate(2027, 12, 10)
        assertTrue(WrappedSeasonGate.isHomeCardInSeason(dec2027))
        assertTrue(WrappedSeasonGate.isHomeCardVisible(dec2027, hasData = true, retiredYears = store.readRetiredYears()))
        assertFalse(WrappedSeasonGate.isHomeCardVisible(LocalDate(2026, 12, 10), hasData = true, retiredYears = store.readRetiredYears()))

        // A snapshot written by a future schema version must be quarantined, not read.
        writer.writeSnapshot("wrapped-season-retired", """{"schemaVersion":99,"retiredYears":[2026]}""")
        assertTrue(store.readRetiredYears().isEmpty())
        assertTrue("wrapped-season-retired_corrupt" in writer.quarantined)
    }
}
