package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import kotlin.math.abs

/**
 * Apple Music main-transport play/pause handoff, ported from BitChord's
 * `ExpandedPlayPauseMotion` (#538 P1; maintainer-directed kang — behaviour and
 * constants preserved, Streamify `ImageVector`s in place of `Painter`s).
 *
 * Fits to consecutive frames of 60fps.design's Apple Music Play Pause
 * Interaction, not published Apple constants. The visible handoff shrinks and
 * blurs the two silhouettes; it does not expose a triangle split into two
 * sharp polygons. Keep the older shared morph unchanged for
 * mini-player/navigation-bar callers.
 *
 * Streamify adaptation: `ControlState` carries no loading flag, so the
 * caller's `active` is the only external gate; foreground and reduce-motion
 * gate inside [rememberExpandedPlayPauseMotion], and inactive states snap
 * instead of replaying missed transitions — which preserves the Apple row's
 * "glyph never disappears under a finger" rule while buffering.
 */
private object ExpandedPlayPauseSpec {
    const val DAMPING = 0.68f
    const val STIFFNESS = 170f
    const val THRESHOLD = 0.0001f
    const val MINIMUM_SCALE = 0.35f
    const val MAXIMUM_SCALE = 1.08f
    const val BLUR_FRACTION = 0.16f
    const val PRESS_SCALE = 0.90f
    const val PRESS_MS = 100
    const val CIRCLE_HOLD_MS = 85
    const val CIRCLE_REMAINING = 0.20f
}

internal fun expandedSymbolScale(weight: Float): Float = weight.coerceIn(ExpandedPlayPauseSpec.MINIMUM_SCALE, ExpandedPlayPauseSpec.MAXIMUM_SCALE)

internal fun expandedSymbolAlpha(weight: Float): Float {
    val w = weight.coerceIn(0f, 1f)
    return w * w * (3f - 2f * w)
}

/** Fraction of the unchanged icon slot, before the symbol's inner scale transform. */
internal fun expandedSymbolBlur(weight: Float): Float = ExpandedPlayPauseSpec.BLUR_FRACTION * (1f - weight.coerceIn(0f, 1f))

internal class ExpandedPlayPauseMotion(
    private val playing: State<Boolean>,
    internal val visible: State<Boolean>,
    internal val reduceMotion: State<Boolean>,
) {
    internal val phase =
        Animatable(
            if (playing.value) 1f else 0f,
            visibilityThreshold = ExpandedPlayPauseSpec.THRESHOLD,
        )
    internal var previousPlaying = playing.value
    internal var wasVisible = visible.value

    // Animatable resets its velocity when a keyed effect is cancelled. Retain
    // the last frame's velocity so rapid reversals continue instead of restarting.
    internal var carriedVelocity = 0f
    internal var taps by mutableIntStateOf(0)

    internal fun target(): Float = if (playing.value) 1f else 0f

    internal fun animates(): Boolean = visible.value && wasVisible && !reduceMotion.value

    internal fun shownPhase(): Float = if (animates()) phase.value else target()

    fun onTap() {
        taps++
    }
}

@Composable
internal fun rememberExpandedPlayPauseMotion(
    isPlaying: Boolean,
    active: Boolean,
    reduceMotion: Boolean,
): ExpandedPlayPauseMotion {
    val foreground by rememberIsForeground()
    val playingState = rememberUpdatedState(isPlaying)
    val visibleState = rememberUpdatedState(active && foreground)
    val reduceState = rememberUpdatedState(reduceMotion)
    val motion = remember { ExpandedPlayPauseMotion(playingState, visibleState, reduceState) }
    LaunchedEffect(isPlaying, active, foreground, reduceMotion) {
        val animate =
            isPlaying != motion.previousPlaying && motion.wasVisible &&
                active && foreground && !reduceMotion
        motion.previousPlaying = isPlaying
        motion.wasVisible = active && foreground
        if (animate) {
            motion.phase.animateTo(
                targetValue = motion.target(),
                animationSpec =
                    spring(
                        dampingRatio = ExpandedPlayPauseSpec.DAMPING,
                        stiffness = ExpandedPlayPauseSpec.STIFFNESS,
                        visibilityThreshold = ExpandedPlayPauseSpec.THRESHOLD,
                    ),
                initialVelocity = motion.carriedVelocity,
            ) {
                motion.carriedVelocity = velocity
            }
        } else {
            // Initial/reopened/hidden/reduced-motion states never replay
            // missed transitions. shownPhase also guards the pre-effect frame.
            motion.phase.snapTo(motion.target())
        }
        motion.carriedVelocity = 0f
    }
    return motion
}

