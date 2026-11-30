package com.streamify.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Crossfades icon or toggle states using Felicity's asymmetric fade curve
 * (`PlayButton` / `FavoriteButton`): accelerate fade-out (`100 ms`), decelerate fade-in (`150 ms`).
 */
@Composable
fun <T> AnimatedIconSwap(
    targetState: T,
    modifier: Modifier = Modifier,
    fadeOutMs: Int = 100,
    fadeInMs: Int = 150,
    label: String = "AnimatedIconSwap",
    content: @Composable (T) -> Unit,
) {
    val config = LocalMotionConfig.current
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (config.reduceMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(
                    animationSpec = tween(
                        durationMillis = fadeInMs,
                        easing = MotionCurves.DecelerateCubicEasing,
                    ),
                ) togetherWith fadeOut(
                    animationSpec = tween(
                        durationMillis = fadeOutMs,
                        easing = MotionCurves.AccelerateEasing,
                    ),
                )
            }
        },
        label = label,
    ) { state ->
        content(state)
    }
}
