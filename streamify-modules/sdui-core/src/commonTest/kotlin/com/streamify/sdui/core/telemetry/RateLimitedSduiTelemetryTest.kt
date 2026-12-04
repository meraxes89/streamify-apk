/**
 * Tests for [RateLimitedSduiTelemetry]: buffered emit + pumpOnce draining, the token bucket
 * (capacity drop, refill after a minute), the dedupe window (duplicate hit, distinct pass,
 * expiry), silent channel-overflow drops (invisible to stats — pinned), the background
 * launchPump and the stats() counters under a mixed load.
 */
package com.streamify.sdui.core.telemetry

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.RecordingTelemetryPort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RateLimitedSduiTelemetryTest {

    private fun event(
        message: String,
        type: SduiDiagnosticEventType = SduiDiagnosticEventType.RENDER_FALLBACK,
        screenId: String? = "home",
    ): SduiDiagnosticEvent = SduiDiagnosticEvent(type = type, screenId = screenId, message = message)

    // ------------------------------------------------------------- emit & pumpOnce

    @Test
    fun `emit buffers the event and pumpOnce forwards it to the inner sink`() = runTest {
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, FakeClock())

        telemetry.emit(event("buffered"))

        assertEquals(0, inner.events.size, "emit only enqueues; the drain path forwards")
        assertTrue(telemetry.pumpOnce(), "at least one event was buffered")
        assertEquals(listOf(event("buffered")), inner.events)
        assertTrue(!telemetry.pumpOnce(), "nothing is left buffered")
    }

    // ------------------------------------------------------------- token bucket

    @Test
    fun `the token bucket drops events past the per-minute capacity`() = runTest {
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, FakeClock(), capacityPerMinute = 3)

        repeat(4) { telemetry.emit(event("m$it")) }
        telemetry.pumpOnce()

        assertEquals(3, inner.events.size, "a 3/min bucket emits three events in the same instant")
        val stats = telemetry.stats()
        assertEquals(3L, stats.emitted)
        assertEquals(1L, stats.dropped, "the 4th event exhausts the bucket and is dropped")
        assertEquals(0L, stats.deduped)
    }

    @Test
    fun `tokens refill after a full minute`() = runTest {
        val clock = FakeClock()
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, clock, capacityPerMinute = 3)

        repeat(3) { telemetry.emit(event("m$it")) }
        telemetry.pumpOnce()
        assertEquals(3, inner.events.size)

        clock.advance(60_000)
        telemetry.emit(event("after-refill"))
        telemetry.pumpOnce()

        assertEquals(4, inner.events.size, "a full minute refills the bucket back to capacity")
    }

    // ------------------------------------------------------------- dedupe

    @Test
    fun `duplicates within the dedupe window are deduped, distinct events pass`() = runTest {
        val clock = FakeClock()
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, clock, capacityPerMinute = 60, dedupeWindowMs = 5_000)

        telemetry.emit(event("same"))
        telemetry.pumpOnce()
        clock.advance(1_000)
        telemetry.emit(event("same"))
        telemetry.pumpOnce()
        assertEquals(1, inner.events.size, "the second occurrence within 5s is deduped")

        telemetry.emit(event("different message"))
        telemetry.pumpOnce()
        assertEquals(2, inner.events.size, "a different message is a different dedupe key")
        assertEquals(1L, telemetry.stats().deduped)
    }

    @Test
    fun `the dedupe key spans type, screenId and message`() = runTest {
        val clock = FakeClock()
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, clock, capacityPerMinute = 60, dedupeWindowMs = 5_000)

        telemetry.emit(event("same"))
        telemetry.emit(event("same", screenId = "other"))
        telemetry.emit(event("same", type = SduiDiagnosticEventType.FETCH_FAILED))
        telemetry.pumpOnce()

        assertEquals(3, inner.events.size, "only the exact type|screenId|message triple is deduped")
    }

    @Test
    fun `the dedupe window expires and the same event passes again`() = runTest {
        val clock = FakeClock()
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, clock, capacityPerMinute = 60, dedupeWindowMs = 5_000)

        telemetry.emit(event("flaky"))
        telemetry.pumpOnce()
        clock.advance(5_001)
        telemetry.emit(event("flaky"))
        telemetry.pumpOnce()

        assertEquals(2, inner.events.size, "past the window the same message is emitted again")
    }

    // ------------------------------------------------------------- overflow

    @Test
    fun `channel overflow never crashes and drops silently beyond capacity`() = runTest {
        val clock = FakeClock()
        val inner = RecordingTelemetryPort()
        // channel capacity = max(capacityPerMinute, 16) = 16 for a 3/min bucket
        val telemetry = RateLimitedSduiTelemetry(inner, clock, capacityPerMinute = 3)

        repeat(21) { telemetry.emit(event("overflow-$it")) } // 5 events exceed the buffer: no crash
        telemetry.pumpOnce() // drains the 16 events trySend accepted

        val stats = telemetry.stats()
        // PIN: the 5 overflow drops happen caller-side (trySend failure) and are INVISIBLE to
        // stats.dropped, which counts only token-exhaustion drops of processed events:
        // 16 drained = 3 emitted + 13 token-drops; the 5 never entered the channel.
        assertEquals(3L, stats.emitted)
        assertEquals(13L, stats.dropped)
        assertEquals(3, inner.events.size)
    }

    // ------------------------------------------------------------- background pump & stats

    @Test
    fun `launchPump drains the channel continuously`() = runTest {
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, FakeClock(), capacityPerMinute = 60)

        val pump = telemetry.launchPump(this)
        repeat(3) { telemetry.emit(event("pumped-$it")) }
        advanceUntilIdle()

        assertEquals(3, inner.events.size, "the background pump forwards every buffered event")
        pump.cancel()
    }

    @Test
    fun `stats reports the mixed counters exactly`() = runTest {
        val inner = RecordingTelemetryPort()
        val telemetry = RateLimitedSduiTelemetry(inner, FakeClock(), capacityPerMinute = 3)

        telemetry.emit(event("a"))
        telemetry.emit(event("a")) // deduped
        telemetry.emit(event("b"))
        telemetry.emit(event("c"))
        telemetry.emit(event("d")) // token-dropped

        val stats = telemetry.stats()

        assertEquals(SduiTelemetryStats(emitted = 3L, dropped = 1L, deduped = 1L), stats)
        assertEquals(listOf("a", "b", "c"), inner.events.map { it.message })
    }
}
