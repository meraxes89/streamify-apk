/**
 * Composite renderers: GlassCard (port-hosted glass surface), GradientBanner (full-bleed
 * gradient) and HeroCollapseHeader (a real scroll-driven collapsing toolbar), plus the pure
 * [collapseFraction] math pinned by tests.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.hero.heroTestTag
import com.streamify.sdui.compose.tokens.color
import com.streamify.sdui.compose.tokens.dp
import com.streamify.sdui.compose.tokens.toPaddingValues
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ArtworkShapeToken
import com.streamify.sdui.contract.ChipRow
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.GradientBanner
import com.streamify.sdui.contract.HeroCollapseHeader
import com.streamify.sdui.contract.SduiContentScale
import com.streamify.sdui.contract.SduiGradientDirection
import com.streamify.sdui.contract.StickyActionBar

/**
 * Frosted-glass card: the app's glass surface (or the module fallback) hosts the server tree;
 * the card's own padding wraps the children INSIDE the surface, and an optional action makes
 * the whole card tappable through [sduiInteractive].
 */
@Composable
internal fun SduiGlassCard(node: GlassCard, context: SduiRenderContext, modifier: Modifier) {
    val action = node.action
    val onClick = if (action != null) {
        { context.ports.onAction(action, context) }
    } else {
        null
    }
    Box(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .clip(RoundedCornerShape((node.cornerRadiusDp ?: 16).dp))
            .sduiInteractive(node.meta.a11y, context, onClick),
    ) {
        context.ports.SduiGlassSurface(node) {
            Column(
                modifier = Modifier.padding(node.padding?.toPaddingValues() ?: PaddingValues(16.dp)),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SduiNodeList(node.children, context)
            }
        }
    }
}

/**
 * Full-bleed gradient banner: a Box painted with a token-mapped linear gradient swept by the
 * node's direction, hosting the children over it; optional whole-banner action.
 */
@Composable
internal fun SduiGradientBanner(node: GradientBanner, context: SduiRenderContext, modifier: Modifier) {
    val action = node.action
    val onClick = if (action != null) {
        { context.ports.onAction(action, context) }
    } else {
        null
    }
    val (start, end) = node.direction.gradientEndPoints()
    val backgroundModifier = when {
        node.colors.isEmpty() -> Modifier
        node.colors.size == 1 -> Modifier.background(node.colors[0].color())
        else -> Modifier.background(
            Brush.linearGradient(
                colors = node.colors.map { it.color() },
                start = start,
                end = end,
            ),
        )
    }
    Box(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .fillMaxWidth()
            .then(backgroundModifier)
            .sduiInteractive(node.meta.a11y, context, onClick)
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
    ) {
        SduiNodeList(node.children, context)
    }
}

/**
 * Pure gradient geometry: HORIZONTAL sweeps left-to-right, VERTICAL top-to-bottom, DIAGONAL
 * corner-to-corner (the linear-gradient default).
 */
fun SduiGradientDirection.gradientEndPoints(): Pair<Offset, Offset> = when (this) {
    SduiGradientDirection.HORIZONTAL ->
        Offset.Zero to Offset(Float.POSITIVE_INFINITY, 0f)
    SduiGradientDirection.VERTICAL ->
        Offset.Zero to Offset(0f, Float.POSITIVE_INFINITY)
    SduiGradientDirection.DIAGONAL ->
        Offset.Zero to Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
}

/**
 * REAL collapsing toolbar header.
 *
 * Integration contract: the host passes the owning LazyColumn's [LazyListState] (the header is
 * expected to be that list's item 0 — the screen renderer wires the state for section-top-level
 * headers). The collapse fraction is derived (not recomposed) from the list's first visible
 * item, and the header's height lerps from [HeroCollapseHeader.expandedHeightDp] to
 * [HeroCollapseHeader.collapsedHeightDp]; without a list state the header renders statically
 * expanded.
 *
 * Choreography (skipped entirely under [SduiRenderContext.motionEnabled] == false): the
 * backdrop artwork parallaxes upward and settles to 1:1 scale as the header pins, keeping the
 * visual continuous without extra frames of work — one derivedStateOf read per scroll frame.
 */
