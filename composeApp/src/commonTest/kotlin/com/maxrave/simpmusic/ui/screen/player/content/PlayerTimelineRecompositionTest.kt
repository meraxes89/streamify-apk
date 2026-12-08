package com.maxrave.simpmusic.ui.screen.player.content

import com.maxrave.domain.data.model.streams.TimeLine
import dev.weft.compose.WeftSnapshotGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerTimelineRecompositionTest {

    @Test
    fun secondQuantizedTimelineFlowEmitsAtMostTwiceAcross120Ticks() = runBlocking {
        WeftSnapshotGuard.strictDebugChecks = true
        val flow = MutableStateFlow(TimeLine(current = 0L, total = 180_000L, loading = false, isCrossfading = false))
        val quantized =
            flow.distinctUntilChanged { a, b ->
                (a.current / 1000L) == (b.current / 1000L) &&
                    a.total == b.total &&
                    a.isCrossfading == b.isCrossfading &&
                    a.loading == b.loading
            }

        var emissions = 0
        // Simulate 120 ticks at 16ms (~1.92 seconds -> only 2 second boundaries: 0s and 1s)
        val collected = mutableListOf<Long>()
        val job =
            kotlinx.coroutines.launch {
                quantized.take(2).collect {
                    emissions++
                    collected.add(it.current / 1000L)
                }
            }
        for (frame in 1..120) {
            flow.value = flow.value.copy(current = frame * 16L)
            kotlinx.coroutines.yield()
        }
        job.join()
        assertTrue(emissions <= 2)
        assertEquals(listOf(0L, 1L), collected)
    }
}