/**
 * Original vectors at every frame, including exact endpoints. Coordinated
 * scale/blur/opacity conceals replacement at reduced size, never two crisp
 * full-size icons. One spring phase makes a reversal continuous in both layers.
 * Below API 31 the native blur pass is skipped explicitly (#538 P4 — no
 * `BlurEffect` is even built; the scale/opacity handoff carries the motion,
 * and the shared contour morph needs no `RenderEffect` at all).
 */
@Composable
internal fun ExpandedPlayPauseGlyph(
    motion: ExpandedPlayPauseMotion,
    interactionSource: MutableInteractionSource,
    playVector: ImageVector,
    pauseVector: ImageVector,
    contentDescription: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val pressed by interactionSource.collectIsPressedAsState()
    val liveBlur = isLiveRenderEffectBlurSupported()
    val pressScale =
        animateFloatAsState(
            targetValue = if (pressed && motion.animates()) ExpandedPlayPauseSpec.PRESS_SCALE else 1f,
            animationSpec = tween(ExpandedPlayPauseSpec.PRESS_MS, easing = LinearOutSlowInEasing),
            label = "expandedPlayPausePress",
        )
    Box(
        modifier =
            modifier
                .semantics { this.contentDescription = contentDescription }
                .graphicsLayer {
                    val scale = if (motion.animates()) pressScale.value else 1f
                    scaleX = scale
                    scaleY = scale
                },
        contentAlignment = Alignment.Center,
    ) {
        for (pause in listOf(false, true)) {
            Icon(
                imageVector = if (pause) pauseVector else playVector,
                contentDescription = null,
                tint = tint,
                modifier =
                    Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            val p = motion.shownPhase()
                            val weight = if (pause) p else 1f - p
                            alpha = expandedSymbolAlpha(weight)
                            val radius = size.width * expandedSymbolBlur(weight)
                            // Blur the scaled silhouette, not the whole player or
                            // its backdrop. Decal prevents edge-colour smearing.
                            // Skipped outright below API 31 (no live path exists).
                            renderEffect =
                                if (liveBlur && alpha > 0f && radius > 0f) {
                                    BlurEffect(radius, radius, TileMode.Decal)
                                } else {
                                    null
                                }
                        }.graphicsLayer {
                            val p = motion.shownPhase()
                            val weight = if (pause) p else 1f - p
                            val scale = expandedSymbolScale(weight)
                            scaleX = scale
                            scaleY = scale
                        },
            )
        }
    }
}

@Composable
internal fun Modifier.expandedPlayPausePressCircle(
    motion: ExpandedPlayPauseMotion,
    interactionSource: MutableInteractionSource,
    tint: Color,
    glyphSize: Dp,
    diameter: Dp,
): Modifier =
    playerPressCircle(
        interactionSource = interactionSource,
        trigger = motion.taps,
        enabled = motion.visible.value,
        reduceMotion = motion.reduceMotion.value,
        tint = tint,
        glyphSize = glyphSize,
        diameter = diameter,
        minimumHoldMs = ExpandedPlayPauseSpec.CIRCLE_HOLD_MS,
        hasMotion = { false }, // External playback changes do not manufacture touch feedback.
        settled = { abs(motion.phase.value - motion.target()) <= ExpandedPlayPauseSpec.CIRCLE_REMAINING },
    )