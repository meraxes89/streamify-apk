package com.maxrave.simpmusic.ui.screen.player.content

import com.maxrave.domain.data.model.streams.TimeLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerTimelineRecompositionTest {
    @Test
    fun quantizeToSecondsCollapsesSubSecondTicksIntoOneEmissionPerSecond() =
        runTest {
            val source = MutableStateFlow(TimeLine(current = 1000L, total = 60_000L, bufferedPercent = 0, loading = false))
            val collected = mutableListOf<Long>()

            val quantized = source.quantizeToSeconds()
            // Simulate 50 ms ticks across 2 seconds
            val samples = listOf(1000L, 1050L, 1200L, 1950L, 2000L, 2050L, 2999L, 3000L)
            val flowValues =
                kotlinx.coroutines.flow.flow {
                    samples.forEach { ms ->
                        emit(TimeLine(current = ms, total = 60_000L, bufferedPercent = 0, loading = false))
                    }
                }.quantizeToSeconds().toList()

            flowValues.forEach { collected.add(it.current) }
            assertEquals(listOf(1000L, 2000L, 3000L), collected)
        }

    @Test
    fun distinctLoadingEmitsOnlyOnLoadingFlips() =
        runTest {
            val flips =
                kotlinx.coroutines.flow.flowOf(
                    TimeLine(current = 0L, total = 60_000L, bufferedPercent = 0, loading = true),
                    TimeLine(current = 50L, total = 60_000L, bufferedPercent = 0, loading = true),
                    TimeLine(current = 100L, total = 60_000L, bufferedPercent = 0, loading = false),
                    TimeLine(current = 150L, total = 60_000L, bufferedPercent = 0, loading = false),
                    TimeLine(current = 200L, total = 60_000L, bufferedPercent = 0, loading = true),
                ).distinctLoading().toList()

            assertEquals(listOf(true, false, true), flips)
        }

    @Test
    fun skipWhenCollapsedDropsAllEmissionsUntilExpanded() =
        runTest {
            val source = MutableStateFlow(TimeLine(current = 0L, total = 60_000L, bufferedPercent = 0))
            assertEquals(
                emptyList(),
                source.skipWhenCollapsed(collapsed = true).firstBatch(),
            )
            assertEquals(
                listOf(0L),
                source.skipWhenCollapsed(collapsed = false).firstBatch(),
            )
        }

    @Test
    fun timelineLabelSecondsRoundLikeFormatDuration() {
        // Total label: whole seconds, negative totals keep the negative sentinel.
        assertEquals(60L, timelineTotalLabelSeconds(60_000L))
        assertEquals(59L, timelineTotalLabelSeconds(59_999L))
        assertEquals(0L, timelineTotalLabelSeconds(0L))
        assertEquals(-1L, timelineTotalLabelSeconds(-1L))

        // Elapsed label: fraction of total, rounded then truncated to whole seconds.
        assertEquals(30L, timelineElapsedLabelSeconds(60_000L, 0.5f))
        assertEquals(0L, timelineElapsedLabelSeconds(60_000L, 0f))
        assertEquals(59L, timelineElapsedLabelSeconds(59_999L, 1f))
        // (-1ms * 0.5).roundToLong() == 0, matching formatDuration(0) == "0:00" today.
        assertEquals(0L, timelineElapsedLabelSeconds(-1L, 0.5f))
        // Zero fraction of a negative total is exactly 0 today (formatDuration(0)); keep it.
        assertEquals(0L, timelineElapsedLabelSeconds(-1L, 0f))
        // Fractions are clamped like the slider range that feeds them.
        assertEquals(60L, timelineElapsedLabelSeconds(60_000L, 1.5f))
    }

    private suspend fun kotlinx.coroutines.flow.Flow<TimeLine>.firstBatch(): List<Long> =
        kotlinx.coroutines.withTimeoutOrNull(50L) {
            take(1).toList().map { it.current }
        } ?: emptyList()
}
