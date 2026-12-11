package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.maxrave.simpmusic.expect.ui.SovereignBackdropRegistry
import com.maxrave.simpmusic.expect.ui.SovereignBackdropState
import com.maxrave.simpmusic.expect.ui.SovereignPyramidPacer
import com.maxrave.simpmusic.expect.ui.shouldInvalidateBackdropForShellChange
import com.streamify.graphics.api.GlassBackdropLevel
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.governor.RenderTier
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
        assertFalse(
            shouldConsumeFullOpticsSlot(
                hasParentBackdrop = false,
                activeTier = RenderTier.Tier4_Safe,
                cropScale = 0f,
            ),
        )
        assertTrue(
            shouldConsumeFullOpticsSlot(
                hasParentBackdrop = false,
                activeTier = RenderTier.Tier1_Ultra,
                cropScale = 1f,
            ),
        )
    }

    @Test
    fun dedicatedCropLayerGateIsPlatformFreeAndSlotBound() {
        // Phase 7: the dedicated-crop gate no longer depends on the platform —
        // Android AGSL and the Skiko layer-effect lane share the owned-crop contract.
        assertTrue(
            shouldUseDedicatedCropLayer(
                isActivePill = false,
                activeTier = RenderTier.Tier2_Balanced,
                cropScale = 0.55f,
                hasFullOpticsSlot = true,
            ),
        )
        assertTrue(
            shouldUseDedicatedCropLayer(
                isActivePill = false,
                activeTier = RenderTier.Tier1_Ultra,
                cropScale = 1f,
                hasFullOpticsSlot = true,
            ),
        )
        // Active pills ride the parent capsule and never record their own crop.
        assertFalse(
            shouldUseDedicatedCropLayer(
                isActivePill = true,
                activeTier = RenderTier.Tier1_Ultra,
                cropScale = 1f,
                hasFullOpticsSlot = true,
            ),
        )
        // Tier 4 / zero scale / slot-capped surfaces fall back to the shared layer.
        assertFalse(
            shouldUseDedicatedCropLayer(
                isActivePill = false,
                activeTier = RenderTier.Tier4_Safe,
                cropScale = 0.55f,
                hasFullOpticsSlot = true,
            ),
        )
        assertFalse(
            shouldUseDedicatedCropLayer(
                isActivePill = false,
                activeTier = RenderTier.Tier2_Balanced,
                cropScale = 0f,
                hasFullOpticsSlot = true,
            ),
        )
        assertFalse(
            shouldUseDedicatedCropLayer(
                isActivePill = false,
                activeTier = RenderTier.Tier2_Balanced,
                cropScale = 0.55f,
                hasFullOpticsSlot = false,
            ),
        )
    }

    @Test
    fun dedicatedCropBypassPacerWhenMorphGeometryChanges() {
        val basePos = Offset(24f, 800f)
        val baseSize = IntSize(600, 120)

        // Initial capture always runs even if pacer skips
        assertTrue(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = -1L,
                lastWindowPos = Offset.Zero,
                lastCropScale = -1f,
                lastSize = IntSize.Zero,
                sceneVersion = 1L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = baseSize,
                captureAllowedThisFrame = false,
            ),
        )

        // Clean state does not recapture
        assertFalse(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 1L,
                lastWindowPos = basePos,
                lastCropScale = 0.55f,
                lastSize = baseSize,
                sceneVersion = 1L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = baseSize,
                captureAllowedThisFrame = true,
            ),
        )

        // Fold morph size change MUST recapture even when pacer denies content capture
        assertTrue(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 1L,
                lastWindowPos = basePos,
                lastCropScale = 0.55f,
                lastSize = baseSize,
                sceneVersion = 1L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = IntSize(128, 128),
                captureAllowedThisFrame = false,
            ),
        )

        // Content-only change still obeys pacer
        assertFalse(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 1L,
                lastWindowPos = basePos,
                lastCropScale = 0.55f,
                lastSize = baseSize,
                sceneVersion = 2L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = baseSize,
                captureAllowedThisFrame = false,
            ),
        )
        assertTrue(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 1L,
                lastWindowPos = basePos,
                lastCropScale = 0.55f,
                lastSize = baseSize,
                sceneVersion = 2L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = baseSize,
                captureAllowedThisFrame = true,
            ),
        )
    }

    @Test
    fun dedicatedCropBypassPacerWhenWindowPositionShiftsDuringSlideIn() {
        val midSlidePos = Offset(24f, 840f)
        val restingPos = Offset(24f, 800f)
        val barSize = IntSize(600, 120)

        // Slide-in / AnimatedVisibility position change MUST recapture even when pacer denies capture
        assertTrue(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 1L,
                lastWindowPos = midSlidePos,
                lastCropScale = 0.55f,
                lastSize = barSize,
                sceneVersion = 1L,
                offset = restingPos,
                cropScale = 0.55f,
                currentSize = barSize,
                captureAllowedThisFrame = false,
            ),
        )
    }

    @Test
    fun markSceneCapturedPreventsSelfInvalidationTrailingFlush() {
        val pendingCallbacks = mutableListOf<() -> Unit>()
        var flushCount = 0
        val pacer = SovereignPyramidPacer(
            scheduleVsync = { cb -> pendingCallbacks.add(cb) },
            onFlushRequested = { flushCount++ },
        )

        pacer.markSceneCaptured()
        assertEquals(1L, pacer.sceneVersion)
        assertEquals(1L, pacer.lastPyramidVersion)
        assertFalse(pacer.skippedWhileDirty)
        assertFalse(pacer.trailingFlushScheduled)
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true))
        assertEquals(0, pendingCallbacks.size)
        assertEquals(0, flushCount)
    }

    @Test
    fun markSceneCapturedResetsTrailingFlushLatchWhenNoOpVsyncUsed() {
        val pacer = SovereignPyramidPacer(
            scheduleVsync = { /* no-op callback, e.g. iOS/Wasm */ },
            onFlushRequested = {},
        )
        pacer.markSceneDirty()
        assertTrue(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))
        pacer.markSceneDirty()
        assertFalse(pacer.shouldUpdatePyramid(paceAt60Hz = true, scrollCaptureHz = 30))
        assertTrue(pacer.trailingFlushScheduled)

        pacer.markSceneCaptured()
        assertFalse(pacer.trailingFlushScheduled)
    }

    // region OpticsSlotLease (#552): slot lifecycle across visibility/owner flips

    private class FakeOpticsOwner {
        var activeSlots: Int = 0
        var releaseCalls: Int = 0

        fun tryAcquire(): Boolean {
            if (activeSlots >= SovereignBackdropState.MAX_FULL_OPTICS_SURFACES) return false
            activeSlots++
            return true
        }

        fun release() {
            releaseCalls++
            activeSlots = (activeSlots - 1).coerceAtLeast(0)
        }
    }

    private fun fakeLease() = OpticsSlotLease<FakeOpticsOwner>(
        tryAcquire = { it.tryAcquire() },
        releaseSlot = { it.release() },
    )

    @Test
    fun opticsLeaseAcquiresOnceAndReleasesWhenSlotNoLongerWanted() {
        val owner = FakeOpticsOwner()
        val lease = fakeLease()

        assertTrue(lease.sync(wantsSlot = true, ownerState = owner))
        assertEquals(1, owner.activeSlots)

        // Re-sync while held must not double-acquire.
        assertTrue(lease.sync(wantsSlot = true, ownerState = owner))
        assertEquals(1, owner.activeSlots)

        // Visibility/tier flip to not-wanted releases exactly once.
        assertFalse(lease.sync(wantsSlot = false, ownerState = owner))
        assertEquals(0, owner.activeSlots)
        assertEquals(1, owner.releaseCalls)

        // Repeated not-wanted syncs and dispose-path releases stay idempotent.
        assertFalse(lease.sync(wantsSlot = false, ownerState = owner))
        lease.release()
        assertEquals(1, owner.releaseCalls)
        assertEquals(0, owner.activeSlots)
    }

    @Test
    fun opticsLeaseReleasesPreviousOwnerWhenBackdropSwitches() {
        val first = FakeOpticsOwner()
        val second = FakeOpticsOwner()
        val lease = fakeLease()

        assertTrue(lease.sync(wantsSlot = true, ownerState = first))
        assertTrue(lease.sync(wantsSlot = true, ownerState = second))

        assertEquals(0, first.activeSlots)
        assertEquals(1, first.releaseCalls)
        assertEquals(1, second.activeSlots)

        lease.release()
        assertEquals(0, second.activeSlots)
        lease.release()
        assertEquals(1, second.releaseCalls)
    }

    @Test
    fun opticsLeaseDenialAtCapRetriesOnNextSyncAfterRelease() {
        val owner = FakeOpticsOwner()
        val leases = List(SovereignBackdropState.MAX_FULL_OPTICS_SURFACES) { fakeLease() }
        leases.forEach { lease ->
            assertTrue(lease.sync(wantsSlot = true, ownerState = owner))
        }
        assertEquals(SovereignBackdropState.MAX_FULL_OPTICS_SURFACES, owner.activeSlots)

        val waiter = fakeLease()
        assertFalse(waiter.sync(wantsSlot = true, ownerState = owner))
        assertFalse(waiter.held)

        leases.first().release()
        assertTrue(waiter.sync(wantsSlot = true, ownerState = owner))
        assertEquals(SovereignBackdropState.MAX_FULL_OPTICS_SURFACES, owner.activeSlots)
    }

    @Test
    fun opticsLeaseSyncWithNullOwnerReleasesAndDenies() {
        val owner = FakeOpticsOwner()
        val lease = fakeLease()

        assertTrue(lease.sync(wantsSlot = true, ownerState = owner))
        assertFalse(lease.sync(wantsSlot = true, ownerState = null))
        assertEquals(0, owner.activeSlots)
        assertFalse(lease.held)
    }

    @Test
    fun scrollFreezeRegistryResetsCleanlyToFalse() {
        SovereignBackdropRegistry.resetScrollPacingForTest()
        SovereignBackdropRegistry.acquireScrollPacing()
        assertTrue(SovereignBackdropRegistry.isScrollInProgress)
        SovereignBackdropRegistry.releaseScrollPacing()
        assertFalse(SovereignBackdropRegistry.isScrollInProgress)
    }

    @Test
    fun dedicatedCropRecapturesWhenSourceCaptureTickAdvanced() {
        val basePos = Offset(24f, 800f)
        val baseSize = IntSize(600, 120)
        assertTrue(
            shouldCaptureDedicatedCrop(
                lastCapturedVersion = 2L,
                lastWindowPos = basePos,
                lastCropScale = 0.55f,
                lastSize = baseSize,
                sceneVersion = 2L,
                offset = basePos,
                cropScale = 0.55f,
                currentSize = baseSize,
                captureAllowedThisFrame = false,
                captureTickChanged = true,
            ),
        )
    }

    @Test
    fun shellBackdropInvalidatesOnReentryOrRouteSwitchOnlyWhenActive() {
        // Returning from nav transition / collapsed NowPlaying -> must invalidate
        assertTrue(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = false,
                isCaptureActive = true,
                previousRoute = "Home",
                currentRoute = "Home",
            ),
        )
        // Instant tab swap while capture stays active -> must invalidate
        assertTrue(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = true,
                isCaptureActive = true,
                previousRoute = "Search",
                currentRoute = "Home",
            ),
        )
        // Steady-state on same route -> do not invalidate
        assertFalse(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = true,
                isCaptureActive = true,
                previousRoute = "Home",
                currentRoute = "Home",
            ),
        )
        // Inactive capture (transition running / fullscreen) -> do not invalidate
        assertFalse(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = true,
                isCaptureActive = false,
                previousRoute = "Album",
                currentRoute = "Home",
            ),
        )
    }

    @Test
    fun shellBackdropInvalidationFreezesWhileSheetInMotion() {
        // Capture reactivating mid-collapse (progress ~0.5) must not flush mid-morph (#585):
        // the App effect freezes its trackers and this predicate suppresses regardless.
        assertFalse(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = false,
                isCaptureActive = true,
                previousRoute = "Home",
                currentRoute = "Home",
                isSheetInMotion = true,
            ),
        )
        // Route switch during motion is likewise deferred, not dropped: at settle the caller
        // re-evaluates with the pre-motion trackers and isSheetInMotion = false.
        assertFalse(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = true,
                isCaptureActive = true,
                previousRoute = "Search",
                currentRoute = "Home",
                isSheetInMotion = true,
            ),
        )
        assertTrue(
            shouldInvalidateBackdropForShellChange(
                wasCaptureActive = true,
                isCaptureActive = true,
                previousRoute = "Search",
                currentRoute = "Home",
                isSheetInMotion = false,
            ),
        )
    }

    @Test
    fun scrollPacingRefcountHoldsUntilLastRelease() {
        SovereignBackdropRegistry.resetScrollPacingForTest()
        try {
            assertFalse(SovereignBackdropRegistry.isScrollInProgress)

            SovereignBackdropRegistry.acquireScrollPacing()
            SovereignBackdropRegistry.acquireScrollPacing()
            assertTrue(SovereignBackdropRegistry.isScrollInProgress)

            // One screen settling must not clear pacing for a list still flinging (#595).
            SovereignBackdropRegistry.releaseScrollPacing()
            assertTrue(SovereignBackdropRegistry.isScrollInProgress)

            SovereignBackdropRegistry.releaseScrollPacing()
            assertFalse(SovereignBackdropRegistry.isScrollInProgress)

            // Over-release is a no-op, never negative or stuck.
            SovereignBackdropRegistry.releaseScrollPacing()
            assertFalse(SovereignBackdropRegistry.isScrollInProgress)
        } finally {
            SovereignBackdropRegistry.resetScrollPacingForTest()
        }
    }
}
