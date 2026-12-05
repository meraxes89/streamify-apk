/**
 * Structural layout renderers: VStack, HStack, BoxOverlay, Grid, HorizontalCarousel and the
 * spacer — pure arrangement, all styling through tokens and [SduiNodeMeta]. Containers are
 * deliberately NON-lazy (bounded by SduiLimits.MAX_TOTAL_NODES = 600 nodes per document); the
 * only lazy container is the screen-level section list.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.tokens.toBoxAlign
import com.streamify.sdui.compose.tokens.toHorizontalAlign
import com.streamify.sdui.compose.tokens.toPaddingValues
import com.streamify.sdui.compose.tokens.toVerticalAlign
import com.streamify.sdui.contract.BoxOverlay
import com.streamify.sdui.contract.Grid
import com.streamify.sdui.contract.HStack
import com.streamify.sdui.contract.HorizontalCarousel
import com.streamify.sdui.contract.SduiAlignment
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.VStack

/**
 * Vertical stack: Column with optional along-axis spacing, cross-axis alignment (STRETCH gives
 * every child fillMaxWidth) and logical padding.
 */
@Composable
internal fun SduiVStack(node: VStack, context: SduiRenderContext, modifier: Modifier) {
    val stretch = node.alignment == SduiAlignment.STRETCH
    Column(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context)
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
        verticalArrangement = node.spacing?.let { Arrangement.spacedBy(it.dp) } ?: Arrangement.Top,
        horizontalAlignment = node.alignment?.toHorizontalAlign() ?: Alignment.Start,
    ) {
        SduiNodeList(node.children, context, if (stretch) Modifier.fillMaxWidth() else Modifier)
    }
}

/**
 * Horizontal stack: Row with optional spacing, cross-axis alignment and logical padding.
 * STRETCH cross-aligns centered — vertical fill inside horizontally scrolling rows is unsafe
 * under unbounded height (see [toVerticalAlign]).
 */
@Composable
internal fun SduiHStack(node: HStack, context: SduiRenderContext, modifier: Modifier) {
    Row(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context)
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
        horizontalArrangement = node.spacing?.let { Arrangement.spacedBy(it.dp) } ?: Arrangement.Start,
        verticalAlignment = node.alignment?.toVerticalAlign() ?: Alignment.CenterVertically,
    ) {
        SduiNodeList(node.children, context)
    }
}

/**
 * Overlay box: children on the Z axis, aligned by the token (2D mapping, vertically centered
 * for the 1D wire tokens). The first child sizes the box; STRETCH lets every child claim the
 * measured bounds via matchParentSize without influencing the measure.
 */
@Composable
internal fun SduiBoxOverlay(node: BoxOverlay, context: SduiRenderContext, modifier: Modifier) {
    val stretch = node.alignment == SduiAlignment.STRETCH
    Box(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context)
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
        contentAlignment = node.alignment?.toBoxAlign() ?: Alignment.Center,
    ) {
        if (stretch) {
            SduiNodeList(node.children, context, Modifier.matchParentSize())
        } else {
            SduiNodeList(node.children, context)
        }
    }
}

/**
 * Fixed-column grid: a Column of Rows chunked by [Grid.columns] with independent
 * vertical/horizontal spacing, logical padding and equal-width cells (each cell takes an equal
 * share of the row).
 *
 * Non-lazy BY DESIGN: grids are bounded by the document's MAX_TOTAL_NODES budget (600 nodes
 * per screen), so a chunked Column keeps structural keys trivial at a scale Compose measures in
 * microseconds; the screen-level LazyColumn owns virtualization. The chunking is remembered so
 * scrolling/recomposing parents never re-chunk.
 */
@Composable
internal fun SduiGrid(node: Grid, context: SduiRenderContext, modifier: Modifier) {
    val responsive = node.responsiveColumns
    if (responsive != null) {
        BoxWithConstraints(modifier = modifier) {
            val cols = when {
                maxWidth < 600.dp -> responsive.compact
                maxWidth < 840.dp -> responsive.medium
                else -> responsive.expanded
            }.coerceAtLeast(1)
            SduiGridColumns(node, cols, context, Modifier)
        }
    } else {
        SduiGridColumns(node, node.columns.coerceAtLeast(1), context, modifier)
    }
}

@Composable
private fun SduiGridColumns(node: Grid, columns: Int, context: SduiRenderContext, modifier: Modifier) {
    val chunked = remember(node.children, columns) { node.children.chunked(columns) }
    Column(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context)
            .then(node.padding?.let { Modifier.padding(it.toPaddingValues()) } ?: Modifier),
        verticalArrangement = Arrangement.spacedBy(node.verticalSpacing?.dp ?: 0.dp),
    ) {
        for (rowIndex in chunked.indices) {
            Row(horizontalArrangement = Arrangement.spacedBy(node.horizontalSpacing?.dp ?: 0.dp)) {
                val row = chunked[rowIndex]
                for (columnIndex in row.indices) {
                    SduiNode(row[columnIndex], context, Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Horizontal carousel: a horizontally scrollable Row with item spacing and logical peek padding
 * (previous/next item hints at the start/end edges).
 *
 * NOTE: [HorizontalCarousel.snap] is accepted but not yet honored — snapping needs the app's
 * fling-behavior/motion integration (foundation pager or a custom flingBehavior), which lands
 * with the app motion tier wiring. Free scroll is the current behavior.
 */
@Composable
internal fun SduiHorizontalCarousel(node: HorizontalCarousel, context: SduiRenderContext, modifier: Modifier) {
    Row(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .focusGroup()
            .sduiInteractive(node.meta.a11y, context)
            .horizontalScroll(rememberScrollState())
            .padding(
                PaddingValues(
                    start = (node.peekStartDp ?: 0).dp,
                    top = 0.dp,
                    end = (node.peekEndDp ?: 0).dp,
                    bottom = 0.dp,
                ),
            ),
        horizontalArrangement = Arrangement.spacedBy(node.itemSpacing?.dp ?: 0.dp),
    ) {
        SduiNodeList(node.children, context)
    }
}

/**
 * Fixed-size spacer: renders the node's dp dimensions; a null dimension collapses on that axis
 * (no modifier for that axis), matching the contract's rhythm semantics.
 */
@Composable
internal fun SduiSpacerNode(node: Spacer, modifier: Modifier) {
    var size: Modifier = Modifier
    val heightDp = node.heightDp
    val widthDp = node.widthDp
    if (heightDp != null) size = size.height(heightDp.dp)
    if (widthDp != null) size = size.width(widthDp.dp)
    Spacer(modifier = Modifier.sduiNodeModifier(node.meta, modifier).then(size))
}
