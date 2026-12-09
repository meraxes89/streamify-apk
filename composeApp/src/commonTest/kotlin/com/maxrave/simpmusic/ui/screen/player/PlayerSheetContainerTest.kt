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
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun externalMorphHelpers_eliminateBlackDeadZoneAndTranslateContentWithSheet() {
        assertEquals(0f, externalContainerFillAlpha(0f), 0.01f)
        assertEquals(0f, externalContainerFillAlpha(0.05f), 0.01f)
        assertEquals(1f, externalContainerFillAlpha(0.40f), 0.01f)

        assertEquals(0f, externalExpandedAlpha(0.15f), 0.01f)
        assertTrue(externalExpandedAlpha(0.40f) >= 0.5f)
        assertEquals(1f, externalExpandedAlpha(0.65f), 0.01f)

        assertEquals(800f, externalContentTranslationY(800f, 0f), 0.01f)
        assertEquals(400f, externalContentTranslationY(800f, 0.5f), 0.01f)
        assertEquals(0f, externalContentTranslationY(800f, 1f), 0.01f)
    }
}
