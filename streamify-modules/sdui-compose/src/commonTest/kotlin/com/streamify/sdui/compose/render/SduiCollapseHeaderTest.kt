/**
 * Tests for the pure collapsing-header math in [SduiCompositeRenderers.kt]:
 *
 * - [collapseFraction] — the scroll-driven collapse fraction (0f expanded .. 1f pinned) the
 *   HeroCollapseHeader derives from the owning LazyColumn's first visible item: offset over the
 *   collapsible range while the header itself is item 0, pinned at 1f once the list scrolls past
 *   it, and 0f for malformed (non-positive) ranges. Public and Compose-free, so it is called
 *   directly.
 *
 * The internal `lerp` helper is not pinned here: its behavior is exercised end-to-end through
 * [collapseFraction] (the fraction drives the lerp inside the composable), and internal members
 * are invisible to a separately-compiled test module.
 */
package com.streamify.sdui.compose.render

import kotlin.test.Test
import kotlin.test.assertEquals

class SduiCollapseHeaderTest {

    // ------------------------------------------------------------- collapseFraction
    // expanded 200dp -> collapsed 100dp gives a 100dp collapsible range.

    @Test
    fun `header at rest at the top of the list is expanded`() {
        assertEquals(0f, collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 0, expandedHeightDp = 200, collapsedHeightDp = 100))
    }

    @Test
    fun `scrolling half the collapsible range half-collapses the header`() {
        assertEquals(
            0.5f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 50, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
    }

    @Test
    fun `the fraction is the raw offset over the collapsible range`() {
        assertEquals(
            0.25f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 25, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
        assertEquals(
            1f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 100, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
    }

    @Test
    fun `an offset beyond the range clamps to fully collapsed`() {
        assertEquals(
            1f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 250, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
    }

    @Test
    fun `a negative scroll offset clamps to expanded`() {
        assertEquals(
            0f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = -40, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
    }

    @Test
    fun `a first visible index past the header pins the header fully collapsed`() {
        // even at scroll offset 0, item 0 (the header) is gone
        assertEquals(
            1f,
            collapseFraction(firstVisibleIndex = 1, firstVisibleScrollOffset = 0, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
        // and deep in the list it stays pinned
        assertEquals(
            1f,
            collapseFraction(firstVisibleIndex = 7, firstVisibleScrollOffset = 999, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
        // index wins over a mid-range offset that would otherwise be a fraction
        assertEquals(
            1f,
            collapseFraction(firstVisibleIndex = 2, firstVisibleScrollOffset = 10, expandedHeightDp = 200, collapsedHeightDp = 100),
        )
    }

    @Test
    fun `equal expanded and collapsed heights yield the expanded state without dividing by zero`() {
        assertEquals(
            0f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 137, expandedHeightDp = 150, collapsedHeightDp = 150),
        )
    }

    @Test
    fun `inverted heights (collapsed above expanded) yield the expanded state`() {
        assertEquals(
            0f,
            collapseFraction(firstVisibleIndex = 0, firstVisibleScrollOffset = 500, expandedHeightDp = 100, collapsedHeightDp = 200),
        )
    }

    @Test
    fun `density scales the dp collapse range to match pixel scroll offsets`() {
        // 100 dp range at 3x density = 300 px range; 150 px scrolled = 0.5f.
        assertEquals(
            0.5f,
            collapseFraction(
                firstVisibleIndex = 0,
                firstVisibleScrollOffset = 150,
                expandedHeightDp = 200,
                collapsedHeightDp = 100,
                density = 3f,
            ),
            absoluteTolerance = 1e-4f,
        )
    }

    @Test
    fun `itemIndex shifts collapse math when preceded by a sticky header or earlier sections`() {
        // When the header is at LazyColumn index 1 (e.g. stickyHeader at 0), index 0 is still expanded.
        assertEquals(
            0f,
            collapseFraction(
                firstVisibleIndex = 0,
                firstVisibleScrollOffset = 50,
                expandedHeightDp = 200,
                collapsedHeightDp = 100,
                itemIndex = 1,
            ),
        )
        assertEquals(
            0.5f,
            collapseFraction(
                firstVisibleIndex = 1,
                firstVisibleScrollOffset = 50,
                expandedHeightDp = 200,
                collapsedHeightDp = 100,
                itemIndex = 1,
            ),
            absoluteTolerance = 1e-4f,
        )
        assertEquals(
            1f,
            collapseFraction(
                firstVisibleIndex = 2,
                firstVisibleScrollOffset = 0,
                expandedHeightDp = 200,
                collapsedHeightDp = 100,
                itemIndex = 1,
            ),
        )
    }
}
