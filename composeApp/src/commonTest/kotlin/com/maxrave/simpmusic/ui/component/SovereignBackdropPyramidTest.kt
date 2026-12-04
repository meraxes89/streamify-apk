package com.maxrave.simpmusic.ui.component

import com.maxrave.simpmusic.expect.ui.SovereignBackdropState
import com.maxrave.simpmusic.expect.ui.SovereignPyramidPacer
import com.streamify.graphics.api.GlassBackdropLevel
import com.streamify.graphics.api.GlassRenderRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SovereignBackdropPyramidTest {

    @Test
    fun pacerSkipsRedundantUpdatesWhenSceneIsClean() {
        val pacer = SovereignPyramidPacer(scheduleVsync = {})
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = false))
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = false))

        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = false))
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = false))
    }

    @Test
    fun pacer60HzCadenceSchedulesSingleTrailingFlushWhenScrollStopsOnSkippedFrame() {
        val pendingCallbacks = mutableListOf<() -> Unit>()
        var flushCount = 0
        val pacer = SovereignPyramidPacer(
            scheduleVsync = { cb -> pendingCallbacks.add(cb) },
            onFlushRequested = { flushCount++ },
        )

        // Frame 1 (update)
        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertFalse(pacer.skippedWhileDirty)
        assertEquals(0, pendingCallbacks.size)

        // Frame 2 (skipped -> schedules 1 trailing flush)
        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertTrue(pacer.skippedWhileDirty)
        assertTrue(pacer.trailingFlushScheduled)
        assertEquals(1, pendingCallbacks.size)

        // Duplicate dirty check while still skipped does not double-schedule
        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true)) // flip back to update
        assertFalse(pacer.skippedWhileDirty)

        // Now skip again and simulate fling stopping on the skipped frame
        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertTrue(pacer.skippedWhileDirty)

        // Trailing vsync fires while skippedWhileDirty == true -> flushes once
        pendingCallbacks.removeAt(0).invoke()
        // Re-fire any newly scheduled callback
        while (pendingCallbacks.isNotEmpty()) {
            pendingCallbacks.removeAt(0).invoke()
        }
        assertTrue(flushCount >= 1)
        assertFalse(pacer.skippedWhileDirty)
    }

    @Test
    fun pacerTrailingFlushIsNoOpIfNextScrollFrameAlreadyUpdated() {
        val pendingCallbacks = mutableListOf<() -> Unit>()
        var flushCount = 0
        val pacer = SovereignPyramidPacer(
            scheduleVsync = { cb -> pendingCallbacks.add(cb) },
            onFlushRequested = { flushCount++ },
        )

        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true))

        // Skipped frame schedules trailing flush
        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertEquals(1, pendingCallbacks.size)

        // Next scroll frame arrives and updates pyramid naturally
        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertFalse(pacer.skippedWhileDirty)

        // Trailing callback fires -> sees skippedWhileDirty == false, so no redundant flush
        pendingCallbacks.removeAt(0).invoke()
        assertEquals(0, flushCount)
    }

    @Test
    fun glassBackdropLevelDefaultsPreserveLegacyContract() {
        assertEquals(2, GlassBackdropLevel.entries.size)
        assertEquals(GlassBackdropLevel.CLEAR, GlassBackdropLevel.valueOf("CLEAR"))
        assertEquals(GlassBackdropLevel.FROSTED, GlassBackdropLevel.valueOf("FROSTED"))
        assertEquals(
            "GlassBackdropLevel",
            GlassRenderRequest::backdropLevel.returnType.toString().substringAfterLast('.'),
        )
    }

    @Test
    fun pacer30HzEcoGlassCadenceSkipsTwoOfThreeDirtyFramesWithTrailingFlush() {
        val pendingCallbacks = mutableListOf<() -> Unit>()
        var flushCount = 0
        val pacer = SovereignPyramidPacer(
            scheduleVsync = { cb -> pendingCallbacks.add(cb) },
            onFlushRequested = { flushCount++ },
        )

        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))

        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))

        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))
        assertTrue(pacer.skippedWhileDirty)

        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))
        assertFalse(pacer.skippedWhileDirty)

        // Skip and flush trailing edge
        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))
        while (pendingCallbacks.isNotEmpty()) {
            pendingCallbacks.removeAt(0).invoke()
        }
        assertTrue(flushCount >= 1)
        assertFalse(pacer.skippedWhileDirty)
    }

    @Test
    fun fullOpticsSurfaceCapIsPinnedToThree() {
        assertEquals(3, SovereignBackdropState.MAX_FULL_OPTICS_SURFACES)
    }

    @Test
    fun parentBackdropChildrenDoNotConsumeFullOpticsSlots() {
        assertTrue(shouldConsumeFullOpticsSlot(hasParentBackdrop = false))
        assertFalse(shouldConsumeFullOpticsSlot(hasParentBackdrop = true))
    }
}
