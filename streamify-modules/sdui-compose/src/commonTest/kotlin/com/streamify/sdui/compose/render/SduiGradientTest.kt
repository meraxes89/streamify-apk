/**
 * Tests for the pure gradient geometry `SduiGradientDirection.gradientEndPoints()` in
 * [SduiCompositeRenderers.kt]: HORIZONTAL sweeps left-to-right, VERTICAL top-to-bottom, DIAGONAL
 * corner-to-corner, every sweep anchored at the origin. The return type is a Pair of Compose
 * [androidx.compose.ui.geometry.Offset]s — the Compose jars are on the test classpath, so the
 * endpoints are read through the plain `.x`/`.y` value-class accessors with no reflection.
 */
package com.streamify.sdui.compose.render

import androidx.compose.ui.geometry.Offset
import com.streamify.sdui.contract.SduiGradientDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class SduiGradientTest {

    @Test
    fun `HORIZONTAL sweeps left to right along the x axis`() {
        val (start, end) = SduiGradientDirection.HORIZONTAL.gradientEndPoints()

        assertEquals(0f, start.x)
        assertEquals(0f, start.y)
        assertEquals(Float.POSITIVE_INFINITY, end.x, "the sweep runs to the right edge")
        assertEquals(0f, end.y, "a horizontal sweep never moves on y")
    }

    @Test
    fun `VERTICAL sweeps top to bottom along the y axis`() {
        val (start, end) = SduiGradientDirection.VERTICAL.gradientEndPoints()

        assertEquals(0f, start.x)
        assertEquals(0f, start.y)
        assertEquals(0f, end.x, "a vertical sweep never moves on x")
        assertEquals(Float.POSITIVE_INFINITY, end.y, "the sweep runs to the bottom edge")
    }

    @Test
    fun `DIAGONAL sweeps corner to corner on both axes`() {
        val (start, end) = SduiGradientDirection.DIAGONAL.gradientEndPoints()

        assertEquals(0f, start.x)
        assertEquals(0f, start.y)
        assertEquals(Float.POSITIVE_INFINITY, end.x)
        assertEquals(Float.POSITIVE_INFINITY, end.y)
    }

    @Test
    fun `every direction starts at the platform Offset Zero`() {
        for (direction in SduiGradientDirection.entries) {
            assertEquals(Offset.Zero, direction.gradientEndPoints().first, "start of $direction")
        }
    }

    @Test
    fun `every direction ends on a distinct sweep vector`() {
        val ends = SduiGradientDirection.entries.associateWith { it.gradientEndPoints().second }

        assertEquals(3, ends.size, "the direction table covers HORIZONTAL, VERTICAL and DIAGONAL")
        assertEquals(3, ends.values.toSet().size, "each direction must have a distinct end offset")
        assertNotEquals(ends.getValue(SduiGradientDirection.HORIZONTAL), ends.getValue(SduiGradientDirection.VERTICAL))
        assertNotEquals(ends.getValue(SduiGradientDirection.VERTICAL), ends.getValue(SduiGradientDirection.DIAGONAL))
    }
}
