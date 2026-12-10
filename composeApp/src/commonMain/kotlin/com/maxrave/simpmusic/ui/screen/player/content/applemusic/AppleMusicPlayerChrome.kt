package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSupported
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.dp

/**
 * Whether the player's glyphs and secondary text are blended into the backdrop
 * rather than laid over it. Off wherever it isn't provided, and while a music
 * video fills the backdrop: the video is free to go bright under the controls.
 * Kang of BitChord's `PlayerChrome` (#558).
 */
internal val LocalPlayerChrome = compositionLocalOf { false }

/**
 * Whether the boosted chrome (the bottom row, the bars, the timestamps) is
 * dodged a touch less: over the mesh backdrops, which are already lit with
 * the cover's own colours, the full boost read as too bright. The blurred
 * cover and a Spotify Canvas, darker under the controls, keep it whole.
 */
internal val LocalChromeSoftened = compositionLocalOf { false }

/**
 * How strong a control's "full" white is while the blend is on. Solid white comes
 * out of [additiveChrome] as solid white, with none of the backdrop in it.
 */
internal const val CHROME_FULL_ALPHA = 0.73f

/** How far below its plain strength blended content is drawn, so more of the backdrop comes through. */
private const val CHROME_ALPHA_DROP = 0.15f

/** [chromeWhite]'s alpha math, pure for tests. */
internal fun chromeWhiteAlpha(
    alpha: Float,
    enabled: Boolean,
): Float = if (enabled) alpha - CHROME_ALPHA_DROP else alpha

/** White at [alpha], or that less [CHROME_ALPHA_DROP] while the blend is on. */
@Composable
@ReadOnlyComposable
internal fun chromeWhite(alpha: Float): Color = Color.White.copy(alpha = chromeWhiteAlpha(alpha, LocalPlayerChrome.current))

/**
 * What [vibrantChrome] content is drawn in: a neutral ink, so the hue is all the backdrop's.
 * Its grey sets the dodge's gain, 1 / (1 - grey): 0x99 is about 2.5x. At 0xB4 (3.4x) an
 * already bright or saturated patch of artwork clipped to a flat, loud colour.
 */
internal val VibrantChromeInk = Color(0xFF999999).copy(alpha = 1f - CHROME_ALPHA_DROP)

/**
 * Dodge multiplies, and nothing times black is still black. Laid under the dodge
 * so a glyph on a pure black backdrop is lifted with it rather than vanishing.
 */
private const val VIBRANT_CHROME_FLOOR = 0.12f

/**
 * Adds the content onto the backdrop, so the artwork's colour comes through the
 * glyph as a tinted white instead of the glyph covering it.
 *
 * The blend only reaches what is drawn in the same layer, so this goes outside
 * anything that fades or masks its content in a layer of its own. Solid white
 * stays solid white under it: the effect is in content drawn below full strength.
 */
internal fun Modifier.additiveChrome(enabled: Boolean): Modifier =
    if (!enabled) {
        this
    } else {
        drawWithCache {
            val layer = obtainGraphicsLayer().apply { blendMode = BlendMode.Plus }
            onDrawWithContent {
                layer.record { this@onDrawWithContent.drawContent() }
                drawLayer(layer)
            }
        }
    }

/**
 * Colour-dodges content drawn in [VibrantChromeInk], about 2.5x the backdrop, so
 * the artwork's colour comes back brighter and more saturated rather than paler.
 * Where the platform has no dodge the ink is added instead, as [additiveChrome].
 */
internal fun Modifier.vibrantChrome(enabled: Boolean): Modifier =
    if (!enabled || !BlendMode.ColorDodge.isSupported()) {
        additiveChrome(enabled)
    } else {
        drawWithCache {
            val floor =
                obtainGraphicsLayer().apply {
                    blendMode = BlendMode.Plus
                    alpha = VIBRANT_CHROME_FLOOR
                }
            val dodge =
                obtainGraphicsLayer().apply { blendMode = BlendMode.ColorDodge }
            onDrawWithContent {
                floor.record { this@onDrawWithContent.drawContent() }
                dodge.record { this@onDrawWithContent.drawContent() }
                drawLayer(floor)
                drawLayer(dodge)
            }
        }
    }

/**
 * The bottom row's ink: solid, and a lighter grey than [VibrantChromeInk] for
 * a dodge of about 3x rather than 2.5x. Short of the 3.4x that flattened
 * bright, saturated covers to one loud colour.
 */
private val BrightChromeInk = Color(0xFFAAAAAA)

