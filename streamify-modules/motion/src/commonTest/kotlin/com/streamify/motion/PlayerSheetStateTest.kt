package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSheetStateTest {
    @Test
    fun computePlayerSheetProgress_interpolatesCollapsedToExpandedAndDismissRange() {
        assertEquals(0f, computePlayerSheetProgress(80.dp, collapsedBound = 80.dp, expandedBound = 800.dp))
        assertEquals(0.5f, computePlayerSheetProgress(440.dp, collapsedBound = 80.dp, expandedBound = 800.dp))
        assertEquals(1f, computePlayerSheetProgress(800.dp, collapsedBound = 80.dp, expandedBound = 800.dp))
        assertTrue(computePlayerSheetProgress(40.dp, collapsedBound = 80.dp, expandedBound = 800.dp) < 0f)
        assertEquals(0f, computePlayerSheetProgress(80.dp, collapsedBound = 80.dp, expandedBound = 80.dp))
    }

    @Test
    fun resolvePlayerSheetFlingTarget_respectsVelocityAndMidpoints() {
        // High upward velocity always expands
        assertEquals(
            PlayerSheetAnchor.EXPANDED,
            resolvePlayerSheetFlingTarget(
                velocity = 300f,
                value = 100.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )

        // Downward fling above collapsed collapses rather than dismissing
        assertEquals(
            PlayerSheetAnchor.COLLAPSED,
            resolvePlayerSheetFlingTarget(
                velocity = -300f,
                value = 200.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )

        // Downward fling below collapsed dismisses when allowed, collapses when not
        assertEquals(
            PlayerSheetAnchor.DISMISSED,
            resolvePlayerSheetFlingTarget(
                velocity = -300f,
                value = 60.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )
        assertEquals(
            PlayerSheetAnchor.COLLAPSED,
            resolvePlayerSheetFlingTarget(
                velocity = -300f,
                value = 60.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = false,
            ),
        )

        // Low-velocity midpoint snaps
        assertEquals(
            PlayerSheetAnchor.COLLAPSED,
            resolvePlayerSheetFlingTarget(
                velocity = 0f,
                value = 439.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )
        assertEquals(
            PlayerSheetAnchor.EXPANDED,
            resolvePlayerSheetFlingTarget(
                velocity = 0f,
                value = 441.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )
        assertEquals(
            PlayerSheetAnchor.DISMISSED,
            resolvePlayerSheetFlingTarget(
                velocity = 0f,
                value = 39.dp,
                dismissedBound = 0.dp,
                collapsedBound = 80.dp,
                expandedBound = 800.dp,
                canDismiss = true,
            ),
        )
    }

    @Test
    fun playerSheetState_tracksTargetAnchorWithSeparateExpandSpec() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val animatable = Animatable(60.dp, Dp.VectorConverter).apply {
            updateBounds(60.dp, 800.dp)
        }
        val anchors = mutableListOf<Int>()
        val state = PlayerSheetState(
            draggableState = DraggableState {},
            coroutineScope = scope,
            animatable = animatable,
            onAnchorChanged = { anchors += it },
            initialCollapsedBound = 60.dp,
            initialAnchor = PlayerSheetAnchor.COLLAPSED,
            spatialSpec = snap(),
            expandSpatialSpec = spring(dampingRatio = 0.86f, stiffness = 260f),
            isDismissible = false,
        )

        state.expandSoft()
        assertEquals(PlayerSheetAnchor.EXPANDED, state.targetAnchor)
        state.collapseSoft()
        assertEquals(PlayerSheetAnchor.COLLAPSED, state.targetAnchor)
        assertEquals(listOf(PlayerSheetAnchor.EXPANDED, PlayerSheetAnchor.COLLAPSED), anchors)
    }

    @Test
    fun playerSheetState_updateBoundsWithUnchangedBoundsPreservesCollapsedValue() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val animatable = Animatable(60.dp, Dp.VectorConverter).apply {
            updateBounds(60.dp, 800.dp)
        }
        val state = PlayerSheetState(
            draggableState = DraggableState {},
            coroutineScope = scope,
            animatable = animatable,
            onAnchorChanged = {},
            initialCollapsedBound = 60.dp,
            initialAnchor = PlayerSheetAnchor.COLLAPSED,
            spatialSpec = spring(),
            expandSpatialSpec = spring(dampingRatio = 0.86f, stiffness = 260f),
            isDismissible = false,
        )

        state.updateBounds(0.dp, 800.dp, 60.dp, PlayerSheetAnchor.COLLAPSED)
        assertFalse(state.isExpanded)
        assertEquals(60.dp, state.value)
    }

    @Test
    fun dragDeltaBatcher_coalescesPerFrameAndCancelPendingPreventsStaleSnap() = runBlocking {
        val flushed = mutableListOf<Float>()
        val batcher = DragDeltaBatcher { flushed += it }
        val gate = CompletableDeferred<Unit>()

        batcher.enqueue(-12f, this) { gate.await() }
        batcher.enqueue(-18f, this) { gate.await() }
        yield()
        gate.complete(Unit)
        yield()
        assertEquals(listOf(-30f), flushed)

        // Pending frame snap cancelled by performFling / expand must never flush afterward
        val gate2 = CompletableDeferred<Unit>()
        batcher.enqueue(-25f, this) { gate2.await() }
        yield()
        batcher.cancelPending()
        gate2.complete(Unit)
        yield()
        assertEquals(listOf(-30f), flushed)
    }

    @Test
    fun playerSheetState_performFlingInvokesOnCancelPendingDragBeforeAnimating() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val animatable = Animatable(200.dp, Dp.VectorConverter).apply {
            updateBounds(60.dp, 800.dp)
        }
        var cancelledCount = 0
        val state = PlayerSheetState(
            draggableState = DraggableState {},
            coroutineScope = scope,
            animatable = animatable,
            onAnchorChanged = {},
            initialCollapsedBound = 60.dp,
            initialAnchor = PlayerSheetAnchor.COLLAPSED,
            spatialSpec = snap(),
            expandSpatialSpec = snap(),
            isDismissible = false,
            onCancelPendingDrag = { cancelledCount++ },
        )

        state.performFling(velocity = 400f, onDismiss = null)
        assertEquals(1, cancelledCount)
        assertEquals(PlayerSheetAnchor.EXPANDED, state.targetAnchor)
        assertEquals(800.dp, state.value)
    }
}
