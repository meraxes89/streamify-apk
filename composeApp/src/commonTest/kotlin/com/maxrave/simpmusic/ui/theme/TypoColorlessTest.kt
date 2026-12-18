package com.maxrave.simpmusic.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import kotlin.test.Test
import kotlin.test.assertEquals

class TypoColorlessTest {
    @Test
    fun all_typography_styles_leave_color_unspecified_so_local_content_color_cascades() {
        val ltr = buildAppTypography(FontFamily.Default, rtl = false)
        val rtl = buildAppTypography(FontFamily.Default, rtl = true)

        listOf(ltr, rtl).forEach { t ->
            listOf(
                t.displayLarge,
                t.headlineLarge,
                t.headlineMedium,
                t.titleLarge,
                t.titleMedium,
                t.titleSmall,
                t.bodyLarge,
                t.bodyMedium,
                t.bodySmall,
                t.labelLarge,
                t.labelMedium,
                t.labelSmall,
            ).forEach { style ->
                assertEquals(
                    Color.Unspecified,
                    style.color,
                    "Expected Color.Unspecified on $style so buttons/chips inherit LocalContentColor",
                )
            }
        }
    }

    @Test
    fun rtl_flag_sets_content_direction_and_right_alignment() {
        val ltr = buildAppTypography(FontFamily.Default, rtl = false)
        val rtl = buildAppTypography(FontFamily.Default, rtl = true)

        assertEquals(TextDirection.Unspecified, ltr.labelLarge.textDirection)
        assertEquals(TextAlign.Unspecified, ltr.labelLarge.textAlign)
        assertEquals(TextDirection.Content, rtl.labelLarge.textDirection)
        assertEquals(TextAlign.Right, rtl.labelLarge.textAlign)
    }
}
