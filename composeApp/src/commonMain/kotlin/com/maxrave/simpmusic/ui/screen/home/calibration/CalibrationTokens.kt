package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Centralized design tokens for [com.maxrave.simpmusic.ui.screen.home.TasteCalibrationScreen].
 *
 * All colors, geometry, spacing, and motion tuning knobs live here so visual
 * refinements can be iterated in one place without touching state or layout logic.
 */
@Immutable
data class CalibrationTheme(
    val backdropBase: Color = Color(0xFF07080D),
    val haloPrimary: Color = Color(0xFF6366F1),
    val haloSecondary: Color = Color(0xFFEC4899),
    val haloTertiary: Color = Color(0xFF06B6D4),
    val glassContainerBg: Color = Color(0xE611131C),
    val glassContainerBorder: Color = Color(0x24FFFFFF),
    val tileSurface: Color = Color(0xFF171A26),
    val tileBorder: Color = Color(0x1FFFFFFF),
    val tileSelectedRing: Color = Color(0xFF818CF8),
    val tileSelectedGlow: Color = Color(0x33818CF8),
    val badgeBg: Color = Color(0xFF6366F1),
    val badgeIcon: Color = Color.White,
    val pillDefaultBg: Color = Color(0xFF151824),
    val pillDefaultBorder: Color = Color(0x26FFFFFF),
    val pillSelectedBg: Color = Color(0xFF6366F1),
    val pillSelectedBorder: Color = Color(0xFFA5B4FC),
    val pillSuggestedBorder: Color = Color(0x66EC4899),
    val searchFieldBg: Color = Color(0xCC141722),
    val searchFieldBorder: Color = Color(0x26FFFFFF),
    val footerBg: Color = Color(0xEB0C0E16),
    val footerBorder: Color = Color(0x22FFFFFF),
    val ctaActiveBg: Color = Color.White,
    val ctaActiveContent: Color = Color(0xFF090B11),
    val ctaDisabledBg: Color = Color(0x33FFFFFF),
    val ctaDisabledContent: Color = Color(0x88FFFFFF),
    val textPrimary: Color = Color(0xFFF8FAFC),
    val textSecondary: Color = Color(0xFFB3BAC9),
    val textMuted: Color = Color(0xFF7A8296),
    val progressTrack: Color = Color(0x22FFFFFF),
    val progressFill: Color = Color(0xFF818CF8),
    val errorBg: Color = Color(0x33EF4444),
    val errorText: Color = Color(0xFFFCA5A5),
    val expandedCardMaxWidth: Dp = 780.dp,
    val expandedCardRadius: Dp = 28.dp,
    val artistTileSizeCompact: Dp = 92.dp,
    val artistTileSizeExpanded: Dp = 104.dp,
    val gridSpacingCompact: Dp = 14.dp,
    val gridSpacingExpanded: Dp = 18.dp,
    val footerHeight: Dp = 84.dp,
    val selectionScaleSelected: Float = 1.05f,
    val stepTransitionMs: Int = 260,
)

val LocalCalibrationTheme = staticCompositionLocalOf { CalibrationTheme() }

internal val CalibrationMonogramPalette: List<Color> = listOf(
    Color(0xFF4F46E5),
    Color(0xFF7C3AED),
    Color(0xFFDB2777),
    Color(0xFF0891B2),
    Color(0xFF059669),
    Color(0xFFD97706),
    Color(0xFF2563EB),
    Color(0xFFE11D48),
)
