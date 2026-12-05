/**
 * Renderer ports: the seam through which sdui-compose reaches app-owned rendering — native
 * domain widgets, glass surfaces, artwork loading, native slots, data paging and action
 * dispatch. The app (composeApp) implements this interface with real adapters (HomeBrain/Room,
 * Coil/palette artwork, liquid-glass, StreamifyNavigator); every default implementation renders
 * a graceful in-module fallback so documents always render, even in previews and tests.
 */
package com.streamify.sdui.compose.ports

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.render.SduiFallbackArtwork
import com.streamify.sdui.compose.render.SduiFallbackCard
import com.streamify.sdui.compose.render.SduiFallbackRow
import com.streamify.sdui.compose.render.SduiRenderContext
import com.streamify.sdui.compose.tokens.color
import com.streamify.sdui.compose.tokens.dp
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiGlassStyle
import com.streamify.sdui.contract.SduiNowPlayingSummary
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPageResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * App-provided rendering and data services. Every member has a working default (fallback
 * rendering, no-op data/action handling), so an empty implementation still renders any document.
 *
 * Threading discipline: the composable members are called from the sdui-compose render tree;
 * [loadPage] is called from a LaunchedEffect coroutine (main dispatcher) and may suspend;
 * [onAction] is invoked on the composition (main) thread and must return quickly.
 */
interface SduiComposePorts {

    /**
     * Native track row widget (HomeBrain/Room adapter in the app). Default: in-module
     * [SduiFallbackRow] placeholder driven by [TrackRow.trackRef].
     */
    @Composable
    fun SduiTrackRow(node: TrackRow, context: SduiRenderContext) {
        SduiFallbackRow(context, node)
    }

    /**
     * Native media (album/playlist/artist) card widget. Default: in-module [SduiFallbackCard]
     * placeholder sized by [MediaCard.variant].
     */
    @Composable
    fun SduiMediaCard(node: MediaCard, context: SduiRenderContext) {
        SduiFallbackCard(node, context)
    }

    /**
     * Frosted-glass container surface (liquid-glass/kyant pipeline in the app). [content] is the
     * server-authored child tree already carrying the card's inner padding; the implementation
     * clips/blurs/tints it. Default: a plain [MaterialTheme] [Surface] with [GlassCard.elevation]
     * mapped to tonal elevation and [GlassCard.cornerRadiusDp] to the corner radius.
     */
    @Composable
    fun SduiGlassSurface(node: GlassCard, content: @Composable () -> Unit) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape((node.cornerRadiusDp ?: 16).dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = node.elevation.dp(),
        ) {
            content()
        }
    }

    /**
     * Artwork image (Coil + palette pipeline in the app). The implementation owns loading,
     * crossfade, palette-derived tints and hero-transition decode sharing keyed by
     * [com.streamify.sdui.compose.hero.heroArtworkRequestKey]. Default: in-module
     * [SduiFallbackArtwork] tinted placeholder clipped to [ArtworkImage.shape].
     */
    @Composable
    fun SduiArtwork(node: ArtworkImage, context: SduiRenderContext) {
        SduiFallbackArtwork(node)
    }

    /**
     * Hybrid native slot: the app renders its registered adapter content for
     * [LocalSlot.slotKey]. Returns true when slot content was provided — the renderer then skips
     * [LocalSlot.fallback]. Default: false (no adapter), which renders the server fallback tree.
     */
    @Composable
    fun SduiLocalSlot(node: LocalSlot, context: SduiRenderContext): Boolean = false

    /**
     * Icon glyph from the app's icon registry. Default: a small rounded box with the glyph's
     * first letter — legible enough for previews, replaced by the app everywhere.
     *
     * @param name icon glyph name.
     * @param tint color token; null = theme on-surface-variant default.
     * @param sizeDp square glyph size in dp.
     */
    @Composable
    fun SduiIcon(name: String, tint: ColorToken?, sizeDp: Int, context: SduiRenderContext) {
        val color = tint?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant
        Surface(
            modifier = Modifier.size(sizeDp.dp),
            shape = RoundedCornerShape((sizeDp / 4).dp),
            color = color.copy(alpha = 0.16f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = name.take(1).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                )
            }
        }
    }

    /**
     * Loads one page of a local data source for a
     * [com.streamify.sdui.contract.LocalDataBoundList]. Page numbering is 1-based; a page-1
     * result is expected to cover `spec.initialPageCount` pages of content (see
     * [com.streamify.sdui.core.pagination.SectionPaginationState.resetTo]).
     *
     * Returning null means "unknown source": the renderer treats it as an empty, exhausted
     * source (the server-authored empty content renders) — never as a retryable failure.
     * Throwing records a retryable failure with exponential backoff.
     */
    suspend fun loadPage(sourceKey: String, page: Int): SduiPageResult<Map<String, SduiValue>>? = null

    /**
     * Coarse-grained now-playing summary stream for O(1) active-track highlighting.
     * Never emits seekbar ticks. Default: idle summary.
     */
    fun nowPlayingFlow(): StateFlow<SduiNowPlayingSummary> = DefaultIdleNowPlayingFlow

    /**
     * Dispatches a wire [SduiAction] (StreamifyNavigator / NavigationSeedStore adapters in the
     * app). Called on the main thread from click handlers; long work must be launched
     * internally. Default: no-op (actions are dropped — previews/tests).
     */
    fun onAction(action: SduiAction, context: SduiRenderContext) = Unit
}

private val DefaultIdleNowPlayingFlow: StateFlow<SduiNowPlayingSummary> =
    MutableStateFlow(SduiNowPlayingSummary())
