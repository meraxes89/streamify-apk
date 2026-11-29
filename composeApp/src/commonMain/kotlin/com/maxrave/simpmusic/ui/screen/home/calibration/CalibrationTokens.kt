package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.ui.unit.dp

/**
 * Geometry, spacing, glass-rim, and timing tokens for
 * [com.maxrave.simpmusic.ui.screen.home.TasteCalibrationScreen].
 *
 * Deliberately free of hardcoded colors and text sizes (same pattern as
 * [com.maxrave.simpmusic.ui.screen.home.wrapped.WrappedTokens]): colors resolve from
 * `MaterialTheme.colorScheme` (under `ForceDarkContent` so seed / dynamic schemes reach the flow)
 * and typography resolves strictly from `typo()`.
 */
object CalibrationTokens {
    val ScreenPaddingCompact = 20.dp
    val ScreenPaddingExpanded = 28.dp
    val SectionGap = 20.dp

    val GridSpacingCompact = 12.dp
    val GridSpacingExpanded = 16.dp

    // 88.dp yields 2 unclipped columns on 320dp phones and 3 columns on 360dp+ phones.
    val ArtistMinTileCompact = 88.dp
    val ArtistMinTileExpanded = 104.dp
    val ArtistCircleMaxCompact = 88.dp
    val ArtistCircleMaxExpanded = 100.dp

    val ExpandedCardMaxWidth = 780.dp
    val ExpandedCardRadius = 28.dp
    val CardRadius = 20.dp
    val SearchRadius = 24.dp
    val GenreTileRadius = 16.dp
    val FloatingDockMargin = 16.dp
    val FloatingDockRadius = 28.dp
    val ArtistStaggerOffset = 18.dp
    val GenreLaneEndPadding = 28.dp

    val GlassRimWidth = 1.dp
    val SelectionRingWidth = 2.5.dp
    val MinTouchTarget = 48.dp

    const val ARTIST_UNSELECTED_RIM_ALPHA = 0.10f
    const val SELECTION_SCALE_SELECTED = 1.03f
    const val PRESS_SCALE_DOWN = 0.96f
    const val STEP_TRANSITION_MS = 260
    const val SELECTION_COLOR_MS = 180
    const val PRESS_SCALE_MS = 150
    const val PROGRESS_ANIM_MS = 320
}
