package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Apple Music lyric tokens, retained from the retired AMLL-style renderer
// (#538 P3): the swept panel (LyricsView) is now the only consumer, sizing
// its lead/sub lines and gutter from these values. The focus/blur math that
// lived here (appleMusicLyricFocus) and AppleMusicLyricsLineItem were
// deleted with the panel rewrite — depth-of-field now comes from the
// panel's falloff arrays, and plain lines render through PanelVoice.

/**
 * Apple sets lyrics far larger than body copy — a line fills most of the width and wraps after a
 * few words, which is what makes the page readable at arm's length while the phone sits on a desk.
 * The app's own headlineLarge is 23sp, sized for list headers rather than for this, so the size is
 * overridden here while the weight and font family still come from the theme.
 */
internal val AppleMusicLyricFontSize = 28.sp

// Taken from AMLL's stylesheet (packages/core/src/styles/lyric-player.module.css) rather than
// measured off a screenshot. Everything there is expressed in `em`, so it scales with whatever
// font size the host picks — these are those ratios resolved against AppleMusicLyricFontSize.
//
//   .lyricLineWrapper { padding: 0.4em <x> }  -> 0.4 * 32 = 12.8dp above AND below each line
//   .lyricMainLine    — no line-height at all -> the browser default, ~1.2em
//
// Note which one is bigger: the leading INSIDE a wrapped line is tighter than the padding between
// two lines, and that is what makes a wrapped lyric read as one thought instead of two.
internal val AppleMusicLyricLineHeight = 34.sp
internal val AppleMusicLyricGap = 20.dp

// Sizing from .lyricSubLine { font-size: max(0.5em, 10px); line-height: 1.5em }.
//
// Its `opacity: 0.3` is deliberately NOT copied. That rule dresses AMLL's romanisation/ruby row —
// a pronunciation aid you glance at — whereas this row is the TRANSLATION, which the user turned
// on specifically to read. At 0.3 it was unreadable even on the line being sung. It follows the
// line's own colour instead: white-ish while sung, grey with the rest. (The swept panel now
// renders sub-lines at these colours with its own falloff alpha on top.)
internal val AppleMusicSubLineFontSize = 14.sp
internal val AppleMusicSubLineHeight = 21.sp

// .lyricLineWrapper { border-radius: 0.25em } plus its :hover / :active background. There is no
// hover on a phone, so the press state takes the more visible of the two (#fff1). Note it is a
// tinted panel behind the WHOLE wrapper — original line and translation together — not a ripple:
// AMLL never uses one, and a ripple centred on a tap point reads as a button press.
// --lyric-line-padding-x: 20px on a narrow viewport. It lives on .lyricLineWrapper in AMLL, i.e.
// on the LINE, not on whatever screen happens to host the list — which is why LyricsView applies
// it itself rather than trusting each caller. FullscreenLyricsSheet passes a bare fillMaxSize(),
// so a caller-supplied gutter would have left the fullscreen sheet's text flush against both
// edges while the Now Playing tab looked right.
internal val AppleMusicLyricPaddingX = 20.dp

internal val AppleMusicLyricCornerRadius = 8.dp
internal val AppleMusicLyricPressedBackground = Color.White.copy(alpha = 0.067f)

// White, like Apple — NOT the Classic renderer's yellow. Slightly under full opacity so the
// translation still reads as secondary to the line it translates.
internal val AppleMusicTranslatedColor = Color.White.copy(alpha = 0.78f)

// A shade under the translation's: on a line carrying original + reading + translation, the
// reading is the one you stop needing once you know the song, so it recedes first.
internal val AppleMusicRomanizedColor = Color.White.copy(alpha = 0.62f)

/**
 * Rounds a blur radius to 0.5dp buckets. Retained from the retired
 * `appleMusicLyricFocus` (#538 P3) because `NativePlayheadAndBlurTest`
 * pins it; the panel's falloff blur values are already bucketed.
 */
internal fun quantizeBlurDp(
    targetDp: androidx.compose.ui.unit.Dp,
    stepDp: androidx.compose.ui.unit.Dp = 0.5.dp,
): androidx.compose.ui.unit.Dp {
    if (targetDp <= 0.dp || stepDp <= 0.dp) return 0.dp
    val bucket = kotlin.math.round(targetDp.value / stepDp.value)
    return (bucket * stepDp.value).dp
}