package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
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
    fun playerSheetState_tracksTargetAnchorWithUnifiedSpatialSpec() {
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
            isDismissible = false,
        )

        state.updateBounds(0.dp, 800.dp, 60.dp, PlayerSheetAnchor.COLLAPSED)
        assertFalse(state.isExpanded)
        assertEquals(60.dp, state.value)
    }

    @Test
    fun playerSheetState_isSettledExpandedIsFalseWhileDragging() {
        // #557 swipe-down root-cause pin: settling requires !isDragging, and the nested
        // connection sets isDragging on the first overscroll delta — so scrollable
        // content must never gate its enabled state on isSettledExpanded (it would
        // disable the scroller feeding the connection and freeze the collapse).
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val animatable = Animatable(800.dp, Dp.VectorConverter).apply {
            updateBounds(60.dp, 800.dp)
        }
        val state = PlayerSheetState(
            draggableState = DraggableState {},
            coroutineScope = scope,
            animatable = animatable,
            onAnchorChanged = {},
            initialCollapsedBound = 60.dp,
            initialAnchor = PlayerSheetAnchor.EXPANDED,
            spatialSpec = snap(),
            isDismissible = false,
        )

        assertTrue(state.isSettledExpanded)
        state.isDragging = true
        assertFalse(state.isSettledExpanded)
        assertTrue(state.isExpanded)

        state.isDragging = false
        assertTrue(state.isSettledExpanded)
    }

    @Test
    fun playerSheetState_performFlingExpandsWithUnifiedSpatialSpec() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val animatable = Animatable(200.dp, Dp.VectorConverter).apply {
            updateBounds(60.dp, 800.dp)
        }
        val state = PlayerSheetState(
            draggableState = DraggableState {},
            coroutineScope = scope,
            animatable = animatable,
            onAnchorChanged = {},
            initialCollapsedBound = 60.dp,
            initialAnchor = PlayerSheetAnchor.COLLAPSED,
            spatialSpec = snap(),
            isDismissible = false,
        )

        state.performFling(velocity = 400f, onDismiss = null)
        assertEquals(PlayerSheetAnchor.EXPANDED, state.targetAnchor)
        assertEquals(800.dp, state.value)
    }
}
