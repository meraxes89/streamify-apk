package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.RenderTier

/**
 * Whether this platform can actually render `Modifier.blur`.
 *
 * Named after the capability, not the OS version, because the answer differs in kind between
 * targets: Android gained the backing `RenderEffect` in API 31 and **silently ignores** the
 * modifier below that — no crash, no warning, just a page with no blur — while Desktop draws it
 * through skiko regardless of any Android version.
 *
 * Used to hide the Apple Music lyrics style from Settings where it would render as a plain
 * mostly-transparent list, which is not the design.
 */
expect fun isLyricsBlurSupported(): Boolean

/**
 * Whether the live GPU blur path (`Modifier.blur`, `BlurEffect`/`renderEffect`) actually
 * renders on this platform: Android API 31+ only (the backing `RenderEffect` is silently
 * ignored below that), always on Skia targets. Distinct from [isLyricsBlurSupported]:
 * where this is false, surfaces must route to pre-blurred fallbacks instead of live passes.
 */
expect fun isLiveRenderEffectBlurSupported(): Boolean

/** Android API gate for [isLiveRenderEffectBlurSupported], pure so it is unit-testable. */
internal fun isLiveRenderEffectBlurSupportedForSdk(sdkInt: Int): Boolean = sdkInt >= 31

/**
 * Whether blur passes are permitted under the active Sovereign GPU beta tier.
 * When `LocalSovereignGraphicsBeta` is `false`, always returns `true` so existing
 * behavior is unchanged; when `true`, observes [SovereignGraphicsRuntime.tierFlow]
 * and requires `Tier2_Balanced` or higher.
 */
@Composable
fun isSovereignBlurAllowed(): Boolean {
    if (!LocalSovereignGraphicsBeta.current) return true
    val tier by SovereignGraphicsRuntime.tierFlow.collectAsState()
    return SovereignGraphicsRuntime.allowsBlurFor(tier ?: SovereignGraphicsRuntime.currentTier())
}

/**
 * Whether frosted UI surfaces (e.g. Haze top/bottom bars) should stay frosted
 * under Sovereign GPU beta mode. Unlike [isSovereignBlurAllowed] (which gates
 * heavy live shader/blur passes at `Tier2_Balanced+`), frosted Haze bars remain
 * active through `Tier3_Legacy` and only disable on `Tier4_Safe`.
 */
@Composable
fun isSovereignFrostedBlurAllowed(): Boolean {
    if (!LocalSovereignGraphicsBeta.current) return true
    val tier by SovereignGraphicsRuntime.tierFlow.collectAsState()
    return (tier ?: SovereignGraphicsRuntime.currentTier()) != RenderTier.Tier4_Safe
}

/**
 * Returns `true` when Sovereign GPU beta mode has demoted rendering to [RenderTier.Tier4_Safe]
 * (software rasterizer), so expensive shared-element hero overlays can be gated cleanly.
 */
@Composable
fun isTier4SoftwareRasterizer(): Boolean {
    if (!LocalSovereignGraphicsBeta.current) return false
    val tier by SovereignGraphicsRuntime.tierFlow.collectAsState()
    return (tier ?: SovereignGraphicsRuntime.currentTier()) == RenderTier.Tier4_Safe
}

/**
 * Beta-gated wrapper around [Modifier.blur]: byte-identical when `LocalSovereignGraphicsBeta`
 * is `false`, and skips the blur pass cleanly when `true` and the active tier demoted to
 * Tier 3 / Tier 4 (API 26–30, thermal throttle, or software rasterizer).
 */
@Composable
fun Modifier.sovereignBlur(
    radius: Dp,
    edgeTreatment: BlurredEdgeTreatment = BlurredEdgeTreatment.Rectangle,
): Modifier =
    if (isSovereignBlurAllowed()) {
        this.blur(radius, edgeTreatment)
    } else {
        this
    }

/**
 * Beta-gated wrapper around [Modifier.shadow]: identical when `LocalSovereignGraphicsBeta` is
 * `false`, and avoids software-raster shadow blur passes on `Tier4_Safe` while keeping clip
 * geometry intact.
 */
@Composable
fun Modifier.sovereignShadow(
    elevation: Dp,
    shape: Shape = RectangleShape,
    clip: Boolean = elevation > 0.dp,
    ambientColor: Color = Color.Unspecified,
    spotColor: Color = Color.Unspecified,
): Modifier {
    if (LocalSovereignGraphicsBeta.current) {
        val tier by SovereignGraphicsRuntime.tierFlow.collectAsState()
        if ((tier ?: SovereignGraphicsRuntime.currentTier()) == RenderTier.Tier4_Safe) {
            return if (clip) this.clip(shape) else this
        }
    }
    return if (ambientColor != Color.Unspecified || spotColor != Color.Unspecified) {
        this.shadow(
            elevation = elevation,
            shape = shape,
            clip = clip,
            ambientColor = if (ambientColor != Color.Unspecified) ambientColor else Color.Black,
            spotColor = if (spotColor != Color.Unspecified) spotColor else Color.Black,
        )
    } else {
        this.shadow(elevation = elevation, shape = shape, clip = clip)
    }
}