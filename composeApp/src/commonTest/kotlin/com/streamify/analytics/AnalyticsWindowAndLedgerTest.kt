package com.streamify.analytics

import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 8 (#626): deterministic windowing-boundary, invalidation-bus fan-out and event-ledger
 * persistence invariants for `analytics/`. All windows are built from explicit `today` dates
 * (the injectable clock for pure date math), and the ledger runs against a scripted page source.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnalyticsWindowAndLedgerTest {

    private fun event(
        eventId: Long,
        dt: LocalDateTime,
        videoId: String,
        listenedSecond: Long = 100,
    ) = PlaybackEventEntity(
        eventId = eventId,
        timestamp = dt,
        videoId = videoId,
        listenedSecond = listenedSecond,
    )

    private fun ms(dt: LocalDateTime): Long = AnalyticsWindowBuilder.localDateTimeToKeyMs(dt)

    // ── AnalyticsWindowBuilder ──

    @Test
    fun sevenDayWindowIsHalfOpenAtMidnightWithContiguousDayBuckets() {
        val today = LocalDate(2026, 12, 13)
        val w = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_7_DAYS, offset = 0, today = today)

        assertEquals(LocalDate(2026, 12, 7), w.startDate)
        assertEquals(today, w.endDate)
        assertEquals(7, w.totalCalendarDays)
        assertEquals(7, w.buckets.size)

        // Window bounds are half-open: [Dec 7 00:00, Dec 14 00:00) in UTC-keyed ms.
        assertEquals(ms(LocalDate(2026, 12, 7).atTime(0, 0, 0)), w.startInclusiveMs)
        assertEquals(ms(LocalDate(2026, 12, 14).atTime(0, 0, 0)), w.endExclusiveMs)

        // Buckets are Day-typed, oldest → newest, and tile the window exactly.
        w.buckets.forEachIndexed { i, b ->
            val day = LocalDate(2026, 12, 7 + i)
            assertEquals(AnalyticsUiState.ChartType.Day(day), b.chartType)
            assertEquals(ms(day.atTime(0, 0, 0)), b.startInclusiveMs)
            assertEquals(ms(day.plus(DatePeriod(days = 1)).atTime(0, 0, 0)), b.endExclusiveMs)
        }
        for (i in 1 until w.buckets.size) {
            assertEquals(w.buckets[i - 1].endExclusiveMs, w.buckets[i].startInclusiveMs, "Buckets must be contiguous")
        }
    }

    @Test
    fun thirtyAndNinetyDayWindowsUseEqualWidthWeekBuckets() {
        val today = LocalDate(2026, 12, 13)

        val w30 = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_30_DAYS, 0, today)
        assertEquals(30, w30.totalCalendarDays)
        assertEquals(6, w30.buckets.size)
        w30.buckets.forEach { b ->
            val spec = b.chartType as AnalyticsUiState.ChartType.Week
            assertEquals(4, spec.start.daysUntil(spec.end), "30-day range buckets must be 5-day spans")
        }
        // First and last bucket together cover the whole half-open window.
        assertEquals(w30.startInclusiveMs, w30.buckets.first().startInclusiveMs)
        assertEquals(w30.endExclusiveMs, w30.buckets.last().endExclusiveMs)

        val w90 = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_90_DAYS, 0, today)
        assertEquals(90, w90.totalCalendarDays)
        assertEquals(9, w90.buckets.size)
        assertEquals(w90.startInclusiveMs, w90.buckets.first().startInclusiveMs)
        assertEquals(w90.endExclusiveMs, w90.buckets.last().endExclusiveMs)
    }

    @Test
    fun thisYearClampsToTodayAndStepsBackByCalendarYear() {
        val midApril = LocalDate(2026, 4, 15)
        val current = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.THIS_YEAR, 0, midApril)
        assertEquals(LocalDate(2026, 1, 1), current.startDate)
        assertEquals(midApril, current.endDate)
        assertEquals(4, current.buckets.size, "Jan..Apr buckets, December untouched for the current year")
        val lastBucket = current.buckets.last()
        // April's bucket is clamped to tomorrow's midnight (today is inclusive).
        assertEquals(ms(midApril.plus(DatePeriod(days = 1)).atTime(0, 0, 0)), lastBucket.endExclusiveMs)
        assertTrue(current.buckets.dropLast(1).all { it.endExclusiveMs <= lastBucket.startInclusiveMs })

        // offset=1 is the FULL previous calendar year including an unclamped December.
        val previous = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.THIS_YEAR, 1, midApril)
        assertEquals(LocalDate(2025, 1, 1), previous.startDate)
        assertEquals(LocalDate(2025, 12, 31), previous.endDate)
        assertEquals(365, previous.totalCalendarDays)
        assertEquals(12, previous.buckets.size)
        val december = previous.buckets.last()
        val decemberSpec = december.chartType as AnalyticsUiState.ChartType.Month
        assertEquals(kotlinx.datetime.Month.DECEMBER, decemberSpec.month)
        assertEquals(ms(LocalDate(2026, 1, 1).atTime(0, 0, 0)), december.endExclusiveMs)
    }

    @Test
    fun offsetStepsBackByExactlyOneWindowLength() {
        val today = LocalDate(2026, 12, 13)
        val oneBack = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_7_DAYS, 1, today)
        assertEquals(LocalDate(2026, 11, 30), oneBack.startDate)
        assertEquals(LocalDate(2026, 12, 6), oneBack.endDate)

        val twoBack = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_7_DAYS, 2, today)
        assertEquals(LocalDate(2026, 11, 23), twoBack.startDate)

        val monthBack = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_30_DAYS, 1, today)
        assertEquals(today.minus(DatePeriod(days = 59)), monthBack.startDate)
        assertEquals(today.minus(DatePeriod(days = 30)), monthBack.endDate)
    }

    @Test
    fun customWindowsClampInvertedRangesToASingleDay() {
        val start = LocalDate(2026, 5, 10)
        val end = LocalDate(2026, 5, 12)
        val normal = AnalyticsWindowBuilder.buildCustom(start, end)
        assertEquals(start, normal.startDate)
        assertEquals(end, normal.endDate)
        assertEquals(3, normal.totalCalendarDays)
        assertEquals(ms(end.plus(DatePeriod(days = 1)).atTime(0, 0, 0)), normal.endExclusiveMs)

        val inverted = AnalyticsWindowBuilder.buildCustom(startDate = end, endDate = start)
        assertEquals(end, inverted.startDate, "An inverted range collapses onto a single day at startDate")
        assertEquals(end, inverted.endDate)
        assertEquals(1, inverted.totalCalendarDays)
        assertEquals(
            inverted.startInclusiveMs,
            inverted.endExclusiveMs - 86_400_000L,
            "A clamped single-day window spans exactly one day of ms",
        )
    }

    // ── AnalyticsInvalidationBus ──

    @Test
    fun invalidationBusTicksMonotonicallyAndCarriesTheReason() = runTest {
        val bus = AnalyticsInvalidationBus()
        assertEquals(0L, bus.ticks.value.epoch, "A fresh bus starts at epoch 0")

        bus.notifyChanged(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
        bus.notifyChanged(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
        bus.notifyChanged(AnalyticsInvalidationReason.SYNC_APPLIED)
        bus.notifyChanged(AnalyticsInvalidationReason.FULL_RESET)

        assertEquals(4L, bus.ticks.value.epoch)
        assertEquals(AnalyticsInvalidationReason.FULL_RESET, bus.ticks.value.reason)

        // Fan-out: two concurrent subscribers each observe the new epoch after a notify.
        val observedEpochs = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        val collectors = observedEpochs.map { seen ->
            launch {
                bus.ticks.collect { tick -> seen += tick.epoch }
            }
        }
        runCurrent()
        bus.notifyChanged(AnalyticsInvalidationReason.HISTORY_DELETED)
        runCurrent()
        bus.notifyChanged(AnalyticsInvalidationReason.CATALOG_HYDRATED)
        runCurrent()
        assertEquals(6L, bus.ticks.value.epoch)
        for (seen in observedEpochs) {
            assertEquals(6L, seen.last(), "Every subscriber must observe the latest tick")
        }
        collectors.forEach { it.cancel() }
    }

    // ── AnalyticsEventLedger ──

    private class ScriptedPageSource(val rows: MutableList<PlaybackEventEntity>) {
        var fetchCalls = 0

        val fetchPageAfter: suspend (Int, Int, LocalDateTime) -> List<PlaybackEventEntity> = { offset, limit, cutoff ->
            fetchCalls++
            val cutoffMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(cutoff)
            rows
                .filter { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) > cutoffMs }
                .sortedByDescending { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
                .drop(offset)
                .take(limit)
        }
    }

    @Test
    fun ledgerBackfillsOnlyTheRequestedRangeThenServesWindowsFromMemory() = runTest {
        val today = LocalDate(2026, 12, 13)
        val rows = (0 until 31).map { d ->
            event(
                eventId = d.toLong() + 1,
                dt = today.minus(DatePeriod(days = d)).atTime(12, 0, 0),
                videoId = "v$d",
            )
        }.toMutableList()
        val source = ScriptedPageSource(rows)
        val ledger = AnalyticsEventLedger(fetchPageAfter = source.fetchPageAfter, pageSize = 10)

        // Ask for the last 7 days: the low-watermark backfill only fetches rows >= Dec 6.
        val w7 = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_7_DAYS, 0, today)
        assertEquals(7, ledger.getWindow(w7.startInclusiveMs, w7.endExclusiveMs).size)
        val fetchesAfterFirstWindow = source.fetchCalls

        // A narrower window inside the already-loaded range is served purely from memory.
        val oneDay = AnalyticsWindowBuilder.buildCustom(today, today)
        assertEquals(1, ledger.getWindow(oneDay.startInclusiveMs, oneDay.endExclusiveMs).size)
        assertEquals(fetchesAfterFirstWindow, source.fetchCalls, "No refetch for an already-covered window")

        // Asking further back triggers exactly one more backfill down to the new low watermark.
        val w30 = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_30_DAYS, 0, today)
        assertEquals(30, ledger.getWindow(w30.startInclusiveMs, w30.endExclusiveMs).size)
        assertTrue(source.fetchCalls > fetchesAfterFirstWindow)
    }

    @Test
    fun ledgerSlicesHalfOpenAtExactMillisecondBoundaries() = runTest {
        val today = LocalDate(2026, 12, 13)
        val rows = listOf(
            event(1, today.atTime(10, 0, 0), "a"),
            event(2, today.atTime(10, 0, 1), "b"), // +1s
            event(3, today.atTime(23, 59, 59), "c"),
        )
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, _ -> if (offset == 0) rows.take(limit) else emptyList() },
        )

        val a = ms(today.atTime(10, 0, 0))
        val b = ms(today.atTime(10, 0, 1))
        val c = ms(today.atTime(23, 59, 59))

        assertEquals(listOf("a"), ledger.getWindow(a, b).map { it.videoId }, "end is exclusive")
        assertEquals(listOf("b"), ledger.getWindow(b, c).map { it.videoId }, "start is inclusive")
        assertEquals(listOf("a", "b", "c"), ledger.getWindow(a, c + 1).map { it.videoId })
        assertTrue(ledger.getWindow(c, c).isEmpty(), "Empty half-open range yields nothing")
        assertTrue(ledger.getWindow(c, a).isEmpty(), "Inverted range yields nothing")
    }

    @Test
    fun ledgerDeduplicatesByEventIdThenByVideoAndTimestamp() = runTest {
        val today = LocalDate(2026, 12, 13)
        val rows = mutableListOf(
            event(101, today.atTime(9, 30, 0), "vid_pk"),
            event(101, today.atTime(9, 30, 0), "vid_pk_updated"), // same PK — must collapse, last write wins
            event(0, today.atTime(9, 30, 5), "vid_vt"), // no PK: falls back to the videoId+timestamp key
            event(0, today.atTime(9, 30, 5), "vid_vt"), // identical replay of the same fallback key — must collapse
            event(0, today.atTime(9, 30, 10), "vid_vt"), // same video, +5s — a distinct play
        )
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, _ -> if (offset == 0) rows.take(limit) else emptyList() },
        )
        val w = AnalyticsWindowBuilder.buildCustom(today, today)
        val window = ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs)

        assertEquals(3, window.size, "PK dedupe and videoId+timestamp dedupe must both collapse")
        // Distinct timestamps keep the sort deterministic; last write wins per dedupe key.
        assertEquals(
            listOf("vid_pk_updated", "vid_vt", "vid_vt"),
            window.map { it.videoId },
        )
    }

    @Test
    fun catalogHydratedIsANoOpWhileHistoryDeletedAndFullResetForceReload() = runTest {
        val today = LocalDate(2026, 12, 13)
        val rows = mutableListOf(event(1, today.atTime(8, 0, 0), "v1"))
        val source = ScriptedPageSource(rows)
        val ledger = AnalyticsEventLedger(fetchPageAfter = source.fetchPageAfter)
        val w = AnalyticsWindowBuilder.buildCustom(today, today)
        assertEquals(1, ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).size)
        val fetchesAfterLoad = source.fetchCalls

        // CATALOG_HYDRATED must not disturb the loaded window (metadata-only refresh).
        ledger.onInvalidated(AnalyticsInvalidationReason.CATALOG_HYDRATED)
        assertEquals(fetchesAfterLoad, source.fetchCalls)
        assertEquals(1, ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).size)

        // HISTORY_DELETED resets the ledger: the next read re-backfills from the source.
        rows.clear()
        ledger.onInvalidated(AnalyticsInvalidationReason.HISTORY_DELETED)
        assertTrue(ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).isEmpty())
        assertTrue(source.fetchCalls > fetchesAfterLoad)

        // A live play arriving after the reset is picked up by the PLAYBACK_RECORDED delta path.
        rows += event(2, today.atTime(9, 0, 0), "v2")
        ledger.onInvalidated(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
        assertEquals(1, ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).size)

        // FULL_RESET behaves the same for a hard sign-out / data wipe.
        rows.clear()
        ledger.onInvalidated(AnalyticsInvalidationReason.FULL_RESET)
        assertTrue(ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).isEmpty())
    }

    @Test
    fun syncDeltaPicksUpLivePlaysWithinTheOverlapWindow() = runTest {
        val today = LocalDate(2026, 12, 13)
        val rows = mutableListOf(
            event(1, today.atTime(10, 0, 0), "v_head"),
        )
        val ledger = AnalyticsEventLedger(fetchPageAfter = ScriptedPageSource(rows).fetchPageAfter)
        val w = AnalyticsWindowBuilder.buildCustom(today, today)
        assertEquals(1, ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).size)

        // A brand-new play (delta above the high watermark) is picked up without a reset.
        rows += event(2, today.atTime(11, 0, 0), "v_new")
        ledger.syncDelta()
        assertEquals(2, ledger.getWindow(w.startInclusiveMs, w.endExclusiveMs).size)
    }
}
