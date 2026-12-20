package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.maxrave.simpmusic.expect.ui.LocalWindowBackdrop
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * Capability handle for live glass blur above a [GlassBackdropHost] source tree.
 *
 * Descendants inside `content` always receive [Unavailable] so a surface can never
 * accidentally blur its own ancestor `hazeSource`.
 */
@Immutable
data class GlassBackdrop(
    val hazeState: HazeState?,
    val windowBackdrop: PlatformBackdrop?,
    val liveBlurSupported: Boolean,
) {
    val canLiveBlur: Boolean
        get() = liveBlurSupported && (hazeState != null || windowBackdrop != null)

    companion object {
        val Unavailable = GlassBackdrop(
            hazeState = null,
            windowBackdrop = null,
            liveBlurSupported = false,
        )
    }
}

val LocalGlassBackdrop = staticCompositionLocalOf { GlassBackdrop.Unavailable }

/**
 * Two-slot root container that makes Haze blur topology structurally unbreakable:
 * - [content] is wrapped in `Modifier.hazeSource(hazeState)` and receives [GlassBackdrop.Unavailable].
 * - [overlay] is guaranteed to be a sibling above `hazeSource` and is the only scope
 *   where [LocalGlassBackdrop.current.canLiveBlur] can be `true`.
 */
@Composable
fun GlassBackdropHost(
    liveBlurSupported: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val hazeState = rememberHazeState()
    val windowBackdrop = LocalWindowBackdrop.current

    Box(modifier = modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalGlassBackdrop provides GlassBackdrop.Unavailable) {
            Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
                content()
            }
        }

        val backdrop = remember(hazeState, windowBackdrop, liveBlurSupported) {
            GlassBackdrop(
                hazeState = hazeState,
                windowBackdrop = windowBackdrop,
                liveBlurSupported = liveBlurSupported,
            )
        }
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            overlay()
        }
    }
}

/**
 * Contrast-guaranteed material tokens for menu surfaces and scrims.
 * Base fills stay legible over both pure OLED black and pure white backdrops
 * even when live blur is unavailable or disabled.
 */
object GlassSurfaceTokens {
    private val DarkBase = Color(0xFF141418)
    private val DarkOpaqueBase = Color(0xFF16161B)
    private val LightBase = Color(0xFFF5F5F7)
    private val LightOpaqueBase = Color(0xFFF8F8FA)

    fun popoverCardFill(dark: Boolean, liveBlur: Boolean): Color = when {
        dark && liveBlur -> DarkBase.copy(alpha = 0.80f)
        dark -> DarkOpaqueBase.copy(alpha = 0.94f)
        liveBlur -> LightBase.copy(alpha = 0.84f)
        else -> LightOpaqueBase.copy(alpha = 0.96f)
    }

    fun heldCardFill(dark: Boolean, liveBlur: Boolean): Color = when {
        dark && liveBlur -> DarkBase.copy(alpha = 0.86f)
        dark -> DarkOpaqueBase.copy(alpha = 0.95f)
        liveBlur -> LightBase.copy(alpha = 0.90f)
        else -> LightOpaqueBase.copy(alpha = 0.96f)
    }

    fun popoverScrim(dark: Boolean, liveBlur: Boolean): Color = when {
        dark && liveBlur -> Color.Black.copy(alpha = 0.38f)
        dark -> Color.Black.copy(alpha = 0.52f)
        liveBlur -> Color.Black.copy(alpha = 0.18f)
        else -> Color.Black.copy(alpha = 0.28f)
    }

    fun heldScrim(dark: Boolean, liveBlur: Boolean): Color = when {
        dark && liveBlur -> Color.Black.copy(alpha = 0.48f)
        dark -> Color.Black.copy(alpha = 0.66f)
        liveBlur -> Color.Black.copy(alpha = 0.22f)
        else -> Color.Black.copy(alpha = 0.36f)
    }
}
