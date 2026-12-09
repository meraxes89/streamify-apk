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
}
