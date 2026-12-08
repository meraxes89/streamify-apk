package com.streamify.motion

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
