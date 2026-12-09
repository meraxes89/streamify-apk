package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer

//
// Pager-adapted song-info slide (#538 P1), after BitChord's
// `SongInfoTransition`/`SlidingSongInfo`.
//
// BitChord owns the drag itself (info settles, then transport dispatches);
// Streamify's pager inverts that ownership — `settledPage` latches in
// `NowPlayingScreen` are the sole dispatch path, built specifically to avoid
// stale-page replays. This modifier therefore only *follows* the pager: the
// title block translates with the artwork drag in the draw phase, and the
// track change lands exactly when the latch dispatches (offset back at rest,
// new title/artist already in place, marquee keys unchanged during drag).
// No dispatch, no double-dispatch surface.
// /

/**
 * Draw-phase translation for the info block: follows the finger while
 * [androidx.compose.foundation.pager.PagerState.currentPageOffsetFraction]
 * moves (positive toward the next page), clamped to one page width.
 * Pure so the mapping is unit-testable without a pager.
 */
internal fun songInfoTranslationX(
    offsetFraction: Float,
    widthPx: Float,
): Float {
    if (widthPx <= 0f) return 0f
    return (-offsetFraction * widthPx).coerceIn(-widthPx, widthPx)
}

/**
 * Clips the block to its slot and translates it with the pager drag. The
 * offset is read inside `graphicsLayer`, so pager movement redraws this
 * block only — it never recomposes the row.
 */
internal fun Modifier.songInfoSlide(pagerState: PagerState): Modifier =
    clipToBounds()
        .graphicsLayer {
            translationX = songInfoTranslationX(pagerState.currentPageOffsetFraction, size.width)
        }