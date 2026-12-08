package com.maxrave.simpmusic.ui.theme

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import dev.weft.compose.WeftAnimatedPhaseSource
import dev.weft.compose.weftPhaseCanvas

/**
 * True while audio playback is actively advancing (`mediaPlayerState.isPlaying`).
 * Consumed by ambient indicators (e.g., `SireenBrandingBadge`, `AudioPlayingIndicator`)
 * to park `WeftWakeLease` animations at 0 Hz when paused.
 */
val LocalPlaybackActive = compositionLocalOf { false }

/**
 * Draw-phase / frame-phase scroll activity reader (`LazyListState.isScrollInProgress`).
 * Read inside `doFrame` / `graphicsLayer` / `Canvas`, never during composition, so
 * decorative Home shelf animations suspend during flings without triggering recomposition.
 */
val LocalWeftScrollActive = compositionLocalOf<() -> Boolean> { { false } }

/**
 * Draw-phase-only shimmering crossfade label (`0` recompositions/sec).
 */
@Composable
fun CrossfadeShimmerText(
    text: String,
    style: TextStyle,
    baseColor: Color,
    sweepSource: WeftAnimatedPhaseSource,
    active: Boolean,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    shimmerSpan: Float = 140f,
) {
    Text(
        text = text,
        style = style.copy(color = baseColor.copy(alpha = 0.45f)),
        textAlign = textAlign,
        maxLines = maxLines,
        modifier =
            modifier
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .weftPhaseCanvas(
                    source = sweepSource,
                    active = active,
                    drawContentBefore = true,
                ) { _, phase ->
                    val shimmerHead = phase * (shimmerSpan * 3f) - shimmerSpan
                    drawRect(
                        brush =
                            Brush.horizontalGradient(
                                0f to Color.Transparent,
                                0.5f to Color.White,
                                1f to Color.Transparent,
                                startX = shimmerHead,
                                endX = shimmerHead + shimmerSpan,
                                tileMode = TileMode.Clamp,
                            ),
                        blendMode = BlendMode.SrcAtop,
                    )
                },
    )
}
