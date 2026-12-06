package com.maxrave.simpmusic.startup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

private data class TestCrossfadeSnapshot(
    val enabled: Boolean,
    val durationMs: Int,
    val djMode: Boolean,
    val watchVideo: Boolean,
    val skipAlbum: Boolean,
)

class CrossfadePrefsFlowTest {

    @Test
    fun `distinct combine suppresses repeated identical preference emissions`() = runTest {
        val enabled = MutableStateFlow(false)
        val duration = MutableStateFlow(5000)
        val djMode = MutableStateFlow(true)
        val watchVideo = MutableStateFlow(false)
        val skipAlbum = MutableStateFlow(false)

        val collected = mutableListOf<TestCrossfadeSnapshot>()
        val job = launch {
            combine(enabled, duration, djMode, watchVideo, skipAlbum) { e, d, dj, v, s ->
                TestCrossfadeSnapshot(e, d, dj, v, s)
            }.distinctUntilChanged()
                .take(2)
                .toList(collected)
        }

        // Let collector receive initial snapshot before emitting updates
        yield()

        // Simulate unrelated DataStore writes re-emitting identical values
        repeat(5) {
            enabled.value = false
            duration.value = 5000
            yield()
        }
        // Real preference change
        enabled.value = true
        job.join()

        assertEquals(2, collected.size)
        assertEquals(false, collected[0].enabled)
        assertEquals(true, collected[1].enabled)
    }
}
