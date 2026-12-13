package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.streamify.testing.FakeImageBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlayerSheetContainerTest {
    @Test
    fun playerSheetBounds_interpolatesCollapsedToFullScreenAndClamps() {
        val collapsed = Rect(left = 16f, top = 700f, right = 384f, bottom = 764f)
        val expanded = Size(width = 400f, height = 800f)

        assertEquals(collapsed, playerSheetBounds(collapsed, expanded, 0f))
        assertEquals(collapsed, playerSheetBounds(collapsed, expanded, -0.5f))

        val mid = playerSheetBounds(collapsed, expanded, 0.5f)
        assertEquals(8f, mid.left, 0.01f)
        assertEquals(350f, mid.top, 0.01f)
        assertEquals(392f, mid.right, 0.01f)
        assertEquals(782f, mid.bottom, 0.01f)

        assertEquals(Rect(0f, 0f, 400f, 800f), playerSheetBounds(collapsed, expanded, 1f))
        assertEquals(Rect(0f, 0f, 400f, 800f), playerSheetBounds(collapsed, expanded, 1.5f))
    }

    @Test
    fun playerSheetContainerStyle_interpolatesCornerRadiusToZero() {
        val style = PlayerSheetContainerStyle(
            color = Color.DarkGray,
            cornerRadius = 16.dp,
            elevation = 4.dp,
            border = null,
        )
        val density = Density(1f)
        val size = Size(200f, 200f)

        val collapsedOutline = style.shape(0f).createOutline(size, LayoutDirection.Ltr, density)
        assertTrue(collapsedOutline is Outline.Rounded)
        assertEquals(16f, collapsedOutline.roundRect.topLeftCornerRadius.x, 0.01f)

        val midOutline = style.shape(0.5f).createOutline(size, LayoutDirection.Ltr, density)
        assertTrue(midOutline is Outline.Rounded)
        assertEquals(8f, midOutline.roundRect.topLeftCornerRadius.x, 0.01f)

        val expandedOutline = style.shape(1f).createOutline(size, LayoutDirection.Ltr, density)
        assertTrue(expandedOutline is Outline.Rectangle)
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun playerSheetMotion_staggersCollapsedAndExpandedCrossfadeAtMidpoint() {
        val motion = PlayerSheetMotion(MotionScheme.expressive())
        assertEquals(1f, motion.collapsedAlpha(0f), 0.01f)
        assertEquals(0f, motion.collapsedAlpha(0.5f), 0.01f)
        assertEquals(0f, motion.collapsedAlpha(1f), 0.01f)

        assertEquals(0f, motion.expandedAlpha(0f), 0.01f)
        assertEquals(0f, motion.expandedAlpha(0.5f), 0.01f)
        assertEquals(1f, motion.expandedAlpha(1f), 0.01f)
    }

    @Test
    fun playerSheetOutlineCache_cachesExactProgressAndReusesOutlineAndStroke() {
        val cache = PlayerSheetOutlineCache()
        val bounds = Rect(left = 16f, top = 700f, right = 384f, bottom = 764f)
        val style = PlayerSheetContainerStyle(
            color = Color.DarkGray,
            cornerRadius = 16.dp,
            elevation = 4.dp,
            border = null,
        )
        val density = Density(1f)
        val size = Size(400f, 800f)

        val p1 = 0.5f
        val p2 = 0.5f + 0.0005f

        // Exact progress reuses the same Shape and Outline instance
        val shape1 = cache.shape(bounds, style, p1)
        val shape1Again = cache.shape(bounds, style, p1)
        assertSame(shape1, shape1Again)

        val outline1 = cache.outline(bounds, style, p1, size, LayoutDirection.Ltr, density)
        val outline1Again = cache.outline(bounds, style, p1, size, LayoutDirection.Ltr, density)
        assertSame(outline1, outline1Again)

        // Distinct progress values do not quantize to the same shape
        val shape2 = cache.shape(bounds, style, p2)
        assertNotSame(shape1, shape2)

        val stroke1 = cache.borderStroke(2f)
        val stroke2 = cache.borderStroke(2f)
        assertSame(stroke1, stroke2)
    }

    @Test
    fun playerArtworkHandoff_tracksActiveUrlAndResetsOnTrackChange() {
        val handoff = PlayerArtworkHandoff()
        val bmp = FakeImageBitmap(4, 4)

        handoff.expect("https://example.com/a.jpg")
        assertNull(handoff.bitmap)

        handoff.publish("https://example.com/a.jpg", bmp)
        assertEquals("https://example.com/a.jpg", handoff.url)
        assertSame(bmp, handoff.bitmap)

        handoff.expect("https://example.com/b.jpg")
        assertEquals("https://example.com/b.jpg", handoff.url)
        assertNull(handoff.bitmap)
    }

    @Test
    fun playerArtworkHandoffRejectsOversizedPublish() {
        // Predicate boundaries (estimated ARGB_8888 bytes, 16MB cap): 2000x2000 = 16.0MB passes,
        // anything over the cap is rejected without touching retained state (#599).
        assertTrue(isPublishableHandoffSize(2000, 2000))
        assertFalse(isPublishableHandoffSize(3000, 2000))
        assertFalse(isPublishableHandoffSize(0, 100))
        assertFalse(isPublishableHandoffSize(100, 0))

        val handoff = PlayerArtworkHandoff()
        val small = FakeImageBitmap(4, 4)
        handoff.publish("https://example.com/small.jpg", small)
        assertSame(small, handoff.bitmap)

        val oversized = FakeImageBitmap(2049, 2049)
        handoff.publish("https://example.com/small.jpg", oversized)
        assertSame(small, handoff.bitmap)
        assertEquals("https://example.com/small.jpg", handoff.url)

        // Switching expected URL clears prior bitmap, and an oversized publish leaves bitmap null.
        handoff.expect("https://example.com/new.jpg")
        handoff.publish("https://example.com/new.jpg", oversized)
        assertEquals("https://example.com/new.jpg", handoff.url)
        assertNull(handoff.bitmap)
    }

    @Test
    fun playerArtworkHandoff_doesNotOverwriteLargerBitmapWithSmallerForSameUrl() {
        val handoff = PlayerArtworkHandoff()
        val large = FakeImageBitmap(128, 128)
        val thumb = FakeImageBitmap(40, 40)

        handoff.expect("https://example.com/a.jpg")
        handoff.publish("https://example.com/a.jpg", large)
        assertSame(large, handoff.bitmap)

        // Smaller mini-player thumbnail finishing later must not clobber prewarmed bitmap.
        handoff.publish("https://example.com/a.jpg", thumb)
        assertSame(large, handoff.bitmap)
    }

    @Test
    fun shouldComposePlayerSheetContent_keepsContentMountedWhenAlphaVisibleEvenDuringDrag() {
        // Collapsed / pre-threshold stays unmounted when preserveContentWhenCollapsed is false
        assertFalse(
            shouldComposePlayerSheetContent(
                isDismissed = false,
                preserveContentWhenCollapsed = false,
                isContentAlphaVisible = false,
            ),
        )
        // Once expandedAlpha > 0, content must stay composed regardless of drag state
        assertTrue(
            shouldComposePlayerSheetContent(
                isDismissed = false,
                preserveContentWhenCollapsed = false,
                isContentAlphaVisible = true,
            ),
        )
        // Preserved content remains composed unless dismissed
        assertTrue(
            shouldComposePlayerSheetContent(
                isDismissed = false,
                preserveContentWhenCollapsed = true,
                isContentAlphaVisible = false,
            ),
        )
        assertFalse(
            shouldComposePlayerSheetContent(
                isDismissed = true,
                preserveContentWhenCollapsed = true,
                isContentAlphaVisible = true,
            ),
        )
    }

    @Test
    fun landscapePanelWidthMatchesLegacyRowFormula() {
        // Tablet baseline (1600x2560 landscape window, 80dp rail at 2.25 density = 180px):
        // ((2560 - 180) * 0.35).roundToInt() – 0 = 833.
        assertEquals(833, landscapePanelWidthPx(parentMaxWidthPx = 2560, railWidthPx = 180, desktopInsetPx = 0))
        // Desktop subtracts its 8dp inset (the spacer it no longer has).
        assertEquals(815, landscapePanelWidthPx(parentMaxWidthPx = 2560, railWidthPx = 180, desktopInsetPx = 18))
        // Degenerate parents clamp into range instead of going negative.
        assertEquals(0, landscapePanelWidthPx(parentMaxWidthPx = 100, railWidthPx = 180, desktopInsetPx = 0))
        assertEquals(35, landscapePanelWidthPx(parentMaxWidthPx = 100, railWidthPx = 0, desktopInsetPx = 0))
    }

    @Test
    fun landscapePanelChildOffsetRevealsFromEndEdge() {
        // Hidden: content sits fully outside the end-aligned panel bounds (clipped away).
        assertEquals(-833, landscapePanelChildOffsetPx(visibleWidthPx = 0, panelWidthPx = 833))
        // Half revealed: the right half of the final layout is what expandFrom = End shows.
        assertEquals(-416, landscapePanelChildOffsetPx(visibleWidthPx = 417, panelWidthPx = 833))
        // Settled: content flush with the panel bounds.
        assertEquals(0, landscapePanelChildOffsetPx(visibleWidthPx = 833, panelWidthPx = 833))
    }
}
