package com.streamify.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntranceTest {
    @Test
    fun registryRecordsPushAndPopTransitionsByEntryId() {
        val registry = NavEntranceRegistry()

        registry.record(
            entryId = "entry-1",
            spec = MotionSpec(kind = MotionKind.Fade, forward = true, durationMillis = 500),
        )
        val pushInfo = registry.infoFor("entry-1")
        assertNotNull(pushInfo)
        assertEquals("entry-1", pushInfo.entryId)
        assertFalse(pushInfo.isPop)
        assertEquals(MotionKind.Fade, pushInfo.motionKind)
        assertEquals(500, pushInfo.durationMillis)
        assertTrue(pushInfo.shouldAnimateEntrance(reduceMotion = false))
        assertFalse(pushInfo.shouldAnimateEntrance(reduceMotion = true))

        // Re-entering the same entry via pop updates isPop to true so choreography is skipped.
        registry.record(
            entryId = "entry-1",
            spec = MotionSpec(kind = MotionKind.SharedAxisZ, forward = false, durationMillis = 500),
        )
        val popInfo = registry.infoFor("entry-1")
        assertNotNull(popInfo)
        assertTrue(popInfo.isPop)
        assertEquals(MotionKind.SharedAxisZ, popInfo.motionKind)
        assertFalse(popInfo.shouldAnimateEntrance(reduceMotion = false))
    }

    @Test
    fun registryEvictsOldestEntryWhenMaxEntriesReached() {
        val registry = NavEntranceRegistry(maxEntries = 3)
        val spec = MotionSpec(kind = MotionKind.SharedAxisX, forward = true, durationMillis = 500)

        registry.record("e1", spec)
        registry.record("e2", spec)
        registry.record("e3", spec)
        assertEquals(3, registry.size())

        registry.record("e4", spec)
        assertEquals(3, registry.size())
        assertNull(registry.infoFor("e1"))
        assertNotNull(registry.infoFor("e2"))
        assertNotNull(registry.infoFor("e3"))
        assertNotNull(registry.infoFor("e4"))
    }

    @Test
    fun registryEvictRemovesEntryWithoutAffectingOthers() {
        val registry = NavEntranceRegistry()
        val spec = MotionSpec(kind = MotionKind.SharedAxisX, forward = true, durationMillis = 280)

        registry.record("e1", spec)
        registry.record("e2", spec)
        registry.evict("e1")

        assertEquals(1, registry.size())
        assertNull(registry.infoFor("e1"))
        assertNotNull(registry.infoFor("e2"))
    }
}