/** [BrightChromeInk] a touch down, about 2.75x, for [LocalChromeSoftened]. */
private val SoftenedChromeInk = Color(0xFFA2A2A2)

/** Whether the bottom row is drawn at [BrightChromeInk] strength rather than [VibrantChromeInk]. */
private const val BOTTOM_ROW_BRIGHT = true

/** [brightRowInk]'s ink choice, pure for tests. */
internal fun brightRowInkFor(softened: Boolean): Color =
    when {
        !BOTTOM_ROW_BRIGHT -> VibrantChromeInk
        softened -> SoftenedChromeInk
        else -> BrightChromeInk
    }

/**
 * The bottom row's ink, or [VibrantChromeInk] where the row is not bright:
 * the volume bar's two speakers, drawn as the bottom row's glyphs are.
 */
@Composable
@ReadOnlyComposable
internal fun brightRowInk(): Color = brightRowInkFor(LocalChromeSoftened.current)

internal fun Modifier.brightRowChrome(chrome: Boolean): Modifier = vibrantChrome(chrome)

/**
 * The timestamps and the quality badge between them dodged as the bottom row's
 * glyphs are, rather than added in white. False puts them back.
 */
internal const val SCRUBBER_LABELS_DODGED = true

/**
 * The seek and volume bars dodged as the bottom row's glyphs are, rather than
 * laid over the cover in white. False puts them back.
 */
private const val SLIDERS_DODGED = true

/**
 * The bars' ink: a shade lighter than the bottom row's, for about 3.2x. A bar
 * is a thin line too, and at the glyphs' strength it read as dim.
 */
private val SliderChromeInk = Color(0xFFB0B0B0)

/** [SliderChromeInk] a touch down, about 2.9x, for [LocalChromeSoftened]. */
private val SoftenedSliderInk = Color(0xFFA8A8A8)

/** [sliderChromeInk]'s ink choice, pure for tests. */
internal fun sliderChromeInkFor(softened: Boolean): Color = if (softened) SoftenedSliderInk else SliderChromeInk

@Composable
@ReadOnlyComposable
internal fun sliderChromeInk(): Color = sliderChromeInkFor(LocalChromeSoftened.current)

/** The unplayed track's share of [SliderChromeInk]. */
private const val SLIDER_TRACK_ALPHA = 0.6f

/** Played, unplayed and the Automix window, in the bars' ink. */
internal data class SliderInk(
    val active: Color,
    val inactive: Color,
    val marker: Color,
)

/** [sliderInk]'s value, pure for tests; null where the bars are drawn as they always were. */
internal fun sliderInkFor(
    chrome: Boolean,
    softened: Boolean,
): SliderInk? =
    if (chrome && SLIDERS_DODGED) {
        val ink = sliderChromeInkFor(softened)
        SliderInk(
            active = ink,
            // Enough of the cover to read as track, well short of the played part.
            inactive = ink.copy(alpha = SLIDER_TRACK_ALPHA),
            marker = ink.copy(alpha = 0.75f),
        )
    } else {
        null
    }

@Composable
@ReadOnlyComposable
internal fun sliderInk(): SliderInk? = sliderInkFor(LocalPlayerChrome.current, LocalChromeSoftened.current)

/**
 * Whether a slider track should dodge its ink into the backdrop via [Modifier.vibrantChrome].
 * Crossfade tinting supplies its own amber color, so dodging is paused while crossfading.
 */
internal fun isSliderChromeVibrant(
    sliderInk: SliderInk?,
    isCrossfading: Boolean = false,
): Boolean = sliderInk != null && !isCrossfading

private const val CIRCLE_DISC_ALPHA = 0.18f
private const val CIRCLE_DISC_DODGE_GAIN = 2.5f

/**
 * Fill for glass pills/discs (e.g. BestPartPill) over [Modifier.vibrantChrome]:
 * neutral grey scaled by [CIRCLE_DISC_DODGE_GAIN] so the backdrop's hue comes through.
 */
internal fun chromeDiscFill(
    chrome: Boolean,
    alpha: Float = CIRCLE_DISC_ALPHA,
): Color =
    if (chrome) {
        VibrantChromeInk.copy(alpha = (alpha * CIRCLE_DISC_DODGE_GAIN).coerceAtMost(1f))
    } else {
        Color.Black.copy(alpha = 0.45f)
    }

/** Directional glass highlight rim used around adaptive player pills. */
internal fun Modifier.glassRim(shape: Shape): Modifier =
    border(
        width = 1.dp,
        brush =
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.42f),
                1f to Color.White.copy(alpha = 0.14f),
            ),
        shape = shape,
    )