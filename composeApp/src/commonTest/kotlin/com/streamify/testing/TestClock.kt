package com.streamify.testing

import com.streamify.brain.api.OutputRoute
import com.streamify.brain.spi.BrainClock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime

/**
 * Deterministic dual clock for Phase 3–10 unit suites (#615).
 *
 * Wall time and monotonic time move **only** when the test drives them via
 * [advanceWallBy] / [advanceMonotonicBy] / [advanceBothBy]; nothing reads
 * `Clock.System.now()`, `System.currentTimeMillis()` or a real
 * `TimeSource` here, so tests never depend on wall-clock jitter. Both
 * counters are independent: production code that mixes wall and monotonic
 * reads (session buckets vs playback deltas) stays observable separately.
 *
 * The default epoch (2026-06-01T00:00:00Z, a Monday) is arbitrary but
 * fixed; date assertions hold against the injected [zone].
 */
class TestClock(
    startWallMs: Long = DEFAULT_EPOCH_MS,
    startMonotonicMs: Long = 0L,
    private val zone: TimeZone = TimeZone.UTC,
) : BrainClock {
    private var wallMs: Long = startWallMs
    private var monoMs: Long = startMonotonicMs
    private var route: OutputRoute = OutputRoute.UNKNOWN

    /** Wall-clock "now" in epoch milliseconds (fake; moves only via [advanceWallBy]). */
    override fun nowEpochMs(): Long = wallMs

    /**
     * Monotonic "now" in milliseconds. Independent of the wall counter so
     * monotonic-only consumers never observe wall-time jumps.
     */
    override fun monotonicNowMs(): Long = monoMs

    override fun localHourOfDay(): Int = localDateTime().hour

    override fun localDayOfWeek(): Int = localDateTime().dayOfWeek.isoDayNumber

    override fun regionCode(): String = "US"

    override fun outputRoute(): OutputRoute = route

    /** Current fake wall time as an [Instant] (useful for duration math in assertions). */
    fun instant(): Instant = Instant.fromEpochMilliseconds(wallMs)

    /** Local calendar view of the fake wall time in the configured [zone]. */
    fun localDateTime() = instant().toLocalDateTime(zone)

    /** Local calendar date of the fake wall time in the configured [zone]. */
    fun localDate(): LocalDate = localDateTime().date

    /** Advances the wall clock by [ms] and returns the new epoch ms. */
    fun advanceWallBy(ms: Long): Long {
        wallMs += ms
        return wallMs
    }

    /** Advances the monotonic clock by [ms] and returns the new monotonic ms. */
    fun advanceMonotonicBy(ms: Long): Long {
        monoMs += ms
        return monoMs
    }

    /** Advances both counters by [ms]; use for "time passes" scenarios. */
    fun advanceBothBy(ms: Long) {
        advanceWallBy(ms)
        advanceMonotonicBy(ms)
    }

    /** Jumps the wall clock to a fixed instant (monotonic counter untouched). */
    fun setWall(instant: Instant) {
        wallMs = instant.toEpochMilliseconds()
    }

    /** Jumps the monotonic counter (wall counter untouched). */
    fun setMonotonic(ms: Long) {
        monoMs = ms
    }

    /**
     * Repins the fake wall time to [hour]:00 local (same calendar day,
     * configured [zone]) — day-rollover and bucket-boundary suites keep
     * their date fixtures. Pure hour-delta arithmetic; no calendar API.
     */
    fun setLocalHourForTest(hour: Int) {
        wallMs += (hour - localHourOfDay()) * 3_600_000L
    }

    /** Overrides the [OutputRoute] answer (speaker/headset tests without a route listener). */
    fun setOutputRouteForTest(route: OutputRoute) {
        this.route = route
    }

    companion object {
        /** 2026-06-01T00:00:00Z (a Monday) — fixed epoch so date-bucket assertions are stable. */
        const val DEFAULT_EPOCH_MS: Long = 1_780_272_000_000L

        /** Milliseconds in one hour — the only unit conversion this harness needs. */
        const val HOUR_MS: Long = 3_600_000L
    }
}

/**
 * Minimal wall+monotonic fake without the brain SPI — for suites that only
 * need injected time lambdas (the [PlaybackAnalyticsRecorder] idiom:
 * `monotonicNowMs: () -> Long`), not full clock ports. Both shapes are named
 * in #615.
 */
class FakeTimeProvider(
    private var epochMs: Long = TestClock.DEFAULT_EPOCH_MS,
    private var monoMs: Long = 0L,
) {
    /** Wall-clock lambda, directly injectable where production code takes `() -> Long`. */
    val nowMs: () -> Long = { epochMs }

    /** Monotonic lambda, directly injectable where production code takes `() -> Long`. */
    val monotonicMs: () -> Long = { monoMs }

    /** Advances both counters by [ms] (the two never drift for time-lambda consumers). */
    fun advanceBy(ms: Long) {
        epochMs += ms
        monoMs += ms
    }
}
