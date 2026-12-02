package com.streamify.analytics

import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

data class AnalyticsWindow(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val startInclusiveMs: Long,
    val endExclusiveMs: Long,
    val totalCalendarDays: Int,
    val buckets: List<AnalyticsBucketSpec>,
)

data class AnalyticsBucketSpec(
    val chartType: AnalyticsUiState.ChartType,
    val startInclusiveMs: Long,
    val endExclusiveMs: Long,
)

@OptIn(ExperimentalTime::class)
object AnalyticsWindowBuilder {
    fun localDateTimeToKeyMs(dt: LocalDateTime): Long =
        dt.toInstant(TimeZone.UTC).toEpochMilliseconds()

    fun build(
        dayRange: AnalyticsUiState.DayRange,
        offset: Int,
        today: LocalDate,
    ): AnalyticsWindow {
        val (startDate, endDate) = when (dayRange) {
            AnalyticsUiState.DayRange.THIS_YEAR -> {
                val year = today.year - offset
                val start = LocalDate(year, 1, 1)
                val end = if (offset == 0) today else LocalDate(year, 12, 31)
                start to end
            }
            else -> {
                val length = dayRange.lengthInDays
                val end = today.minus(DatePeriod(days = offset * length))
                val start = end.minus(DatePeriod(days = length - 1))
                start to end
            }
        }

        val startMs = localDateTimeToKeyMs(startDate.atTime(0, 0, 0))
        val endExclusiveDate = endDate.plus(DatePeriod(days = 1))
        val endExclusiveMs = localDateTimeToKeyMs(endExclusiveDate.atTime(0, 0, 0))
        val totalDays = (startDate.daysUntil(endDate) + 1).coerceAtLeast(1)

        val buckets = buildBuckets(dayRange, startDate, endDate)
        return AnalyticsWindow(
            startDate = startDate,
            endDate = endDate,
            startInclusiveMs = startMs,
            endExclusiveMs = endExclusiveMs,
            totalCalendarDays = totalDays,
            buckets = buckets,
        )
    }

    fun buildCustom(
        startDate: LocalDate,
        endDate: LocalDate,
    ): AnalyticsWindow {
        val safeEnd = if (endDate < startDate) startDate else endDate
        val startMs = localDateTimeToKeyMs(startDate.atTime(0, 0, 0))
        val endExclusiveMs = localDateTimeToKeyMs(safeEnd.plus(DatePeriod(days = 1)).atTime(0, 0, 0))
        val totalDays = (startDate.daysUntil(safeEnd) + 1).coerceAtLeast(1)
        return AnalyticsWindow(
            startDate = startDate,
            endDate = safeEnd,
            startInclusiveMs = startMs,
            endExclusiveMs = endExclusiveMs,
            totalCalendarDays = totalDays,
            buckets = emptyList(),
        )
    }

    private fun buildBuckets(
        dayRange: AnalyticsUiState.DayRange,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<AnalyticsBucketSpec> = when (dayRange) {
        AnalyticsUiState.DayRange.LAST_7_DAYS -> {
            // Oldest -> newest (7 x 1-day buckets)
            (0 until 7).map { i ->
                val day = startDate.plus(DatePeriod(days = i))
                val s = localDateTimeToKeyMs(day.atTime(0, 0, 0))
                val e = localDateTimeToKeyMs(day.plus(DatePeriod(days = 1)).atTime(0, 0, 0))
                AnalyticsBucketSpec(AnalyticsUiState.ChartType.Day(day), s, e)
            }
        }
        AnalyticsUiState.DayRange.LAST_30_DAYS -> {
            // Oldest -> newest (6 x 5-day buckets covering all 30 days)
            (0 until 6).map { i ->
                val bStart = startDate.plus(DatePeriod(days = i * 5))
                val bEnd = bStart.plus(DatePeriod(days = 4)).let { if (it > endDate) endDate else it }
                val s = localDateTimeToKeyMs(bStart.atTime(0, 0, 0))
                val e = localDateTimeToKeyMs(bEnd.plus(DatePeriod(days = 1)).atTime(0, 0, 0))
                AnalyticsBucketSpec(AnalyticsUiState.ChartType.Week(bStart, bEnd), s, e)
            }
        }
        AnalyticsUiState.DayRange.LAST_90_DAYS -> {
            // Oldest -> newest (9 x 10-day buckets covering all 90 days)
            (0 until 9).map { i ->
                val bStart = startDate.plus(DatePeriod(days = i * 10))
                val bEnd = bStart.plus(DatePeriod(days = 9)).let { if (it > endDate) endDate else it }
                val s = localDateTimeToKeyMs(bStart.atTime(0, 0, 0))
                val e = localDateTimeToKeyMs(bEnd.plus(DatePeriod(days = 1)).atTime(0, 0, 0))
                AnalyticsBucketSpec(AnalyticsUiState.ChartType.Week(bStart, bEnd), s, e)
            }
        }
        AnalyticsUiState.DayRange.THIS_YEAR -> {
            // Oldest -> newest (Jan..endDate.month)
            (1..endDate.month.number).map { monthNum ->
                val month = Month(monthNum)
                val mStart = LocalDate(endDate.year, monthNum, 1)
                val nextMonthStart = if (month == Month.DECEMBER) {
                    LocalDate(endDate.year + 1, 1, 1)
                } else {
                    LocalDate(endDate.year, monthNum + 1, 1)
                }
                val clampedEndExclusive = if (mStart <= endDate) {
                    val endPlusOne = endDate.plus(DatePeriod(days = 1))
                    if (nextMonthStart > endPlusOne) endPlusOne else nextMonthStart
                } else {
                    mStart
                }
                AnalyticsBucketSpec(
                    chartType = AnalyticsUiState.ChartType.Month(month, endDate.year),
                    startInclusiveMs = localDateTimeToKeyMs(mStart.atTime(0, 0, 0)),
                    endExclusiveMs = localDateTimeToKeyMs(clampedEndExclusive.atTime(0, 0, 0)),
                )
            }
        }
    }
}
