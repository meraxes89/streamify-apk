package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Mirrors BitChord's `QUEUE_TRAVEL_MS` for the full sleeve <-> compact header morph. */
internal const val APPLE_MUSIC_ART_MORPH_MS = 420

/** Pure rectangle used by [computeArtworkMorphPose] so geometry stays testable in commonTest. */
internal data class AppleMusicMorphRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val isValid: Boolean get() = width > 1f && height > 1f
}

/** GPU `graphicsLayer` transform with `TransformOrigin(0f, 0f)` relative to the source rect. */
internal data class AppleMusicArtworkMorphPose(
    val translationX: Float,
    val translationY: Float,
    val scaleX: Float,
    val scaleY: Float,
    val cornerRadiusDp: Float,
)

internal fun Rect.toMorphRect(): AppleMusicMorphRect =
    AppleMusicMorphRect(
        left = left,
        top = top,
        width = width,
        height = height,
    )

internal fun morphDurationMs(
    from: Float,
    target: Float,
): Int = (APPLE_MUSIC_ART_MORPH_MS * abs(target - from)).roundToInt().coerceAtLeast(1)

internal fun computeArtworkMorphPose(
    from: AppleMusicMorphRect,
    to: AppleMusicMorphRect,
    progress: Float,
    startCornerDp: Float = 0f,
    endCornerDp: Float = 8f,
): AppleMusicArtworkMorphPose? {
    if (!from.isValid || !to.isValid) return null
    val p = progress.coerceIn(0f, 1f)
    val targetScaleX = to.width / from.width
    val targetScaleY = to.height / from.height
    return AppleMusicArtworkMorphPose(
        translationX = (to.left - from.left) * p,
        translationY = (to.top - from.top) * p,
        scaleX = 1f + (targetScaleX - 1f) * p,
        scaleY = 1f + (targetScaleY - 1f) * p,
        cornerRadiusDp = startCornerDp + (endCornerDp - startCornerDp) * p,
    )
}

/**
 * Shared state for the Apple Music Main <-> Lyrics/Queue thumbnail zoom-out morph.
 *
 * [progress] is animated inside `LaunchedEffect` and read only inside `graphicsLayer` lambdas
 * so frames never recompose or re-measure the underlying views.
 */
internal class AppleMusicArtworkMorphState {
    val progress = Animatable(0f)

    var rootBounds by mutableStateOf<Rect?>(null)
        private set
    var mainArtBounds by mutableStateOf<Rect?>(null)
        private set
    var compactArtBounds by mutableStateOf<Rect?>(null)
        private set
    var enabled by mutableStateOf(true)

    fun recordRoot(coords: LayoutCoordinates) {
        val bounds = coords.boundsInRoot()
        if (bounds.width > 1f && bounds.height > 1f) rootBounds = bounds
    }

    fun recordMainArt(coords: LayoutCoordinates) {
        val bounds = coords.boundsInRoot()
        if (bounds.width > 1f && bounds.height > 1f) mainArtBounds = bounds
    }

    fun recordCompactArt(coords: LayoutCoordinates) {
        val bounds = coords.boundsInRoot()
        if (bounds.width > 1f && bounds.height > 1f) compactArtBounds = bounds
    }

    fun localMainRect(): AppleMusicMorphRect? = relativeToRoot(mainArtBounds)

    fun localCompactRect(): AppleMusicMorphRect? = relativeToRoot(compactArtBounds)

    fun canMorph(): Boolean = enabled && localMainRect()?.isValid == true && localCompactRect()?.isValid == true

    /** True only during the active zoom-out/in flight, when the single overlay owns the cover. */
    fun hidesRestingArtwork(): Boolean {
        if (!canMorph()) return false
        val p = progress.value
        return p > 0f && p < 1f
    }

    private fun relativeToRoot(bounds: Rect?): AppleMusicMorphRect? {
        val root = rootBounds ?: return null
        val rect = bounds ?: return null
        return AppleMusicMorphRect(
            left = rect.left - root.left,
            top = rect.top - root.top,
            width = rect.width,
            height = rect.height,
        )
    }
}

/**
 * Applies the flying artwork morph transform in `graphicsLayer` so negative
 * `boundsInRoot()`-relative origins during scrolls/drags/transitions never hit
 * `Modifier.padding(start, top)`'s non-negative invariant.
 */
internal fun Modifier.appleMusicArtworkMorphLayer(
    fromRect: AppleMusicMorphRect,
    toRect: AppleMusicMorphRect,
    progress: () -> Float,
): Modifier =
    graphicsLayer {
        val pose = computeArtworkMorphPose(fromRect, toRect, progress())
        if (pose != null) {
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = fromRect.left + pose.translationX
            translationY = fromRect.top + pose.translationY
            scaleX = pose.scaleX
            scaleY = pose.scaleY
            shape = RoundedCornerShape(pose.cornerRadiusDp.dp)
            clip = true
        }
    }

internal val LocalAppleMusicArtworkMorph = compositionLocalOf<AppleMusicArtworkMorphState?> { null }
