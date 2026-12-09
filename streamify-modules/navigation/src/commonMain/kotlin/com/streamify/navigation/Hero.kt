package com.streamify.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlin.jvm.JvmInline

/**
 * Strongly-typed shared-element key. Use [HeroKeys.of] with an explicit [mount] discriminator
 * so identical entities rendered in two carousels cannot collide during a morph.
 */
@JvmInline
value class HeroKey(val value: String)

/**
 * Factory for deterministic [HeroKey] instances.
 */
object HeroKeys {
    fun of(
        origin: String,
        id: String,
        mount: String = "default",
    ): HeroKey = HeroKey("${origin.trim()}:${mount.trim()}:${id.trim()}")
}

/**
 * Thin wrapper around Compose's `SharedTransitionScope` so `Modifier.sharedHero` can opt in
 * without leaking `ExperimentalSharedTransitionApi` to every screen.
 */
interface SharedTransitionScopeHolder {
    @Composable
    fun sharedElement(
        modifier: Modifier,
        key: Any,
        animatedVisibilityScope: AnimatedVisibilityScope,
    ): Modifier
}

val LocalSharedTransitionScope: ProvidableCompositionLocal<SharedTransitionScopeHolder?> =
    staticCompositionLocalOf { null }

val LocalNavAnimatedVisibilityScope: ProvidableCompositionLocal<AnimatedVisibilityScope?> =
    staticCompositionLocalOf { null }

/**
 * Provides a shell-wide `SharedTransitionLayout` so both `NavHost` destinations and
 * shell-level overlays (such as MiniPlayer or NowPlaying) can participate when both
 * [LocalSharedTransitionScope] and [LocalNavAnimatedVisibilityScope] are present.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun StreamifySharedTransitionLayout(
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        CompositionLocalProvider(LocalSharedTransitionScope provides null) {
            content()
        }
        return
    }
    SharedTransitionLayout {
        val scope = this
        val holder = remember(scope) {
            object : SharedTransitionScopeHolder {
                @Composable
                override fun sharedElement(
                    modifier: Modifier,
                    key: Any,
                    animatedVisibilityScope: AnimatedVisibilityScope,
                ): Modifier = with(scope) {
                    modifier.sharedElement(
                        sharedContentState = rememberSharedContentState(key = key),
                        animatedVisibilityScope = animatedVisibilityScope,
                        boundsTransform = { _, _ ->
                            spring(dampingRatio = 0.95f, stiffness = 380f)
                        },
                    )
                }
            }
        }
        CompositionLocalProvider(LocalSharedTransitionScope provides holder) {
            content()
        }
    }
}

/**
 * Opts this element into a shared-element morph when both [LocalSharedTransitionScope]
 * and [LocalNavAnimatedVisibilityScope] are provided; otherwise safely no-ops.
 */
@Composable
fun Modifier.sharedHero(key: HeroKey): Modifier {
    val sharedScope = LocalSharedTransitionScope.current ?: return this
    val visibilityScope = LocalNavAnimatedVisibilityScope.current ?: return this
    return sharedScope.sharedElement(
        modifier = this,
        key = key.value,
        animatedVisibilityScope = visibilityScope,
    )
}
