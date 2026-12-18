package com.maxrave.data.repository

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RacingVideoIdsTest {
    @Test
    fun beginAndEndTrackMembership() {
        val racing = RacingVideoIds()
        assertTrue(racing.ids.value.isEmpty())

        racing.begin("video-a")
        racing.begin("video-b")
        assertEquals(setOf("video-a", "video-b"), racing.ids.value)

        racing.end("video-a")
        assertEquals(setOf("video-b"), racing.ids.value)

        racing.end("video-b")
        assertTrue(racing.ids.value.isEmpty())
        // Ending an id that never began is a no-op (every settlement path ends its own race).
        racing.end("video-b")
        assertFalse("video-b" in racing.ids.value)
    }

    @Test
    fun beginIsIdempotentPerVideo() {
        val racing = RacingVideoIds()
        racing.begin("video-a")
        racing.begin("video-a")
        assertEquals(setOf("video-a"), racing.ids.value)
    }
}