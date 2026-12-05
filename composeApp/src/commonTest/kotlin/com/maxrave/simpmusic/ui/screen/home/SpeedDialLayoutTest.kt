package com.maxrave.simpmusic.ui.screen.home

import kotlin.test.Test
import kotlin.test.assertEquals

class SpeedDialLayoutTest {
    private fun tier(
        widthDp: Int,
        count: Int,
    ) = resolveSpeedDialLayout(widthDp, count).tier

    @Test
    fun sparseCountsHideOrSnapToCompleteRows() {
        assertEquals(SpeedDialLayoutTier.HIDDEN, tier(360, 0))
        assertEquals(SpeedDialLayoutTier.HIDDEN, tier(360, 2))
        assertEquals(SpeedDialLayoutTier.COMPACT_1X3, tier(360, 3))
        assertEquals(SpeedDialLayoutTier.COMPACT_1X3, tier(360, 5))
        assertEquals(SpeedDialLayoutTier.COMPACT_2X3, tier(360, 6))
        assertEquals(SpeedDialLayoutTier.COMPACT_2X3, tier(360, 8))
        assertEquals(SpeedDialLayoutTier.COMPACT_3X3_PAGER, tier(360, 9))
    }

    @Test
    fun compactNeverShowsAnEmptyGridHole() {
        for (count in 3..27) {
            val layout = resolveSpeedDialLayout(360, count)
            assertEquals(0, layout.visibleCount % 3, "count $count must snap to complete rows")
            assertEquals(
                layout.pageCount * layout.rowsPerPage * SPEED_DIAL_COLUMNS >= layout.visibleCount,
                true,
                "count $count pages must hold every visible tile",
            )
        }
    }

    @Test
    fun compactPagerPagesAndCaps() {
        val ten = resolveSpeedDialLayout(360, 10)
        assertEquals(1, ten.pageCount)
        assertEquals(9, ten.visibleCount)

        val eighteen = resolveSpeedDialLayout(360, 18)
        assertEquals(2, eighteen.pageCount)
        assertEquals(18, eighteen.visibleCount)

        val twentySeven = resolveSpeedDialLayout(360, 27)
        assertEquals(3, twentySeven.pageCount)
        assertEquals(27, twentySeven.visibleCount)
    }

    @Test
    fun rowTiersKeepEveryItemOnOneLine() {
        assertEquals(SpeedDialLayoutTier.MEDIUM_ROW, tier(700, 3))
        assertEquals(SpeedDialLayoutTier.MEDIUM_ROW, tier(700, 18))
        assertEquals(SpeedDialLayoutTier.EXPANDED_ROW, tier(1280, 18))
        val row = resolveSpeedDialLayout(1280, 18)
        assertEquals(18, row.visibleCount)
        assertEquals(1, row.pageCount)
    }

    @Test
    fun breakpointEdgesFollowWindowSizeClass() {
        assertEquals(SpeedDialLayoutTier.COMPACT_2X3, tier(599, 6))
        assertEquals(SpeedDialLayoutTier.MEDIUM_ROW, tier(600, 6))
        assertEquals(SpeedDialLayoutTier.MEDIUM_ROW, tier(839, 6))
        assertEquals(SpeedDialLayoutTier.EXPANDED_ROW, tier(840, 6))
    }
}