@Composable
internal fun SduiHeroCollapseHeaderNode(
    node: HeroCollapseHeader,
    context: SduiRenderContext,
    listState: LazyListState?,
    modifier: Modifier,
    itemIndex: Int = 0,
) {
    val density = LocalDensity.current.density
    val fraction = if (listState != null) {
        val derived = remember(listState, node, density, itemIndex) {
            derivedStateOf {
                collapseFraction(
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
                    expandedHeightDp = node.expandedHeightDp,
                    collapsedHeightDp = node.collapsedHeightDp,
                    density = density,
                    itemIndex = itemIndex,
                )
            }
        }
        derived.value
    } else {
        0f
    }
    val heightPx = lerp(node.expandedHeightDp.toFloat(), node.collapsedHeightDp.toFloat(), fraction)
    val heroTag = heroTestTag(node.heroKey)
    val artworkUri = node.artworkUri

    Box(
        modifier = modifier
            .sduiNodeModifier(node.meta, Modifier)
            .fillMaxWidth()
            .height(heightPx.dp)
            .clipToBounds(),
    ) {
        if (artworkUri != null) {
            val artwork = remember(node) {
                ArtworkImage(
                    artworkUri = artworkUri,
                    shape = ArtworkShapeToken.SQUARE,
                    decorative = true,
                    heroKey = node.heroKey,
                    contentScale = SduiContentScale.CROP,
                )
            }
            val motion = context.motionEnabled
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .then(heroTag?.let { Modifier.testTag(it) } ?: Modifier)
                    .graphicsLayer {
                        if (motion) {
                            // Parallax: the backdrop travels half the collapse distance while
                            // scaling from a subtle zoom-in to rest.
                            translationY = -fraction * (node.collapsedHeightDp.dp.toPx() * 0.5f)
                            val scale = lerp(1.06f, 1f, fraction)
                            scaleX = scale
                            scaleY = scale
                        }
                    },
            ) {
                context.ports.SduiArtwork(artwork, context)
            }
        }
        // Legibility scrim anchored to the text baseline edge.
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = context.resolveText(node.title),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.sduiInteractive(node.meta.a11y, context),
            )
            val subtitle = node.subtitle
            if (subtitle != null) {
                Text(
                    text = context.resolveText(subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Pure collapse math, clamped 0..1: when the header itself is list item 0, the fraction is the
 * item's scroll offset over the collapsible range (expanded - collapsed); once the first
 * visible index moves past the header, the header is fully pinned (1f). A non-positive range
 * (malformed heights) yields 0f — expanded, motionless.
 */
fun collapseFraction(
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    expandedHeightDp: Int,
    collapsedHeightDp: Int,
    density: Float = 1f,
    itemIndex: Int = 0,
): Float {
    if (firstVisibleIndex < itemIndex) return 0f
    if (firstVisibleIndex > itemIndex) return 1f
    val rangePx = (expandedHeightDp - collapsedHeightDp) * density
    if (rangePx <= 0f || density <= 0f) return 0f
    return (firstVisibleScrollOffset.toFloat() / rangePx).coerceIn(0f, 1f)
}

/**
 * Pure float lerp (start + (stop - start) * fraction) — kept local to avoid stretching the
 * ui-util dependency surface; fraction is expected pre-clamped.
 */
internal fun lerp(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

@Composable
internal fun SduiChipRow(node: ChipRow, context: SduiRenderContext, modifier: Modifier) {
    Row(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context)
            .horizontalScroll(rememberScrollState())
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
        horizontalArrangement = Arrangement.spacedBy((node.spacing ?: 8).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SduiNodeList(node.children, context)
    }
}

@Composable
internal fun SduiStickyActionBar(node: StickyActionBar, context: SduiRenderContext, modifier: Modifier) {
    Surface(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .fillMaxWidth(),
        tonalElevation = node.elevation.dp(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            node.primaryAction?.let { action ->
                Button(onClick = { context.ports.onAction(action, context) }) {
                    Text(context.resolveText(node.primaryLabel).ifEmpty { "Play" })
                }
            }
            node.secondaryAction?.let { action ->
                FilledTonalButton(onClick = { context.ports.onAction(action, context) }) {
                    Text(context.resolveText(node.secondaryLabel).ifEmpty { "Shuffle" })
                }
            }
            node.saveAction?.let { action ->
                Spacer(Modifier.weight(1f))
                FilledTonalButton(onClick = { context.ports.onAction(action, context) }) {
                    Text("Save")
                }
            }
        }
    }
}
