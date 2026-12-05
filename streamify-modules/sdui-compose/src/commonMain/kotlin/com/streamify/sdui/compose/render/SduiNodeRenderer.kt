/**
 * The exhaustive node dispatcher: every [SduiNode] leaf maps to exactly one renderer; adding a
 * contract leaf without a branch here is a compile error. Also owns the shared node-identity
 * modifier (meta test tags) and the visibility gate.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.BadgePill
import com.streamify.sdui.contract.BoxOverlay
import com.streamify.sdui.contract.ChipRow
import com.streamify.sdui.contract.FilterChip
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.GradientBanner
import com.streamify.sdui.contract.Grid
import com.streamify.sdui.contract.HStack
import com.streamify.sdui.contract.HeroCollapseHeader
import com.streamify.sdui.contract.HorizontalCarousel
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.ProgressBar
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiNodeMeta
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.VStack

/**
 * Renders one node: the visibility gate (with reactive subscription for predicate-gated nodes),
 * then the exhaustive dispatch over all 20 leaves.
 */
@Composable
fun SduiNode(node: SduiNode, context: SduiRenderContext) {
    SduiNode(node, context, Modifier)
}

/**
 * Renders one node with an outer [modifier] (used by container renderers for cross-axis
 * stretch, box matchParentSize and test-tag chaining).
 */
@Composable
internal fun SduiNode(node: SduiNode, context: SduiRenderContext, modifier: Modifier) {
    if (node.meta.visibleWhen != null) {
        // Predicate-gated nodes subscribe so state writes (e.g. a SetState that flips
        // visibility) recompose this node; unconditional subscription would be wasteful.
        context.observeStates()
    }
    if (!context.visible(node)) return
    when (node) {
        is VStack -> SduiVStack(node, context, modifier)
        is HStack -> SduiHStack(node, context, modifier)
        is BoxOverlay -> SduiBoxOverlay(node, context, modifier)
        is Grid -> SduiGrid(node, context, modifier)
        is HorizontalCarousel -> SduiHorizontalCarousel(node, context, modifier)
        is Spacer -> SduiSpacerNode(node, modifier)
        is TokenText -> SduiTokenText(node, context, modifier)
        is TokenButton -> SduiTokenButton(node, context, modifier)
        is FilterChip -> SduiFilterChip(node, context, modifier)
        is BadgePill -> SduiBadgePill(node, context, modifier)
        is ProgressBar -> SduiProgressBar(node, context, modifier)
        is TokenIcon -> SduiTokenIcon(node, context, modifier)
        is ArtworkImage -> SduiArtworkImage(node, context, modifier)
        is GlassCard -> SduiGlassCard(node, context, modifier)
        is GradientBanner -> SduiGradientBanner(node, context, modifier)
        is HeroCollapseHeader -> SduiHeroCollapseHeaderNode(node, context, null, modifier)
        is ChipRow -> SduiChipRow(node, context, modifier)
        is StickyActionBar -> SduiStickyActionBar(node, context, modifier)
        is TrackRow -> Box(
            modifier = Modifier
                .sduiNodeModifier(node.meta, modifier)
                .sduiInteractive(
                    a11y = node.meta.a11y,
                    context = context,
                    onClick = node.onTap?.let { act -> { context.ports.onAction(act, context) } },
                    onSecondaryClick = node.onSecondaryAction?.let { act -> { context.ports.onAction(act, context) } },
                ),
        ) {
            context.ports.SduiTrackRow(node, context)
        }

        is MediaCard -> Box(
            modifier = Modifier
                .sduiNodeModifier(node.meta, modifier)
                .sduiInteractive(
                    a11y = node.meta.a11y,
                    context = context,
                    onClick = node.onTap?.let { act -> { context.ports.onAction(act, context) } },
                    onSecondaryClick = node.onSecondaryAction?.let { act -> { context.ports.onAction(act, context) } },
                ),
        ) {
            context.ports.SduiMediaCard(node, context)
        }
        is LocalSlot -> SduiLocalSlotNode(node, context, modifier)
        is LocalDataBoundList -> SduiLocalDataBoundList(node, node.sourceKey, context, null, modifier)
    }
}

/**
 * Renders a child list in order; each child gets [childModifier] (default none). Used by every
 * container renderer.
 */
@Composable
fun SduiNodeList(nodes: List<SduiNode>, context: SduiRenderContext) {
    SduiNodeList(nodes, context, Modifier)
}

/**
 * Renders a child list where every child starts with [childModifier] (container stretch /
 * overlay sizing hook).
 */
@Composable
internal fun SduiNodeList(nodes: List<SduiNode>, context: SduiRenderContext, childModifier: Modifier) {
    for (index in nodes.indices) {
        SduiNode(nodes[index], context, childModifier)
    }
}

/**
 * Node-identity modifier chain applied by every renderer: meta test tag when declared, then the
 * caller's outer modifier.
 */
internal fun Modifier.sduiNodeModifier(meta: SduiNodeMeta, outer: Modifier): Modifier {
    val tag = meta.testTag
    val tagged = if (tag != null) this.testTag(tag) else this
    return tagged.then(outer)
}
