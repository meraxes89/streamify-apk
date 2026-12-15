package com.streamify.vault.ui.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VaultScrollbarMathTest {
    @Test
    fun thumbHiddenWhenContentFitsOrEmpty() {
        assertNull(vaultScrollbarThumb(totalItems = 0, firstVisibleIndex = 0, visibleCount = 0))
        assertNull(vaultScrollbarThumb(totalItems = 5, firstVisibleIndex = 0, visibleCount = 5))
        assertNull(vaultScrollbarThumb(totalItems = 5, firstVisibleIndex = 0, visibleCount = 9))
        assertNull(vaultScrollbarThumb(totalItems = 5, firstVisibleIndex = 0, visibleCount = 0))
    }

    @Test
    fun thumbFractionsScaleWithPosition() {
        val top = vaultScrollbarThumb(totalItems = 100, firstVisibleIndex = 0, visibleCount = 10)
        assertNotNull(top)
        assertEquals(0f, top.offsetFraction)
        assertEquals(0.1f, top.sizeFraction, 0.0001f)

        val middle = vaultScrollbarThumb(totalItems = 100, firstVisibleIndex = 50, visibleCount = 10)
        assertNotNull(middle)
        assertEquals(0.5f, middle.offsetFraction, 0.0001f)

        val end = vaultScrollbarThumb(totalItems = 100, firstVisibleIndex = 95, visibleCount = 10)
        assertNotNull(end)
        // Offset clamps so thumb + offset never exceed the track.
        assertEquals(0.9f, end.offsetFraction, 0.0001f)
    }

    @Test
    fun thumbHasMinimumSizeForHugeLists() {
        val thumb = vaultScrollbarThumb(totalItems = 100_000, firstVisibleIndex = 0, visibleCount = 10)
        assertNotNull(thumb)
        assertEquals(0.05f, thumb.sizeFraction, 0.0001f)
    }

    @Test
    fun dragTargetClampsToBounds() {
        assertEquals(60, vaultScrollbarDragTargetIndex(startIndex = 10, dragDeltaFraction = 0.5f, totalItems = 100))
        assertEquals(0, vaultScrollbarDragTargetIndex(startIndex = 10, dragDeltaFraction = -0.5f, totalItems = 100))
        assertEquals(99, vaultScrollbarDragTargetIndex(startIndex = 90, dragDeltaFraction = 1f, totalItems = 100))
        assertEquals(0, vaultScrollbarDragTargetIndex(startIndex = 0, dragDeltaFraction = 0.5f, totalItems = 0))
    }
}