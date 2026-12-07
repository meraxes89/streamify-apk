package com.streamify.wrapped

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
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
}
